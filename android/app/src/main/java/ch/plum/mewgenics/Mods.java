/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
package ch.plum.mewgenics;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The mods in <game>/mods. The game is given every folder in there whose name does not start with "_"
 * (android_main.c), in the order of their names, so turning one off is putting that sign in front.
 * Note: Mewgenics data mods loaded via -modpaths do NOT disable Steam achievements.
 */
final class Mods {
    /** The name to show, for the ones put in from the menu: the folder's own has no room for spaces or accents. */
    static final String NAME = ".mewdroid-name";
    private static final String PREF_LAST = "mods_last";
    private Mods() { }

    static final class Mod {
        File dir;
        String name;
        boolean on() { return !dir.getName().startsWith("_"); }
        /** Where it came from: "gb123" for number 123 of the library, "zip" for a file, or nothing. */
        String mark() { return dir.getName().replaceFirst("^.*_", ""); }
    }

    static final class Result {
        final boolean ok;
        final String message;
        final Pack pack;
        Result(boolean ok, String m) { this.ok = ok; message = m; pack = null; }
        Result(Pack p) { ok = true; message = ""; pack = p; }
    }

    interface Progress { void at(String name, int percent); }

    static File folder(Context c) { return new File(Launcher.gameDir(c), "mods"); }

    private static String small(File f, int most) {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[most];
            int n = 0;
            for (int k; n < most && (k = in.read(b, n, most - n)) > 0; ) n += k;
            return new String(b, 0, n, StandardCharsets.UTF_8);
        } catch (IOException e) { return ""; }
    }

    static List<Mod> all(Context c) {
        List<Mod> out = new ArrayList<>();
        File[] in = folder(c).listFiles(File::isDirectory);
        if (in != null) for (File d : in) {
            if (d.getName().startsWith(".") || d.getName().equals(CatNames.FOLDER)) continue;
            Mod m = new Mod();
            m.dir = d;
            m.name = ModLibrary.words(small(new File(d, NAME), 400), 70);
            if (m.name.isEmpty()) {
                java.util.regex.Matcher t = java.util.regex.Pattern.compile("\"title\"\\s*:\\s*\"([^\"]{1,200})\"")
                        .matcher(small(new File(d, "description.json"), 1 << 16));
                m.name = t.find() ? ModLibrary.words(t.group(1), 70) : "";
            }
            if (m.name.isEmpty()) m.name = ModLibrary.words(d.getName().replace('_', ' '), 70);
            out.add(m);
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    /** The one that came with that mark, on or off; null if there is none. */
    static File withMark(File mods, String mark) {
        File[] in = mark.equals("zip") ? null : mods.listFiles(File::isDirectory);
        if (in != null) for (File d : in) if (d.getName().endsWith("_" + mark)) return d;
        return null;
    }

    static boolean turn(Mod m, boolean on) {
        if (m.on() == on) return true;
        // a name with a space is skipped by the game whatever it starts with
        File to = new File(m.dir.getParentFile(),
                on ? m.dir.getName().replaceFirst("^_+", "").replace(' ', '_') : "_" + m.dir.getName());
        if (to.exists() || !m.dir.renameTo(to)) return false;
        m.dir = to;
        return true;
    }

    static Result fault(Context c, IOException e) {
        android.util.Log.w("MewDroid", "mod: " + e);
        if (!(e instanceof ModZip.Bad)) return new Result(false, c.getString(R.string.mod_no_net));
        switch (((ModZip.Bad) e).why) {
            case NAME: return new Result(false, c.getString(R.string.mod_unsafe));
            case BIG: return new Result(false, c.getString(R.string.mod_big));
            case PROGRAM: return new Result(false, c.getString(R.string.mod_program));
            case OTHER_KIND: return new Result(false, c.getString(R.string.mod_other_kind));
            case NOT_A_MOD: return new Result(false, c.getString(R.string.mod_zip_bad));
            default: return new Result(false, c.getString(R.string.mod_broken));
        }
    }

    static Result fromLibrary(Context c, ModLibrary.Item x, ModLibrary.Offer o, Progress p) {
        try {
            ModLibrary.install(folder(c), x, o, pct -> p.at(x.name, pct));
            return new Result(true, c.getString(R.string.mod_added, x.name));
        } catch (IOException e) { return fault(c, e); }
    }

    /** A pack already opened that brings more than one mod: which of them go in is for the player to say. */
    static final class Pack {
        File work;
        List<File> in;
        boolean windows;
    }

    private static File work(Context c) { return new File(Launcher.gameDir(c), ".mod-zip"); }
    static void forget(Context c) { ModZip.wipe(work(c)); }

    static Result fromZip(Context c, Uri from, Progress p) {
        File work = work(c);
        ModZip.wipe(work);
        boolean kept = false;
        try (InputStream in = c.getContentResolver().openInputStream(from)) {
            if (in == null || !work.mkdirs()) return new Result(false, c.getString(R.string.mod_broken));
            String said = ModLibrary.words(ModZip.title(SaveManager.displayName(c.getContentResolver(), from)), 70);
            String name = said.isEmpty() ? "mod" : said;
            File zip = new File(work, "mod.zip"), out = new File(work, "open");
            try (OutputStream o = new FileOutputStream(zip)) {
                byte[] b = new byte[1 << 16];
                long n = 0;
                for (int k; (k = in.read(b)) > 0; ) {
                    if ((n += k) > ModLibrary.MAX_FILE) throw new ModZip.Bad(ModZip.Bad.Why.BIG, "too much");
                    o.write(b, 0, k);
                }
            }
            Pack k = new Pack();
            k.work = work;
            k.windows = ModZip.open(zip, out, (d, all) -> p.at(name, all > 0 ? (int) (d * 99 / all) : 0));
            zip.delete();
            try { k.in = ModZip.mods(out); }
            catch (ModZip.Bad e) { throw k.windows ? new ModZip.Bad(ModZip.Bad.Why.PROGRAM, "only a program") : e; }
            if (k.in.size() > 1) { kept = true; return new Result(k); }
            ModLibrary.put(folder(c), work, k.in.get(0), name, "zip");
            return added(c, name, k.windows);
        } catch (ModZip.Bad e) {
            return fault(c, e);
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("MewDroid", "zip", e);
            return new Result(false, c.getString(R.string.mod_broken));
        } finally {
            if (!kept) ModZip.wipe(work);
        }
    }

    private static Result added(Context c, String names, boolean windows) {
        String s = c.getString(R.string.mod_added, names);
        return new Result(!windows, windows ? s + ". " + c.getString(R.string.mod_part) : s);
    }

    /** The ones chosen of a pack, each in its folder; the rest are deleted. */
    static Result keep(Context c, Pack k, List<File> chosen) {
        StringBuilder names = new StringBuilder();
        try {
            for (File m : chosen) {
                String n = title(m);
                ModLibrary.put(folder(c), k.work, m, n, "zip");
                names.append(names.length() > 0 ? ", " : "").append(n);
            }
            return added(c, ModLibrary.words(names.toString(), 160), k.windows);
        } catch (IOException e) {
            android.util.Log.w("MewDroid", "pack", e);
            return new Result(false, c.getString(R.string.mod_broken));
        } finally {
            ModZip.wipe(k.work);
        }
    }

    static String title(File m) {
        String n = ModLibrary.words(m.getName().replace('_', ' '), 70);
        return n.isEmpty() ? "mod" : n;
    }

    /** Out of the way in one move and only then deleted: a mod is never left by halves. */
    static Result remove(Context c, Mod m) {
        File gone = new File(Launcher.gameDir(c), ".mod-gone");
        ModZip.wipe(gone);
        if (!folder(c).equals(m.dir.getParentFile()) || !m.dir.renameTo(gone)) {
            return new Result(false, c.getString(R.string.mod_stays, m.name));
        }
        ModZip.wipe(gone);
        return new Result(true, c.getString(R.string.mod_removed, m.name));
    }

    /**
     * Before launching with a different active mod set than last time, snapshots the active SteamID's
     * saves into backups/ (keeping the last 5 per slot) so you can always roll back cleanly.
     */
    static void keepSaves(Context c) {
        StringBuilder s = new StringBuilder();
        List<String> on = new ArrayList<>();
        for (Mod m : all(c)) if (m.on()) on.add(m.dir.getName());
        java.util.Collections.sort(on);
        for (String n : on) s.append(n).append('\n');
        SharedPreferences p = c.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE);
        String last = p.getString(PREF_LAST, "");
        if (s.toString().equals(last)) return;
        boolean ok = true;
        String when = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(new java.util.Date());
        File userDir = Launcher.userDir(c);
        for (int i = 0; i < SaveManager.SLOT_FILES.length; i++) {
            File f = SaveManager.slotFile(c, userDir, i);
            if (!f.isFile() || f.length() == 0) continue;
            File dir = new File(f.getParentFile(), "backups");
            File to = new File(dir, f.getName() + ".before_mods_" + when + ".sav");
            dir.mkdirs();
            try { SaveManager.copyFile(f, to); }
            catch (IOException e) { ok = false; android.util.Log.w("MewDroid", "copy of the saves", e); }
            SaveManager.keepLast(dir, f.getName() + ".before_mods_", 5);
        }
        if (ok) p.edit().putString(PREF_LAST, s.toString()).apply();
    }
}
