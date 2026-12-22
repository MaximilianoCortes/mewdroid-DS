package ch.plum.mewgenics;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen animated Mewgenics hillside loading scene:
 * 60 FPS animated cats deciding to walk up the hill to the crooked house while the game loads,
 * with the paw-print MEWDROID DS! logo top-left and a hand-inked Mewgenics progress bar at bottom.
 */
final class LoadingView extends FrameLayout {
    private static final String PREF_LAST_START = "last_start_ms";
    private static final long FIRST_GUESS_MS = 25_000;

    private final Activity act;
    private final InkProgressBar bar;
    private final long t0 = SystemClock.elapsedRealtime(), expected;
    private boolean leaving;
    private int last, smooth, waited;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            int f = MewActivity.gameFrames();
            if (f > 0) {
                smooth = last > 0 && f - last >= 2 ? smooth + 1 : 0;
                if (smooth >= 3 || ++waited > 60) { leave(); return; }
                last = f;
            }
            float x = (float) (SystemClock.elapsedRealtime() - t0) / expected;
            float frac = x < 0.9f ? x : 0.9f + 0.09f * (1f - (float) Math.exp(-(x - 0.9f) * 5f));
            bar.setFraction(frac);
            postDelayed(this, 60);
        }
    };

    LoadingView(Activity a) {
        super(a);
        act = a;
        expected = Math.max(2000, prefs().getLong(PREF_LAST_START, FIRST_GUESS_MS));

        // 1. Full-screen 60 FPS animated hillside + both cats story scene!
        addView(new MewLoadingSceneView(a),
                new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. Top-left hand-lettered MEWDROID DS! paw-print logo (fades in smoothly as hillside blooms!)
        ImageView titleLogo = new ImageView(a);
        titleLogo.setImageResource(R.drawable.mew_title_logo);
        titleLogo.setScaleType(ImageView.ScaleType.FIT_START);
        titleLogo.setAdjustViewBounds(true);
        titleLogo.setAlpha(0f);
        titleLogo.animate().alpha(1f).setStartDelay(220).setDuration(420).start();
        LayoutParams tlp = new LayoutParams(dp(340), dp(92), Gravity.TOP | Gravity.START);
        tlp.leftMargin = dp(20);
        tlp.topMargin = dp(14);
        addView(titleLogo, tlp);

        // 3. Bottom-center hand-inked Mewgenics progress bar + label (fades in gently after DS pop-out!)
        LinearLayout bottom = new LinearLayout(a);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        bottom.setAlpha(0f);
        bottom.animate().alpha(1f).setStartDelay(320).setDuration(420).start();

        TextView lbl = new TextView(a);
        lbl.setText(R.string.status_loading);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        lbl.setTextColor(0xFFF8F6EE);
        lbl.setShadowLayer(dp(3), dp(2), dp(2), 0xFF0E0C0B);
        try {
            lbl.setTypeface(Typeface.createFromAsset(a.getAssets(), "fonts/Pangolin-Regular.ttf"));
        } catch (Throwable ignored) { }
        bottom.addView(lbl, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bar = new InkProgressBar(a);
        bar.setContentDescription(a.getString(R.string.status_loading));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(300), dp(22));
        bp.topMargin = dp(6);
        bottom.addView(bar, bp);

        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = dp(24);
        addView(bottom, blp);
    }

    private SharedPreferences prefs() { return act.getSharedPreferences(Launcher.PREFS, Activity.MODE_PRIVATE); }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        post(tick);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        super.onDetachedFromWindow();
    }

    private void leave() {
        if (leaving) return;
        leaving = true;
        bar.setFraction(1f);
        prefs().edit().putLong(PREF_LAST_START, SystemClock.elapsedRealtime() - t0).apply();
        ObjectAnimator fade = ObjectAnimator.ofFloat(this, ALPHA, 1f, 0f).setDuration(250);
        fade.start();
        postDelayed(() -> { if (getParent() != null) ((ViewGroup) getParent()).removeView(this); }, 300);
    }

    /** Chunky hand-inked Mewgenics progress bar (thick black ink frame + warm mustard fill + offset drop shadow). */
    private final class InkProgressBar extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float frac;

        InkProgressBar(Activity a) { super(a); }

        void setFraction(float f) {
            frac = Math.max(0f, Math.min(1f, f));
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float sh = dp(3), sw = dp(3), rad = dp(6);
            // Offset drop shadow
            p.setStyle(Paint.Style.FILL);
            p.setColor(0x880E0C0B);
            r.set(sh, sh, w, h);
            c.drawRoundRect(r, rad, rad, p);
            // Paper track
            float rw = w - sh, rh = h - sh;
            p.setColor(0xFFEFECE4);
            r.set(sw / 2f, sw / 2f, rw - sw / 2f, rh - sw / 2f);
            c.drawRoundRect(r, rad, rad, p);
            // Mustard fill
            if (frac > 0.005f) {
                float fillRight = Math.max(sw + rad, sw / 2f + (rw - sw) * frac);
                p.setColor(0xFFE5B84B);
                r.set(sw, sw, Math.min(rw - sw, fillRight), rh - sw);
                c.drawRoundRect(r, rad * 0.5f, rad * 0.5f, p);
            }
            // Thick black ink border
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(0xFF0E0C0B);
            r.set(sw / 2f, sw / 2f, rw - sw / 2f, rh - sw / 2f);
            c.drawRoundRect(r, rad, rad, p);
        }
    }
}
