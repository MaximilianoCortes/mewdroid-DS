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
import android.graphics.PixelFormat;
import android.graphics.Rect;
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
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.Switch;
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

    static final String PREFS = "mewgenics";
    static final String PREF_FULL_RES = "full_res";          // legacy boolean
    static final String PREF_RENDER_MODE = "render_mode";    // 3 = 960p Low, 0 = 1280p Perf, 1 = 1920p Std, 2 = Native
    static final String PREF_TOUCH_PILL = "touch_pill_v2";   // floating R / M helper pill (OFF by default)
    static final String PREF_PANEL = "second_screen_panel";  // companion panel on a second display (AOT only)
    static final String PREF_SKIP_MENU = "skip_menu";        // the icon opens the game straight away
    static final String PREF_PERF = "performance_report";    // CPU / GPU / memory measurements in runtime.log
    static final String PREF_THOR_CONTROLS = "thor_controls";// physical L1/R1/L2/R2 shortcuts for bottom panel
    static final String PREF_CLEAN_TOP_HUD = "clean_top_hud";// experimental (OFF by default): hide redundant bottom HUD on top screen
    static final String PREF_COMBAT_ZOOM = "combat_auto_zoom";// experimental (OFF by default): native engine zoom-in on combat start
    /** Long-press shortcut "Options" (publishOptionsShortcut): always shows the menu. */
    static final String ACTION_OPTIONS = "ch.plum.mewgenics.OPCIONES";
    static final String PREF_PILL_X = "pill_x";
    static final String PREF_PILL_Y = "pill_y";

    // Vintage Mewgenics / 2000s Newgrounds Flash parchment & thick black ink palette
    static final int DOOR = 0xFFDCD2BC, PANEL = 0xFFF3ECDC, LINE = 0xFFC5B99E, BRASS = 0xFFE5B84B,
            BRASS_DARK = 0xFFC6962C, SMOKE = 0xFF564B40, PAPER = 0xFF1A1614, ALERT = 0xFFB03A2E,
            INK = 0xFF1A1614, MOSS = 0xFF4F7B55;
    private static final int PAGE_MAIN = 0, PAGE_LANGUAGE = 1, PAGE_MORE = 2;

    private TextView status, saveStatus, dataInfo, play, importBtn, steamDlBtn, clearJitBtn, steamStatus;
    private ProgressBar bar;
    private ScrollView pages;
    private int page = PAGE_MAIN;
    private Typeface display, body, strong;
    private GameImporter importer;
    private boolean depotDownloading = false;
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

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    /** The menu's own language is the game's, not the device's. */
    @Override protected void attachBaseContext(Context base) {
        Configuration c = new Configuration();
        c.setLocale(GameSettings.locale(GameSettings.language(GameProfile.userDir(base))));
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
        if (b == null && prefs.getBoolean(PREF_SKIP_MENU, false) && !ACTION_OPTIONS.equals(getIntent().getAction())
                && GameImporter.installed(gameDir(this)) && !Prepare.running() && !Prepare.needed(this)) {
            launchMewActivity();
            finish();
            return;
        }

        display = font("'wght' 800, 'wdth' 78, 'opsz' 72");
        body = font("'wght' 420, 'wdth' 100, 'opsz' 14");
        strong = font("'wght' 640, 'wdth' 96, 'opsz' 18");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackground(new Planks(dp(18), dp(1)));
        root.setOnApplyWindowInsetsListener((v, in) -> {
            Rect r = insets(in);
            v.setPadding(r.left, r.top, r.right, r.bottom);
            return in;
        });
        root.addView(leftSide(b == null), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.42f));

        pages = new ScrollView(this);
        pages.setFillViewport(true);
        pages.setVerticalScrollBarEnabled(false);
        GradientDrawable panel = shape(PANEL, 10);
        panel.setStroke(dp(3), INK);
        pages.setBackground(panel);
        pages.setClipToOutline(true);
        pages.setElevation(dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.58f);
        lp.setMargins(0, dp(16), dp(20), dp(16));
        root.addView(pages, lp);
        setContentView(root);
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        show(b == null ? PAGE_MAIN : b.getInt("page", PAGE_MAIN));
        refresh();
        if (play.isEnabled()) play.requestFocus();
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
        col.setGravity(Gravity.CENTER_VERTICAL);
        boolean low = getResources().getConfiguration().screenHeightDp < 420;   // phones lying down: Play must fit
        col.setPadding(dp(24), dp(low ? 8 : 14), dp(22), dp(low ? 8 : 14));

        FrameLayout heroBox = new FrameLayout(this);
        GradientDrawable heroFrame = shape(DOOR, 12);
        heroFrame.setStroke(dp(3), INK);
        heroBox.setBackground(heroFrame);
        heroBox.setPadding(dp(3), dp(3), dp(3), dp(3));
        heroBox.setClipToOutline(true);

        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.mew_cats_hero);
        mark.setScaleType(ImageView.ScaleType.CENTER_CROP);
        heroBox.addView(mark, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(low ? 132 : 186));
        col.addView(heroBox, mlp);

        TextView title = text(getString(R.string.app_name) + "!", low ? 34 : 42, display, INK);
        title.setIncludeFontPadding(false);
        title.setShadowLayer(0f, dp(2), dp(2), 0xFFF7F1E2);
        col.addView(title, below(8));
        col.addView(text(getString(R.string.tagline), 13.5f, body, SMOKE), below(2));

        play = text(getString(R.string.btn_play), 24, display, INK);
        play.setGravity(Gravity.CENTER);
        StateListDrawable plate = new StateListDrawable();
        plate.addState(new int[] { android.R.attr.state_pressed }, new Plate(BRASS_DARK, 0));
        plate.addState(new int[] { android.R.attr.state_focused }, new Plate(BRASS, MOSS));
        plate.addState(new int[0], new Plate(BRASS, 0));
        play.setBackground(plate);
        play.setFocusable(true);
        play.setOnClickListener(v -> { if (Prepare.needed(this)) prepare(true); else startGame(); });
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        plp.topMargin = dp(low ? 10 : 16);
        col.addView(play, plp);

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(INK));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
        bar.setVisibility(View.GONE);
        col.addView(bar, below(10));

        status = text("", 13.5f, body, SMOKE);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        col.addView(status, below(10));

        importBtn = button(R.string.btn_import_data, v -> pickFolder());
        importBtn.setVisibility(View.GONE);
        col.addView(importBtn, wrap(10));

        steamDlBtn = button(R.string.btn_download_steam, v -> startSteamDepotDownload());
        steamDlBtn.setVisibility(View.GONE);
        col.addView(steamDlBtn, wrap(8));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(col);
        return sv;
    }

    // ---------------------------------------------------------------- right: the pages

    private void show(int which) {
        page = which;
        saveStatus = dataInfo = clearJitBtn = steamStatus = null;
        LinearLayout p = which == PAGE_LANGUAGE ? languagePage() : which == PAGE_MORE ? morePage() : mainPage();
        pages.removeAllViews();
        pages.addView(p);
        pages.scrollTo(0, 0);
        if (which != PAGE_MAIN) { p.getChildAt(0).requestFocus(); refreshInfo(); }
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (page != PAGE_MAIN) show(PAGE_MAIN); else super.onBackPressed();
    }

    private LinearLayout mainPage() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        LinearLayout p = column();
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setPadding(dp(10), dp(8), dp(10), dp(8));

        p.addView(stackedRow(getString(R.string.row_branch),
                getString(GameProfile.isBetaBranch(this) ? R.string.row_branch_beta_help : R.string.row_branch_default_help),
                branchPicker()));
        p.addView(line());
        steamStatus = text(ch.plum.mewgenics.steam.SteamUiController.statusSummary(this), 13, body, SMOKE);
        LinearLayout steamRow = row(getString(R.string.row_steam), null, arrow(0),
                v -> ch.plum.mewgenics.steam.SteamUiController.openAccountDialog(this, () -> {
                    if (steamStatus != null) steamStatus.setText(ch.plum.mewgenics.steam.SteamUiController.statusSummary(this));
                    refresh();
                }));
        ((LinearLayout) steamRow.getChildAt(0)).addView(steamStatus);
        p.addView(steamRow);
        p.addView(line());
        TextView lang = text(GameSettings.name(GameSettings.language(userDir(this))), 17, strong, MOSS);
        p.addView(row(getString(R.string.row_language), null, withArrow(lang), v -> show(PAGE_LANGUAGE)));
        p.addView(line());
        p.addView(stackedRow(getString(R.string.row_fps), getString(R.string.row_fps_help), fpsPicker()));
        p.addView(line());
        {
            boolean second = MewPanel.findSecondDisplay(this) != null;
            boolean game = GameImporter.installed(gameDir(this));
            int help = !second ? R.string.row_panel_none
                    : game && !GameImporter.knownBuild(gameDir(this)) ? R.string.panel_beta_degraded
                    : !BuildConfig.LAZY_JIT && !MewPanel.installed(this) ? R.string.panel_push : R.string.row_panel_help;
            p.addView(toggleRow(R.string.row_panel, getString(help), second && prefs.getBoolean(PREF_PANEL, true), second, PREF_PANEL));
            p.addView(line());
        }
        p.addView(toggleRow(R.string.row_direct, getString(R.string.row_direct_help), prefs.getBoolean(PREF_SKIP_MENU, false), true, PREF_SKIP_MENU));
        p.addView(line());
        p.addView(row(getString(R.string.row_more), getString(R.string.row_more_help), arrow(0), v -> show(PAGE_MORE)));
        return p;
    }

    private View branchPicker() {
        LinearLayout seg = new LinearLayout(this);
        final String[] ids = { GameProfile.BRANCH_DEFAULT, GameProfile.BRANCH_BETA };
        final int[] labels = { R.string.branch_default, R.string.branch_beta };
        final TextView[] b = new TextView[ids.length];
        String now = GameProfile.activeBranch(this);
        for (int i = 0; i < ids.length; i++) {
            final String target = ids[i];
            boolean on = target.equals(now);
            b[i] = text(getString(labels[i]), 15, strong, INK);
            b[i].setGravity(Gravity.CENTER);
            b[i].setPadding(dp(12), 0, dp(12), 0);
            b[i].setFocusable(true);
            StateListDrawable bg = new StateListDrawable();
            GradientDrawable f = shape(on ? BRASS : DOOR, 7), n = shape(on ? BRASS : DOOR, 7);
            f.setStroke(dp(3), MOSS);
            n.setStroke(dp(2), INK);
            bg.addState(new int[] { android.R.attr.state_focused }, f);
            bg.addState(new int[0], n);
            b[i].setBackground(bg);
            b[i].setSelected(on);
            b[i].setOnClickListener(x -> {
                if (!target.equals(GameProfile.activeBranch(this))) {
                    GameProfile.setBranch(this, target);
                    recreate();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (i > 0) lp.leftMargin = dp(8);
            seg.addView(b[i], lp);
        }
        return seg;
    }

    private View fpsPicker() {
        LinearLayout seg = new LinearLayout(this);
        final int[] caps = { 30, 60, 120 };
        final TextView[] b = new TextView[caps.length];
        Runnable paint = () -> {
            String now = frameCap();
            for (int i = 0; i < caps.length; i++) {
                boolean on = String.valueOf(caps[i]).equals(now);
                StateListDrawable bg = new StateListDrawable();
                GradientDrawable f = shape(on ? BRASS : DOOR, 7), n = shape(on ? BRASS : DOOR, 7);
                f.setStroke(dp(3), MOSS);
                n.setStroke(dp(2), INK);
                bg.addState(new int[] { android.R.attr.state_focused }, f);
                bg.addState(new int[0], n);
                b[i].setBackground(bg);
                b[i].setTextColor(INK);
                b[i].setSelected(on);
            }
        };
        for (int i = 0; i < caps.length; i++) {
            final String v = String.valueOf(caps[i]);
            b[i] = text(v, 16, strong, PAPER);
            b[i].setGravity(Gravity.CENTER);
            b[i].setFocusable(true);
            b[i].setContentDescription(getString(R.string.fps_value, caps[i]));
            b[i].setOnClickListener(x -> { GameSettings.put(userDir(this), GameSettings.FRAME_CAP, v); paint.run(); });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (i > 0) lp.leftMargin = dp(8);
            seg.addView(b[i], lp);
        }
        paint.run();
        return seg;
    }

    /** The cap the game will use; 30 until it has settings of its own. */
    private String frameCap() {
        String v = GameSettings.get(userDir(this), GameSettings.FRAME_CAP);
        return v != null ? v : "30";
    }

    private LinearLayout languagePage() {
        LinearLayout p = subPage(R.string.row_language);
        String now = GameSettings.language(userDir(this));
        LinearLayout pair = null;
        for (int i = 0; i < GameSettings.CODES.length; i++) {
            if (i % 2 == 0) { pair = new LinearLayout(this); p.addView(pair); }
            final String code = GameSettings.CODES[i];
            boolean on = code.equals(now);
            TextView t = text(GameSettings.NAMES[i], 18, on ? strong : body, on ? MOSS : PAPER);
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(dp(14), 0, dp(14), 0);
            t.setTextLocale(GameSettings.locale(code));
            t.setBackground(rowStates());
            t.setFocusable(true);
            t.setSelected(on);
            t.setOnClickListener(v -> {
                GameSettings.put(userDir(this), GameSettings.LANGUAGE, code);
                recreate();   // the menu changes language too
            });
            pair.addView(t, new LinearLayout.LayoutParams(0, dp(56), 1));
        }
        return p;
    }

    private LinearLayout morePage() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        LinearLayout p = subPage(R.string.row_more);

        p.addView(heading(R.string.hdr_render_res));
        final int[] modes = { 3, 0, 1, 2 };
        final int[] labels = { R.string.res_low, R.string.res_perf, R.string.res_std, R.string.res_full };
        final int[] helps = { R.string.res_low_help, R.string.res_perf_help, R.string.res_std_help, R.string.res_full_help };
        final RadioButton[] dots = new RadioButton[modes.length];
        int cur = getRenderMode(prefs);
        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i], me = i;
            dots[i] = new RadioButton(this);
            dots[i].setButtonTintList(new ColorStateList(new int[][] { { android.R.attr.state_checked }, { } }, new int[] { MOSS, SMOKE }));
            dots[i].setClickable(false);
            dots[i].setFocusable(false);
            dots[i].setChecked(mode == cur);
            p.addView(row(getString(labels[i]), getString(helps[i]), dots[i], v -> {
                prefs.edit().putInt(PREF_RENDER_MODE, mode).putBoolean(PREF_FULL_RES, mode == 2).apply();
                for (int k = 0; k < dots.length; k++) dots[k].setChecked(k == me);
            }));
        }

        p.addView(heading(R.string.hdr_touch));
        p.addView(toggleRow(R.string.touch_pill_label, getString(R.string.touch_help), prefs.getBoolean(PREF_TOUCH_PILL, false), true, PREF_TOUCH_PILL));
        p.addView(toggleRow(R.string.thor_controls_label, getString(R.string.thor_controls_help), prefs.getBoolean(PREF_THOR_CONTROLS, true), true, PREF_THOR_CONTROLS));
        p.addView(toggleRow(R.string.clean_top_hud_label, getString(R.string.clean_top_hud_help), prefs.getBoolean(PREF_CLEAN_TOP_HUD, false), true, PREF_CLEAN_TOP_HUD));
        p.addView(toggleRow(R.string.combat_zoom_label, getString(R.string.combat_zoom_help), prefs.getBoolean(PREF_COMBAT_ZOOM, false), true, PREF_COMBAT_ZOOM));

        p.addView(heading(R.string.hdr_saves));
        saveStatus = note("");
        p.addView(saveStatus);
        p.addView(buttons(button(R.string.btn_import_save, v -> pickSaveImport()), button(R.string.btn_export_save, v -> pickSaveExportSlot())));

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
        p.addView(toggleRow(R.string.perf_label, getString(R.string.perf_help), prefs.getBoolean(PREF_PERF, false), true, PREF_PERF));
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

    /** A page with its name on top; the name goes back. */
    private LinearLayout subPage(int title) {
        LinearLayout p = column();
        p.setPadding(dp(10), dp(8), dp(10), dp(20));
        LinearLayout back = new LinearLayout(this);
        back.setGravity(Gravity.CENTER_VERTICAL);
        back.setPadding(dp(10), 0, dp(14), 0);
        back.setBackground(rowStates());
        back.setFocusable(true);
        back.setContentDescription(getString(R.string.back_from, getString(title)));
        back.setOnClickListener(v -> show(PAGE_MAIN));
        back.addView(arrow(180));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        back.addView(text(getString(title), 24, display, PAPER), lp);
        p.addView(back, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)));
        return p;
    }

    private LinearLayout row(String title, String help, View control, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(dp(60));
        r.setPadding(dp(14), dp(9), dp(14), dp(9));
        LinearLayout words = column();
        words.addView(text(title, 17, strong, PAPER));
        if (help != null) words.addView(text(help, 13, body, SMOKE));
        r.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(18);
        r.addView(control, lp);
        if (click != null) {
            r.setBackground(rowStates());
            r.setFocusable(true);
            r.setOnClickListener(click);
        }
        return r;
    }

    /** Full-width label + description above a segmented picker so text never wraps into a narrow column. */
    private LinearLayout stackedRow(String title, String help, View control) {
        LinearLayout r = column();
        r.setPadding(dp(14), dp(9), dp(14), dp(11));
        r.addView(text(title, 17, strong, PAPER));
        if (help != null) r.addView(text(help, 13, body, SMOKE));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        r.addView(control, lp);
        return r;
    }

    private View toggleRow(int title, String help, boolean on, boolean enabled, String pref) {
        Switch s = new Switch(this);
        int[][] st = { { android.R.attr.state_checked }, { } };
        s.setThumbTintList(new ColorStateList(st, new int[] { BRASS, 0xFF7A6D5E }));
        s.setTrackTintList(new ColorStateList(st, new int[] { MOSS, LINE }));
        s.setChecked(on);
        s.setClickable(false);
        s.setFocusable(false);
        LinearLayout r = row(getString(title), help, s, v -> {
            s.toggle();
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(pref, s.isChecked()).apply();
        });
        if (!enabled) {
            s.setEnabled(false);
            s.setAlpha(0.4f);
            r.setOnClickListener(null);
            r.setClickable(false);
            r.setFocusable(false);
        }
        return r;
    }

    private View withArrow(TextView value) {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.addView(value);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(20), dp(20));
        lp.leftMargin = dp(6);
        l.addView(arrow(0), lp);
        return l;
    }

    private ImageView arrow(int turn) {
        ImageView i = new ImageView(this);
        i.setImageResource(R.drawable.ic_flecha);
        i.setRotation(turn);
        return i;
    }

    private View line() {
        View v = new View(this);
        v.setBackgroundColor(LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.setMargins(dp(14), 0, dp(14), 0);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView heading(int s) {
        TextView t = text(getString(s), 19, display, INK);
        t.setPadding(dp(14), dp(22), dp(14), dp(4));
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
        t.setMinHeight(dp(46));
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable pr = shape(BRASS, 7), fo = shape(PANEL, 7), no = shape(PANEL, 7);
        pr.setStroke(dp(2), INK);
        fo.setStroke(dp(3), MOSS);
        no.setStroke(dp(2), INK);
        bg.addState(new int[] { android.R.attr.state_pressed }, pr);
        bg.addState(new int[] { android.R.attr.state_focused }, fo);
        bg.addState(new int[0], no);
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

    private Typeface font(String axes) {
        Typeface t = new Typeface.Builder(getAssets(), "fonts/BricolageGrotesque.ttf")
                .setFontVariationSettings(axes).setFallback("sans-serif").build();
        return t != null ? t : Typeface.DEFAULT;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private StateListDrawable rowStates() {
        StateListDrawable s = new StateListDrawable();
        GradientDrawable f = shape(0, 7);
        f.setStroke(dp(2), MOSS);
        s.addState(new int[] { android.R.attr.state_pressed }, shape(DOOR, 7));
        s.addState(new int[] { android.R.attr.state_focused }, f);
        return s;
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

    /** Vintage aged parchment canvas with subtle hand-inked Mewgenics notebook border and sepia vignette. */
    private static final class Planks extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int edge, thin;
        Planks(int edge, int thin) { this.edge = edge; this.thin = Math.max(1, thin); }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            c.drawColor(DOOR);
            // Subtle worn notebook vertical stitch/grain accents
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x14000000);
            int m = Math.max(4, edge / 3);
            c.drawRect(b.left, b.top, b.right, b.top + m, p);
            c.drawRect(b.left, b.bottom - m, b.right, b.bottom, p);
            c.drawRect(b.left, b.top, b.left + m, b.bottom, p);
            c.drawRect(b.right - m, b.top, b.right, b.bottom, p);
            // Warm horizontal paper fold line
            p.setColor(0x0E3A2F26);
            for (int y = b.top + edge * 2; y < b.bottom; y += edge * 2) {
                c.drawRect(b.left, y, b.right, y + thin, p);
            }
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.OPAQUE; }
    }

    /** Chunky Flash/Mewgenics hand-inked Play button with solid black outline and comic drop shadow. */
    private final class Plate extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int color, ring;
        Plate(int color, int ring) { this.color = color; this.ring = ring; }
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            float r = dp(10), sh = dp(4), sw = dp(3);
            // Hard offset comic shadow
            p.setStyle(Paint.Style.FILL);
            p.setColor(INK);
            c.drawRoundRect(b.left + sh, b.top + sh, b.right, b.bottom, r, r, p);
            // Main mustard plate
            float right = b.right - sh, bottom = b.bottom - sh;
            p.setColor(color);
            c.drawRoundRect(b.left + sw / 2, b.top + sw / 2, right - sw / 2, bottom - sw / 2, r, r, p);
            // Subtle top highlight stripe
            p.setColor(0x38FFF8E0);
            c.drawRoundRect(b.left + sw * 2, b.top + sw * 1.6f, right - sw * 2, b.top + (bottom - b.top) * 0.36f, r * 0.5f, r * 0.5f, p);
            // Thick hand-inked black outline (or moss focus ring)
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(ring != 0 ? ring : INK);
            c.drawRoundRect(b.left + sw / 2, b.top + sw / 2, right - sw / 2, bottom - sw / 2, r, r, p);
        }
        @Override public void setAlpha(int a) { }
        @Override public void setColorFilter(ColorFilter f) { }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    @Override protected void onResume() {
        super.onResume();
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

    /** A line under Play: only problems and the result of what was just done. */
    private void say(String msg, boolean alert) {
        status.setText(msg);
        status.setTextColor(alert ? ALERT : SMOKE);
        status.setVisibility(msg == null || msg.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void refresh() {
        boolean ok = GameImporter.installed(gameDir(this));
        play.setEnabled(ok && !depotDownloading);
        play.setAlpha(ok && !depotDownloading ? 1f : 0.4f);
        importBtn.setVisibility(ok || depotDownloading ? View.GONE : View.VISIBLE);
        if (steamDlBtn != null) steamDlBtn.setVisibility(ok || depotDownloading ? View.GONE : View.VISIBLE);
        if (!ok) say(getString(R.string.status_no_data), true);
        else {
            String note = null;
            if (gameLaunched) {
                gameLaunched = false;
                note = readCrashHint(new File(userDir(this), "runtime.log"));
            }
            say(note, note != null);
        }
        refreshInfo();
    }

    /** What "More options" says about saves and game files. */
    private void refreshInfo() {
        if (steamStatus != null) steamStatus.setText(ch.plum.mewgenics.steam.SteamUiController.statusSummary(this));
        if (saveStatus != null) saveStatus.setText(SaveManager.allSlotsSummary(this, userDir(this)));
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
        Intent i = new Intent(this, MewActivity.class);
        i.putExtra(PREF_RENDER_MODE, getRenderMode(prefs));
        i.putExtra(PREF_TOUCH_PILL, prefs.getBoolean(PREF_TOUCH_PILL, false));
        i.putExtra(PREF_THOR_CONTROLS, prefs.getBoolean(PREF_THOR_CONTROLS, true));
        i.putExtra(PREF_CLEAN_TOP_HUD, prefs.getBoolean(PREF_CLEAN_TOP_HUD, false));
        i.putExtra(PREF_COMBAT_ZOOM, prefs.getBoolean(PREF_COMBAT_ZOOM, false));
        gameLaunched = true;
        startActivity(i);
    }

    private String buildDiagnosticHeader() {
        String abi = android.os.Build.SUPPORTED_ABIS.length > 0 ? android.os.Build.SUPPORTED_ABIS[0] : "?";
        int mode = getRenderMode(getSharedPreferences(PREFS, MODE_PRIVATE));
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
                + "Chip: " + chip() + " | RAM: " + ramMb() + " MB | Frame cap: " + frameCap()
                + " | Performance report: " + (getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(PREF_PERF, false) ? "on" : "off") + "\n"
                + "=============================\n";
    }

    private static String chip() {
        if (android.os.Build.VERSION.SDK_INT >= 31) return android.os.Build.SOC_MANUFACTURER + " " + android.os.Build.SOC_MODEL;
        return android.os.Build.HARDWARE;
    }

    private long ramMb() {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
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

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (req == PICK_EXPORT_LOG) {
            final String hdr = buildDiagnosticHeader();
            final File udir = userDir(this);
            say(getString(R.string.status_log_exporting), false);
            new Thread(() -> {
                try {
                    String content = LogExporter.buildFullExport(hdr, udir, "runtime.log");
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
}
