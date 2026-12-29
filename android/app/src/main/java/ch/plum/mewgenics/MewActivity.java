package ch.plum.mewgenics;

import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;

/** Runs the recompiled game: SDL3 hosts the window, input and audio; libmain.so is the game. */
public class MewActivity extends SDLActivity {
    /** Longest side of the render surface for Ultra-Perf / Performance / Standard presets. */
    static final int RENDER_LOW = 960;
    static final int RENDER_PERF = 1280;
    static final int RENDER_MAX = 1920;

    static native void nativeSetMouseMode(int mode);
    static native int nativeGetMouseMode();
    static native void nativeSetMiddleHold(boolean on);
    static native boolean nativeGetMiddleHold();
    static native void nativeSetDisplayRefresh(int hz);
    static native void nativeSetFrameCap(int fps);
    static native void nativeTrimMemory(int level);
    static native void nativeSetCleanTopHud(boolean hide);
    static native void nativeInjectMouseRel(float dx, float dy);
    static native void nativeInjectMouseClick(int btn);
    static native void nativeInjectMouseWheel(float dy);
    private static native int nativeFrames();
    private static native void nativeDiag(String line);

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView btnRight, btnMid, btnFold;
    private LinearLayout pill;
    private LinearLayout achToastBox;
    private android.widget.ImageView achToastIcon;
    private TextView achToastTitle, achToastDesc;
    private final java.util.ArrayDeque<String[]> achToastQueue = new java.util.ArrayDeque<>();
    private String achToastCurrentIcon = "";
    private boolean achToastShowing = false;
    private final Runnable achToastHideTask = this::hideAchievementToast;
    private float requestedSurfaceRate = 0f;
    private boolean rateCallbackAttached = false;
    private final android.view.SurfaceHolder.Callback rateCallback = new android.view.SurfaceHolder.Callback() {
        @Override public void surfaceCreated(android.view.SurfaceHolder h) { }
        @Override public void surfaceDestroyed(android.view.SurfaceHolder h) { }
        @Override public void surfaceChanged(android.view.SurfaceHolder h, int f, int w, int t) {
            if (android.os.Build.VERSION.SDK_INT >= 30 && requestedSurfaceRate > 0f) {
                try {
                    h.getSurface().setFrameRate(requestedSurfaceRate,
                            android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                } catch (RuntimeException e) {
                    Log.w("Mewgenics", "screen rate", e);
                }
            }
        }
    };
    private boolean folded;
    private int lastPillRm = -1;
    private boolean lastPillMh = false;
    private MewPanel panel;
    private boolean resumed;
    private boolean thorControlsEnabled = true;
    private boolean cleanTopHudEnabled = false;
    private boolean combatZoomEnabled = false;
    private boolean rightStickAimEnabled = false;
    private boolean lidAutoPauseEnabled = true;
    private String panelProfile = Launcher.PROFILE_AMOLED;
    private boolean panelAmoledBg = true;
    private int panelPollMs = 320;
    private int panelDimSecs = 60;
    private boolean lidClosedPaused = false;
    private boolean cleanHudApplied = false;
    private boolean combatZoomed = false;
    private boolean panelInCombat = false;
    private volatile boolean panelOwnsDpad = false;
    private volatile boolean panelDpadEngaged = false;
    private int lastHatX = 0, lastHatY = 0;
    private long lastDpadMs = 0;
    private android.hardware.SensorManager sensorManager;
    private android.hardware.Sensor hingeSensor;
    private boolean screenReceiverRegistered = false;
    private final android.content.BroadcastReceiver screenStateReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context context, android.content.Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (android.content.Intent.ACTION_SCREEN_OFF.equals(act)) {
                enterLidPause("screen_off");
            } else if (android.content.Intent.ACTION_SCREEN_ON.equals(act)) {
                exitLidPause("screen_on");
            }
        }
    };
    private final android.hardware.SensorEventListener hingeListener = new android.hardware.SensorEventListener() {
        @Override public void onSensorChanged(android.hardware.SensorEvent event) {
            if (!lidAutoPauseEnabled || event.values == null || event.values.length == 0) return;
            float angle = event.values[0];
            if (angle <= 18f && !lidClosedPaused) {
                enterLidPause("hinge=" + Math.round(angle));
            } else if (angle >= 35f && lidClosedPaused) {
                exitLidPause("hinge=" + Math.round(angle));
            }
        }
        @Override public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) { }
    };
    /** La segunda pantalla puede aparecer o irse con el juego abierto (funda, cable, plegado). */
    private final android.hardware.display.DisplayManager.DisplayListener displayListener =
            new android.hardware.display.DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) { if (resumed && !lidClosedPaused) showPanel(); }
        @Override public void onDisplayRemoved(int id) {
            if (panel != null && panel.getDisplay().getDisplayId() == id) { hidePanel(); if (resumed && !lidClosedPaused) showPanel(); }
        }
        @Override public void onDisplayChanged(int id) {
            if (!lidAutoPauseEnabled || id != android.view.Display.DEFAULT_DISPLAY) return;
            android.view.Display def = displays().getDisplay(android.view.Display.DEFAULT_DISPLAY);
            if (def == null) return;
            int st = def.getState();
            if (st == android.view.Display.STATE_OFF && !lidClosedPaused) {
                enterLidPause("display_off");
            } else if (st == android.view.Display.STATE_ON && lidClosedPaused) {
                exitLidPause("display_on");
            }
        }
    };
    private final Runnable syncTask = new Runnable() {
        @Override public void run() {
            syncPillState();
            ui.postDelayed(this, 180);
        }
    };

    @Override protected String[] getLibraries() {
        return new String[] { "SDL3", "main" };
    }

    @Override protected String[] getArguments() {
        return new String[] { Launcher.gameDir(this).getAbsolutePath(), Launcher.userDir(this).getAbsolutePath() };
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override protected void onCreate(Bundle b) {
        branchEnv();
        if (MewPanel.displayFor(this) != null) {
            GameSettings.endTurnKey(Launcher.userDir(this), ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this));
        }
        SharedPreferences bootPrefs = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        try { android.system.Os.setenv("W64_PICTURES", new String[] { "light", "smooth", "pc" }[Launcher.pictures(this)], true); }
        catch (Exception e) { Log.w("mew", "setenv W64_PICTURES", e); }
        try { android.system.Os.setenv("W64_EFFECTS", bootPrefs.getBoolean(Launcher.PREF_EFFECTS, false) ? "light" : "full", true); }
        catch (Exception e) { Log.w("mew", "setenv W64_EFFECTS", e); }
        try { android.system.Os.setenv("W64_WEATHER", bootPrefs.getBoolean(Launcher.PREF_WEATHER, false) ? "light" : "full", true); }
        catch (Exception e) { Log.w("mew", "setenv W64_WEATHER", e); }
        try { android.system.Os.setenv("W64_FP16", bootPrefs.getBoolean(Launcher.PREF_FP16_SHADERS, false) ? "1" : "0", true); }
        catch (Exception e) { Log.w("mew", "setenv W64_FP16", e); }
        try { android.system.Os.setenv("W64_FRAME_SKIP", bootPrefs.getBoolean(Launcher.PREF_FRAME_SKIP, false) ? "1" : "0", true); }
        catch (Exception e) { Log.w("mew", "setenv W64_FRAME_SKIP", e); }
        boolean perf = bootPrefs.getBoolean(Launcher.PREF_PERF, false);
        perfEnv(perf);   // before SDL starts the game thread, which reads them once
        super.onCreate(b);
        ch.plum.mewgenics.steam.SteamNativeBridge.attachToNative(this);
        SharedPreferences prefs = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        if (perf) {
            perfThread = new android.os.HandlerThread("mew-perf");
            perfThread.start();
            new Handler(perfThread.getLooper()).postDelayed(perfTask, 5000);
        }
        int renderMode = getIntent() != null && getIntent().hasExtra(Launcher.PREF_RENDER_MODE)
                ? getIntent().getIntExtra(Launcher.PREF_RENDER_MODE, 1)
                : Launcher.getRenderMode(prefs);
        boolean showPill = getIntent() != null && getIntent().hasExtra(Launcher.PREF_TOUCH_PILL)
                ? getIntent().getBooleanExtra(Launcher.PREF_TOUCH_PILL, false)
                : prefs.getBoolean(Launcher.PREF_TOUCH_PILL, false);
        thorControlsEnabled = getIntent() != null && getIntent().hasExtra(Launcher.PREF_THOR_CONTROLS)
                ? getIntent().getBooleanExtra(Launcher.PREF_THOR_CONTROLS, true)
                : prefs.getBoolean(Launcher.PREF_THOR_CONTROLS, true);
        cleanTopHudEnabled = getIntent() != null && getIntent().hasExtra(Launcher.PREF_CLEAN_TOP_HUD)
                ? getIntent().getBooleanExtra(Launcher.PREF_CLEAN_TOP_HUD, false)
                : prefs.getBoolean(Launcher.PREF_CLEAN_TOP_HUD, false);
        combatZoomEnabled = getIntent() != null && getIntent().hasExtra(Launcher.PREF_COMBAT_ZOOM)
                ? getIntent().getBooleanExtra(Launcher.PREF_COMBAT_ZOOM, false)
                : prefs.getBoolean(Launcher.PREF_COMBAT_ZOOM, false);
        lidAutoPauseEnabled = getIntent() != null && getIntent().hasExtra(Launcher.PREF_LID_AUTOPAUSE)
                ? getIntent().getBooleanExtra(Launcher.PREF_LID_AUTOPAUSE, true)
                : prefs.getBoolean(Launcher.PREF_LID_AUTOPAUSE, true);
        panelProfile = Launcher.getPanelProfile(prefs);
        panelAmoledBg = Launcher.getPanelAmoledBg(prefs);
        panelPollMs = Launcher.getPanelPollMs(prefs);
        panelDimSecs = Launcher.getPanelDimSecs(prefs);
        rightStickAimEnabled = prefs.getBoolean(Launcher.PREF_RIGHT_STICK_AIM, false);
        org.libsdl.app.SDLControllerManager.swapSticksForAim = rightStickAimEnabled;
        initLidMonitoring();
        keepBarsHidden();
        applyRenderScale(renderMode);
        syncDisplayRefreshRate(MewPanel.displayFor(this) != null);
        if (showPill) {
            installMousePill(prefs);
        }
        if (mLayout != null && gameFrames() == 0) mLayout.addView(new LoadingView(this), new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        installAchievementToastOverlay();
        ch.plum.mewgenics.steam.SteamNativeBridge.setAchievementToastListener((apiName, title, desc, iconName) ->
                showAchievementToast(title, desc, iconName));
    }

    private void initLidMonitoring() {
        try {
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.content.Intent.ACTION_SCREEN_OFF);
            f.addAction(android.content.Intent.ACTION_SCREEN_ON);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenStateReceiver, f, RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenStateReceiver, f);
            }
            screenReceiverRegistered = true;
        } catch (Throwable t) {
            Log.w("Mewgenics", "screenStateReceiver: " + t);
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                sensorManager = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
                if (sensorManager != null) {
                    hingeSensor = sensorManager.getDefaultSensor(android.hardware.Sensor.TYPE_HINGE_ANGLE);
                }
            } catch (Throwable t) {
                Log.w("Mewgenics", "hingeSensor: " + t);
            }
        }
    }

    private void enterLidPause(String reason) {
        if (!lidAutoPauseEnabled || lidClosedPaused) return;
        lidClosedPaused = true;
        Log.i("Mewgenics", "Lid-close auto-pause (" + reason + "): pausing game & powering down second screen");
        try {
            if (gameFrames() > 0) {
                SDLActivity.onNativeKeyDown(android.view.KeyEvent.KEYCODE_ESCAPE);
                SDLActivity.onNativeKeyUp(android.view.KeyEvent.KEYCODE_ESCAPE);
            }
        } catch (Throwable ignored) { }
        try {
            pauseNativeThread();
        } catch (Throwable ignored) { }
        try {
            nativeTrimMemory(80);
        } catch (Throwable ignored) { }
        try {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Throwable ignored) { }
        hidePanel();
        ch.plum.mewgenics.steam.SteamNativeBridge.onActivityStop(this);
        ch.plum.mewgenics.steam.SteamCloudWorker.enqueue(this, 8L);
    }

    private void exitLidPause(String reason) {
        if (!lidClosedPaused) return;
        lidClosedPaused = false;
        Log.i("Mewgenics", "Lid-open resume (" + reason + ")");
        if (resumed) {
            try {
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } catch (Throwable ignored) { }
            try {
                resumeNativeThread();
            } catch (Throwable ignored) { }
            showPanel();
        }
    }

    private void branchEnv() {
        try {
            android.system.Os.setenv("W64_BRANCH", GameProfile.activeBranch(this), true);
            android.system.Os.setenv("W64_IS_BETA", GameProfile.isBetaBranch(this) ? "1" : "0", true);
            String sha = GameProfile.exeSha256(this);
            if (!sha.isEmpty()) android.system.Os.setenv("W64_EXE_SHA256", sha, true);
            ch.plum.mewgenics.steam.SteamSession ss = ch.plum.mewgenics.steam.SteamSessionStore.load(this);
            String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
            android.system.Os.setenv("W64_STEAM_ID", sid, true);
            String persona = ss.isValid()
                    ? (!ss.getPersonaName().isEmpty() ? ss.getPersonaName() : ss.getAccountName())
                    : "Player";
            if (!persona.isEmpty()) android.system.Os.setenv("W64_STEAM_PERSONA", persona, true);
        } catch (Exception e) {
            Log.w("mew", "setenv branchEnv", e);
        }
    }

    /**
     * "Performance report" in the launcher's More page: the runtime's sampling profiler (W64_PROF), import calls per
     * frame (W64_GLSTAT) and a [perf] line every 5 s (W64_FRAMESTAT, given the frame cap), plus a [diag] line with
     * the temperature state and free memory, which only Android can tell. All of it lands in runtime.log, which
     * Export log already sends. Off by default: the profiler costs a little speed.
     */
    private void perfEnv(boolean on) {
        String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
        String cap = GameSettings.get(Launcher.userDir(this), sid, GameSettings.FRAME_CAP);
        try { android.system.Os.setenv("W64_FRAME_CAP", cap != null ? cap : "30", true); }   // the performance hint's frame time
        catch (Exception e) { Log.w("mew", "setenv W64_FRAME_CAP", e); }
        String[][] vars = { { "W64_PROF", "1" }, { "W64_GLSTAT", "1" }, { "W64_FRAMESTAT", cap != null ? cap : "30" } };
        for (String[] v : vars) {
            try {
                if (on) android.system.Os.setenv(v[0], v[1], true); else android.system.Os.unsetenv(v[0]);
            } catch (Exception e) { Log.w("mew", "setenv " + v[0], e); }
        }
    }

    private android.os.HandlerThread perfThread;   // binder calls and /proc reads stay off the UI thread

    private static String procStatus() {
        StringBuilder out = new StringBuilder();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/status"))) {
            for (String l; (l = r.readLine()) != null; ) {
                if (l.startsWith("VmRSS:") || l.startsWith("VmSwap:")) {
                    long kb = Long.parseLong(l.replaceAll("[^0-9]", ""));
                    if (out.length() > 0) out.append(", ");
                    out.append(l.startsWith("VmRSS") ? "in RAM " : "swapped ").append(kb >> 10).append(" MB");
                }
            }
        } catch (Exception e) { return "?"; }
        return out.toString();
    }

    private static final String[] THERMAL = { "none", "light", "moderate", "severe", "critical", "emergency", "shutdown" };
    private final Runnable perfTask = new Runnable() {
        @Override public void run() {
            StringBuilder sb = new StringBuilder();
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && android.os.Build.VERSION.SDK_INT >= 29) {
                int t = pm.getCurrentThermalStatus();
                sb.append("thermal ").append(t >= 0 && t < THERMAL.length ? THERMAL[t] : String.valueOf(t));
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    float h = pm.getThermalHeadroom(10);
                    if (!Float.isNaN(h)) sb.append(String.format(java.util.Locale.US, " (headroom %.2f)", h));
                }
                sb.append(" | ");
            }
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                sb.append("memory free ").append(mi.availMem >> 20).append(" of ").append(mi.totalMem >> 20).append(" MB");
                if (mi.lowMemory) sb.append(" (LOW)");
            }
            sb.append(" | game ").append(procStatus());   // resident and swapped-out memory of this process
            try { nativeDiag(sb.toString()); } catch (Throwable ignored) { }
            if (perfThread != null) new Handler(perfThread.getLooper()).postDelayed(this, 5000);
        }
    };

    /** Frames shown, 0 while the game still loads. */
    static int gameFrames() { try { return nativeFrames(); } catch (Throwable t) { return 0; } }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (lidClosedPaused) {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isInteractive()) {
                lidClosedPaused = false;
                try { getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); } catch (Throwable ignored) { }
            }
        }
        if (!lidClosedPaused) showPanel();
        displays().registerDisplayListener(displayListener, ui);
        if (sensorManager != null && hingeSensor != null && lidAutoPauseEnabled) {
            try { sensorManager.registerListener(hingeListener, hingeSensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL); }
            catch (Throwable ignored) { }
        }
        if (pill != null && pill.getVisibility() == View.VISIBLE) {
            ui.removeCallbacks(syncTask);
            ui.postDelayed(syncTask, 200);
        }
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        org.libsdl.app.SDLControllerManager.suppressHatToGame = false;
        panelOwnsDpad = false;
        panelDpadEngaged = false;
        if (sensorManager != null && hingeSensor != null) {
            try { sensorManager.unregisterListener(hingeListener); } catch (Throwable ignored) { }
        }
        displays().unregisterDisplayListener(displayListener);
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (lidAutoPauseEnabled && pm != null && !pm.isInteractive()) {
            enterLidPause("pause_noninteractive");
        } else {
            hidePanel();
        }
        ui.removeCallbacks(syncTask);
    }

    /**
     * SDL hides the system bars with the old view flags, and Android 13 drops those when the previous window (the start
     * menu, a full-screen frontend) had the bars hidden already: the game then ran with both bars over it. Whenever the
     * bars come back they are hidden again; a swipe from the edge still shows them for a moment.
     */
    private void keepBarsHidden() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        getWindow().setDecorFitsSystemWindows(false);
        int bars = android.view.WindowInsets.Type.systemBars();
        android.view.View decor = getWindow().getDecorView();
        Runnable hide = () -> {
            android.view.WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            c.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(bars);
        };
        decor.post(hide);
        decor.setOnApplyWindowInsetsListener((v, in) -> {
            if (in.isVisible(android.view.WindowInsets.Type.statusBars()) || in.isVisible(android.view.WindowInsets.Type.navigationBars())) v.post(hide);
            return v.onApplyWindowInsets(in);
        });
    }

    private void applyRenderScale(int mode) {
        if (mSurface == null) return;
        if (mode == 2) return; // Native full resolution
        int cap = (mode == 3) ? RENDER_LOW : ((mode == 0) ? RENDER_PERF : RENDER_MAX);
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        int w = Math.max(dm.widthPixels, dm.heightPixels), h = Math.min(dm.widthPixels, dm.heightPixels);
        if (w <= cap) return;
        int sw = cap, sh = Math.round((float) h * cap / w);
        Log.i("Mewgenics", "render surface " + sw + "x" + sh + " (display " + w + "x" + h + ", mode " + mode + ")");
        mSurface.setLayoutParams(new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        mSurface.getHolder().setFixedSize(sw, sh);
        nativeSetenv("W64_RENDER_SIZE", sw + "x" + sh);
    }

    private void installMousePill(SharedPreferences prefs) {
        if (mLayout == null) return;
        pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.VERTICAL);
        pill.setGravity(Gravity.CENTER_HORIZONTAL);
        pill.setPadding(dp(4), dp(4), dp(4), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(155, 22, 18, 30));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.argb(110, 255, 214, 120));
        pill.setBackground(bg);

        // Drag handle + collapse toggle
        btnFold = makeBtn("≡ ›", 12, dp(38), dp(24));
        btnFold.setTextColor(Color.argb(200, 210, 200, 220));
        pill.addView(btnFold);

        // R = Right-Click (tap = next tap is right click, long-press = locked right click)
        btnRight = makeBtn("R", 15, dp(38), dp(36));
        btnRight.setOnClickListener(v -> {
            int cur = safeGetMouseMode();
            int next = (cur == 0) ? 1 : 0;
            safeSetMouseMode(next);
            syncPillState();
        });
        btnRight.setOnLongClickListener(v -> {
            int cur = safeGetMouseMode();
            safeSetMouseMode(cur == 2 ? 0 : 2);
            syncPillState();
            return true;
        });
        pill.addView(btnRight);

        // M = Middle-Click (toggles tactical view hold ON / OFF)
        btnMid = makeBtn("M", 15, dp(38), dp(36));
        btnMid.setOnClickListener(v -> {
            boolean cur = safeGetMiddleHold();
            safeSetMiddleHold(!cur);
            syncPillState();
        });
        pill.addView(btnMid);

        // Draggable handle: tap folds/unfolds, drag repositions pill anywhere on screen
        btnFold.setOnTouchListener(new View.OnTouchListener() {
            float downRx, downRy, startX, startY;
            boolean dragging;
            @Override public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRx = ev.getRawX(); downRy = ev.getRawY();
                    startX = pill.getX(); startY = pill.getY();
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = ev.getRawX() - downRx, dy = ev.getRawY() - downRy;
                    if (!dragging && (dx * dx + dy * dy) > dp(8) * dp(8)) dragging = true;
                    if (dragging) {
                        int pw = mLayout.getWidth(), ph = mLayout.getHeight();
                        float nx = Math.max(dp(4), Math.min(pw - pill.getWidth() - dp(4), startX + dx));
                        float ny = Math.max(dp(4), Math.min(ph - pill.getHeight() - dp(4), startY + dy));
                        pill.setX(nx); pill.setY(ny);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (dragging) {
                        prefs.edit().putFloat(Launcher.PREF_PILL_X, pill.getX()).putFloat(Launcher.PREF_PILL_Y, pill.getY()).apply();
                    } else {
                        folded = !folded;
                        btnRight.setVisibility(folded ? View.GONE : View.VISIBLE);
                        btnMid.setVisibility(folded ? View.GONE : View.VISIBLE);
                        btnFold.setText(folded ? "‹" : "≡ ›");
                    }
                    return true;
                }
                return false;
            }
        });

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        lp.addRule(RelativeLayout.CENTER_VERTICAL);
        lp.rightMargin = dp(8);
        mLayout.addView(pill, lp);

        // Restore saved drag position once laid out
        if (prefs.contains(Launcher.PREF_PILL_X) && prefs.contains(Launcher.PREF_PILL_Y)) {
            final float sx = prefs.getFloat(Launcher.PREF_PILL_X, -1f);
            final float sy = prefs.getFloat(Launcher.PREF_PILL_Y, -1f);
            pill.post(() -> {
                int pw = mLayout.getWidth(), ph = mLayout.getHeight();
                if (pw > 0 && ph > 0 && sx >= 0 && sy >= 0) {
                    pill.setX(Math.max(dp(4), Math.min(pw - pill.getWidth() - dp(4), sx)));
                    pill.setY(Math.max(dp(4), Math.min(ph - pill.getHeight() - dp(4), sy)));
                }
            });
        }
        lastPillRm = -1;
        syncPillState();
    }

    private TextView makeBtn(String label, float sp, int w, int h) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
        lp.topMargin = dp(3);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void styleBtn(TextView tv, int bgColor, int fgColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(bgColor);
        d.setCornerRadius(dp(10));
        tv.setBackground(d);
        tv.setTextColor(fgColor);
    }

    private void syncPillState() {
        if (btnRight == null || btnMid == null) return;
        int rm = safeGetMouseMode();
        boolean mh = safeGetMiddleHold();
        if (rm == lastPillRm && mh == lastPillMh) return;
        lastPillRm = rm;
        lastPillMh = mh;
        if (rm == 2) {
            btnRight.setText("R🔒");
            styleBtn(btnRight, Color.argb(230, 230, 110, 20), Color.WHITE);
        } else if (rm == 1) {
            btnRight.setText("R");
            styleBtn(btnRight, Color.argb(225, 245, 180, 40), Color.rgb(24, 18, 30));
        } else {
            btnRight.setText("R");
            styleBtn(btnRight, Color.argb(120, 65, 58, 82), Color.rgb(235, 230, 245));
        }

        if (mh) {
            styleBtn(btnMid, Color.argb(225, 65, 195, 235), Color.rgb(16, 22, 32));
        } else {
            styleBtn(btnMid, Color.argb(120, 65, 58, 82), Color.rgb(235, 230, 245));
        }
    }

    private int safeGetMouseMode()     { try { return nativeGetMouseMode(); } catch (Throwable t) { return 0; } }
    private void safeSetMouseMode(int m) { try { nativeSetMouseMode(m); } catch (Throwable t) {} }
    private boolean safeGetMiddleHold() { try { return nativeGetMiddleHold(); } catch (Throwable t) { return false; } }
    private void safeSetMiddleHold(boolean on) { try { nativeSetMiddleHold(on); } catch (Throwable t) {} }

    // ---- Panel de la segunda pantalla (opcional: sin ella, todo esto no hace nada) ---------------

    private android.hardware.display.DisplayManager displays() {
        return (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
    }

    private void showPanel() {
        if (panel != null && panel.isShowing()) return;
        try {
            android.view.Display d = MewPanel.displayFor(this);
            if (d == null) { syncDisplayRefreshRate(false); return; }
            panel = new MewPanel(this, d);
            panel.show();
            PanelBack.open(this, d);
            syncDisplayRefreshRate(true);
        } catch (Throwable t) {
            Log.w("Mewgenics", "panel: " + t);
            panel = null;
            syncDisplayRefreshRate(false);
        }
    }

    private void hidePanel() {
        applyCleanTopHud(false);
        if (panel == null) return;
        try { panel.dismiss(); } catch (Throwable ignored) { }
        panel = null;
        panelInCombat = false;
        panelOwnsDpad = false;
        panelDpadEngaged = false;
        org.libsdl.app.SDLControllerManager.suppressHatToGame = false;
        syncDisplayRefreshRate(false);
    }

    /**
     * Display refresh rate & ADPF pacing:
     * - Always notifies the native ADPF hint of the true frame cap (30/45/60/90) — never 120 Hz —
     *   so Snapdragon prime cores don't overclock at 30/45/60 FPS.
     * - For 45 and 90 FPS, picks an exact harmonic display mode (90/120 Hz) via FrameRate.pick()
     *   and requests it via preferredDisplayModeId + Surface.setFrameRate().
     * - For 30 and 60 FPS, requests 60 Hz when available (avoids dual-screen judder on AYN Thor
     *   and cuts AMOLED DDIC power vs 120 Hz with zero visual difference).
     */
    private void syncDisplayRefreshRate(boolean dualScreenActive) {
        int desiredCap = 30;
        try {
            String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
            String capStr = GameSettings.get(Launcher.userDir(this), sid, GameSettings.FRAME_CAP);
            if (capStr != null) desiredCap = Integer.parseInt(capStr.trim());
        } catch (Exception ignored) { }
        if (desiredCap < 30) desiredCap = 30;
        if (desiredCap > 120) desiredCap = 120;

        try {
            nativeSetFrameCap(desiredCap);
        } catch (Throwable ignored) { }

        try {
            android.view.Display d = getWindowManager().getDefaultDisplay();
            java.util.List<android.view.Display.Mode> same = FrameRate.sameSizeModes(d);
            float[] rates = FrameRate.rates(same);
            int modeIdx = (desiredCap == 30 || desiredCap == 60)
                    ? FrameRate.pick60(rates)
                    : FrameRate.pick(desiredCap, rates);
            float targetRate = modeIdx >= 0 ? same.get(modeIdx).getRefreshRate()
                    : (dualScreenActive ? Math.min(desiredCap, 60) : desiredCap);

            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            if (modeIdx >= 0) {
                lp.preferredDisplayModeId = same.get(modeIdx).getModeId();
                lp.preferredRefreshRate = targetRate;
            } else {
                lp.preferredDisplayModeId = 0;
                lp.preferredRefreshRate = targetRate;
            }
            getWindow().setAttributes(lp);

            requestedSurfaceRate = targetRate;
            if (android.os.Build.VERSION.SDK_INT >= 30 && mSurface != null && mSurface.getHolder() != null) {
                if (!rateCallbackAttached) {
                    mSurface.getHolder().addCallback(rateCallback);
                    rateCallbackAttached = true;
                }
                android.view.Surface surf = mSurface.getHolder().getSurface();
                if (surf != null && surf.isValid()) {
                    surf.setFrameRate(targetRate, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                }
            }
            int reportedHz = Math.max(30, Math.min(120, Math.round(targetRate)));
            nativeSetDisplayRefresh(reportedHz);
            Log.i("Mewgenics", "display sync: cap=" + desiredCap + " fps, display=" + targetRate
                    + " Hz (dual=" + dualScreenActive + ", modeIdx=" + modeIdx + ")");
        } catch (Throwable t) {
            Log.w("Mewgenics", "syncDisplayRefreshRate: " + t);
        }
    }

    // ---- Top-screen bottom-right Steam-style Achievement Toast Overlay (0 cost when GONE) -------

    private void installAchievementToastOverlay() {
        if (mLayout == null || achToastBox != null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(11), dp(9), dp(14), dp(9));
        box.setClickable(false);
        box.setFocusable(false);
        box.setFocusableInTouchMode(false);
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        box.setElevation(dp(10));

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.argb(238, 22, 28, 38));
        cardBg.setCornerRadius(dp(10));
        cardBg.setStroke(Math.max(2, dp(1)), Color.argb(220, 214, 168, 72));
        box.setBackground(cardBg);

        android.widget.FrameLayout iconFrame = new android.widget.FrameLayout(this);
        GradientDrawable iconBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] { Color.rgb(42, 36, 26), Color.rgb(18, 22, 30) });
        iconBg.setCornerRadius(dp(8));
        iconBg.setStroke(Math.max(2, dp(1)), Color.argb(215, 232, 188, 84));
        iconFrame.setBackground(iconBg);
        int pad = Math.max(2, dp(2));
        iconFrame.setPadding(pad, pad, pad, pad);

        achToastIcon = new android.widget.ImageView(this);
        achToastIcon.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        achToastIcon.setImageResource(R.drawable.ic_steam_trophy);
        achToastIcon.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(6));
            }
        });
        achToastIcon.setClipToOutline(true);
        iconFrame.addView(achToastIcon, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        iconLp.rightMargin = dp(11);
        box.addView(iconFrame, iconLp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView kicker = new TextView(this);
        kicker.setText(getString(R.string.steam_ach_unlocked));
        kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        kicker.setTypeface(Typeface.DEFAULT_BOLD);
        kicker.setTextColor(Color.rgb(232, 188, 84));
        kicker.setAllCaps(true);
        kicker.setLetterSpacing(0.08f);
        col.addView(kicker);

        achToastTitle = new TextView(this);
        achToastTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        achToastTitle.setTypeface(Typeface.DEFAULT_BOLD);
        achToastTitle.setTextColor(Color.rgb(246, 242, 233));
        achToastTitle.setMaxLines(2);
        achToastTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        achToastTitle.setMaxWidth(dp(245));
        col.addView(achToastTitle);

        achToastDesc = new TextView(this);
        achToastDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        achToastDesc.setTextColor(Color.rgb(184, 198, 214));
        achToastDesc.setMaxLines(2);
        achToastDesc.setEllipsize(android.text.TextUtils.TruncateAt.END);
        achToastDesc.setMaxWidth(dp(245));
        col.addView(achToastDesc);

        box.addView(col);
        box.setVisibility(View.GONE);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        lp.rightMargin = dp(18);
        lp.bottomMargin = dp(16);
        mLayout.addView(box, lp);
        achToastBox = box;
    }

    private void showAchievementToast(String title, String desc, String iconName) {
        if (title == null || title.trim().isEmpty()) return;
        ui.post(() -> {
            if (isFinishing() || achToastBox == null) return;
            achToastQueue.addLast(new String[] {
                    title.trim(),
                    desc != null ? desc.trim() : "",
                    iconName != null ? iconName.trim() : ""
            });
            if (!achToastShowing) pumpAchievementToast();
        });
    }

    private void pumpAchievementToast() {
        if (achToastBox == null) return;
        String[] next = achToastQueue.pollFirst();
        if (next == null) {
            achToastShowing = false;
            achToastCurrentIcon = "";
            achToastBox.setVisibility(View.GONE);
            return;
        }
        achToastShowing = true;
        achToastTitle.setText(next[0]);
        if (next[1].isEmpty()) {
            achToastDesc.setVisibility(View.GONE);
        } else {
            achToastDesc.setText(next[1]);
            achToastDesc.setVisibility(View.VISIBLE);
        }
        final String iconKey = next.length > 2 ? next[2] : "";
        achToastCurrentIcon = iconKey;
        if (achToastIcon != null) {
            android.graphics.Bitmap cached = iconKey.isEmpty() ? null
                    : ch.plum.mewgenics.steam.SteamIconCache.getCachedBitmap(this, iconKey);
            if (cached != null) {
                achToastIcon.setPadding(0, 0, 0, 0);
                achToastIcon.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                achToastIcon.setImageBitmap(cached);
            } else {
                int fp = dp(7);
                achToastIcon.setPadding(fp, fp, fp, fp);
                achToastIcon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
                achToastIcon.setImageResource(R.drawable.ic_steam_trophy);
                if (!iconKey.isEmpty()) {
                    ch.plum.mewgenics.steam.SteamIconCache.loadBitmapAsync(this, iconKey, bmp -> {
                        if (bmp != null && !isFinishing() && achToastIcon != null
                                && achToastShowing && iconKey.equals(achToastCurrentIcon)) {
                            achToastIcon.setPadding(0, 0, 0, 0);
                            achToastIcon.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
                            achToastIcon.setImageBitmap(bmp);
                        }
                        return kotlin.Unit.INSTANCE;
                    });
                }
            }
        }
        achToastBox.animate().cancel();
        achToastBox.setVisibility(View.VISIBLE);
        achToastBox.bringToFront();
        achToastBox.setAlpha(0f);
        achToastBox.setTranslationY(dp(26));
        achToastBox.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .start();
        ui.removeCallbacks(achToastHideTask);
        ui.postDelayed(achToastHideTask, 4200);
    }

    private void hideAchievementToast() {
        if (achToastBox == null) return;
        achToastBox.animate().cancel();
        achToastBox.animate()
                .alpha(0f)
                .translationY(dp(18))
                .setDuration(300)
                .withEndAction(() -> {
                    if (achToastBox != null) achToastBox.setVisibility(View.GONE);
                    pumpAchievementToast();
                })
                .start();
    }

    private boolean panelDpadActive() {
        return thorControlsEnabled && panel != null && panel.isShowing() && panelInCombat && panelOwnsDpad;
    }

    private void refreshHatSuppression() {
        org.libsdl.app.SDLControllerManager.suppressHatToGame = panelDpadActive();
    }

    void setPanelInputMode(boolean ownsDpad, boolean engaged) {
        panelOwnsDpad = ownsDpad;
        panelDpadEngaged = ownsDpad && engaged;
        refreshHatSuppression();
    }

    private static boolean pushed(MotionEvent e, int axis) { return Math.abs(e.getAxisValue(axis)) > 0.5f; }

    private void showPill(boolean on) {
        if (pill == null || on == (pill.getVisibility() == View.VISIBLE)) return;
        if (!on && (safeGetMouseMode() != 0 || safeGetMiddleHold())) return;
        pill.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
        ui.removeCallbacks(syncTask);
        if (on && resumed) {
            syncPillState();
            ui.postDelayed(syncTask, 180);
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            showPill(true);
            if (panel != null && panel.isShowing()) panel.wakeSoon();
        }
        return super.dispatchTouchEvent(event);
    }

    /** Route gamepad D-Pad HAT axes to bottom panel ONLY when bottom menu owns D-Pad;
     *  while aiming on top screen, enemy turn, pause, or menus, D-Pad passes natively to Mewgenics! */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (event.isFromSource(android.view.InputDevice.SOURCE_CLASS_JOYSTICK)
                && (pushed(event, MotionEvent.AXIS_X) || pushed(event, MotionEvent.AXIS_Y)
                || pushed(event, MotionEvent.AXIS_Z) || pushed(event, MotionEvent.AXIS_RZ)
                || pushed(event, MotionEvent.AXIS_HAT_X) || pushed(event, MotionEvent.AXIS_HAT_Y))) {
            showPill(false);
        }
        if (panelDpadActive() && event.isFromSource(android.view.InputDevice.SOURCE_CLASS_JOYSTICK)
                && event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            int hx = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_X));
            int hy = Math.round(event.getAxisValue(MotionEvent.AXIS_HAT_Y));
            if (hx != lastHatX || hy != lastHatY) {
                lastHatX = hx;
                lastHatY = hy;
                if (hx != 0 || hy != 0) {
                    lastDpadMs = android.os.SystemClock.uptimeMillis();
                    panelDpadEngaged = true;
                    panel.dpadMove(hx, hy);
                }
            }
        } else if (lastHatX != 0 || lastHatY != 0) {
            lastHatX = 0;
            lastHatY = 0;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    /**
     * Physical AYN Thor controls respecting Mewgenics native gamepad layout:
     *  - L2/R2 (LT/RT) are NEVER stolen -> stay native camera Zoom Out / Zoom In!
     *  - L1/R1 (LB/RB) cycle usable cards cleanly during combat (synced with bottom screen).
     *  - D-Pad navigates the structured bottom menu ONLY while player is choosing an action on their turn
     *    (or reading a bottom sheet); as soon as an ability/Move is selected to aim on the top screen,
     *    D-Pad immediately returns to Mewgenics so all native D-Pad board shortcuts & tile navigation work!
     */
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && (android.view.KeyEvent.isGamepadButton(event.getKeyCode())
                || event.isFromSource(android.view.InputDevice.SOURCE_DPAD))) {
            showPill(false);
            if (panel != null && panel.isShowing()) panel.wakeSoon();
        }
        if (thorControlsEnabled && panel != null && panel.isShowing() && panelInCombat) {
            int kc = event.getKeyCode();
            if (kc == android.view.KeyEvent.KEYCODE_BUTTON_L1 || kc == android.view.KeyEvent.KEYCODE_BUTTON_R1) {
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    panel.cycleCard(kc == android.view.KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1);
                }
                return true;
            }
            if (panelOwnsDpad) {
                int dx = 0, dy = 0;
                if (kc == android.view.KeyEvent.KEYCODE_DPAD_LEFT) dx = -1;
                else if (kc == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) dx = 1;
                else if (kc == android.view.KeyEvent.KEYCODE_DPAD_UP) dy = -1;
                else if (kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN) dy = 1;
                if (dx != 0 || dy != 0) {
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                        long now = android.os.SystemClock.uptimeMillis();
                        if (event.getRepeatCount() > 0 || now - lastDpadMs > 45) {
                            lastDpadMs = now;
                            panelDpadEngaged = true;
                            panel.dpadMove(dx, dy);
                        }
                    }
                    return true;
                }
                if (panelDpadEngaged && (kc == android.view.KeyEvent.KEYCODE_BUTTON_A
                        || kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER)) {
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        panel.dpadConfirm();
                    }
                    return true;
                }
                if (panelDpadEngaged && kc == android.view.KeyEvent.KEYCODE_BUTTON_B) {
                    if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        panel.dpadCancel();
                    }
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * Independent optional experimental options (both OFF by default):
     *  - cleanTopHudEnabled: hides redundant combat HUD natively inside the engine (TacticsTest+0xb4:
     *    CombatMenu, StatusMenu portrait, TurnOrderPortrait) with ZERO SurfaceView scaling/cropping!
     *  - combatZoomEnabled: sends +2 native engine zoom ticks once per combat start while second screen is active.
     */
    void onPanelCombatState(boolean inCombat) {
        boolean panelUp = panel != null && panel.isShowing();
        panelInCombat = inCombat;
        if (!inCombat) {
            panelOwnsDpad = false;
            panelDpadEngaged = false;
            if (panel != null) panel.dpadClear();
        }
        refreshHatSuppression();
        boolean wantClean = cleanTopHudEnabled && panelUp && inCombat;
        boolean wantZoom = combatZoomEnabled && panelUp && inCombat;
        if (wantZoom && !combatZoomed) {
            combatZoomed = true;
            safeInjectMouseWheel(1.0f);
            ui.postDelayed(() -> safeInjectMouseWheel(1.0f), 110);
        } else if (!inCombat) {
            combatZoomed = false;
        }
        applyCleanTopHud(wantClean);
    }

    private void applyCleanTopHud(boolean active) {
        if (active == cleanHudApplied) return;
        cleanHudApplied = active;
        try {
            nativeSetCleanTopHud(active);
        } catch (Throwable t) {
            Log.w("Mewgenics", "nativeSetCleanTopHud: " + t);
        }
    }

    boolean panelToggleCleanHud() {
        cleanTopHudEnabled = !cleanTopHudEnabled;
        getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).edit()
                .putBoolean(Launcher.PREF_CLEAN_TOP_HUD, cleanTopHudEnabled).apply();
        if (!cleanTopHudEnabled) applyCleanTopHud(false);
        return cleanTopHudEnabled;
    }

    boolean panelIsCleanHud() { return cleanTopHudEnabled; }

    boolean panelToggleCombatZoom() {
        combatZoomEnabled = !combatZoomEnabled;
        getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).edit()
                .putBoolean(Launcher.PREF_COMBAT_ZOOM, combatZoomEnabled).apply();
        return combatZoomEnabled;
    }

    boolean panelIsCombatZoom() { return combatZoomEnabled; }

    boolean panelToggleRightStickAim() {
        rightStickAimEnabled = !rightStickAimEnabled;
        org.libsdl.app.SDLControllerManager.swapSticksForAim = rightStickAimEnabled;
        getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).edit()
                .putBoolean(Launcher.PREF_RIGHT_STICK_AIM, rightStickAimEnabled).apply();
        return rightStickAimEnabled;
    }

    boolean panelIsRightStickAim() { return rightStickAimEnabled; }

    String panelProfileState() { return panelProfile; }
    boolean panelAmoledBgState() { return panelAmoledBg; }
    int panelPollMsState() { return panelPollMs; }
    int panelDimSecsState() { return panelDimSecs; }

    String panelPowerJson() {
        try {
            org.json.JSONObject j = new org.json.JSONObject();
            j.put("profile", panelProfile);
            j.put("amoledBg", panelAmoledBg);
            j.put("pollMs", panelPollMs);
            j.put("dimSecs", panelDimSecs);
            return j.toString();
        } catch (Exception e) {
            return "{\"profile\":\"amoled\",\"amoledBg\":true,\"pollMs\":320,\"dimSecs\":60}";
        }
    }

    String panelCycleProfile() {
        String next = Launcher.PROFILE_NORMAL.equals(panelProfile) ? Launcher.PROFILE_AMOLED
                : Launcher.PROFILE_AMOLED.equals(panelProfile) ? Launcher.PROFILE_ECO_AMOLED
                : Launcher.PROFILE_NORMAL;
        SharedPreferences prefs = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        Launcher.applyPanelProfile(prefs, next);
        reloadPanelPower(prefs);
        return panelPowerJson();
    }

    void panelSetAmoledBg(boolean on) {
        SharedPreferences prefs = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        Launcher.savePanelCustom(prefs, on, panelPollMs, panelDimSecs);
        reloadPanelPower(prefs);
    }

    void panelSetDimSecs(int secs) {
        SharedPreferences prefs = getSharedPreferences(Launcher.PREFS, MODE_PRIVATE);
        Launcher.savePanelCustom(prefs, panelAmoledBg, panelPollMs, secs);
        reloadPanelPower(prefs);
    }

    private void reloadPanelPower(SharedPreferences prefs) {
        panelProfile = Launcher.getPanelProfile(prefs);
        panelAmoledBg = Launcher.getPanelAmoledBg(prefs);
        panelPollMs = Launcher.getPanelPollMs(prefs);
        panelDimSecs = Launcher.getPanelDimSecs(prefs);
        if (panel != null) panel.setPanelPower(panelProfile, panelAmoledBg, panelPollMs, panelDimSecs);
    }

    boolean panelIsEcoAmoled() { return Launcher.PROFILE_ECO_AMOLED.equals(panelProfile); }

    boolean panelToggleLidAutoPause() {
        lidAutoPauseEnabled = !lidAutoPauseEnabled;
        getSharedPreferences(Launcher.PREFS, MODE_PRIVATE).edit()
                .putBoolean(Launcher.PREF_LID_AUTOPAUSE, lidAutoPauseEnabled).apply();
        if (sensorManager != null && hingeSensor != null && resumed) {
            try {
                if (lidAutoPauseEnabled) {
                    sensorManager.registerListener(hingeListener, hingeSensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
                } else {
                    sensorManager.unregisterListener(hingeListener);
                }
            } catch (Throwable ignored) { }
        }
        return lidAutoPauseEnabled;
    }

    boolean panelIsLidAutoPause() { return lidAutoPauseEnabled; }

    void safeInjectMouseRel(float dx, float dy) { try { nativeInjectMouseRel(dx, dy); } catch (Throwable ignored) { } }
    void safeInjectMouseClick(int btn)          { try { nativeInjectMouseClick(btn); } catch (Throwable ignored) { } }
    void safeInjectMouseWheel(float dy)         { try { nativeInjectMouseWheel(dy); } catch (Throwable ignored) { } }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_MODERATE || level >= TRIM_MEMORY_UI_HIDDEN) {
            try { nativeTrimMemory(level); } catch (Throwable ignored) { }
            ch.plum.mewgenics.steam.SteamIconCache.clearMemoryCache();
            if (level >= TRIM_MEMORY_UI_HIDDEN && panel != null) {
                panel.trimMemory();
            }
        }
    }

    @Override protected void onStop() {
        super.onStop();
        ch.plum.mewgenics.steam.SteamNativeBridge.onActivityStop(this);
        ch.plum.mewgenics.steam.SteamCloudWorker.enqueue(this, 12L);
        // Asleep it stays, ready for waking up; if you go somewhere else, the other display goes back to what it had.
        android.os.PowerManager pm = getSystemService(android.os.PowerManager.class);
        if (pm != null && pm.isInteractive()) PanelBack.close();
    }

    @Override protected void onDestroy() {
        ch.plum.mewgenics.steam.SteamNativeBridge.setAchievementToastListener(null);
        ui.removeCallbacks(achToastHideTask);
        if (rateCallbackAttached && mSurface != null && mSurface.getHolder() != null) {
            try { mSurface.getHolder().removeCallback(rateCallback); } catch (Throwable ignored) { }
            rateCallbackAttached = false;
        }
        org.libsdl.app.SDLControllerManager.swapSticksForAim = false;
        org.libsdl.app.SDLControllerManager.suppressHatToGame = false;
        if (screenReceiverRegistered) {
            try { unregisterReceiver(screenStateReceiver); } catch (Throwable ignored) { }
            screenReceiverRegistered = false;
        }
        if (sensorManager != null && hingeSensor != null) {
            try { sensorManager.unregisterListener(hingeListener); } catch (Throwable ignored) { }
        }
        PanelBack.close();
        hidePanel();
        if (perfThread != null) { perfThread.quit(); perfThread = null; }
        super.onDestroy();
    }

    int panelGetMouseMode()            { return safeGetMouseMode(); }
    void panelSetMouseMode(int m)      { safeSetMouseMode(m); }
    boolean panelGetMiddleHold()       { return safeGetMiddleHold(); }
    void panelSetMiddleHold(boolean on) { safeSetMiddleHold(on); }
}
