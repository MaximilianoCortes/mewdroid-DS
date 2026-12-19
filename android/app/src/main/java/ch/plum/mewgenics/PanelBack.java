package ch.plum.mewgenics;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

/**
 * An empty black screen under the second-screen panel. The panel is a Presentation, a window and not an activity, so
 * whatever was on that display (a launcher with an animated wallpaper, say) stayed resumed and kept drawing unseen: on
 * the AYN Thor, most of a core and the heat that goes with it. With this in front of it, Android stops it.
 */
public final class PanelBack extends Activity {
    private static final String AT = "at";
    private static PanelBack live;

    /** Call it right before starting the game, whose screen must be the last one opened to keep the buttons. */
    static void open(Activity from) {
        Display d = MewPanel.displayFor(from);
        if (d == null) return;
        try {
            from.startActivity(new Intent(from, PanelBack.class).putExtra(AT, SystemClock.elapsedRealtime())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                    ActivityOptions.makeBasic().setLaunchDisplayId(d.getDisplayId()).toBundle());
        } catch (RuntimeException e) { Log.w("Mewgenics", "panel back: " + e); }      // a display that takes no activities
    }

    static void close() {
        if (live != null) live.finishAndRemoveTask();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Android opens it again by itself if the game's process dies: then there is nothing to cover.
        if (b != null || SystemClock.elapsedRealtime() - getIntent().getLongExtra(AT, 0) > 20_000) { finishAndRemoveTask(); return; }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        if (live != null && live != this) live.finishAndRemoveTask();
        live = this;
    }

    @Override protected void onDestroy() {
        if (live == this) live = null;
        super.onDestroy();
    }
}
