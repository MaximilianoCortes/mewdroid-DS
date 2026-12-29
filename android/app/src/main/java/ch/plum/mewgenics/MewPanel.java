package ch.plum.mewgenics;

import android.annotation.SuppressLint;
import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONObject;
import org.libsdl.app.SDLActivity;

import java.io.File;
import java.nio.charset.Charset;

/**
 * Panel de la pantalla de abajo (consolas con dos pantallas, como la AYN Thor), versión 4.
 *
 * Es una página (files/panel/index.html) que se ve en un WebView. Unas 4 veces por segundo este código le pasa:
 *  - las líneas de combate del registro del juego (quién empieza turno, qué habilidad usa, quién cae…), y
 *  - la ficha en directo de quien juega y de todas las unidades, leída de la memoria del juego (nativeLive).
 * La página manda las acciones al juego con las teclas que el propio juego tiene asignadas (Q, W…T, 1-3, F5, Esc).
 *
 * El paquete files/panel/ lleva dibujos y textos del juego: lo hace la app en el aparato con la copia de cada cual
 * (Prepare, panelkit); no va dentro del APK. Si falta, no hay panel y el lanzador lo dice (ver displayFor).
 */
final class MewPanel extends Presentation {
    static native byte[] nativePollLog();
    static native String nativeLive(boolean force);
    static native void nativeCaja(long id);
    static native void nativeMoverSala(long id, String hab);
    static native String nativeCajaEstado();
    static native String nativeGatos(boolean todo);
    static native String nativePartida();
    static native long nativePanelEpoch();
    static native boolean nativeInCombat();

    private static final Charset CP1252 = Charset.forName("windows-1252");

    private final MewActivity act;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView web;
    private boolean running, ready, nativeOk = true;
    private String panelProfile = Launcher.PROFILE_AMOLED;
    private boolean amoledBg = true;
    private int pollMs = 320;
    private int dimSecs = 60;
    private String lastLive = null, lastCaja = "";   // null: la primera vez se avisa siempre, aunque no haya combate
    private int lastToggles = -1;
    private long lastEpoch = -1;
    private int idleStreak = 0;
    // Lo escrito por el juego desde que empezó el combate. Al ir a otra aplicación y volver, el panel es nuevo: sin esto
    // no sabría los nombres de los gatos ni qué habilidades están gastadas. Solo se toca desde el hilo de la interfaz.
    private static final StringBuilder story = new StringBuilder();
    private boolean told;
    // partida guardada (fuera de combate): se relee en otro hilo cuando cambia el archivo
    private final java.util.concurrent.ExecutorService saveThread = java.util.concurrent.Executors.newSingleThreadExecutor();
    private long saveSeen = -1, saveCheckedAt;
    private String saveName;             // la partida que el juego tiene abierta
    private volatile boolean saveBusy;
    private File indexFile;
    private String currentLang = "";
    private long langFileMtime = -1, langCheckedAt;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            boolean active = frame();
            long activeMs = Math.max(120, Math.min(1000, pollMs));
            long idleMs = idleStreak >= 12 ? Math.max(2200, activeMs * 4) : Math.min(1600, activeMs * 2 + 160);
            long delay = active ? activeMs : idleMs;
            if (running) ui.postDelayed(this, delay);
        }
    };

    /** Wake polling immediately after player touch or gamepad input so lower polling feels 100% instant. */
    void wakeSoon() {
        if (!running) return;
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, 45);
    }

    void trimMemory() {
        ui.post(() -> {
            if (web != null) {
                try { web.clearCache(false); } catch (Throwable ignored) { }
            }
        });
    }

    void setPanelPower(String profile, boolean amoled, int pollIntervalMs, int dimSeconds) {
        ui.post(() -> {
            panelProfile = profile != null ? profile : Launcher.PROFILE_AMOLED;
            amoledBg = amoled;
            pollMs = Math.max(120, Math.min(1000, pollIntervalMs));
            dimSecs = Math.max(0, dimSeconds);
            if (web != null && ready) {
                web.evaluateJavascript(
                        "if(window.mew&&mew.setPanelPower)mew.setPanelPower("
                                + JSONObject.quote(panelProfile) + "," + amoledBg + "," + dimSecs + ")", null);
            }
        });
    }

    void cycleCard(int dir) {
        ui.post(() -> {
            if (web != null && ready) web.evaluateJavascript("if(window.mew&&mew.cycleCard)mew.cycleCard(" + dir + ")", null);
        });
    }

    void cycleTab(int dir) {
        ui.post(() -> {
            if (web != null && ready) web.evaluateJavascript("if(window.mew&&mew.cycleTab)mew.cycleTab(" + dir + ")", null);
        });
    }

    void dpadMove(int dx, int dy) {
        ui.post(() -> {
            if (web != null && ready) web.evaluateJavascript("if(window.mew&&mew.dpadMove)mew.dpadMove(" + dx + "," + dy + ")", null);
        });
    }

    void dpadConfirm() {
        ui.post(() -> {
            if (web != null && ready) web.evaluateJavascript("if(window.mew&&mew.dpadConfirm)mew.dpadConfirm()", null);
        });
    }

    void dpadCancel() {
        ui.post(() -> {
            if (web != null && ready) web.evaluateJavascript("if(window.mew&&mew.dpadCancel)mew.dpadCancel()", null);
        });
    }

    void dpadClear() {
        ui.post(() -> {
            if (web != null && ready) web.evaluateJavascript("if(window.mew&&mew.dpadClear)mew.dpadClear()", null);
        });
    }

    /** ¿Está el paquete del panel (files/panel/) copiado en el aparato? */
    static boolean installed(Context ctx) {
        return new File(dir(ctx), "index.html").isFile();
    }

    static File dir(Context ctx) { return GameProfile.panelDir(ctx); }

    /**
     * La pantalla donde va el panel, o null si no toca: una segunda pantalla, el paquete copiado y la casilla del
     * lanzador puesta. En builds Beta no verificadas la parte nativa degrada de forma segura sin colgar el juego.
     */
    static Display displayFor(android.app.Activity ctx) {
        if (!installed(ctx)) return null;
        if (!ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE).getBoolean(Launcher.PREF_PANEL, true)) return null;
        return findSecondDisplay(ctx);
    }

    /** La segunda pantalla, o null si el aparato solo tiene una. */
    static Display findSecondDisplay(Context ctx) {
        DisplayManager dm = (DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) return null;
        Display[] ds = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (ds.length > 0) return ds[0];
        for (Display d : dm.getDisplays()) if (d.getDisplayId() != Display.DEFAULT_DISPLAY) return d;
        return null;
    }

    /** Idioma del panel, el del juego (current_language en settings.txt): los europeos que tiene el juego; los demás, «en». */
    static String panelLanguage(String game) {
        switch (game) {
            case "sp": case "es": return "es";
            case "fr": case "de": case "it": case "ru": return game;
            case "pt-br": case "pt": return "pt";
            default: return "en";
        }
    }

    private static File settingsFile(android.app.Activity ctx) {
        String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(ctx);
        File f = GameSettings.file(Launcher.userDir(ctx), sid);
        return f.isFile() ? f : null;
    }

    /** Idioma del panel, el del juego (current_language en settings.txt de la cuenta activa). */
    private static String language(android.app.Activity ctx) {
        File f = settingsFile(ctx);
        if (f != null) try (java.util.Scanner s = new java.util.Scanner(f, "UTF-8")) {
            while (s.hasNextLine()) {
                String l = s.nextLine().trim();
                if (l.startsWith("current_language ")) return panelLanguage(l.substring(17).trim());
            }
        } catch (java.io.IOException e) { Log.w("Mewgenics", "panel language: " + e); }
        return panelLanguage(java.util.Locale.getDefault().getLanguage());   // primer arranque
    }

    MewPanel(MewActivity act, Display display) {
        super(act, display);
        this.act = act;
    }

    @SuppressLint({ "SetJavaScriptEnabled", "AddJavascriptInterface" })
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Que tocar el panel no le quite el foco (ni el teclado) al juego.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        panelProfile = act.panelProfileState();
        amoledBg = act.panelAmoledBgState();
        pollMs = act.panelPollMsState();
        dimSecs = act.panelDimSecsState();
        File dir = dir(act);
        try { Prepare.page(act, dir); } catch (java.io.IOException e) { Log.w("Mewgenics", "panel: " + e); }
        indexFile = new File(dir, "index.html");
        web = new WebView(getContext());
        web.setBackgroundColor(Color.BLACK);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(WebView.OVER_SCROLL_NEVER);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);          // ajustes del panel (localStorage)
        s.setAllowFileAccess(true);            // dibujos y letra del paquete
        s.setAllowContentAccess(false);
        s.setSupportZoom(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        web.addJavascriptInterface(new Bridge(), "Mew");
        web.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                ready = true; lastLive = null; lastCaja = ""; lastToggles = -1; saveSeen = -1; told = false;
                v.evaluateJavascript(
                        "if(window.mew&&mew.setPanelPower)mew.setPanelPower("
                                + JSONObject.quote(panelProfile) + "," + amoledBg + "," + dimSecs + ")", null);
            }
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView v, android.webkit.WebResourceRequest r) {
                try {
                    android.net.Uri u = r != null ? r.getUrl() : null;
                    String p = u != null ? u.getPath() : null;
                    int idx = p != null ? p.indexOf("/steam-icon/") : -1;
                    if (idx >= 0) {
                        String name = p.substring(idx + "/steam-icon/".length());
                        File f = ch.plum.mewgenics.steam.SteamIconCache.cachedFile(act, name);
                        if (f != null) {
                            return new android.webkit.WebResourceResponse(
                                    ch.plum.mewgenics.steam.SteamIconCache.mimeTypeFor(f.getName()),
                                    null,
                                    new java.io.FileInputStream(f));
                        }
                    }
                } catch (Throwable ignored) { }
                return super.shouldInterceptRequest(v, r);
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, android.webkit.WebResourceRequest r) { return true; }
        });
        setContentView(web);
        File sf = settingsFile(act);
        langFileMtime = sf != null ? sf.lastModified() : -1L;
        currentLang = language(act);
        web.loadUrl(indexFile.toURI() + "?lang=" + currentLang + "#" + currentLang);
    }

    /** Detects language changes made inside the game's menu and reloads the panel live. */
    private boolean checkLanguage() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - langCheckedAt < 2000) return false;
        langCheckedAt = now;
        File sf = settingsFile(act);
        long mt = sf != null ? sf.lastModified() : -1L;
        if (mt == langFileMtime) return false;
        langFileMtime = mt;
        String nl = language(act);
        if (nl.equals(currentLang) || web == null || indexFile == null) return false;
        Log.i("Mewgenics", "panel language changed: " + currentLang + " -> " + nl);
        currentLang = nl;
        ready = false;
        web.loadUrl(indexFile.toURI() + "?lang=" + currentLang + "#" + currentLang);
        return true;
    }

    @Override protected void onStart() {
        super.onStart();
        if (web != null) {
            web.onResume();
            web.resumeTimers();
        }
        running = true;
        ui.removeCallbacks(tick);
        ui.post(tick);
    }

    @Override protected void onStop() {
        running = false;
        ui.removeCallbacks(tick);
        if (web != null) {
            web.onPause();
            web.pauseTimers();
        }
        super.onStop();
    }

    // ---- Bucle: registro + memoria del juego → página (event-driven + backoff adaptativo) ------

    private boolean frame() {
        if (web == null || !ready) return false;
        if (checkLanguage()) return true;
        boolean changed = false;
        try {
            int tg = (act.panelGetMouseMode() != 0 ? 1 : 0) | (act.panelGetMiddleHold() ? 2 : 0);
            if (tg != lastToggles) {
                lastToggles = tg;
                changed = true;
                web.evaluateJavascript("mew.toggles(" + ((tg & 1) != 0) + "," + ((tg & 2) != 0) + ")", null);
            }
            if (!nativeOk) return false;

            boolean inCombat = nativeInCombat();
            act.onPanelCombatState(inCombat);

            long ep = nativePanelEpoch();
            boolean epochChanged = (ep != lastEpoch);
            if (epochChanged) {
                lastEpoch = ep;
                changed = true;
                idleStreak = 0;
            } else {
                idleStreak++;
            }

            // When idle outside combat and nothing changed natively, only recheck saves every ~6 ticks (3s)
            if (!epochChanged && !inCombat && told && (idleStreak % 6) != 0) {
                return false;
            }

            checkSave();
            String caja = nativeCajaEstado();   // ¿casa cargada?, gatos en la caja de aventura y respuesta a «a la caja»
            if (caja != null && !caja.equals(lastCaja)) { lastCaja = caja; changed = true; web.evaluateJavascript("mew.caja(" + caja + ")", null); }
            String gatos = nativeGatos(!told);   // características, vida y habitaciones, calculadas por el juego
            if (gatos != null) { changed = true; web.evaluateJavascript("mew.reales(" + gatos + ")", null); }
            if (!told) {
                told = true;
                if (story.length() > 0) web.evaluateJavascript("mew.repasar(" + JSONObject.quote(story.toString()) + ")", null);
            }
            byte[] raw = nativePollLog();
            if (raw != null) { remember(new String(raw, CP1252)); changed = true; }
            String live = nativeLive(lastLive == null);
            if ("=".equals(live)) {
                if (raw == null) return changed;
                live = lastLive != null ? lastLive : "";
            } else {
                if (live == null) live = "";
                if (raw == null && live.equals(lastLive)) return changed;
                lastLive = live;
            }
            changed = true;
            String lines = raw == null ? "" : new String(raw, CP1252);
            web.evaluateJavascript("mew.recibir(" + JSONObject.quote(lines) + "," + (live.isEmpty() ? "null" : live) + ")", null);
            return true;
        } catch (Throwable t) {
            nativeOk = false;   // libmain.so sin estas funciones: la página se queda con lo que tenga
            Log.w("Mewgenics", "panel: " + t);
            return false;
        }
    }

    private static void remember(String lines) {
        int i = lines.lastIndexOf("LOAD LEVEL");
        if (i >= 0) { story.setLength(0); lines = lines.substring(i); }
        if (story.length() + lines.length() < 400_000) story.append(lines);
    }

    /** Al cargar una partida y luego cada 3 s: si ha cambiado, la lee (en otro hilo) y se la pasa a la página. Cuál es lo dice el juego. */
    private void checkSave() {
        long now = android.os.SystemClock.uptimeMillis();
        String name = nativePartida();
        if (name == null) return;
        if (!name.equals(saveName)) { saveName = name; saveSeen = -1; saveCheckedAt = 0; }
        if (saveBusy || now - saveCheckedAt < 3000) return;
        saveCheckedAt = now;
        File sav = MewSave.find(Launcher.userDir(act), name);
        if (sav == null || sav.lastModified() == saveSeen) return;
        final long mt = sav.lastModified();
        saveBusy = true;
        final File cache = act.getCacheDir();
        saveThread.execute(() -> {
            String json = MewSave.read(sav, cache);
            ui.post(() -> {
                saveBusy = false;
                if (json == null || web == null || !ready || !name.equals(saveName)) return;
                saveSeen = mt;
                web.evaluateJavascript("mew.partida(" + json + ")", null);
            });
        });
    }

    // ---- Lo que la página puede pedir ----------------------------------------------------------

    private final class Bridge {
        /** Pulsar una tecla del juego: Q, W, E, R, T, Y, 1, 2, 3, F5 o ESC. */
        @JavascriptInterface public void tecla(String k) {
            final int code = keyFor(k);
            if (code == 0) return;
            ui.post(() -> {
                try {
                    SDLActivity.onNativeKeyDown(code);
                    ui.postDelayed(() -> { try { SDLActivity.onNativeKeyUp(code); } catch (Throwable ignored) { } }, 70);
                    wakeSoon();
                } catch (Throwable t) { Log.w("Mewgenics", "panel tecla " + k + ": " + t); }
            });
        }

        @JavascriptInterface public void vibrar(int ms) {
            ui.post(() -> { if (web != null) web.performHapticFeedback(ms >= 40 ? HapticFeedbackConstants.LONG_PRESS : HapticFeedbackConstants.VIRTUAL_KEY,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING); });
        }

        /** Mete en la caja de aventura al gato con esta clave (la de la tabla cats de la partida); con «-clave», lo saca. */
        @JavascriptInterface public void caja(String id) {
            try { nativeCaja(Long.parseLong(id)); wakeSoon(); } catch (Throwable t) { Log.w("Mewgenics", "panel caja: " + t); }
        }

        /** Mueve un gato de la casa directamente a la habitación indicada (p. ej. "Attic", "Floor1_Large"). */
        @JavascriptInterface public void moverSala(String id, String hab) {
            try {
                if (hab != null && !hab.isEmpty()) {
                    nativeMoverSala(Long.parseLong(id), hab);
                    wakeSoon();
                }
            } catch (Throwable t) { Log.w("Mewgenics", "panel moverSala: " + t); }
        }

        /** El siguiente toque arriba es clic derecho (examinar). Devuelve si queda puesto. */
        @JavascriptInterface public boolean examinar() {
            boolean on = act.panelGetMouseMode() == 0;
            act.panelSetMouseMode(on ? 1 : 0);
            lastToggles = -1;
            wakeSoon();
            return on;
        }

        /** Vista táctica (mantener Ctrl) puesta o quitada. Devuelve si queda puesta. */
        @JavascriptInterface public boolean tactica() {
            boolean on = !act.panelGetMiddleHold();
            act.panelSetMiddleHold(on);
            lastToggles = -1;
            wakeSoon();
            return on;
        }

        /** Trackpad fallback: relative cursor delta on top display. */
        @JavascriptInterface public void trackpadMove(float dx, float dy) {
            act.safeInjectMouseRel(dx, dy);
        }

        /** Trackpad fallback: synthetic mouse click (1=left, 2=middle, 3=right). */
        @JavascriptInterface public void trackpadClick(int btn) {
            act.safeInjectMouseClick(btn);
        }

        /** Trackpad / zoom buttons: native engine mouse wheel zoom. */
        @JavascriptInterface public void trackpadWheel(float dy) {
            act.safeInjectMouseWheel(dy);
        }

        /** Sync bottom-panel D-Pad ownership & engagement with MewActivity so native board shortcuts always work while aiming. */
        @JavascriptInterface public void setDpadMode(boolean ownsDpad, boolean engaged) {
            act.setPanelInputMode(ownsDpad, engaged);
        }

        /** Toggle optional experimental Clean Top Screen live. */
        @JavascriptInterface public boolean cleanHudToggle() {
            return act.panelToggleCleanHud();
        }

        @JavascriptInterface public boolean cleanHudState() {
            return act.panelIsCleanHud();
        }

        /** Toggle optional experimental Combat Auto-Zoom live. */
        @JavascriptInterface public boolean combatZoomToggle() {
            return act.panelToggleCombatZoom();
        }

        @JavascriptInterface public boolean combatZoomState() {
            return act.panelIsCombatZoom();
        }

        /** Toggle live Right-Stick cursor aiming (swaps Right Stick <-> Left Stick). */
        @JavascriptInterface public boolean rightStickAimToggle() {
            return act.panelToggleRightStickAim();
        }

        @JavascriptInterface public boolean rightStickAimState() {
            return act.panelIsRightStickAim();
        }

        /** Granular AMOLED / Eco bottom-screen power profile bridge (never overrides hardware brightness). */
        @JavascriptInterface public String panelPowerJson() {
            return act.panelPowerJson();
        }

        @JavascriptInterface public String panelProfileState() {
            return act.panelProfileState();
        }

        @JavascriptInterface public String cyclePanelProfile() {
            return act.panelCycleProfile();
        }

        @JavascriptInterface public void setAmoledBg(boolean on) {
            act.panelSetAmoledBg(on);
        }

        @JavascriptInterface public void setPanelDimSecs(int secs) {
            act.panelSetDimSecs(secs);
        }

        @JavascriptInterface public boolean ecoAmoledState() {
            return act.panelIsEcoAmoled();
        }

        /** Toggle lid-close auto-pause live. */
        @JavascriptInterface public boolean lidAutoPauseToggle() {
            return act.panelToggleLidAutoPause();
        }

        @JavascriptInterface public boolean lidAutoPauseState() {
            return act.panelIsLidAutoPause();
        }

        /** JSON snapshot of Steam account, Cloud status, and full official Steam achievements + progress for bottom HUD. */
        @JavascriptInterface public String steamHud() {
            try {
                ch.plum.mewgenics.steam.SteamSession s = ch.plum.mewgenics.steam.SteamSessionStore.load(act);
                java.util.List<ch.plum.mewgenics.steam.SteamAchievementEntry> all =
                        ch.plum.mewgenics.steam.SteamClientService.getAchievementsList(act);
                int unlocked = 0;
                org.json.JSONArray arr = new org.json.JSONArray();
                java.util.List<String> toPrefetch = new java.util.ArrayList<>();
                for (ch.plum.mewgenics.steam.SteamAchievementEntry a : all) {
                    if (a.getUnlocked()) unlocked++;
                    org.json.JSONObject item = new org.json.JSONObject();
                    item.put("id", a.getApiName());
                    item.put("n", a.getDisplayName().isEmpty() ? a.getApiName() : a.getDisplayName());
                    item.put("d", a.getDescription());
                    item.put("u", a.getUnlocked());
                    item.put("h", a.getHidden());
                    item.put("t", a.getUnlockTime());
                    String rawIc = a.getUnlocked()
                            ? a.getIcon()
                            : (!a.getIconGray().isEmpty() ? a.getIconGray() : a.getIcon());
                    String safeIc = ch.plum.mewgenics.steam.SteamIconCache.sanitizeName(rawIc);
                    if (!safeIc.isEmpty()) {
                        if (ch.plum.mewgenics.steam.SteamIconCache.cachedFile(act, safeIc) != null) {
                            item.put("ic", safeIc);
                        } else {
                            toPrefetch.add(rawIc);
                        }
                    }
                    if (a.getProgressMax() > 0) {
                        item.put("pc", a.getProgressCur());
                        item.put("pm", a.getProgressMax());
                    }
                    arr.put(item);
                }
                if (!toPrefetch.isEmpty()) {
                    ch.plum.mewgenics.steam.SteamIconCache.prefetchIconsAsync(act, toPrefetch, () -> {
                        if (web != null && ready) {
                            web.evaluateJavascript("if(window.mew&&mew.refreshSteam)mew.refreshSteam()", null);
                        }
                    });
                }
                org.json.JSONObject j = new org.json.JSONObject();
                j.put("loggedIn", s.isValid());
                j.put("persona", s.getPersonaName().isEmpty() ? s.getAccountName() : s.getPersonaName());
                j.put("steamId", String.valueOf(s.getSteamId64()));
                j.put("beta", GameProfile.isCloudPushBlocked(act));
                j.put("cloud", s.getLastCloudSummary());
                j.put("unlocked", unlocked);
                j.put("total", all.size());
                j.put("items", arr);
                return j.toString();
            } catch (Throwable t) {
                return "{\"loggedIn\":false,\"unlocked\":0,\"total\":0,\"items\":[]}";
            }
        }

        /** Triggers a non-blocking Steam achievements/schema refresh and re-renders #steamHud when done. */
        @JavascriptInterface public void refreshSteamAchievements() {
            ch.plum.mewgenics.steam.SteamUiController.refreshAchievementsAsync(act, () -> {
                if (web != null && ready) {
                    web.evaluateJavascript("if(window.mew&&mew.refreshSteam)mew.refreshSteam()", null);
                }
            });
        }

        /** Shows a live preview of the top-screen bottom-right Steam achievement toast popup. */
        @JavascriptInterface public void testAchievementToast() {
            ch.plum.mewgenics.steam.SteamNativeBridge.triggerTestAchievementToast(act);
        }
    }

    private static int keyFor(String k) {
        if (k == null) return 0;
        switch (k) {
            case "Q": return KeyEvent.KEYCODE_Q;
            case "W": return KeyEvent.KEYCODE_W;
            case "E": return KeyEvent.KEYCODE_E;
            case "R": return KeyEvent.KEYCODE_R;
            case "T": return KeyEvent.KEYCODE_T;
            case "Y": return KeyEvent.KEYCODE_Y;
            case "1": return KeyEvent.KEYCODE_1;
            case "2": return KeyEvent.KEYCODE_2;
            case "3": return KeyEvent.KEYCODE_3;
            case "F5": return KeyEvent.KEYCODE_F5;
            case "ESC": return KeyEvent.KEYCODE_ESCAPE;
            default: return 0;
        }
    }
}
