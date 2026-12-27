/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
package ch.plum.mewgenics;

import android.view.Display;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The frames per second of the start menu, and the screen rate that suits each. */
final class FrameRate {
    private static final int[] CAPS = { 30, 45, 60, 90 };

    private FrameRate() { }

    /** Display modes matching the active physical resolution. */
    static List<Display.Mode> sameSizeModes(Display d) {
        List<Display.Mode> same = new ArrayList<>();
        if (d == null) return same;
        Display.Mode now = d.getMode();
        if (now == null) return same;
        for (Display.Mode m : d.getSupportedModes()) {
            if (m.getPhysicalWidth() == now.getPhysicalWidth()
                    && m.getPhysicalHeight() == now.getPhysicalHeight()) {
                same.add(m);
            }
        }
        return same;
    }

    static float[] rates(List<Display.Mode> modes) {
        float[] r = new float[modes.size()];
        for (int i = 0; i < r.length; i++) r[i] = modes.get(i).getRefreshRate();
        return r;
    }

    /** The caps to offer: 30, 45 and 60 always, and more than 60 only where the screen can show them. */
    static int[] caps(float[] rates) {
        float top = 60;
        for (float r : rates) top = Math.max(top, r);
        int n = 0;
        while (n < CAPS.length && CAPS[n] <= top + 1) n++; // a 90 Hz screen may say 89.9
        return Arrays.copyOf(CAPS, n);
    }

    /**
     * Which of the screen's rates to ask for: the lowest that shows every frame for the same time;
     * if none does, the highest, where the difference is smallest. -1: nothing to ask.
     */
    static int pick(int cap, float[] rates) {
        if (cap <= 0 || cap == 30 || cap == 60) return -1;
        int even = -1, top = -1;
        for (int i = 0; i < rates.length; i++) {
            float k = rates[i] / cap;
            if (Math.round(k) >= 1 && Math.abs(k - Math.round(k)) < 0.02f && (even < 0 || rates[i] < rates[even])) even = i;
            if (top < 0 || rates[i] > rates[top]) top = i;
        }
        return even >= 0 ? even : top;
    }

    /** Finds a mode close to 60 Hz (used to lock 30/60 FPS to 60 Hz on 120 Hz AMOLED displays). */
    static int pick60(float[] rates) {
        int best = -1;
        float bestDiff = 3f;
        for (int i = 0; i < rates.length; i++) {
            float diff = Math.abs(rates[i] - 60f);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }
}
