/* MewDroid Duo / MewDroid DS — Custom Cat Names mod generator
 * SPDX-License-Identifier: GPL-3.0-or-later */
package ch.plum.mewgenics;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Injects the player's own custom cat names into Mewgenics's random name pools via an internal
 * `-modpaths` overlay folder (`data/catnames_*.txt.append`) without modifying any game files.
 * Empty by default — zero hardcoded names.
 */
final class CatNames {
    /** Internal folder inside mods/; hidden from the user's installed mod list and panel stamp. */
    static final String FOLDER = "mewdroid_names";
    /** Share of drawn names (~8%) when the player enters their own custom names. */
    static final int SHARE = 8;

    static final String PREF_ANY = "custom_cat_names_any";
    static final String PREF_MALE = "custom_cat_names_male";
    static final String PREF_FEMALE = "custom_cat_names_female";

    private static final String[] LISTS = { "neutral", "male", "female" };
    private static final String[] TONGUES = { "en", "ja", "ko", "ru", "zh-cn" };
    private static final int[][] SIZES = {
        { 7372, 2798, 2388 },
        { 7372, 2796, 2388 },
        { 7372, 2798, 2388 },
        { 1211, 4255, 2032 },
        { 2294, 2483, 1852 }
    };

    private CatNames() { }

    static String[] parseList(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new String[0];
        List<String> out = new ArrayList<>();
        for (String part : raw.split("[,\\r\\n;]+")) {
            String s = part.trim();
            if (!s.isEmpty() && s.length() <= 32) out.add(s);
        }
        return out.toArray(new String[0]);
    }

    static String[][] loadFromPrefs(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE);
        return new String[][] {
            parseList(p.getString(PREF_ANY, "")),
            parseList(p.getString(PREF_MALE, "")),
            parseList(p.getString(PREF_FEMALE, ""))
        };
    }

    static int count(Context ctx) {
        String[][] n = loadFromPrefs(ctx);
        return n[0].length + n[1].length + n[2].length;
    }

    static void saveAndApply(Context ctx, String anyRaw, String maleRaw, String femaleRaw, File modsDir, String language)
            throws IOException {
        ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE).edit()
                .putString(PREF_ANY, anyRaw != null ? anyRaw.trim() : "")
                .putString(PREF_MALE, maleRaw != null ? maleRaw.trim() : "")
                .putString(PREF_FEMALE, femaleRaw != null ? femaleRaw.trim() : "")
                .apply();
        toGame(loadFromPrefs(ctx), modsDir, language);
    }

    static void syncToGame(Context ctx, File modsDir, String language) throws IOException {
        toGame(loadFromPrefs(ctx), modsDir, language);
    }

    static String lines(String[][] names, int list, int size) {
        StringBuilder once = new StringBuilder();
        int n = 0;
        for (int from = 0; from <= list; from += Math.max(1, list)) {
            for (String x : names[from]) {
                once.append(x).append('\n');
                n++;
            }
        }
        if (n == 0) return "";
        long times = Math.max(1, Math.round((double) size * SHARE / (100 - SHARE) / n));
        StringBuilder all = new StringBuilder("\n");
        for (long i = 0; i < times; i++) all.append(once);
        return all.toString();
    }

    static void toGame(String[][] names, File mods, String language) throws IOException {
        File dir = new File(mods, FOLDER), data = new File(dir, "data");
        if (names[0].length + names[1].length + names[2].length == 0) {
            wipe(dir);
            return;
        }
        if (!data.isDirectory() && !data.mkdirs()) throw new IOException("cannot make " + data);
        for (int t = 0; t < TONGUES.length; t++) {
            for (int l = 0; l < LISTS.length; l++) {
                File f = new File(data, "catnames_" + LISTS[l] + "_" + TONGUES[t] + ".txt.append");
                String s = t == 0 || TONGUES[t].equals(language) ? lines(names, l, SIZES[t][l]) : "";
                if (s.isEmpty()) f.delete(); else put(f, s.getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private static void put(File f, byte[] b) throws IOException {
        if (f.length() == b.length && java.util.Arrays.equals(Files.readAllBytes(f.toPath()), b)) return;
        File part = new File(f.getParentFile(), f.getName() + ".part");
        try (OutputStream o = new FileOutputStream(part)) { o.write(b); }
        if (!part.renameTo(f)) {
            part.delete();
            throw new IOException("cannot write " + f.getName());
        }
    }

    private static void wipe(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) wipe(x);
        f.delete();
    }
}
