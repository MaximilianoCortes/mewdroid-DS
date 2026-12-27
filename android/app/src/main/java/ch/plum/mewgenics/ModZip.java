/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
package ch.plum.mewgenics;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Opens a mod somebody else has packed. What is inside is not to be trusted: not its names, not its sizes, not how many there
 * are. No Android in here, so that it can be tried on its own (android/test/ModZipTest.java).
 */
final class ModZip {
    static final long MAX_BYTES = 768L << 20;
    static final int MAX_FILES = 40000, MAX_NAME = 200, MAX_DEPTH = 24, MAX_MODS = 60;
    /** Nothing a mod of this game needs, and what somebody who meant harm would send: these never leave the pack. Not a reason
     *  to refuse the rest: many authors forget in it the script they build their mod with. */
    private static final Set<String> NEVER = new HashSet<>(java.util.Arrays.asList("exe", "dll", "so", "dylib", "bat", "cmd", "com", "scr", "msi", "ps1", "psm1", "vbs", "vbe", "js", "jse", "wsf", "hta", "lnk", "url", "reg", "sh", "apk", "dex", "jar", "sys", "drv", "cpl", "pif"));

    static final class Bad extends IOException {
        enum Why { NAME, BIG, BROKEN, NOT_A_MOD, PROGRAM, OTHER_KIND }
        final Why why;
        Bad(Why w, String m) { super(w + ": " + m); why = w; }
    }

    private ModZip() { }

    /** A name inside the pack, as a path below the folder; it throws if it wants to be anywhere else. */
    static String inside(String name) throws Bad {
        String n = name.replace('\\', '/');
        if (n.isEmpty() || n.length() > 900 || n.startsWith("/") || n.indexOf('\0') >= 0 || n.matches("^[A-Za-z]:.*")) throw new Bad(Bad.Why.NAME, "a path of its own");
        StringBuilder b = new StringBuilder();
        int depth = 0;
        for (String p : n.split("/")) {
            if (p.isEmpty() || p.equals(".")) continue;
            if (p.equals("..") || p.length() > MAX_NAME || ++depth > MAX_DEPTH) throw new Bad(Bad.Why.NAME, "a path that goes out, or too long");
            for (int i = 0; i < p.length(); i++) if (p.charAt(i) < ' ' || p.charAt(i) == 127) throw new Bad(Bad.Why.NAME, "signs that cannot be seen");
            b.append(b.length() > 0 ? "/" : "").append(p);
        }
        return b.toString();
    }

    static boolean program(String name) {
        String n = name.toLowerCase(Locale.ROOT).replaceAll("[. ]+$", "");
        return NEVER.contains(n.substring(n.lastIndexOf('.') + 1)) && n.indexOf('.') >= 0;
    }
    /** What changes the PC game with code for Windows. It never comes out of the pack, and whoever adds the mod is told. */
    static boolean windows(String name) {
        String n = name.toLowerCase(Locale.ROOT).replaceAll("[. ]+$", "");
        return n.endsWith(".dll") || n.endsWith(".exe");
    }
    private static boolean junk(String path) { return path.startsWith("__MACOSX/") || path.endsWith(".DS_Store") || path.contains(".git/") || path.endsWith("Thumbs.db") || path.endsWith("desktop.ini"); }

    private static long room(File f) { while (f != null && !f.exists()) f = f.getAbsoluteFile().getParentFile(); return f == null ? 0 : f.getUsableSpace(); }

    interface Progress { void at(long done, long all); }

    /** A pack of another kind, by how it begins: whatever its name says, RAR and 7z cannot be opened here. */
    private static boolean otherKind(File f) {
        byte[] b = new byte[6];
        try (InputStream in = new java.io.FileInputStream(f)) { if (in.read(b) < 6) return false; } catch (IOException e) { return false; }
        return b[0] == 'R' && b[1] == 'a' && b[2] == 'r' && b[3] == '!' || b[0] == '7' && b[1] == 'z' && b[2] == (byte) 0xbc && b[3] == (byte) 0xaf;
    }

    /** Everything into `to`, an empty folder, or nothing: on any fault what had come out is deleted. Whether there were programs for Windows. */
    static boolean open(File zip, File to, Progress p) throws IOException {
        if (to.exists()) throw new IOException("not empty: " + to.getName());
        if (otherKind(zip)) throw new Bad(Bad.Why.OTHER_KIND, "not a ZIP");
        boolean ok = false, windows = false;
        try (ZipFile z = new ZipFile(zip)) {
            long said = 0, done = 0;
            int n = 0;
            Set<String> names = new HashSet<>();
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                ZipEntry x = e.nextElement();
                if (++n > MAX_FILES) throw new Bad(Bad.Why.BIG, "too many files");
                String in = inside(x.getName());
                if (!x.isDirectory() && !junk(in)) windows |= windows(in);
                if (x.isDirectory() || in.isEmpty() || junk(in) || program(in)) continue;
                if (!names.add(in.toLowerCase(Locale.ROOT))) throw new Bad(Bad.Why.NAME, "the same file twice");
                said += Math.max(0, x.getSize());
                if (said > MAX_BYTES) throw new Bad(Bad.Why.BIG, "too much");
            }
            if (room(to) < said + (64L << 20)) throw new Bad(Bad.Why.BIG, "no room");
            String base = to.getCanonicalPath() + File.separator;
            byte[] b = new byte[1 << 16];
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                ZipEntry x = e.nextElement();
                String in = inside(x.getName());
                if (x.isDirectory() || in.isEmpty() || junk(in) || program(in)) continue;
                File f = new File(to, in);
                if (!f.getCanonicalPath().startsWith(base)) throw new Bad(Bad.Why.NAME, "a path that goes out");
                File dir = f.getParentFile();
                if (!dir.isDirectory() && !dir.mkdirs()) throw new Bad(Bad.Why.NAME, "a file where a folder goes");
                try (InputStream i = z.getInputStream(x); OutputStream o = new FileOutputStream(f)) {
                    long left = x.getSize();                                                  // what it said, and not one byte more
                    for (int k; (k = i.read(b)) > 0; ) {
                        if (left >= 0 && (left -= k) < 0) throw new Bad(Bad.Why.BROKEN, "more than it said");
                        if ((done += k) > MAX_BYTES) throw new Bad(Bad.Why.BIG, "too much");
                        o.write(b, 0, k);
                        if (p != null) p.at(done, said);
                    }
                }
            }
            ok = true;
            return windows;
        } catch (java.util.zip.ZipException | IllegalArgumentException e) {
            throw new Bad(Bad.Why.BROKEN, String.valueOf(e.getMessage()));
        } finally { if (!ok) wipe(to); }
    }

    private static final Set<String> OWN = new HashSet<>(java.util.Arrays.asList("data", "levels", "swfs", "audio", "textures", "shaders"));
    /** What a mod of this game has in its folder: some of the folders the game's own data is in. */
    static boolean is(File d) {
        File[] in = d.listFiles(File::isDirectory);
        if (in != null) for (File f : in) if (OWN.contains(f.getName().toLowerCase(Locale.ROOT))) return true;      // many authors write "Data"
        return false;
    }

    /** The folder with the mod: this one, or one a few levels in when the pack brings its own. */
    static File mod(File in, int deeper) throws Bad {
        if (is(in)) return in;
        File[] all = in.listFiles(File::isDirectory);
        if (all != null && deeper > 0) {
            java.util.Arrays.sort(all);
            for (File d : all) try { return mod(d, deeper - 1); } catch (Bad next) { /* not in this one */ }
        }
        throw new Bad(Bad.Why.NOT_A_MOD, "none of the game's folders");
    }

    /** All the mods in a pack: some bring one with its extras, or several versions to choose from. */
    static java.util.List<File> mods(File in) throws Bad {
        java.util.List<File> all = new java.util.ArrayList<>();
        find(in, 7, all);
        if (all.isEmpty()) throw new Bad(Bad.Why.NOT_A_MOD, "none of the game's folders");
        return all;
    }
    private static void find(File in, int deeper, java.util.List<File> all) {
        if (all.size() >= MAX_MODS) return;
        if (is(in)) { all.add(in); return; }
        File[] d = deeper > 0 ? in.listFiles(File::isDirectory) : null;
        if (d == null) return;
        java.util.Arrays.sort(d, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : d) find(f, deeper - 1, all);
    }

    /** The name in a file's: Nexus Mods puts after it the mod's number, its version and when it was sent. */
    static String title(String file) {
        return file.replaceFirst("(?i)\\.(zip|rar|7z)$", "").replaceFirst(" ?\\(\\d{1,3}\\)$", "").replaceFirst("^(.+?)-\\d+(-[0-9A-Za-z.]+)*-\\d{10}$", "$1").trim();
    }

    /** What a mod's folder is called here: letters, numbers and little else, and never empty. No spaces (the
     *  game gets them on its command line) and no "_" first (that is how one is turned off). */
    static String folder(String name) {
        String n = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD).replaceAll("[^A-Za-z0-9 ._-]", "").replaceAll("\\s+", "_").trim().replaceAll("^[._ ]+|[._ ]+$", "").toLowerCase(Locale.ROOT);
        return n.isEmpty() ? "mod" : n.length() > 60 ? n.substring(0, 60).trim() : n;
    }

    static void wipe(File f) {
        if (!java.nio.file.Files.isSymbolicLink(f.toPath())) { File[] in = f.listFiles(); if (in != null) for (File x : in) wipe(x); }
        f.delete();
    }
}
