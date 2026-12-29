package ch.plum.mewgenics;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

/**
 * MewDroid DS's start menu. On the left the cats hero and Play; on the right the few choices that matter before playing
 * (branch, Steam account, game language, frame-rate cap, second-screen panel, skipping this menu) and, one step further,
 * everything else: render size, touch buttons, Thor controls, saves, game files and logs.
 */
public class Launcher extends Activity {
    private static final int PICK_FOLDER = 1;
    private static final int PICK_SAVE_IMPORT = 2;
    private static final int PICK_SAVE_EXPORT = 3;
    private static final int PICK_EXPORT_LOG = 4;
    private static final int PICK_ZIP_EXPORT = 5;
    private static final int PICK_ZIP_IMPORT = 6;
    private static final int PICK_MOD_ZIP = 7;

    static final String PREFS = "mewgenics";
    static final String PREF_FULL_RES = "full_res";          // legacy boolean
    static final String PREF_PICTURES = "pictures";          // 0 = light, 1 = smooth, 2 = pc
    static final String PREF_EFFECTS = "light_effects";      // simpler floor light / no rays/dust/grain
    static final String PREF_WEATHER = "light_weather";      // fewer weather particles (rain/snow/sandstorm/wind)
    static final String PREF_FP16_SHADERS = "fp16_shaders";  // opt-in (OFF by default): selective FP16 color/sampler shaders
    static final String PREF_FRAME_SKIP = "frame_skip";      // opt-in (OFF by default): skip identical/still frames
    static final String PREF_RENDER_MODE = "render_mode";    // 3 = 960p Low, 0 = 1280p Perf, 1 = 1920p Std, 2 = Native
    static final String PREF_TOUCH_PILL = "touch_pill_v2";   // floating R / M helper pill (OFF by default)
    static final String PREF_PANEL = "second_screen_panel";  // companion panel on a second display (AOT only)
    static final String PREF_SKIP_MENU = "skip_menu";        // the icon opens the game straight away
    static final String PREF_PERF = "performance_report";    // CPU / GPU / memory measurements in runtime.log
    static final String PREF_THOR_CONTROLS = "thor_controls";// physical L1/R1/L2/R2 shortcuts for bottom panel
    static final String PREF_CLEAN_TOP_HUD = "clean_top_hud";// experimental (OFF by default): hide redundant bottom HUD on top screen
    static final String PREF_COMBAT_ZOOM = "combat_auto_zoom";// experimental (OFF by default): native engine zoom-in on combat start
    static final String PREF_RIGHT_STICK_AIM = "right_stick_aim";// swap Right Stick -> aim cursor on top screen (toggleable live in-game)
    static final String PREF_LID_AUTOPAUSE = "lid_autopause";// auto-pause & power-save when clamshell lid closes (ON by default)
    static final String PREF_ECO_AMOLED = "eco_amoled";      // legacy toggle (migrated to PREF_PANEL_PROFILE)
    static final String PREF_PANEL_PROFILE = "panel_profile";// normal | amoled (default) | eco_amoled | custom
    static final String PREF_AMOLED_BG = "panel_amoled_bg";  // pure black #000000 bottom panel (ON by default)
    static final String PREF_PANEL_POLL_MS = "panel_poll_ms";// 150 (fast) | 320 (balanced, default) | 700 (low power)
    static final String PREF_PANEL_DIM_SECS = "panel_dim_secs";// 0 (off) | 10 | 15 | 30 | 60
    static final String PROFILE_NORMAL = "normal";
    static final String PROFILE_AMOLED = "amoled";
    static final String PROFILE_ECO_AMOLED = "eco_amoled";
    static final String PROFILE_CUSTOM = "custom";
    /** Long-press shortcut "Options" (publishOptionsShortcut): always shows the menu. */
    static final String ACTION_OPTIONS = "ch.plum.mewgenics.OPCIONES";
    static final String PREF_PILL_X = "pill_x";
    static final String PREF_PILL_Y = "pill_y";

    // Vintage Mewgenics / 2000s Newgrounds Flash parchment & thick black ink palette
    static final int DOOR = 0xFFDCD2BC, PANEL = 0xFFF3ECDC, LINE = 0xFFC5B99E, BRASS = 0xFFE5B84B,
            BRASS_DARK = 0xFFC6962C, SMOKE = 0xFF564B40, PAPER = 0xFF1A1614, ALERT = 0xFFB03A2E,
            INK = 0xFF1A1614, MOSS = 0xFF4F7B55;
    private static final int PAGE_MAIN = 0, PAGE_LANGUAGE = 1, PAGE_MORE = 2, PAGE_MODS = 3, PAGE_ACHIEVEMENTS = 4;

    private TextView status, saveStatus, dataInfo, play, importBtn, steamDlBtn, clearJitBtn, steamStatus, achStatus, verView;
    private View sheetWrap, titleLogoView, emblemView;
    private ProgressBar bar;
    private ScrollView pages;
    private int page = PAGE_MAIN;
    private Typeface display, body, strong;
    private GameImporter importer;
    private boolean depotDownloading = false;
    private boolean modBusy = false;
    private int pendingExportSlot = 0;
    private boolean gameLaunched = false;
    private boolean launching = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** Where the game data is imported to (Launcher import, USB copy) for the active branch. */
    static File importDir(Context a) { return GameProfile.importDir(a); }
    /** Where Plum Hub's store puts the app's companion files (its OBB folder). */
    static File obbDir(Context a) { return a.getObbDir(); }
    /** The game data the game runs from for the active branch. */
    static File gameDir(Context a) { return GameProfile.gameDir(a); }
    /** Active branch user directory (files/user for default, files/user_beta for beta). */
    static File userDir(Context a) { return GameProfile.userDir(a); }

    static int getRenderMode(SharedPreferences prefs) {
        if (prefs.contains(PREF_RENDER_MODE)) return prefs.getInt(PREF_RENDER_MODE, 1);
        return prefs.getBoolean(PREF_FULL_RES, false) ? 2 : 1;
    }

    static boolean canPc(Context c) { return ramMb(c) >= 11500; }

    static int pictures(Context c) {
        int v = c.getSharedPreferences(PREFS, MODE_PRIVATE).getInt(PREF_PICTURES, 0);
        if (v < 0 || v > 2 || (v == 2 && !canPc(c))) return 0;
        return v;
    }

    static String getPanelProfile(SharedPreferences prefs) {
        if (prefs.contains(PREF_PANEL_PROFILE)) return prefs.getString(PREF_PANEL_PROFILE, PROFILE_AMOLED);
        return prefs.getBoolean(PREF_ECO_AMOLED, false) ? PROFILE_ECO_AMOLED : PROFILE_AMOLED;
    }

    static boolean getPanelAmoledBg(SharedPreferences prefs) {
        if (prefs.contains(PREF_AMOLED_BG)) return prefs.getBoolean(PREF_AMOLED_BG, true);
        return !PROFILE_NORMAL.equals(getPanelProfile(prefs));
    }

    static int getPanelPollMs(SharedPreferences prefs) {
        if (prefs.contains(PREF_PANEL_POLL_MS)) return prefs.getInt(PREF_PANEL_POLL_MS, 320);
        String p = getPanelProfile(prefs);
        if (PROFILE_NORMAL.equals(p)) return 150;
        if (PROFILE_ECO_AMOLED.equals(p)) return 700;
        return 320;
    }

    static int getPanelDimSecs(SharedPreferences prefs) {
        if (prefs.contains(PREF_PANEL_DIM_SECS)) return prefs.getInt(PREF_PANEL_DIM_SECS, 60);
        return PROFILE_ECO_AMOLED.equals(getPanelProfile(prefs)) ? 15 : 60;
    }

    static void applyPanelProfile(SharedPreferences prefs, String profile) {
        boolean amoled = !PROFILE_NORMAL.equals(profile);
        int poll = PROFILE_NORMAL.equals(profile) ? 150 : (PROFILE_ECO_AMOLED.equals(profile) ? 700 : 320);
        int dim = PROFILE_ECO_AMOLED.equals(profile) ? 15 : 60;
        prefs.edit()
                .putString(PREF_PANEL_PROFILE, profile)
                .putBoolean(PREF_AMOLED_BG, amoled)
                .putInt(PREF_PANEL_POLL_MS, poll)
                .putInt(PREF_PANEL_DIM_SECS, dim)
                .putBoolean(PREF_ECO_AMOLED, PROFILE_ECO_AMOLED.equals(profile))
                .apply();
    }

    static void savePanelCustom(SharedPreferences prefs, boolean amoled, int poll, int dim) {
        String prof = PROFILE_CUSTOM;
        if (!amoled && poll == 150 && dim == 60) prof = PROFILE_NORMAL;
        else if (amoled && poll == 320 && dim == 60) prof = PROFILE_AMOLED;
        else if (amoled && poll == 700 && dim == 15) prof = PROFILE_ECO_AMOLED;
        prefs.edit()
                .putString(PREF_PANEL_PROFILE, prof)
                .putBoolean(PREF_AMOLED_BG, amoled)
                .putInt(PREF_PANEL_POLL_MS, poll)
                .putInt(PREF_PANEL_DIM_SECS, dim)
                .putBoolean(PREF_ECO_AMOLED, PROFILE_ECO_AMOLED.equals(prof))
                .apply();
    }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    /** The menu's own language is the game's, not the device's. */
    @Override protected void attachBaseContext(Context base) {
        Configuration c = new Configuration();
        String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(base);
        c.setLocale(GameSettings.locale(GameSettings.language(GameProfile.userDir(base), sid)));
        super.attachBaseContext(base.createConfigurationContext(c));
    }

    @SuppressWarnings("deprecation")
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        publishOptionsShortcut();
        if (b != null) pendingExportSlot = b.getInt("exportSlot");
        // Relaunched from the home screen while the game runs further up the same task: show the game.
        if (!isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)) {
            finish();
            return;
        }
        importDir(this).mkdirs();
        userDir(this).mkdirs();

        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        boolean incomingMod = modUriFrom(getIntent()) != null;
        if (b == null && !incomingMod && prefs.getBoolean(PREF_SKIP_MENU, false) && !ACTION_OPTIONS.equals(getIntent().getAction())
                && GameImporter.installed(gameDir(this)) && !Prepare.running() && !Prepare.needed(this)) {
            launchMewActivity();
            finish();
            return;
        }

        display = assetFont("fonts/Chewy-Regular.ttf", Typeface.BOLD);
        body = assetFont("fonts/Pangolin-Regular.ttf", Typeface.NORMAL);
        strong = assetFont("fonts/Pangolin-Regular.ttf", Typeface.BOLD);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackground(new MewMoodyBg());
        root.setOnApplyWindowInsetsListener((v, in) -> {
            Rect r = insets(in);
            v.setPadding(r.left, r.top, r.right, r.bottom);
            return in;
        });
        root.addView(leftSide(b == null), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f));

        // Wrap the ScrollView INSIDE a padded TornSheet container so scrolled rows NEVER overflow
        // the ragged top/bottom/side edges or V-notches of the torn paper sheet!
        FrameLayout sw = new FrameLayout(this);
        sw.setBackground(new MewTornSheet());
        sw.setPadding(dp(16), dp(22), dp(22), dp(24));
        sw.setClipToPadding(true);
        sheetWrap = sw;

        pages = new ScrollView(this);
        pages.setFillViewport(true);
        pages.setVerticalScrollBarEnabled(false);
        sw.addView(pages, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.62f);
        lp.setMargins(dp(4), dp(12), dp(18), dp(12));
        root.addView(sw, lp);
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        show(b == null ? (incomingMod ? PAGE_MODS : PAGE_MAIN) : b.getInt("page", PAGE_MAIN));
        refresh();
        if (b == null && incomingMod) handleIncomingModIntent(getIntent());
        if (play.isEnabled()) play.requestFocus();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingModIntent(intent);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("exportSlot", pendingExportSlot);       // Android may close the app while the file picker is open
        out.putInt("page", page == PAGE_LANGUAGE ? PAGE_MAIN : page);
    }

    @SuppressWarnings("deprecation")
    private static Rect insets(WindowInsets in) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets i = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            return new Rect(i.left, i.top, i.right, i.bottom);
        }
        return new Rect(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
    }

    // ---------------------------------------------------------------- left: the mark and Play

    private View leftSide(boolean swing) {
        LinearLayout col = column();
        col.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
        boolean low = getResources().getConfiguration().screenHeightDp < 420;
        col.setPadding(dp(20), dp(low ? 8 : 14), dp(14), dp(low ? 8 : 16));

        // Top: hand-lettered "MEWDROID DS!" paw-print title floating over the dark misty backdrop
        ImageView titleLogo = new ImageView(this);
        titleLogo.setImageResource(R.drawable.mew_title_logo);
        titleLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        titleLogo.setAdjustViewBounds(true);
        titleLogoView = titleLogo;
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(low ? 56 : 78));
        col.addView(titleLogo, tlp);

        // Center: transparent Charcoal Cat-Eared DS emblem with both cats (no frame box!)
        ImageView emblem = new ImageView(this);
        emblem.setImageResource(R.drawable.mew_ds_emblem);
        emblem.setScaleType(ImageView.ScaleType.FIT_CENTER);
        emblem.setAdjustViewBounds(true);
        emblemView = emblem;
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(low ? 150 : 210));
        elp.topMargin = dp(low ? 4 : 8);
        elp.bottomMargin = dp(low ? 6 : 12);
        col.addView(emblem, elp);

        // Bottom: Authentic borderless in-game Mewgenics "🐾 JUGAR" with the EXACT SAME crisp
        // thick black outline + warm white fill + Chewy font as "MEWDROID DS!" (zero blurry shadow!).
        play = new OutlinedMewText(this);
        play.setText(getString(R.string.btn_play).toUpperCase(java.util.Locale.getDefault()));
        play.setTextSize(TypedValue.COMPLEX_UNIT_SP, low ? 34 : 42);
        play.setTypeface(display);
        play.setGravity(Gravity.CENTER);
        play.setPadding(dp(12), dp(4), dp(18), dp(6));
        play.setTextColor(new ColorStateList(
                new int[][] { { android.R.attr.state_pressed }, { android.R.attr.state_focused }, { } },
                new int[] { 0xFFFFE07D, 0xFFFFFFFF, 0xFFF8F6EE }));
        android.graphics.drawable.Drawable paw = getDrawable(R.drawable.ic_mew_paw);
        if (paw != null) {
            int ps = dp(low ? 28 : 34);
            paw.setBounds(0, 0, ps, ps);
            play.setCompoundDrawables(paw, null, null, null);
            play.setCompoundDrawablePadding(dp(10));
        }
        play.setBackground(null);
        play.setFocusable(true);
        play.setOnClickListener(v -> { if (Prepare.needed(this)) prepare(true); else startGame(); });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        col.addView(play, plp);

        // Status message slot (missing-files notice or Cloud status) — visible above action buttons!
        status = text("", 12f, body, 0xFFEBE8DE);
        status.setShadowLayer(dp(2), dp(1), dp(1), 0xFF0A0908);
        status.setGravity(Gravity.CENTER_HORIZONTAL);
        status.setMinHeight(dp(20));
        status.setMaxLines(2);
        status.setVisibility(View.INVISIBLE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        col.addView(status, below(4));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(BRASS));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x66000000));
        bar.setVisibility(View.GONE);
        col.addView(bar, below(4));

        steamDlBtn = button(R.string.btn_download_steam, v -> startSteamDepotDownload());
        steamDlBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        steamDlBtn.setMinHeight(dp(38));
        steamDlBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        steamDlBtn.setVisibility(View.GONE);
        col.addView(steamDlBtn, below(6));

        importBtn = button(R.string.btn_import_data, v -> pickFolder());
        importBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        importBtn.setMinHeight(dp(38));
        importBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        importBtn.setVisibility(View.GONE);
        col.addView(importBtn, below(6));

        // Version stamp at bottom-left just like Mewgenics "1.1.21239"
        verView = text("v" + BuildConfig.VERSION_NAME, 12f, body, 0x90ECE9DF);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(6);
        col.addView(verView, vlp);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(col);
        return sv;
    }

    // ---------------------------------------------------------------- right: the pages

    private void show(int which) {
        page = which;
        saveStatus = dataInfo = clearJitBtn = steamStatus = achStatus = null;
        LinearLayout p = which == PAGE_LANGUAGE ? languagePage()
                : which == PAGE_MORE ? morePage()
                : which == PAGE_MODS ? modsPage()
                : which == PAGE_ACHIEVEMENTS ? achievementsPage()
                : mainPage();
        pages.removeAllViews();
        pages.addView(p);
        pages.scrollTo(0, 0);
        if (which != PAGE_MAIN) { p.getChildAt(0).requestFocus(); refreshInfo(); }
    }

    private LinearLayout achievementsPage() {
        LinearLayout p = subPage(R.string.row_achievements);
        p.addView(ch.plum.mewgenics.steam.SteamUiController.buildAchievementsPageView(
                this, display, strong, body,
                this::refreshInfo,
                () -> show(PAGE_ACHIEVEMENTS)));
        return p;
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (page != PAGE_MAIN) show(PAGE_MAIN); else super.onBackPressed();
    }

    private LinearLayout mainPage() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        LinearLayout p = column();
        p.setPadding(dp(6), dp(4), dp(6), dp(10));

        // Clean in-game Mewgenics sheet header ("Opciones" — identical to "Ajustes de juego" in-game!)
        TextView hdr = text(getString(R.string.shortcut_options), 25, strong, INK);
        hdr.setPadding(dp(12), dp(2), dp(12), dp(6));
        p.addView(hdr);

        // Alternating clean white/shaded Mewgenics paper strips (NO harsh divider lines, NO boxy yellow buttons!)
        final int STRIP_LIGHT = 0xD8FFFFFF;
        final int STRIP_CLEAR = 0x00000000;

        // 1. Branch: 🐾 Estable 🐾 / 🐾 Beta 🐾
        boolean isBeta = GameProfile.isBetaBranch(this);
        Runnable toggleBranch = () -> {
            GameProfile.setBranch(this, isBeta ? GameProfile.BRANCH_DEFAULT : GameProfile.BRANCH_BETA);
            recreate();
        };
        LinearLayout branchRow = row(
                getString(R.string.row_branch),
                getString(isBeta ? R.string.row_branch_beta_help : R.string.row_branch_default_help),
                pawStepper(getString(isBeta ? R.string.branch_beta : R.string.branch_default), toggleBranch, toggleBranch),
                v -> toggleBranch.run());
        branchRow.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(branchRow);

        // 2. Steam Account & Cloud
        steamStatus = text(ch.plum.mewgenics.steam.SteamUiController.statusSummary(this), 13, body, SMOKE);
        LinearLayout steamRow = row(getString(R.string.row_steam), null, pawIcon(),
                v -> ch.plum.mewgenics.steam.SteamUiController.openAccountDialog(this, () -> {
                    if (steamStatus != null) steamStatus.setText(ch.plum.mewgenics.steam.SteamUiController.statusSummary(this));
                    if (achStatus != null) achStatus.setText(ch.plum.mewgenics.steam.SteamUiController.achievementsSummary(this));
                    refresh();
                }));
        ((LinearLayout) steamRow.getChildAt(0)).addView(steamStatus);
        steamRow.setBackground(stripedRowStates(STRIP_LIGHT));
        p.addView(steamRow);

        // 3. Steam Achievements (native integrated page with official icons & progress bars)
        achStatus = text(ch.plum.mewgenics.steam.SteamUiController.achievementsSummary(this), 13, body, SMOKE);
        LinearLayout achRow = row(getString(R.string.row_achievements), null, pawIcon(),
                v -> show(PAGE_ACHIEVEMENTS));
        ((LinearLayout) achRow.getChildAt(0)).addView(achStatus);
        achRow.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(achRow);

        // 4. Language: 🐾 Español 🐾
        final String activeSid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
        LinearLayout langRow = row(
                getString(R.string.row_language), null,
                pawStepper(GameSettings.name(GameSettings.language(userDir(this), activeSid)), () -> show(PAGE_LANGUAGE), () -> show(PAGE_LANGUAGE)),
                v -> show(PAGE_LANGUAGE));
        langRow.setBackground(stripedRowStates(STRIP_LIGHT));
        p.addView(langRow);

        // 5. FPS: 🐾 60 🐾 (cycles 30 / 45 / 60 / 90 matching the display's supported refresh modes)
        final int[] caps = FrameRate.caps(FrameRate.rates(FrameRate.sameSizeModes(getWindowManager().getDefaultDisplay())));
        final TextView fpsVal = text(frameCap(), 17, strong, INK);
        fpsVal.setGravity(Gravity.CENTER);
        fpsVal.setMinWidth(dp(86));
        java.util.function.IntConsumer stepFps = delta -> {
            String cur = frameCap();
            int idx = 0;
            for (int i = 0; i < caps.length; i++) {
                if (String.valueOf(caps[i]).equals(cur)) { idx = i; break; }
            }
            String nv = String.valueOf(caps[(idx + delta + caps.length) % caps.length]);
            GameSettings.putAll(userDir(this), ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this), GameSettings.FRAME_CAP, nv);
            fpsVal.setText(nv);
        };
        LinearLayout fpsRow = row(getString(R.string.row_fps), getString(R.string.row_fps_help),
                pawStepperView(fpsVal, () -> stepFps.accept(-1), () -> stepFps.accept(1)), v -> stepFps.accept(1));
        fpsRow.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(fpsRow);

        // 6. Second screen toggle (hand-drawn Mewgenics checkbox!)
        {
            boolean second = MewPanel.findSecondDisplay(this) != null;
            boolean game = GameImporter.installed(gameDir(this));
            int help = !second ? R.string.row_panel_none
                    : game && !GameImporter.knownBuild(gameDir(this)) ? R.string.panel_beta_degraded
                    : !BuildConfig.LAZY_JIT && !MewPanel.installed(this) ? R.string.panel_push : R.string.row_panel_help;
            View r4 = toggleRow(R.string.row_panel, getString(help), second && prefs.getBoolean(PREF_PANEL, true), second, PREF_PANEL);
            r4.setBackground(stripedRowStates(STRIP_LIGHT));
            p.addView(r4);
        }

        // 7. Direct to game toggle
        View r5 = toggleRow(R.string.row_direct, getString(R.string.row_direct_help), prefs.getBoolean(PREF_SKIP_MENU, false), true, PREF_SKIP_MENU);
        r5.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(r5);

        // 8. Mods (GameBanana, Nexus .zip & Custom Cat Names)
        java.util.List<Mods.Mod> installedMods = Mods.all(this);
        int activeMods = 0;
        for (Mods.Mod m : installedMods) if (m.on()) activeMods++;
        int customNames = CatNames.count(this);
        String modsHelp = activeMods > 0
                ? getString(R.string.row_mods_active, activeMods, installedMods.size())
                : (customNames > 0 ? getString(R.string.row_mods_names_count, customNames) : getString(R.string.row_mods_help));
        LinearLayout modsRow = row(getString(R.string.row_mods), modsHelp, pawIcon(), v -> show(PAGE_MODS));
        modsRow.setBackground(stripedRowStates(STRIP_LIGHT));
        p.addView(modsRow);

        // 9. More options
        LinearLayout moreRow = row(getString(R.string.row_more), getString(R.string.row_more_help), pawIcon(), v -> show(PAGE_MORE));
        moreRow.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(moreRow);
        return p;
    }

    private LinearLayout modsPage() {
        LinearLayout p = subPage(R.string.row_mods);
        final int STRIP_LIGHT = 0xD8FFFFFF;
        final int STRIP_CLEAR = 0x00000000;

        p.addView(note(getString(R.string.mods_achievements_note)));
        p.addView(buttons(
                button(R.string.btn_mod_library, v -> openModLibrary()),
                button(R.string.btn_mod_zip, v -> pickModZip())));

        p.addView(heading(R.string.hdr_mods_installed));
        java.util.List<Mods.Mod> list = Mods.all(this);
        if (list.isEmpty()) {
            p.addView(note(getString(R.string.mods_none)));
        } else {
            for (int i = 0; i < list.size(); i++) {
                final Mods.Mod mod = list.get(i);
                LinearLayout controls = new LinearLayout(this);
                controls.setGravity(Gravity.CENTER_VERTICAL);

                MewCheckbox box = new MewCheckbox(this);
                box.setChecked(mod.on());
                controls.addView(box);

                TextView del = text("✕", 16, strong, ALERT);
                del.setGravity(Gravity.CENTER);
                del.setPadding(dp(8), dp(4), dp(8), dp(4));
                del.setOnClickListener(v -> confirmRemoveMod(mod));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(34), dp(34));
                dlp.leftMargin = dp(6);
                controls.addView(del, dlp);

                String mark = mod.mark();
                String sub = (mod.on() ? getString(R.string.mod_state_on) : getString(R.string.mod_state_off))
                        + (mark.startsWith("gb") ? " · GameBanana" : ("zip".equals(mark) ? " · ZIP" : ""));
                LinearLayout mr = row(mod.name, sub, controls, v -> {
                    boolean next = !mod.on();
                    if (Mods.turn(mod, next)) {
                        show(PAGE_MODS);
                    }
                });
                mr.setBackground(stripedRowStates(i % 2 == 1 ? STRIP_LIGHT : STRIP_CLEAR));
                p.addView(mr);
            }
        }

        p.addView(heading(R.string.hdr_cat_names));
        int nameCount = CatNames.count(this);
        String nameSub = nameCount > 0
                ? getString(R.string.cat_names_summary, nameCount)
                : getString(R.string.cat_names_help);
        LinearLayout cnRow = row(getString(R.string.cat_names_title), nameSub, pawIcon(), v -> openCatNamesDialog());
        cnRow.setBackground(stripedRowStates(STRIP_LIGHT));
        p.addView(cnRow);
        return p;
    }

    /** In-game Mewgenics paw-flanked value stepper ("🐾 Español 🐾" / "🐾 60 🐾"). */
    private View pawStepper(String value, Runnable onPrev, Runnable onNext) {
        TextView tv = text(value, 17, strong, INK);
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(dp(86));
        return pawStepperView(tv, onPrev, onNext);
    }

    private View pawStepperView(TextView valueView, Runnable onPrev, Runnable onNext) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);

        android.widget.FrameLayout leftBox = new android.widget.FrameLayout(this);
        ImageView leftPaw = new ImageView(this);
        leftPaw.setImageResource(R.drawable.ic_mew_paw_dark);
        leftPaw.setScaleType(ImageView.ScaleType.FIT_CENTER);
        leftPaw.setRotation(180f);
        leftBox.addView(leftPaw, new android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        leftBox.setOnClickListener(v -> onPrev.run());
        l.addView(leftBox, new LinearLayout.LayoutParams(dp(34), dp(34)));

        l.addView(valueView);

        android.widget.FrameLayout rightBox = new android.widget.FrameLayout(this);
        ImageView rightPaw = new ImageView(this);
        rightPaw.setImageResource(R.drawable.ic_mew_paw_dark);
        rightPaw.setScaleType(ImageView.ScaleType.FIT_CENTER);
        rightBox.addView(rightPaw, new android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        rightBox.setOnClickListener(v -> onNext.run());
        l.addView(rightBox, new LinearLayout.LayoutParams(dp(34), dp(34)));
        return l;
    }

    /** The cap the game will use; 30 until it has settings of its own. */
    private String frameCap() {
        String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
        String v = GameSettings.get(userDir(this), sid, GameSettings.FRAME_CAP);
        return v != null ? v : "30";
    }

    private LinearLayout languagePage() {
        LinearLayout p = subPage(R.string.row_language);
        final String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
        String now = GameSettings.language(userDir(this), sid);
        LinearLayout pair = null;
        for (int i = 0; i < GameSettings.CODES.length; i++) {
            if (i % 2 == 0) {
                pair = new LinearLayout(this);
                if ((i / 2) % 2 == 1) pair.setBackgroundColor(0xD8FFFFFF);
                p.addView(pair);
            }
            final String code = GameSettings.CODES[i];
            boolean on = code.equals(now);
            TextView t = text(GameSettings.NAMES[i], 18, on ? strong : body, INK);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(dp(12), 0, dp(12), 0);
            t.setTextLocale(GameSettings.locale(code));
            if (on) {
                android.graphics.drawable.Drawable paw = getDrawable(R.drawable.ic_mew_paw_dark);
                if (paw != null) {
                    int ps = dp(18);
                    paw.setBounds(0, 0, ps, ps);
                    t.setCompoundDrawables(paw, null, null, null);
                    t.setCompoundDrawablePadding(dp(8));
                }
            }
            t.setBackground(stripedRowStates(0x00000000));
            t.setFocusable(true);
            t.setSelected(on);
            t.setOnClickListener(v -> {
                String curSid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
                GameSettings.putAll(userDir(this), curSid, GameSettings.LANGUAGE, code);
                GameSettings.putAll(userDir(this), curSid, "prev_steam_language", "en");
                recreate();
            });
            pair.addView(t, new LinearLayout.LayoutParams(0, dp(52), 1));
        }
        return p;
    }

    private String panelProfileName(String p) {
        if (PROFILE_NORMAL.equals(p)) return getString(R.string.panel_profile_normal);
        if (PROFILE_ECO_AMOLED.equals(p)) return getString(R.string.panel_profile_eco);
        if (PROFILE_CUSTOM.equals(p)) return getString(R.string.panel_profile_custom);
        return getString(R.string.panel_profile_amoled);
    }

    private String panelPollName(int ms) {
        if (ms <= 180) return getString(R.string.panel_poll_fast);
        if (ms >= 550) return getString(R.string.panel_poll_eco);
        return getString(R.string.panel_poll_balanced);
    }

    private String panelDimName(int secs) {
        return secs <= 0 ? getString(R.string.panel_dim_off) : (secs + " s");
    }

    private LinearLayout morePage() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        LinearLayout p = subPage(R.string.row_more);
        final int STRIP_LIGHT = 0xD8FFFFFF;
        final int STRIP_CLEAR = 0x00000000;

        p.addView(heading(R.string.hdr_render_res));
        final int[] modes = { 3, 0, 1, 2 };
        final int[] labels = { R.string.res_low, R.string.res_perf, R.string.res_std, R.string.res_full };
        final int[] helps = { R.string.res_low_help, R.string.res_perf_help, R.string.res_std_help, R.string.res_full_help };
        final MewRadio[] dots = new MewRadio[modes.length];
        int cur = getRenderMode(prefs);
        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i], me = i;
            dots[i] = new MewRadio(this);
            dots[i].setChecked(mode == cur);
            LinearLayout rr = row(getString(labels[i]), getString(helps[i]), dots[i], v -> {
                prefs.edit().putInt(PREF_RENDER_MODE, mode).putBoolean(PREF_FULL_RES, mode == 2).apply();
                for (int k = 0; k < dots.length; k++) dots[k].setChecked(k == me);
            });
            rr.setBackground(stripedRowStates(i % 2 == 1 ? STRIP_LIGHT : STRIP_CLEAR));
            p.addView(rr);
        }

        p.addView(heading(R.string.hdr_pictures));
        final int picCount = canPc(this) ? 3 : 2;
        final int[] picLabels = { R.string.pic_light, R.string.pic_smooth, R.string.pic_pc };
        final int[] picHelps = { R.string.pic_light_help, R.string.pic_smooth_help, R.string.pic_pc_help };
        final MewRadio[] picDots = new MewRadio[picCount];
        int curPic = pictures(this);
        for (int i = 0; i < picCount; i++) {
            final int kind = i;
            picDots[i] = new MewRadio(this);
            picDots[i].setChecked(kind == curPic);
            LinearLayout pr = row(getString(picLabels[i]), getString(picHelps[i]), picDots[i], v -> {
                prefs.edit().putInt(PREF_PICTURES, kind).apply();
                for (int k = 0; k < picDots.length; k++) picDots[k].setChecked(k == kind);
            });
            pr.setBackground(stripedRowStates(i % 2 == 1 ? STRIP_LIGHT : STRIP_CLEAR));
            p.addView(pr);
        }
        View fxRow = toggleRow(R.string.effects_label, getString(R.string.effects_help), prefs.getBoolean(PREF_EFFECTS, false), true, PREF_EFFECTS);
        fxRow.setBackground(stripedRowStates(picCount % 2 == 1 ? STRIP_LIGHT : STRIP_CLEAR));
        p.addView(fxRow);
        View wxRow = toggleRow(R.string.weather_label, getString(R.string.weather_help), prefs.getBoolean(PREF_WEATHER, false), true, PREF_WEATHER);
        wxRow.setBackground(stripedRowStates((picCount + 1) % 2 == 1 ? STRIP_LIGHT : STRIP_CLEAR));
        p.addView(wxRow);
        View fp16Row = toggleRow(R.string.fp16_label, getString(R.string.fp16_help), prefs.getBoolean(PREF_FP16_SHADERS, false), true, PREF_FP16_SHADERS);
        fp16Row.setBackground(stripedRowStates((picCount + 2) % 2 == 1 ? STRIP_LIGHT : STRIP_CLEAR));
        p.addView(fp16Row);
        View skipRow = toggleRow(R.string.frameskip_label, getString(R.string.frameskip_help), prefs.getBoolean(PREF_FRAME_SKIP, false), true, PREF_FRAME_SKIP);
        skipRow.setBackground(stripedRowStates((picCount + 3) % 2 == 1 ? STRIP_LIGHT : STRIP_CLEAR));
        p.addView(skipRow);

        p.addView(heading(R.string.hdr_panel_power));
        final String[] profiles = { PROFILE_NORMAL, PROFILE_AMOLED, PROFILE_ECO_AMOLED };
        final int[] pollOpts = { 150, 320, 700 };
        final int[] dimOpts = { 0, 10, 15, 30, 60 };
        final TextView profVal = text(panelProfileName(getPanelProfile(prefs)), 16, strong, INK);
        profVal.setGravity(Gravity.CENTER);
        profVal.setMinWidth(dp(96));
        final MewCheckbox amoledBox = new MewCheckbox(this);
        amoledBox.setChecked(getPanelAmoledBg(prefs));
        final TextView pollVal = text(panelPollName(getPanelPollMs(prefs)), 16, strong, INK);
        pollVal.setGravity(Gravity.CENTER);
        pollVal.setMinWidth(dp(96));
        final TextView dimVal = text(panelDimName(getPanelDimSecs(prefs)), 16, strong, INK);
        dimVal.setGravity(Gravity.CENTER);
        dimVal.setMinWidth(dp(64));

        Runnable syncPowerUi = () -> {
            profVal.setText(panelProfileName(getPanelProfile(prefs)));
            amoledBox.setChecked(getPanelAmoledBg(prefs));
            pollVal.setText(panelPollName(getPanelPollMs(prefs)));
            dimVal.setText(panelDimName(getPanelDimSecs(prefs)));
        };
        java.util.function.IntConsumer stepProfile = delta -> {
            String pCur = getPanelProfile(prefs);
            int idx = PROFILE_NORMAL.equals(pCur) ? 0 : (PROFILE_AMOLED.equals(pCur) ? 1 : (PROFILE_ECO_AMOLED.equals(pCur) ? 2 : 0));
            String next = profiles[(idx + delta + profiles.length) % profiles.length];
            applyPanelProfile(prefs, next);
            syncPowerUi.run();
        };
        LinearLayout profRow = row(getString(R.string.panel_profile_label), getString(R.string.panel_profile_help),
                pawStepperView(profVal, () -> stepProfile.accept(-1), () -> stepProfile.accept(1)),
                v -> stepProfile.accept(1));
        profRow.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(profRow);

        LinearLayout amoledRow = row(getString(R.string.panel_amoled_bg_label), getString(R.string.panel_amoled_bg_help),
                amoledBox, v -> {
                    boolean next = !amoledBox.isChecked();
                    savePanelCustom(prefs, next, getPanelPollMs(prefs), getPanelDimSecs(prefs));
                    syncPowerUi.run();
                });
        amoledRow.setBackground(stripedRowStates(STRIP_LIGHT));
        p.addView(amoledRow);

        java.util.function.IntConsumer stepPoll = delta -> {
            int cMs = getPanelPollMs(prefs);
            int idx = cMs <= 180 ? 0 : (cMs >= 550 ? 2 : 1);
            int next = pollOpts[(idx + delta + pollOpts.length) % pollOpts.length];
            savePanelCustom(prefs, getPanelAmoledBg(prefs), next, getPanelDimSecs(prefs));
            syncPowerUi.run();
        };
        LinearLayout pollRow = row(getString(R.string.panel_poll_label), getString(R.string.panel_poll_help),
                pawStepperView(pollVal, () -> stepPoll.accept(-1), () -> stepPoll.accept(1)),
                v -> stepPoll.accept(1));
        pollRow.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(pollRow);

        java.util.function.IntConsumer stepDim = delta -> {
            int cSec = getPanelDimSecs(prefs);
            int idx = 4;
            for (int k = 0; k < dimOpts.length; k++) if (dimOpts[k] == cSec) { idx = k; break; }
            int next = dimOpts[(idx + delta + dimOpts.length) % dimOpts.length];
            savePanelCustom(prefs, getPanelAmoledBg(prefs), getPanelPollMs(prefs), next);
            syncPowerUi.run();
        };
        LinearLayout dimRow = row(getString(R.string.panel_dim_label), getString(R.string.panel_dim_help),
                pawStepperView(dimVal, () -> stepDim.accept(-1), () -> stepDim.accept(1)),
                v -> stepDim.accept(1));
        dimRow.setBackground(stripedRowStates(STRIP_LIGHT));
        p.addView(dimRow);

        p.addView(heading(R.string.hdr_touch));
        View t0 = toggleRow(R.string.touch_pill_label, getString(R.string.touch_help), prefs.getBoolean(PREF_TOUCH_PILL, false), true, PREF_TOUCH_PILL);
        View t1 = toggleRow(R.string.thor_controls_label, getString(R.string.thor_controls_help), prefs.getBoolean(PREF_THOR_CONTROLS, true), true, PREF_THOR_CONTROLS);
        View t2 = toggleRow(R.string.clean_top_hud_label, getString(R.string.clean_top_hud_help), prefs.getBoolean(PREF_CLEAN_TOP_HUD, false), true, PREF_CLEAN_TOP_HUD);
        View t3 = toggleRow(R.string.combat_zoom_label, getString(R.string.combat_zoom_help), prefs.getBoolean(PREF_COMBAT_ZOOM, false), true, PREF_COMBAT_ZOOM);
        View t4 = toggleRow(R.string.lid_autopause_label, getString(R.string.lid_autopause_help), prefs.getBoolean(PREF_LID_AUTOPAUSE, true), true, PREF_LID_AUTOPAUSE);
        t0.setBackground(stripedRowStates(STRIP_CLEAR));
        t1.setBackground(stripedRowStates(STRIP_LIGHT));
        t2.setBackground(stripedRowStates(STRIP_CLEAR));
        t3.setBackground(stripedRowStates(STRIP_LIGHT));
        t4.setBackground(stripedRowStates(STRIP_CLEAR));
        p.addView(t0); p.addView(t1); p.addView(t2); p.addView(t3); p.addView(t4);

        p.addView(heading(R.string.hdr_saves));
        saveStatus = note("");
        p.addView(saveStatus);
        p.addView(buttons(button(R.string.btn_import_save, v -> pickSaveImport()), button(R.string.btn_export_save, v -> pickSaveExportSlot())));
        p.addView(buttons(button(R.string.btn_export_zip, v -> pickZipExport()), button(R.string.btn_import_zip, v -> pickZipImportOrRestore())));
        p.addView(buttons(
                button(R.string.steam_btn_sync_now, v -> ch.plum.mewgenics.steam.SteamUiController.syncCloudNow(this, this::refresh)),
                button(R.string.btn_earlier_saves, v -> showEarlierSavesDialog())));
        java.util.List<SaveManager.Copy> strays = SaveManager.strays(this, getExternalFilesDir(null));
        if (!strays.isEmpty()) {
            p.addView(note(getString(R.string.stray_saves_found, strays.size())));
            p.addView(buttons(button(R.string.btn_adopt_strays, v -> showStraySavesDialog(strays))));
        }

        p.addView(heading(R.string.hdr_game_data));
        dataInfo = note("");
        p.addView(dataInfo);
        TextView again = button(R.string.btn_import_data, v -> pickFolder());
        TextView dlSteam = button(R.string.btn_download_steam, v -> startSteamDepotDownload());
        p.addView(buttons(again, dlSteam));
        if (BuildConfig.LAZY_JIT) {
            clearJitBtn = button(R.string.btn_clear_jit, v -> clearJitCache());
            p.addView(buttons(clearJitBtn));
        }
        p.addView(note(getString(R.string.help_footer, importDir(this).getAbsolutePath(),
                obbDir(this) != null ? obbDir(this).getAbsolutePath() : "Android/obb/" + getPackageName())));

        p.addView(heading(R.string.hdr_diagnostics));
        View tp = toggleRow(R.string.perf_label, getString(R.string.perf_help), prefs.getBoolean(PREF_PERF, false), true, PREF_PERF);
        tp.setBackground(stripedRowStates(STRIP_LIGHT));
        p.addView(tp);
        p.addView(buttons(button(R.string.btn_copy_log, v -> copyDiagnosticLog()), button(R.string.btn_export_log, v -> exportDiagnosticLog())));

        p.addView(heading(R.string.hdr_about));
        p.addView(note(getString(R.string.about, BuildConfig.VERSION_NAME, BuildConfig.LAZY_JIT ? "Lazy JIT" : "AOT")));
        return p;
    }

    // ---------------------------------------------------------------- pieces

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** A sub-page inside the Mewgenics torn-paper sheet with a paw-print Back header (like in-game Atrás). */
    private LinearLayout subPage(int title) {
        LinearLayout p = column();
        p.setPadding(dp(6), dp(4), dp(6), dp(14));
        LinearLayout back = new LinearLayout(this);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setPadding(dp(12), dp(6), dp(16), dp(6));
        StateListDrawable bbg = new StateListDrawable();
        bbg.addState(new int[] { android.R.attr.state_pressed }, new PencilButtonDrawable(0xFFE0DDD4, INK));
        bbg.addState(new int[] { android.R.attr.state_focused }, new PencilButtonDrawable(0xFFFFFFFF, INK));
        bbg.addState(new int[0], new PencilButtonDrawable(0xCCFAF9F5, 0xFF6B6862));
        back.setBackground(bbg);
        back.setFocusable(true);
        back.setContentDescription(getString(R.string.back_from, getString(title)));
        back.setOnClickListener(v -> show(PAGE_MAIN));
        ImageView backPaw = new ImageView(this);
        backPaw.setImageResource(R.drawable.ic_mew_paw_dark);
        backPaw.setScaleType(ImageView.ScaleType.FIT_CENTER);
        backPaw.setRotation(180f);
        back.addView(backPaw, new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(10);
        back.addView(text(getString(title), 23, strong, INK), lp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.bottomMargin = dp(8);
        p.addView(back, blp);
        return p;
    }

    private LinearLayout row(String title, String help, View control, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(50));
        r.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout words = column();
        words.addView(text(title, 17, strong, PAPER));
        if (help != null) words.addView(text(help, 13, body, SMOKE));
        r.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ViewGroup.LayoutParams existing = control.getLayoutParams();
        int cw = existing != null ? existing.width : ViewGroup.LayoutParams.WRAP_CONTENT;
        int ch = existing != null ? existing.height : ViewGroup.LayoutParams.WRAP_CONTENT;
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(cw, ch);
        lp.leftMargin = dp(18);
        r.addView(control, lp);
        if (click != null) {
            r.setBackground(rowStates());
            r.setFocusable(true);
            r.setOnClickListener(click);
        }
        return r;
    }

    private View toggleRow(int title, String help, boolean on, boolean enabled, String pref) {
        MewCheckbox box = new MewCheckbox(this);
        box.setChecked(on);
        LinearLayout r = row(getString(title), help, box, v -> {
            box.toggle();
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(pref, box.isChecked()).apply();
        });
        if (!enabled) {
            box.setAlpha(0.35f);
            r.setOnClickListener(null);
            r.setClickable(false);
            r.setFocusable(false);
        }
        return r;
    }

    /** Mewgenics dark paw-print indicator centered inside a 34dp slot so it aligns with checkboxes & steppers. */
    private View pawIcon() {
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
        ImageView i = new ImageView(this);
        i.setImageResource(R.drawable.ic_mew_paw_dark);
        i.setScaleType(ImageView.ScaleType.FIT_CENTER);
        box.addView(i, new android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER));
        return box;
    }

    private TextView heading(int s) {
        TextView t = text(getString(s), 20, strong, INK);
        t.setPadding(dp(10), dp(18), dp(10), dp(6));
        t.setAccessibilityHeading(true);
        return t;
    }

    private TextView note(String s) {
        TextView t = text(s, 13, body, SMOKE);
        t.setPadding(dp(14), dp(4), dp(14), dp(6));
        return t;
    }

    private TextView button(int label, View.OnClickListener click) {
        TextView t = text(getString(label), 15, strong, INK);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(44));
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] { android.R.attr.state_pressed }, new PencilButtonDrawable(0xFFE3E0D6, INK));
        bg.addState(new int[] { android.R.attr.state_focused }, new PencilButtonDrawable(0xFFFFFFFF, INK));
        bg.addState(new int[0], new PencilButtonDrawable(0xF5F6F5F0, 0xFF5A5854));
        t.setBackground(bg);
        t.setFocusable(true);
        t.setOnClickListener(click);
        return t;
    }

    private View buttons(TextView... bs) {
        LinearLayout l = new LinearLayout(this);
        l.setPadding(dp(14), dp(6), dp(14), dp(6));
        for (int i = 0; i < bs.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
            if (i > 0) lp.leftMargin = dp(10);
            l.addView(bs[i], lp);
        }
        return l;
    }

    private TextView text(String s, float sp, Typeface tf, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(tf);
        t.setTextColor(color);
        return t;
    }

    private Typeface assetFont(String path, int style) {
        try {
            Typeface t = Typeface.createFromAsset(getAssets(), path);
            return style == Typeface.NORMAL ? t : Typeface.create(t, style);
        } catch (Throwable ignored) {
            return Typeface.create(Typeface.DEFAULT, style);
        }
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private StateListDrawable rowStates() {
        return stripedRowStates(0x00000000);
    }

    private LinearLayout.LayoutParams below(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(top);
        return lp;
    }

    private LinearLayout.LayoutParams wrap(int top) {
        LinearLayout.LayoutParams lp = below(top);
        lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        return lp;
    }

    private StateListDrawable stripedRowStates(int baseColor) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[] { android.R.attr.state_pressed }, new PencilButtonDrawable(0xFFDFDDD4, INK));
        s.addState(new int[] { android.R.attr.state_focused }, new PencilButtonDrawable(baseColor == 0 ? 0xCCF4F3EE : baseColor, INK));
        s.addState(new int[0], shape(baseColor, 0));
        return s;
    }

    /** TextView that paints a crisp solid jet-black Flash stroke outline matching the MEWDROID DS! title logo. */
    private final class OutlinedMewText extends TextView {
        OutlinedMewText(Context ctx) { super(ctx); }
        @Override protected void onDraw(Canvas c) {
            android.text.Layout lay = getLayout();
            if (lay == null) { super.onDraw(c); return; }
            android.text.TextPaint tp = getPaint();
            c.save();
            int textX = getTotalPaddingLeft();
            int textY = (getHeight() - lay.getHeight()) / 2;
            c.translate(textX, textY);
            tp.setStyle(Paint.Style.STROKE);
            tp.setStrokeJoin(Paint.Join.ROUND);
            tp.setStrokeCap(Paint.Cap.ROUND);
            tp.setStrokeWidth(dp(7));
            tp.setColor(0xFF0E0C0B);
            lay.draw(c);
            tp.setStyle(Paint.Style.FILL);
            tp.setColor(getCurrentTextColor());
            lay.draw(c);
            c.restore();

            android.graphics.drawable.Drawable[] ds = getCompoundDrawables();
            if (ds[0] != null) {
                c.save();
                int dy = (getHeight() - ds[0].getBounds().height()) / 2;
                c.translate(getPaddingLeft(), dy);
                ds[0].draw(c);
                c.restore();
            }
        }
    }

    /** Dark dimmed Mewgenics moody backdrop (matches the dimmed screen behind in-game Ajustes sheets!). */
    private final class MewMoodyBg extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float cx = b.width() * 0.35f, cy = b.height() * 0.45f;
            float rad = Math.max(b.width(), b.height()) * 0.85f;
            p.setShader(new RadialGradient(cx, cy, Math.max(1f, rad),
                    new int[] { 0xFF3E4741, 0xFF2B322E, 0xFF1A1F1C },
                    new float[] { 0f, 0.58f, 1f }, Shader.TileMode.CLAMP));
            c.drawRect(b, p);
            p.setShader(null);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Thin sketchy pencil-outlined Mewgenics paper button (like in-game Atrás / Ajustes de juego tabs). */
    private final class PencilButtonDrawable extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int fill, stroke;
        PencilButtonDrawable(int fill, int stroke) { this.fill = fill; this.stroke = stroke; }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float m = dp(2), j = dp(1);
            path.reset();
            path.moveTo(b.left + m, b.top + m + j);
            path.lineTo(b.right - m, b.top + m);
            path.lineTo(b.right - m - j, b.bottom - m);
            path.lineTo(b.left + m + j, b.bottom - m - j);
            path.close();
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawPath(path, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1) * 1.6f);
            p.setColor(stroke);
            c.drawPath(path, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /**
     * Authentic borderless Mewgenics torn-paper sheet (matching in-game Ajustes!):
     * Soft floating drop shadow, ragged hand-torn edges with small V-notches, subtle smoky watercolor
     * smudges in corners, translucent masking tape strips — NO heavy black rectangle box border!
     */
    private final class MewTornSheet extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path sheet = new Path();

        private void buildTornPath(float l, float t, float r, float b) {
            float w = r - l, h = b - t, n = dp(7);
            sheet.reset();
            // Top ragged edge with a cute small paper tear notch near right
            sheet.moveTo(l + dp(2), t + dp(3));
            sheet.lineTo(l + w * 0.22f, t + dp(1));
            sheet.lineTo(l + w * 0.48f, t + dp(3));
            sheet.lineTo(l + w * 0.78f, t + dp(1));
            sheet.lineTo(l + w * 0.84f, t + dp(2));
            sheet.lineTo(l + w * 0.86f, t + n * 1.4f);   // little V-notch tear like in-game Mewgenics paper!
            sheet.lineTo(l + w * 0.88f, t + dp(2));
            sheet.lineTo(r - dp(2), t + dp(4));
            // Right edge (gently uneven paper cut)
            sheet.lineTo(r, t + h * 0.35f);
            sheet.lineTo(r - dp(2), t + h * 0.68f);
            sheet.lineTo(r - dp(1), b - dp(3));
            // Bottom ragged edge with tiny notch
            sheet.lineTo(l + w * 0.72f, b - dp(1));
            sheet.lineTo(l + w * 0.42f, b - dp(3));
            sheet.lineTo(l + w * 0.24f, b - dp(2));
            sheet.lineTo(l + w * 0.22f, b - n * 1.2f);
            sheet.lineTo(l + w * 0.20f, b - dp(2));
            sheet.lineTo(l + dp(1), b - dp(4));
            // Left edge
            sheet.lineTo(l + dp(3), t + h * 0.62f);
            sheet.lineTo(l, t + h * 0.28f);
            sheet.close();
        }

        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float sh = dp(7);
            float l = b.left + dp(4), t = b.top + dp(4), r = b.right - sh, bt = b.bottom - sh;

            // Soft layered paper drop shadow
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x28000000);
            buildTornPath(l + sh, t + sh, r + sh, bt + sh);
            c.drawPath(sheet, p);
            p.setColor(0x38000000);
            buildTornPath(l + sh * 0.55f, t + sh * 0.55f, r + sh * 0.55f, bt + sh * 0.55f);
            c.drawPath(sheet, p);

            // Off-white matte Mewgenics paper sheet
            p.setColor(0xFFECEBE6);
            buildTornPath(l, t, r, bt);
            c.drawPath(sheet, p);

            // Subtle smoky watercolor corner smudges inside the paper (exact in-game Mewgenics look!)
            c.save();
            c.clipPath(sheet);
            p.setShader(new RadialGradient(r - dp(24), t + dp(24), dp(140),
                    0x2A8A8882, 0x008A8882, Shader.TileMode.CLAMP));
            c.drawRect(l, t, r, bt, p);
            p.setShader(new RadialGradient(l + dp(30), bt - dp(24), dp(160),
                    0x248A8882, 0x008A8882, Shader.TileMode.CLAMP));
            c.drawRect(l, t, r, bt, p);
            p.setShader(null);
            c.restore();

            // Subtle translucent masking tape piece holding the left-top edge (signature Mewgenics touch!)
            p.setColor(0x55FFFFFF);
            c.save();
            c.rotate(-4f, l + dp(18), t + dp(70));
            c.drawRect(l - dp(6), t + dp(56), l + dp(24), t + dp(74), p);
            c.restore();

            // Very subtle delicate paper edge line (NOT a heavy cartoon box!)
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(1));
            p.setColor(0x301A1614);
            buildTornPath(l, t, r, bt);
            c.drawPath(sheet, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** Authentic Mewgenics hand-drawn square checkbox with overflowing bold ink checkmark (identical to in-game Ajustes!). */
    private final class MewCheckbox extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path box = new Path();
        private final Path check = new Path();
        private boolean checked;

        MewCheckbox(Context ctx) {
            super(ctx);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
        }

        boolean isChecked() { return checked; }
        void setChecked(boolean c) { checked = c; invalidate(); }
        void toggle() { checked = !checked; invalidate(); }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(dp(34), dp(34));
        }

        @Override protected void onDraw(Canvas c) {
            float l = dp(5), t = dp(7), r = dp(26), b = dp(28);
            // Slightly hand-drawn crooked square box
            box.reset();
            box.moveTo(l, t + dp(1));
            box.quadTo((l + r) * 0.5f, t - dp(1), r, t);
            box.quadTo(r + dp(1), (t + b) * 0.5f, r - dp(1), b);
            box.quadTo((l + r) * 0.5f, b + dp(1), l + dp(1), b - dp(1));
            box.quadTo(l - dp(1), (t + b) * 0.5f, l, t + dp(1));
            box.close();

            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFAF8F2);
            c.drawPath(box, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(3));
            p.setColor(INK);
            c.drawPath(box, p);

            if (checked) {
                // Bold Mewgenics checkmark poking happily out the top-right corner!
                check.reset();
                check.moveTo(l + dp(4), t + dp(11));
                check.lineTo(l + dp(10), b - dp(5));
                check.lineTo(r + dp(5), t - dp(4));
                p.setStrokeWidth(dp(4));
                p.setColor(INK);
                c.drawPath(check, p);
            }
        }
    }

    /** Authentic Mewgenics hand-drawn ink radio circle. */
    private final class MewRadio extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean checked;

        MewRadio(Context ctx) { super(ctx); }
        void setChecked(boolean c) { checked = c; invalidate(); }

        @Override protected void onMeasure(int wSpec, int hSpec) {
            setMeasuredDimension(dp(34), dp(34));
        }

        @Override protected void onDraw(Canvas c) {
            float cx = getWidth() * 0.5f, cy = getHeight() * 0.5f, rad = dp(10);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFFFAF8F2);
            c.drawCircle(cx, cy, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dp(3));
            p.setColor(INK);
            c.drawCircle(cx, cy, rad, p);
            if (checked) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(INK);
                c.drawCircle(cx, cy, dp(5), p);
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (sheetWrap != null) {
            sheetWrap.animate().cancel();
            sheetWrap.setAlpha(1f);
            sheetWrap.setTranslationX(0f);
        }
        if (titleLogoView != null) { titleLogoView.animate().cancel(); titleLogoView.setAlpha(1f); }
        if (verView != null) { verView.animate().cancel(); verView.setAlpha(1f); }
        if (status != null) { status.animate().cancel(); status.setAlpha(1f); }
        if (Prepare.running()) prepare(playWhenReady);
        else if (play != null && importer == null) refresh();
    }

    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(watchPrepare);
    }

    private static boolean playWhenReady;      // Play was pressed: open the game when the translation ends

    /** Translate the game (once per game version), showing how far it is. */
    private void prepare(boolean thenPlay) {
        playWhenReady = thenPlay;
        Prepare.start(this);
        play.setEnabled(false);
        play.setAlpha(0.4f);
        importBtn.setVisibility(View.GONE);
        bar.setProgress(Prepare.progress());
        bar.setVisibility(View.VISIBLE);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ui.removeCallbacks(watchPrepare);
        ui.post(watchPrepare);
    }

    private final Runnable watchPrepare = new Runnable() {
        @Override public void run() {
            if (Prepare.running()) {
                int p = Prepare.progress();
                bar.setProgress(p);
                say(getString(R.string.status_preparing, p / 10), false);
                ui.postDelayed(this, 250);
                return;
            }
            bar.setVisibility(View.GONE);
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            boolean ok = Boolean.TRUE.equals(Prepare.takeResult());
            refresh();
            if (!ok) say(getString(R.string.status_prepare_failed), true);
            else if (playWhenReady) startGame();
            else { say(getString(R.string.status_ready), false); play.requestFocus(); }
            playWhenReady = false;
        }
    };

    private static long dirBytes(File dir) {
        long total = 0;
        File[] cf = dir.listFiles();
        if (cf != null) for (File f : cf) total += f.isDirectory() ? dirBytes(f) : f.length();
        return total;
    }

    private static int clearDirFiles(File dir) {
        int removed = 0;
        File[] cf = dir.listFiles();
        if (cf != null) for (File f : cf) {
            if (f.isDirectory()) { removed += clearDirFiles(f); f.delete(); }
            else if (f.delete()) removed++;
        }
        return removed;
    }

    private long jitCacheBytes() {
        return dirBytes(new File(userDir(this), "jit_cache"));
    }

    private void clearJitCache() {
        int removed = clearDirFiles(new File(userDir(this), "jit_cache"));
        refresh();
        say(getString(R.string.status_jit_cleared, removed), false);
    }

    /** A line under Play: keeps its reserved slot (INVISIBLE when empty) so the hero never jumps! */
    private void say(String msg, boolean alert) {
        status.setText(msg == null ? "" : msg);
        status.setTextColor(alert ? 0xFFFFA090 : 0xFFEBE8DE);
        status.setVisibility(msg == null || msg.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    private void refresh() {
        boolean ok = GameImporter.installed(gameDir(this));
        boolean low = getResources().getConfiguration().screenHeightDp < 420;
        boolean compact = !ok || depotDownloading;
        if (titleLogoView != null && titleLogoView.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) titleLogoView.getLayoutParams();
            int wantH = compact ? dp(low ? 40 : 50) : dp(low ? 56 : 78);
            if (tlp.height != wantH) { tlp.height = wantH; titleLogoView.setLayoutParams(tlp); }
        }
        if (emblemView != null && emblemView.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams elp = (LinearLayout.LayoutParams) emblemView.getLayoutParams();
            int wantH = compact ? dp(low ? 86 : 112) : dp(low ? 150 : 210);
            int wantTop = compact ? dp(2) : dp(low ? 4 : 8);
            int wantBot = compact ? dp(4) : dp(low ? 6 : 12);
            if (elp.height != wantH || elp.topMargin != wantTop || elp.bottomMargin != wantBot) {
                elp.height = wantH; elp.topMargin = wantTop; elp.bottomMargin = wantBot;
                emblemView.setLayoutParams(elp);
            }
        }
        play.setVisibility(compact ? View.GONE : View.VISIBLE);
        play.setEnabled(ok && !depotDownloading);
        play.setAlpha(ok && !depotDownloading ? 1f : 0.4f);
        if (steamDlBtn != null) steamDlBtn.setVisibility(ok || depotDownloading ? View.GONE : View.VISIBLE);
        importBtn.setVisibility(ok || depotDownloading ? View.GONE : View.VISIBLE);
        if (!ok && !depotDownloading) say(getString(R.string.status_no_data), true);
        else if (ok && !depotDownloading) {
            String note = null;
            if (gameLaunched) {
                gameLaunched = false;
                note = readCrashHint(new File(userDir(this), "runtime.log"));
                ch.plum.mewgenics.steam.SteamUiController.syncAfterGameReturn(this, summary -> {
                    refreshInfo();
                    if (status != null && (status.getText() == null || status.getText().length() == 0)) {
                        say(summary, false);
                    }
                    return kotlin.Unit.INSTANCE;
                });
            }
            say(note, note != null);
        }
        refreshInfo();
    }

    /** What "More options" says about saves and game files. */
    private void refreshInfo() {
        if (steamStatus != null) steamStatus.setText(ch.plum.mewgenics.steam.SteamUiController.statusSummary(this));
        if (achStatus != null) achStatus.setText(ch.plum.mewgenics.steam.SteamUiController.achievementsSummary(this));
        if (saveStatus != null) {
            String summary = SaveManager.allSlotsSummary(this, userDir(this));
            File locked = SaveManager.locked(this, userDir(this));
            if (locked != null) summary += "\n" + getString(R.string.saves_locked_note, locked.getName());
            saveStatus.setText(summary);
        }
        long cache = BuildConfig.LAZY_JIT ? jitCacheBytes() : 0;
        if (clearJitBtn != null) { clearJitBtn.setEnabled(cache > 0); clearJitBtn.setAlpha(cache > 0 ? 1f : 0.4f); }
        if (dataInfo == null) return;
        if (!GameImporter.installed(gameDir(this))) { dataInfo.setText(R.string.status_no_data); return; }
        String msg = getString(R.string.status_data_found, new File(gameDir(this), "resources.gpak").length() / 1e9,
                getString(gameDir(this).equals(importDir(this)) ? R.string.source_imported : R.string.source_plum_hub));
        String depotMeta = ch.plum.mewgenics.steam.SteamDepotDownloader.installedMeta(gameDir(this));
        if (depotMeta != null) msg += "\nSteam Depot: " + depotMeta;
        if (BuildConfig.LAZY_JIT) msg += "\n" + (cache > 0 ? getString(R.string.status_jit_cache_ready, cache / 1e6) : getString(R.string.status_jit_first_run));
        dataInfo.setText(msg);
    }

    private String readCrashHint(File log) {
        if (!log.isFile() || log.length() == 0) return null;
        try (java.io.RandomAccessFile rf = new java.io.RandomAccessFile(log, "r")) {
            long len = rf.length();
            long start = Math.max(0, len - 8192);
            rf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            rf.readFully(buf);
            String tail = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
            if (tail.contains("[android] exit 0") || tail.contains("[proc] ExitProcess(0)")) return null;
            String[] lines = tail.split("\n");
            for (int i = lines.length - 1; i >= 0; i--) {
                String l = lines[i].trim();
                if (l.contains("FATAL:") || l.contains("cannot load")) {
                    return getString(R.string.crash_hint_fatal, l);
                }
            }
            return getString(R.string.crash_hint_unexpected);
        } catch (Exception ignored) {
            return null;
        }
    }

    /** The long-press "Options" shortcut, published from here. A static one (res/xml) has to name the app id, which
     *  changes with MEW_APP_ID, and Android does not resolve a @string there: it pointed at no app and did nothing.
     *  New task and clear task, as Android starts static shortcuts: the menu replaces a game left open. Published on
     *  every start, so its label follows the system language. */
    private void publishOptionsShortcut() {
        try {
            android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
            if (sm == null) return;
            Intent i = new Intent(ACTION_OPTIONS).setClass(this, Launcher.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            android.content.pm.ShortcutInfo s = new android.content.pm.ShortcutInfo.Builder(this, "options")
                    .setShortLabel(getString(R.string.shortcut_options))
                    .setLongLabel(getString(R.string.shortcut_options_long))
                    .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.mipmap.ic_launcher))
                    .setIntent(i).build();
            sm.setDynamicShortcuts(java.util.Collections.singletonList(s));
        } catch (RuntimeException ignored) {
            // a launcher without shortcuts, or the rate limit: the menu is still one tap away with the switch off
        }
    }

    private void startGame() {
        if (launching) return;
        launching = true;
        if (play != null) { play.setEnabled(false); play.setAlpha(0.5f); }
        ch.plum.mewgenics.steam.SteamUiController.preLaunchPullIfNeeded(
                this,
                msg -> {
                    if (status != null) say(msg, false);
                    return kotlin.Unit.INSTANCE;
                },
                () -> {
                    launching = false;
                    launchMewActivity();
                });
    }

    private void launchMewActivity() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String steamId = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
        GameSettings.prepare(userDir(this), frameCap(), steamId);
        try {
            Mods.keepSaves(this);
            CatNames.syncToGame(this, Mods.folder(this), GameSettings.language(userDir(this), steamId));
        } catch (Exception e) {
            android.util.Log.w("Mewgenics", "pre-launch mod/name prep: " + e);
        }
        Intent i = new Intent(this, MewActivity.class);
        i.putExtra(PREF_RENDER_MODE, getRenderMode(prefs));
        i.putExtra(PREF_TOUCH_PILL, prefs.getBoolean(PREF_TOUCH_PILL, false));
        i.putExtra(PREF_THOR_CONTROLS, prefs.getBoolean(PREF_THOR_CONTROLS, true));
        i.putExtra(PREF_CLEAN_TOP_HUD, prefs.getBoolean(PREF_CLEAN_TOP_HUD, false));
        i.putExtra(PREF_COMBAT_ZOOM, prefs.getBoolean(PREF_COMBAT_ZOOM, false));
        i.putExtra(PREF_LID_AUTOPAUSE, prefs.getBoolean(PREF_LID_AUTOPAUSE, true));
        gameLaunched = true;
        if (sheetWrap != null) {
            // Smoothly whisk away the torn-paper menu & UI, leaving ONLY the Charcoal DS on the
            // dark backdrop so LoadingView's DS pop-out animation hands off seamlessly!
            sheetWrap.animate().alpha(0f).translationX(dp(48)).setDuration(220).start();
            if (titleLogoView != null) titleLogoView.animate().alpha(0f).setDuration(180).start();
            if (play != null) play.animate().alpha(0f).setDuration(180).start();
            if (verView != null) verView.animate().alpha(0f).setDuration(160).start();
            if (status != null) status.animate().alpha(0f).setDuration(160).start();
            ui.postDelayed(() -> {
                startActivity(i);
                overridePendingTransition(0, 0);
            }, 225);
        } else {
            startActivity(i);
            overridePendingTransition(0, 0);
        }
    }

    private String buildDiagnosticHeader() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String abi = android.os.Build.SUPPORTED_ABIS.length > 0 ? android.os.Build.SUPPORTED_ABIS[0] : "?";
        int mode = getRenderMode(prefs);
        String resLabel = mode == 3 ? "960px Low"
                : (mode == 0 ? "1280px Perf" : (mode == 2 ? "Full native" : "1920px Std"));
        String sha = GameProfile.exeSha256(this);
        return "=== Mewgenics Diagnostics ===\n"
                + "App: " + BuildConfig.VERSION_NAME + " (versionCode=" + BuildConfig.VERSION_CODE
                + ", mode=" + (BuildConfig.LAZY_JIT ? "Lazy JIT" : "AOT")
                + ", branch=" + GameProfile.activeBranch(this)
                + ", exe=" + (sha.length() >= 12 ? sha.substring(0, 12) : "none") + ")\n"
                + "Device: " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                + " (Android " + android.os.Build.VERSION.RELEASE + ", SDK " + android.os.Build.VERSION.SDK_INT + ", ABI " + abi + ")\n"
                + "Render Resolution: " + resLabel + " | Renderer: OpenGL ES 3.x (SDL3)\n"
                + "Chip: " + chip() + " | RAM: " + ramMb(this) + " MB | Pictures: "
                + new String[] { "light", "smooth", "pc" }[pictures(this)]
                + (prefs.getBoolean(PREF_EFFECTS, false) ? ", light effects" : "")
                + " | Panel: " + getPanelProfile(prefs) + " (amoled=" + getPanelAmoledBg(prefs)
                + ", poll=" + getPanelPollMs(prefs) + "ms, dim=" + getPanelDimSecs(prefs) + "s)"
                + " | Frame cap: " + frameCap()
                + " | Performance report: " + (prefs.getBoolean(PREF_PERF, false) ? "on" : "off") + "\n"
                + "=============================\n";
    }

    private static String chip() {
        if (android.os.Build.VERSION.SDK_INT >= 31) return android.os.Build.SOC_MANUFACTURER + " " + android.os.Build.SOC_MODEL;
        return android.os.Build.HARDWARE;
    }

    static long ramMb(Context ctx) {
        android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        if (am != null) am.getMemoryInfo(mi);
        return mi.totalMem / (1024 * 1024);
    }

    private void copyDiagnosticLog() {
        String header = buildDiagnosticHeader();
        String body = LogExporter.readFilteredTail(new File(userDir(this), "runtime.log"), 100);
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Mewgenics log", header + body));
        }
        say(getString(R.string.status_log_copied), false);
    }

    private void exportDiagnosticLog() {
        Intent i = LogExporter.createExportIntent("mewgenics");
        try {
            startActivityForResult(i, PICK_EXPORT_LOG);
        } catch (Exception e) {
            say(getString(R.string.status_log_export_failed, String.valueOf(e.getMessage())), true);
        }
    }

    private void startSteamDepotDownload() {
        if (depotDownloading) {
            ch.plum.mewgenics.steam.SteamDepotDownloader.INSTANCE.cancelCurrentDownload();
            return;
        }
        ch.plum.mewgenics.steam.SteamUiController.openDepotDownloader(
                this,
                prog -> {
                    if (!depotDownloading) {
                        depotDownloading = true;
                        play.setVisibility(View.GONE);
                        play.setEnabled(false);
                        play.setAlpha(0.4f);
                        if (importBtn != null) importBtn.setVisibility(View.GONE);
                        if (steamDlBtn != null) steamDlBtn.setVisibility(View.GONE);
                        bar.setVisibility(View.VISIBLE);
                        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                    long tot = prog.getTotalBytes();
                    bar.setProgress(tot > 0 ? (int) (prog.getDoneBytes() * 1000L / tot) : 0);
                    String spd = prog.getBytesPerSec() > 0 ? getString(R.string.status_speed, prog.getBytesPerSec() / 1e6) : "";
                    if (tot > 0) {
                        say(prog.getStage() + " " + prog.getCurrentFile() + " · "
                                + String.format(java.util.Locale.US, "%.2f / %.2f GB", prog.getDoneBytes() / 1e9, tot / 1e9)
                                + spd, false);
                    } else {
                        say(prog.getStage(), false);
                    }
                    return kotlin.Unit.INSTANCE;
                },
                res -> {
                    depotDownloading = false;
                    bar.setVisibility(View.GONE);
                    getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    refresh();
                    if (!res.getOk()) {
                        say(res.getMessage(), true);
                    } else if (Prepare.needed(this)) {
                        say(res.getMessage(), false);
                        prepare(false);
                    } else {
                        say(res.getMessage(), false);
                    }
                    return kotlin.Unit.INSTANCE;
                });
    }

    private void pickFolder() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(i, PICK_FOLDER);
    }

    private void pickSaveImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, PICK_SAVE_IMPORT);
    }

    private void pickSaveExportSlot() {
        String[] items = new String[SaveManager.SLOT_FILES.length];
        for (int i = 0; i < items.length; i++) items[i] = SaveManager.slotSummary(this, userDir(this), i);
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_export_title)
                .setItems(items, (d, which) -> {
                    File f = SaveManager.slotFile(this, userDir(this), which);
                    if (!f.isFile() || f.length() == 0) {
                        say(getString(R.string.status_slot_empty, which + 1), true);
                        return;
                    }
                    pendingExportSlot = which;
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("application/octet-stream");
                    i.putExtra(Intent.EXTRA_TITLE, SaveManager.SLOT_FILES[which]);
                    startActivityForResult(i, PICK_SAVE_EXPORT);
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void askImportSlotAndRun(Uri srcUri) {
        String name = SaveManager.displayName(getContentResolver(), srcUri);
        int suggested = SaveManager.guessSlot(name);
        String[] items = new String[SaveManager.SLOT_FILES.length];
        for (int i = 0; i < items.length; i++) {
            items[i] = SaveManager.slotSummary(this, userDir(this), i) + (i == suggested ? "  ★" : "");
        }
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.dlg_import_title, name))
                .setItems(items, (d, which) -> {
                    say(getString(R.string.status_importing_slot, which + 1), false);
                    new Thread(() -> {
                        SaveManager.Result r = SaveManager.importSave(this, getContentResolver(), srcUri, userDir(this), which);
                        ui.post(() -> {
                            refresh();
                            say(r.message, !r.ok);
                        });
                    }, "save-import").start();
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void pickZipExport() {
        String ts = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(new java.util.Date());
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/zip");
        i.putExtra(Intent.EXTRA_TITLE, "MewDroid-saves-" + ts + ".zip");
        try {
            startActivityForResult(i, PICK_ZIP_EXPORT);
        } catch (Exception e) {
            say(getString(R.string.save_export_failed, String.valueOf(e.getMessage())), true);
        }
    }

    private void pickZipImportOrRestore() {
        java.util.List<File> autoBackups = ch.plum.mewgenics.steam.SteamCloudManager.listBackupZips(userDir(this));
        if (autoBackups.isEmpty()) {
            openZipImportDocument();
            return;
        }
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault());
        String[] items = new String[autoBackups.size() + 1];
        items[0] = getString(R.string.dlg_zip_pick_file);
        for (int i = 0; i < autoBackups.size(); i++) {
            File f = autoBackups.get(i);
            long kb = Math.max(1L, (f.length() + 1023L) / 1024L);
            items[i + 1] = f.getName() + " (" + kb + " KB · " + fmt.format(new java.util.Date(f.lastModified())) + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_zip_import_title)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        openZipImportDocument();
                    } else {
                        File chosen = autoBackups.get(which - 1);
                        say(getString(R.string.status_restoring_zip), false);
                        new Thread(() -> {
                            SaveManager.Result r = SaveManager.importBackupZipFile(this, chosen, userDir(this));
                            ui.post(() -> {
                                refresh();
                                say(r.message, !r.ok);
                            });
                        }, "zip-restore").start();
                    }
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void openZipImportDocument() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] { "application/zip", "application/octet-stream", "*/*" });
        try {
            startActivityForResult(i, PICK_ZIP_IMPORT);
        } catch (Exception e) {
            say(getString(R.string.save_import_failed, String.valueOf(e.getMessage())), true);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == PICK_EXPORT_LOG) {
            final String hdr = buildDiagnosticHeader();
            final File udir = userDir(this);
            final File clog = ch.plum.mewgenics.steam.SteamSessionStore.cloudLogFile(this);
            final File cdir = getCacheDir();
            say(getString(R.string.status_log_exporting), false);
            new Thread(() -> {
                try {
                    String content = LogExporter.buildFullExport(hdr, udir, "runtime.log", clog, cdir);
                    long n = LogExporter.writeToUri(getContentResolver(), uri, content);
                    ui.post(() -> say(getString(R.string.status_log_exported, Math.max(1L, (n + 1023L) / 1024L)), false));
                } catch (Exception e) {
                    ui.post(() -> say(getString(R.string.status_log_export_failed, String.valueOf(e.getMessage())), true));
                }
            }, "log-export").start();
            return;
        }
        if (req == PICK_SAVE_IMPORT) {
            askImportSlotAndRun(uri);
            return;
        }
        if (req == PICK_SAVE_EXPORT) {
            int slot = pendingExportSlot;
            new Thread(() -> {
                SaveManager.Result r = SaveManager.exportSave(this, getContentResolver(), userDir(this), slot, uri);
                ui.post(() -> say(r.message, !r.ok));
            }, "save-export").start();
            return;
        }
        if (req == PICK_ZIP_EXPORT) {
            say(getString(R.string.status_exporting_zip), false);
            new Thread(() -> {
                SaveManager.Result r = SaveManager.exportBackupZip(this, getContentResolver(), userDir(this), uri);
                ui.post(() -> say(r.message, !r.ok));
            }, "zip-export").start();
            return;
        }
        if (req == PICK_ZIP_IMPORT) {
            say(getString(R.string.status_restoring_zip), false);
            new Thread(() -> {
                SaveManager.Result r = SaveManager.importBackupZip(this, getContentResolver(), uri, userDir(this));
                ui.post(() -> {
                    refresh();
                    say(r.message, !r.ok);
                });
            }, "zip-import").start();
            return;
        }
        if (req == PICK_MOD_ZIP) {
            importModZipUri(uri);
            return;
        }
        if (req != PICK_FOLDER) return;
        play.setEnabled(false);
        importBtn.setEnabled(false);
        bar.setVisibility(View.VISIBLE);
        importer = new GameImporter(this, getContentResolver(), importDir(this), (file, done, total, bps) -> ui.post(() -> {
            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
            String spd = bps > 0 ? getString(R.string.status_speed, bps / 1e6) : "";
            say(getString(R.string.status_copying, file, done / 1e9, total / 1e9, spd), false);
        }));
        new Thread(() -> {
            GameImporter.Result r = importer.importTree(uri);
            ui.post(() -> {
                importer = null;
                bar.setVisibility(View.GONE);
                importBtn.setEnabled(true);
                refresh();
                if (!r.ok || !GameImporter.installed(gameDir(this))) say(r.message, true);
                else if (Prepare.needed(this)) prepare(false);
                else say(r.message + getString(R.string.status_ready_suffix), false);
            });
        }, "import").start();
    }

    // ---- Earlier saves (backups/) & manually-copied stray PC saves ------------------------------

    private void showEarlierSavesDialog() {
        say(getString(R.string.earlier_saves_loading), false);
        new Thread(() -> {
            java.util.List<SaveManager.Copy> all = SaveManager.copies(this, userDir(this));
            int limit = Math.min(all.size(), 24);
            java.util.List<SaveManager.Copy> copies = new java.util.ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                SaveManager.Copy c = all.get(i);
                SaveManager.look(this, c);
                copies.add(c);
            }
            ui.post(() -> {
                if (isFinishing()) return;
                say("", false);
                if (copies.isEmpty()) {
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.earlier_saves_title)
                            .setMessage(R.string.earlier_saves_none)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    return;
                }
                java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("dd.MM HH:mm", java.util.Locale.getDefault());
                String[] labels = new String[copies.size()];
                for (int i = 0; i < copies.size(); i++) {
                    SaveManager.Copy c = copies.get(i);
                    String when = fmt.format(new java.util.Date(c.when));
                    String why = c.why != 0 ? " · " + getString(c.why) : "";
                    if (c.readable()) {
                        String place = getString(c.away ? R.string.earlier_saves_away : R.string.earlier_saves_home);
                        labels[i] = getString(R.string.earlier_saves_row, c.slot + 1, c.day, c.percent, when)
                                + " (" + place + ")" + why;
                    } else {
                        labels[i] = (c.slot + 1) + " · " + c.file.getName() + " · " + when + why;
                    }
                }
                new AlertDialog.Builder(this)
                        .setTitle(R.string.earlier_saves_title)
                        .setItems(labels, (d, which) -> confirmRestoreCopy(copies.get(which), "before_return"))
                        .setNegativeButton(R.string.btn_cancel, null)
                        .show();
            });
        }, "earlier-saves").start();
    }

    private void showStraySavesDialog(java.util.List<SaveManager.Copy> strays) {
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault());
        String[] labels = new String[strays.size()];
        File root = getExternalFilesDir(null);
        String base = root != null ? root.getAbsolutePath() : "";
        for (int i = 0; i < strays.size(); i++) {
            SaveManager.Copy c = strays.get(i);
            String rel = c.file.getAbsolutePath();
            if (!base.isEmpty() && rel.startsWith(base)) rel = rel.substring(base.length());
            long kb = Math.max(1L, (c.file.length() + 1023L) / 1024L);
            labels[i] = c.file.getName() + " (" + kb + " KB · " + fmt.format(new java.util.Date(c.when)) + ")\n" + rel;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.stray_saves_title)
                .setItems(labels, (d, which) -> confirmRestoreCopy(strays.get(which), "pre_import"))
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void confirmRestoreCopy(SaveManager.Copy copy, String backupTag) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.earlier_saves_title)
                .setMessage(getString(R.string.earlier_saves_confirm, copy.slot + 1))
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    say(getString(R.string.status_importing_slot, copy.slot + 1), false);
                    new Thread(() -> {
                        SaveManager.Result r = SaveManager.restoreCopy(this, copy.file, userDir(this), copy.slot, backupTag);
                        ui.post(() -> {
                            refresh();
                            if (page == PAGE_MORE) show(PAGE_MORE);
                            say(r.message, !r.ok);
                        });
                    }, "restore-copy").start();
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    // ---- Mods: GameBanana catalog, Nexus .zip / Share / Open-with, pack picker & Custom Cat Names

    @SuppressWarnings("deprecation")
    private static Uri modUriFrom(Intent intent) {
        if (intent == null) return null;
        String act = intent.getAction();
        if (Intent.ACTION_VIEW.equals(act)) return intent.getData();
        if (Intent.ACTION_SEND.equals(act)) return intent.getParcelableExtra(Intent.EXTRA_STREAM);
        return null;
    }

    private void handleIncomingModIntent(Intent intent) {
        Uri uri = modUriFrom(intent);
        if (uri == null) return;
        show(PAGE_MODS);
        importModZipUri(uri);
    }

    private void pickModZip() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {
                "application/zip", "application/x-zip", "application/x-zip-compressed",
                "application/octet-stream", "*/*"
        });
        try {
            startActivityForResult(i, PICK_MOD_ZIP);
        } catch (Exception e) {
            say(getString(R.string.mod_broken), true);
        }
    }

    private void importModZipUri(Uri uri) {
        if (modBusy) return;
        modBusy = true;
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        say(getString(R.string.mod_installing, "ZIP", 0), false);
        new Thread(() -> {
            Mods.Result r = Mods.fromZip(this, uri, (name, pct) -> ui.post(() -> {
                bar.setProgress(pct * 10);
                say(getString(R.string.mod_installing, name, pct), false);
            }));
            ui.post(() -> {
                modBusy = false;
                bar.setVisibility(View.GONE);
                if (isFinishing()) return;
                if (r.pack != null) {
                    say("", false);
                    showModPackPicker(r.pack);
                } else {
                    if (page == PAGE_MODS || page == PAGE_MAIN) show(PAGE_MODS);
                    refresh();
                    say(r.message, !r.ok);
                }
            });
        }, "mod-zip").start();
    }

    private void showModPackPicker(Mods.Pack pack) {
        String[] labels = new String[pack.in.size()];
        boolean[] checked = new boolean[pack.in.size()];
        for (int i = 0; i < pack.in.size(); i++) {
            labels[i] = Mods.title(pack.in.get(i));
            checked[i] = true;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.mod_pack_title)
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.btn_install, (d, w) -> {
                    java.util.List<File> chosen = new java.util.ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) chosen.add(pack.in.get(i));
                    if (chosen.isEmpty()) {
                        Mods.forget(this);
                        return;
                    }
                    new Thread(() -> {
                        Mods.Result r = Mods.keep(this, pack, chosen);
                        ui.post(() -> {
                            show(PAGE_MODS);
                            refresh();
                            say(r.message, !r.ok);
                        });
                    }, "mod-pack").start();
                })
                .setNegativeButton(R.string.btn_cancel, (d, w) -> Mods.forget(this))
                .setOnCancelListener(d -> Mods.forget(this))
                .show();
    }

    private void confirmRemoveMod(Mods.Mod mod) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.mod_remove_title)
                .setMessage(getString(R.string.mod_remove_msg, mod.name))
                .setPositiveButton(R.string.btn_remove, (d, w) -> {
                    Mods.Result r = Mods.remove(this, mod);
                    show(PAGE_MODS);
                    refresh();
                    say(r.message, !r.ok);
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void openModLibrary() {
        AlertDialog loading = new AlertDialog.Builder(this)
                .setTitle(R.string.btn_mod_library)
                .setMessage(R.string.mod_lib_loading)
                .setCancelable(true)
                .show();
        new Thread(() -> {
            try {
                java.util.List<ModLibrary.Item> items = ModLibrary.list();
                ui.post(() -> {
                    if (loading.isShowing()) loading.dismiss();
                    if (isFinishing()) return;
                    if (items.isEmpty()) {
                        new AlertDialog.Builder(this)
                                .setTitle(R.string.btn_mod_library)
                                .setMessage(R.string.mod_lib_empty)
                                .setPositiveButton(android.R.string.ok, null)
                                .show();
                        return;
                    }
                    showModLibraryDialog(items);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (loading.isShowing()) loading.dismiss();
                    if (isFinishing()) return;
                    say(getString(R.string.mod_no_net), true);
                });
            }
        }, "mod-library-list").start();
    }

    private void showModLibraryDialog(java.util.List<ModLibrary.Item> allItems) {
        LinearLayout box = column();
        box.setPadding(dp(16), dp(10), dp(16), dp(8));

        android.widget.EditText search = new android.widget.EditText(this);
        search.setHint(R.string.mod_lib_search_hint);
        search.setSingleLine(true);
        box.addView(search);

        android.widget.ListView lv = new android.widget.ListView(this);
        java.util.List<ModLibrary.Item> shown = new java.util.ArrayList<>(allItems);
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.Set<String> installedMarks = new java.util.HashSet<>();
        for (Mods.Mod m : Mods.all(this)) installedMarks.add(m.mark());

        android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(
                this, android.R.layout.simple_list_item_1, labels);
        lv.setAdapter(adapter);

        Runnable rebuild = () -> {
            String q = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            shown.clear();
            labels.clear();
            for (ModLibrary.Item it : allItems) {
                if (!q.isEmpty() && !it.name.toLowerCase(java.util.Locale.ROOT).contains(q)
                        && !it.author.toLowerCase(java.util.Locale.ROOT).contains(q)) continue;
                shown.add(it);
                String tag = installedMarks.contains("gb" + it.id) ? " ✓" : "";
                labels.add(it.name + tag + (it.author.isEmpty() ? "" : "\n— " + it.author));
            }
            adapter.notifyDataSetChanged();
        };
        rebuild.run();

        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { rebuild.run(); }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });

        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(320));
        llp.topMargin = dp(8);
        box.addView(lv, llp);

        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(R.string.btn_mod_library)
                .setView(box)
                .setNegativeButton(R.string.btn_cancel, null)
                .show();

        lv.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos < 0 || pos >= shown.size()) return;
            ModLibrary.Item picked = shown.get(pos);
            dlg.dismiss();
            openModOffer(picked);
        });
    }

    private void openModOffer(ModLibrary.Item item) {
        AlertDialog loading = new AlertDialog.Builder(this)
                .setTitle(item.name)
                .setMessage(R.string.mod_lib_checking)
                .setCancelable(true)
                .show();
        new Thread(() -> {
            try {
                ModLibrary.Offer offer = ModLibrary.offer(item);
                android.graphics.Bitmap pic = ModLibrary.picture(item);
                ui.post(() -> {
                    if (loading.isShowing()) loading.dismiss();
                    if (isFinishing()) return;
                    LinearLayout box = column();
                    box.setPadding(dp(18), dp(12), dp(18), dp(8));
                    if (pic != null) {
                        ImageView iv = new ImageView(this);
                        iv.setImageBitmap(pic);
                        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                        iv.setAdjustViewBounds(true);
                        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, dp(120));
                        ilp.bottomMargin = dp(8);
                        box.addView(iv, ilp);
                    }
                    StringBuilder info = new StringBuilder();
                    if (!item.author.isEmpty()) info.append(item.author).append("\n");
                    if (offer.text != null && !offer.text.isEmpty()) info.append(offer.text).append("\n\n");
                    if (offer.file != null) {
                        double mb = Math.max(0.01, offer.size / 1_048_576.0);
                        info.append(String.format(java.util.Locale.US, "%s (%.2f MB)", offer.file, mb));
                    } else {
                        info.append(getString(R.string.mod_lib_no_zip));
                    }
                    TextView tv = new TextView(this);
                    tv.setText(info.toString().trim());
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                    box.addView(tv);

                    AlertDialog.Builder b = new AlertDialog.Builder(this)
                            .setTitle(item.name)
                            .setView(box)
                            .setNeutralButton(R.string.mod_lib_open_web, (d, w) -> {
                                try {
                                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(item.page)));
                                } catch (Exception ignored) { }
                            })
                            .setNegativeButton(R.string.btn_cancel, null);
                    if (offer.file != null) {
                        b.setPositiveButton(R.string.btn_install, (d, w) -> installFromLibrary(item, offer));
                    }
                    b.show();
                });
            } catch (Exception e) {
                ui.post(() -> {
                    if (loading.isShowing()) loading.dismiss();
                    if (isFinishing()) return;
                    say(getString(R.string.mod_no_net), true);
                });
            }
        }, "mod-offer").start();
    }

    private void installFromLibrary(ModLibrary.Item item, ModLibrary.Offer offer) {
        if (modBusy) return;
        modBusy = true;
        bar.setVisibility(View.VISIBLE);
        bar.setProgress(0);
        say(getString(R.string.mod_installing, item.name, 0), false);
        new Thread(() -> {
            Mods.Result r = Mods.fromLibrary(this, item, offer, (name, pct) -> ui.post(() -> {
                bar.setProgress(pct * 10);
                say(getString(R.string.mod_installing, name, pct), false);
            }));
            ui.post(() -> {
                modBusy = false;
                bar.setVisibility(View.GONE);
                if (isFinishing()) return;
                show(PAGE_MODS);
                refresh();
                say(r.message, !r.ok);
            });
        }, "mod-install").start();
    }

    private void openCatNamesDialog() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        LinearLayout box = column();
        box.setPadding(dp(18), dp(10), dp(18), dp(8));

        android.widget.EditText edAny = new android.widget.EditText(this);
        edAny.setHint(R.string.cat_names_hint_any);
        edAny.setText(p.getString(CatNames.PREF_ANY, ""));
        edAny.setMinLines(2);
        edAny.setMaxLines(4);
        box.addView(edAny);

        android.widget.EditText edMale = new android.widget.EditText(this);
        edMale.setHint(R.string.cat_names_hint_male);
        edMale.setText(p.getString(CatNames.PREF_MALE, ""));
        edMale.setMaxLines(3);
        box.addView(edMale, below(8));

        android.widget.EditText edFemale = new android.widget.EditText(this);
        edFemale.setHint(R.string.cat_names_hint_female);
        edFemale.setText(p.getString(CatNames.PREF_FEMALE, ""));
        edFemale.setMaxLines(3);
        box.addView(edFemale, below(8));

        new AlertDialog.Builder(this)
                .setTitle(R.string.cat_names_title)
                .setView(box)
                .setPositiveButton(R.string.btn_save, (d, w) -> {
                    String sid = ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(this);
                    String lang = GameSettings.language(userDir(this), sid);
                    try {
                        CatNames.saveAndApply(this,
                                edAny.getText().toString(),
                                edMale.getText().toString(),
                                edFemale.getText().toString(),
                                Mods.folder(this), lang);
                        int cnt = CatNames.count(this);
                        show(PAGE_MODS);
                        say(getString(R.string.cat_names_saved, cnt), false);
                    } catch (Exception e) {
                        say(String.valueOf(e.getMessage()), true);
                    }
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }
}
