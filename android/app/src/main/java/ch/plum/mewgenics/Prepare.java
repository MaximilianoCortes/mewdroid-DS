package ch.plum.mewgenics;

import android.app.Activity;
import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;

/**
 * What the app makes from your copy of the game before the first start: its code translated for this processor
 * (jit/src/pretranslate.rs) and, if there is a second screen, that screen's drawings and texts (panelkit/). It runs on its
 * own thread and outlives the menu's activity, which only looks at it.
 */
final class Prepare {
    /** Raise it when panelkit writes something different. */
    private static final int PANEL_FORMAT = 8;
    private static final String PREF_PANEL_FAILED = "panel_failed";

    private static volatile Thread thread;
    private static volatile Boolean result;
    private static volatile int from, share;      // part of the bar the current step fills, out of 1000

    private Prepare() { }

    private static File cacheDir(Context a) { return GameProfile.jitCacheDir(a); }

    private static String id(File f) { return f.length() + " " + f.lastModified(); }

    private static String read(File f) {
        try { return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8); } catch (IOException e) { return ""; }
    }

    /** Names the translated code goes with: cache format version + executable SHA-256. */
    private static String codeStamp(Context a) {
        String sha = GameProfile.exeSha256(a);
        if (sha.isEmpty()) sha = id(new File(Launcher.gameDir(a), "Mewgenics.exe"));
        return BuildConfig.JIT_CACHE + " " + sha;
    }

    /** Names the drawings go with: the game's data, the active mods, and the format. */
    private static String panelStamp(Context a) {
        StringBuilder s = new StringBuilder(PANEL_FORMAT + " " + id(new File(Launcher.gameDir(a), "resources.gpak")));
        File[] mods = new File(Launcher.gameDir(a), "mods").listFiles(File::isDirectory);
        if (mods != null) {
            Arrays.sort(mods);
            for (File m : mods) {
                String n = m.getName();
                if (n.equals(CatNames.FOLDER) || n.startsWith("_") || n.startsWith(".")) continue;
                s.append(' ').append(n).append(' ').append(m.lastModified());
            }
        }
        return s.toString();
    }

    static boolean needed(Activity a) { return BuildConfig.LAZY_JIT && (codeNeeded(a) || panelNeeded(a)); }

    private static boolean codeNeeded(Context a) {
        File dir = cacheDir(a);
        if (!read(new File(dir, "stamp")).equals(codeStamp(a))) return true;
        File[] f = dir.listFiles((d, n) -> n.startsWith("mewjit-v" + BuildConfig.JIT_CACHE + "-") && n.endsWith(".bin"));
        return f == null || f.length == 0 || !complete(f[0]);
    }

    private static boolean panelNeeded(Activity a) {
        android.content.SharedPreferences p = a.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE);
        if (!p.getBoolean(Launcher.PREF_PANEL, true) || MewPanel.findSecondDisplay(a) == null) return false;
        String s = panelStamp(a);
        return !read(new File(MewPanel.dir(a), "stamp")).equals(s) && !s.equals(p.getString(PREF_PANEL_FAILED, ""));
    }

    /** Header of cache.rs: flag 1 at byte 24. */
    private static boolean complete(File f) {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.seek(24);
            return (r.read() & 1) == 1;
        } catch (IOException e) { return false; }
    }

    static boolean running() { return thread != null; }

    /** null until it ends; then whether the game can be played. Reading it clears it. */
    static Boolean takeResult() { Boolean r = result; result = null; return r; }

    /** 0..1000 */
    static int progress() {
        long p = thread == null ? 0 : nativeProgress();
        long done = p >>> 32, total = p & 0xffffffffL;
        return from + (total == 0 ? 0 : (int) (done * share / total));
    }

    static void start(Activity activity) {
        if (thread != null) return;
        result = null;
        System.loadLibrary("SDL3");
        System.loadLibrary("main");
        Context a = activity.getApplicationContext();
        boolean code = codeNeeded(a), panel = panelNeeded(activity);
        from = 0;
        share = code && panel ? 750 : 1000;
        Thread t = new Thread(() -> {
            boolean ok = false;
            try {
                ok = !code || translate(a);
                if (ok && panel) {
                    if (code) { from = 750; share = 250; }
                    drawPanel(a);
                }
            } catch (IOException e) {
                Log.w("Mewgenics", "prepare: " + e);
            } finally {
                result = ok;
                thread = null;
            }
        }, "prepare");
        thread = t;
        t.start();
    }

    private static boolean translate(Context a) throws IOException {
        long t0 = System.nanoTime();
        File dir = cacheDir(a);
        dir.mkdirs();
        String stamp = codeStamp(a);
        int n = nativeTranslate(new File(Launcher.gameDir(a), "Mewgenics.exe").getPath(), dir.getPath(), Runtime.getRuntime().availableProcessors());
        Log.i("Mewgenics", "translated " + n + " functions in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        if (n <= 0) return false;
        Files.write(new File(dir, "stamp").toPath(), stamp.getBytes(StandardCharsets.UTF_8));
        return true;
    }

    /** Made aside and swapped in whole. If it fails the game can still be played, without the second screen. */
    private static void drawPanel(Context a) throws IOException {
        long t0 = System.nanoTime();
        File dir = MewPanel.dir(a), next = new File(dir.getPath() + ".new"), old = new File(dir.getPath() + ".old");
        String stamp = panelStamp(a);
        delete(next);
        delete(old);
        next.mkdirs();
        String why = nativePanel(new File(Launcher.gameDir(a), "resources.gpak").getPath(), new File(Launcher.gameDir(a), "mods").getPath(),
                next.getPath(), Runtime.getRuntime().availableProcessors());
        Log.i("Mewgenics", "second screen " + (why == null ? "made" : "failed: " + why) + " in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
        if (why != null) {
            delete(next);
            a.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE).edit().putString(PREF_PANEL_FAILED, stamp).apply();
            return;
        }
        Files.write(new File(next, "stamp").toPath(), stamp.getBytes(StandardCharsets.UTF_8));
        page(a, next);
        if (dir.exists() && !dir.renameTo(old)) throw new IOException("cannot replace " + dir);
        if (!next.renameTo(dir)) throw new IOException("cannot create " + dir);
        delete(old);
    }

    /** The page itself comes in the app: put it next to its drawings, again after every update of the app. */
    static void page(Context a, File dir) throws IOException {
        File mark = new File(dir, "page");
        String now;
        try { now = String.valueOf(a.getPackageManager().getPackageInfo(a.getPackageName(), 0).lastUpdateTime); }
        catch (android.content.pm.PackageManager.NameNotFoundException e) { throw new IOException(e); }
        if (read(mark).equals(now)) return;
        for (String n : a.getAssets().list("panel"))
            try (InputStream in = a.getAssets().open("panel/" + n)) { Files.copy(in, new File(dir, n).toPath(), StandardCopyOption.REPLACE_EXISTING); }
        Files.write(mark.toPath(), now.getBytes(StandardCharsets.UTF_8));
    }

    private static void delete(File f) {
        File[] in = f.listFiles();
        if (in != null) for (File x : in) delete(x);
        f.delete();
    }

    private static native int nativeTranslate(String exe, String dir, int threads);
    private static native String nativePanel(String gpak, String mods, String out, int threads);
    private static native long nativeProgress();
    static native void nativeStop();
}
