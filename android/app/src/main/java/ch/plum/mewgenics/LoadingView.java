package ch.plum.mewgenics;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.AnimationDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * Covers the game until it runs: it loads for a while on a black screen. The bar follows the time the last start took,
 * and waits near the end if this one is slower. Touches go through to the game.
 */
final class LoadingView extends LinearLayout {
    private static final String PREF_LAST_START = "last_start_ms";
    private static final long FIRST_GUESS_MS = 25_000;

    private final Activity act;
    private final ProgressBar bar;
    private final AnimationDrawable catsAnim;
    private final long t0 = SystemClock.elapsedRealtime(), expected;
    private boolean leaving;
    private int last, smooth, waited;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            // its first frames after loading take long and are black: wait until it runs smoothly
            int f = MewActivity.gameFrames();
            if (f > 0) {
                smooth = last > 0 && f - last >= 2 ? smooth + 1 : 0;
                if (smooth >= 3 || ++waited > 60) { leave(); return; }
                last = f;
            }
            float x = (float) (SystemClock.elapsedRealtime() - t0) / expected;
            // straight up to 90 %, then slower and slower: it never says "done" before the game does
            bar.setProgress((int) (1000 * (x < 0.9f ? x : 0.9f + 0.09f * (1 - (float) Math.exp(-(x - 0.9f) * 5)))));
            postDelayed(this, 100);
        }
    };

    LoadingView(Activity a) {
        super(a);
        act = a;
        expected = Math.max(2000, prefs().getLong(PREF_LAST_START, FIRST_GUESS_MS));
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setBackgroundColor(a.getColor(R.color.gatera_puerta));

        FrameLayout heroBox = new FrameLayout(a);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(0xFFDCD2BC);
        frame.setCornerRadius(dp(12));
        frame.setStroke(dp(3), 0xFF1A1614);
        heroBox.setBackground(frame);
        heroBox.setPadding(dp(3), dp(3), dp(3), dp(3));
        heroBox.setClipToOutline(true);

        ImageView mark = new ImageView(a);
        mark.setImageResource(R.drawable.mew_loading_anim);
        mark.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Drawable d = mark.getDrawable();
        catsAnim = (d instanceof AnimationDrawable) ? (AnimationDrawable) d : null;
        heroBox.addView(mark, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        addView(heroBox, new LayoutParams(dp(288), dp(192)));

        TextView name = new TextView(a);
        name.setText(R.string.app_name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        name.setTextColor(Launcher.PAPER);
        name.setIncludeFontPadding(false);
        Typeface t = new Typeface.Builder(a.getAssets(), "fonts/BricolageGrotesque.ttf")
                .setFontVariationSettings("'wght' 800, 'wdth' 78, 'opsz' 72").setFallback("sans-serif").build();
        if (t != null) name.setTypeface(t);
        LayoutParams np = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.topMargin = dp(12);
        addView(name, np);

        bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(Launcher.INK));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0xFFB9AC92));
        bar.setContentDescription(a.getString(R.string.status_loading));
        LayoutParams bp = new LayoutParams(dp(240), ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(18);
        addView(bar, bp);
    }

    private SharedPreferences prefs() { return act.getSharedPreferences(Launcher.PREFS, Activity.MODE_PRIVATE); }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (catsAnim != null) post(catsAnim::start);
        post(tick);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        if (catsAnim != null) catsAnim.stop();
        super.onDetachedFromWindow();
    }

    private void leave() {
        if (leaving) return;
        leaving = true;
        bar.setProgress(1000);
        prefs().edit().putLong(PREF_LAST_START, SystemClock.elapsedRealtime() - t0).apply();
        ObjectAnimator fade = ObjectAnimator.ofFloat(this, ALPHA, 1f, 0f).setDuration(250);
        fade.start();
        postDelayed(() -> { if (getParent() != null) ((ViewGroup) getParent()).removeView(this); }, 300);
    }
}
