package ch.plum.mewgenics;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Import and export Mewgenics PC save files (steamcampaign01.sav .. steamcampaign03.sav).
 *
 * On Windows Steam, saves live in %APPDATA%\Glaiel Games\Mewgenics\<SteamID64>\saves\.
 * This port uses fake SteamID 76561197960265729 (0x0110000100000001); the game loads the saves of
 * any Steam account. On import, we validate the SQLite3 database on a copy, back up any existing
 * save in the target slot, remove stale WAL/SHM sidecars, and store the file byte for byte.
 */
final class SaveManager {
    static final String STEAM_ID = "76561197960265729";
    static final String[] SLOT_FILES = {
        "steamcampaign01.sav",
        "steamcampaign02.sav",
        "steamcampaign03.sav"
    };

    static final class Result {
        final boolean ok;
        final String message;
        Result(boolean ok, String message) { this.ok = ok; this.message = message; }
    }

    static File savesDir(Context ctx, File userDir) {
        String id = ctx != null ? ch.plum.mewgenics.steam.SteamSessionStore.activeSteamIdString(ctx) : STEAM_ID;
        return new File(userDir, "pref/Glaiel Games/Mewgenics/" + id + "/saves");
    }

    static File savesDir(File userDir) {
        return savesDir(null, userDir);
    }

    static File slotFile(Context ctx, File userDir, int slotIndex) {
        return new File(savesDir(ctx, userDir), SLOT_FILES[slotIndex]);
    }

    static File slotFile(File userDir, int slotIndex) {
        return slotFile(null, userDir, slotIndex);
    }

    static String displayName(ContentResolver cr, Uri uri) {
        try (Cursor c = cr.query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String s = c.getString(0);
                if (s != null && !s.isEmpty()) return s;
            }
        } catch (Exception ignored) {}
        String p = uri.getLastPathSegment();
        return p != null ? p : "save.sav";
    }

    /** The folder on the way to saves that the app cannot write to, or null (0.6.1). */
    static File locked(Context ctx, File userDir) {
        for (File d = savesDir(ctx, userDir); d != null && d.getPath().startsWith(userDir.getPath()); d = d.getParentFile())
            if (d.exists() && !d.canWrite()) return d;
        return null;
    }

    /** Guess target slot (0..2) from filename like steamcampaign02.sav, defaulting to 0. */
    static int guessSlot(String filename) {
        if (filename == null) return 0;
        String l = filename.toLowerCase(Locale.ROOT);
        if (l.contains("03") || l.contains("slot3") || l.endsWith("3.sav")) return 2;
        if (l.contains("02") || l.contains("slot2") || l.endsWith("2.sav")) return 1;
        return 0;
    }

    static String slotSummary(Context ctx, File userDir, int slotIndex) {
        File f = slotFile(ctx, userDir, slotIndex);
        if (!f.isFile() || f.length() == 0) return ctx.getString(R.string.save_slot_empty, slotIndex + 1);
        double kb = Math.max(1.0, f.length() / 1024.0);
        String date = new SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault()).format(new Date(f.lastModified()));
        MewSave.SlotProgress p = MewSave.peekProgress(f, ctx.getCacheDir());
        if (p.isUnplayed(f.length())) {
            return ctx.getString(R.string.save_slot_nodata, slotIndex + 1, kb, date);
        }
        if (p.parsed && p.day >= 0 && p.cats >= 0) {
            return ctx.getString(R.string.save_slot_progress, slotIndex + 1, kb, p.day, p.cats, date);
        }
        return ctx.getString(R.string.save_slot_info, slotIndex + 1, kb, date);
    }

    static String allSlotsSummary(Context ctx, File userDir) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < SLOT_FILES.length; i++) {
            if (i > 0) sb.append("  ·  ");
            sb.append(slotSummary(ctx, userDir, i));
        }
        return sb.toString();
    }

    static Result importSave(Context ctx, ContentResolver cr, Uri srcUri, File userDir, int slotIndex) {
        File dir = savesDir(ctx, userDir);
        dir.mkdirs();
        File target = slotFile(ctx, userDir, slotIndex);
        File tmp = new File(dir, target.getName() + ".import_tmp");
        File work = new File(ctx.getCacheDir(), target.getName() + ".import");
        try {
            try (InputStream in = cr.openInputStream(srcUri)) {
                if (in == null) return new Result(false, ctx.getString(R.string.save_err_open));
                byte[] hdr = new byte[16];
                int hread = readFully(in, hdr);
                byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
                if (hread < 16 || !bytesEqual(hdr, magic)) {
                    return new Result(false, ctx.getString(R.string.save_err_not_sqlite));
                }
                try (OutputStream out = new FileOutputStream(tmp)) {
                    out.write(hdr, 0, hread);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }

            // Validate it on a copy: Android deletes a database that it takes for corrupt
            MewSave.readableCopy(tmp, work);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(work.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                if (!tableExists(db, "properties") && !tableExists(db, "cats")) {
                    tmp.delete();
                    return new Result(false, ctx.getString(R.string.save_err_no_tables));
                }
                try (Cursor c = db.rawQuery("PRAGMA quick_check(1)", null)) {
                    if (!c.moveToFirst() || !"ok".equals(c.getString(0))) throw new IOException(c.getCount() > 0 ? c.getString(0) : "quick_check");
                }
            } catch (Exception e) {
                tmp.delete();
                return new Result(false, ctx.getString(R.string.save_err_db, e.getMessage()));
            }

            // Back up any existing save in this slot before replacing
            if (target.isFile() && target.length() > 0) {
                File bakDir = new File(dir, "backups");
                bakDir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
                File bak = new File(bakDir, target.getName() + ".pre_import_" + ts + ".sav");
                copyFile(target, bak);
            }

            // Remove stale WAL/SHM/journal sidecars
            new File(target.getPath() + "-wal").delete();
            new File(target.getPath() + "-shm").delete();
            new File(target.getPath() + "-journal").delete();

            if (!tmp.renameTo(target)) {
                target.delete();
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                    return new Result(false, ctx.getString(R.string.save_err_overwrite));
                }
            }
            return new Result(true, ctx.getString(R.string.save_import_ok,
                    slotIndex + 1, target.getName()));
        } catch (Exception e) {
            tmp.delete();
            return new Result(false, ctx.getString(R.string.save_import_failed, e.getMessage()));
        } finally {
            SQLiteDatabase.deleteDatabase(work);
        }
    }

    static Result exportSave(Context ctx, ContentResolver cr, File userDir, int slotIndex, Uri dstUri) {
        File src = slotFile(ctx, userDir, slotIndex);
        if (!src.isFile() || src.length() == 0) {
            return new Result(false, ctx.getString(R.string.status_slot_empty, slotIndex + 1));
        }
        try (OutputStream out = cr.openOutputStream(dstUri)) {
            if (out == null) return new Result(false, ctx.getString(R.string.save_err_write));
            byte[] data = ch.plum.mewgenics.steam.SteamCloudManager.readConsistentSaveBytes(ctx, src);
            out.write(data);
            return new Result(true, ctx.getString(R.string.save_export_ok, slotIndex + 1, src.getName()));
        } catch (Exception e) {
            return new Result(false, ctx.getString(R.string.save_export_failed, e.getMessage()));
        }
    }

    /** Exports all local .sav files for the active profile into a single .zip archive. */
    static Result exportBackupZip(Context ctx, ContentResolver cr, File userDir, Uri dstUri) {
        File dir = savesDir(ctx, userDir);
        File[] all = dir.listFiles();
        java.util.List<File> savs = new java.util.ArrayList<>();
        if (all != null) {
            for (File f : all) {
                if (f.isFile() && f.length() > 0 && f.getName().toLowerCase(Locale.ROOT).endsWith(".sav")
                        && !f.getName().equalsIgnoreCase("test00.sav")) {
                    savs.add(f);
                }
            }
        }
        if (savs.isEmpty()) {
            return new Result(false, ctx.getString(R.string.save_zip_none_local));
        }
        try (OutputStream os = cr.openOutputStream(dstUri)) {
            if (os == null) return new Result(false, ctx.getString(R.string.save_err_write));
            try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(os)) {
                for (File f : savs) {
                    byte[] data = ch.plum.mewgenics.steam.SteamCloudManager.readConsistentSaveBytes(ctx, f);
                    java.util.zip.ZipEntry ze = new java.util.zip.ZipEntry(f.getName());
                    ze.setTime(f.lastModified());
                    zos.putNextEntry(ze);
                    zos.write(data);
                    zos.closeEntry();
                }
            }
            return new Result(true, ctx.getString(R.string.save_zip_export_ok, savs.size()));
        } catch (Exception e) {
            return new Result(false, ctx.getString(R.string.save_export_failed, e.getMessage()));
        }
    }

    /** Restores validated .sav files from a user-selected .zip backup URI. */
    static Result importBackupZip(Context ctx, ContentResolver cr, Uri srcUri, File userDir) {
        try (InputStream in = cr.openInputStream(srcUri)) {
            if (in == null) return new Result(false, ctx.getString(R.string.save_err_open));
            return importBackupZipStream(ctx, in, userDir);
        } catch (Exception e) {
            return new Result(false, ctx.getString(R.string.save_import_failed, e.getMessage()));
        }
    }

    /** Restores validated .sav files from a local automatic rotating backup .zip file. */
    static Result importBackupZipFile(Context ctx, File zipFile, File userDir) {
        if (zipFile == null || !zipFile.isFile()) {
            return new Result(false, ctx.getString(R.string.save_err_open));
        }
        try (InputStream in = new FileInputStream(zipFile)) {
            return importBackupZipStream(ctx, in, userDir);
        } catch (Exception e) {
            return new Result(false, ctx.getString(R.string.save_import_failed, e.getMessage()));
        }
    }

    private static Result importBackupZipStream(Context ctx, InputStream rawIn, File userDir) {
        File dir = savesDir(ctx, userDir);
        dir.mkdirs();
        java.util.List<File> staged = new java.util.ArrayList<>();
        java.util.List<String> names = new java.util.ArrayList<>();
        byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
        try (java.util.zip.ZipInputStream zis = new java.util.zip.ZipInputStream(rawIn)) {
            java.util.zip.ZipEntry ze;
            byte[] buf = new byte[65536];
            while ((ze = zis.getNextEntry()) != null) {
                if (ze.isDirectory()) continue;
                String base = new File(ze.getName().replace('\\', '/')).getName();
                if (base.isEmpty() || base.contains("..") || !base.toLowerCase(Locale.ROOT).endsWith(".sav")
                        || base.equalsIgnoreCase("test00.sav")) {
                    continue;
                }
                File tmp = new File(dir, base + ".zip_tmp");
                File work = new File(ctx.getCacheDir(), base + ".zip_check");
                try {
                    try (OutputStream out = new FileOutputStream(tmp)) {
                        int n;
                        while ((n = zis.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    if (tmp.length() < 16) {
                        tmp.delete();
                        continue;
                    }
                    byte[] hdr = new byte[16];
                    try (InputStream hi = new FileInputStream(tmp)) {
                        if (readFully(hi, hdr) < 16 || !bytesEqual(hdr, magic)) {
                            tmp.delete();
                            continue;
                        }
                    }
                    MewSave.readableCopy(tmp, work);
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(work.getPath(), null,
                            SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                        if (!tableExists(db, "properties") && !tableExists(db, "cats")) {
                            tmp.delete();
                            continue;
                        }
                        try (Cursor c = db.rawQuery("PRAGMA quick_check(1)", null)) {
                            if (!c.moveToFirst() || !"ok".equals(c.getString(0))) {
                                tmp.delete();
                                continue;
                            }
                        }
                    }
                    staged.add(tmp);
                    names.add(base);
                } catch (Exception ignored) {
                    tmp.delete();
                } finally {
                    SQLiteDatabase.deleteDatabase(work);
                }
            }
        } catch (Exception e) {
            for (File f : staged) f.delete();
            return new Result(false, ctx.getString(R.string.save_import_failed, e.getMessage()));
        }

        if (staged.isEmpty()) {
            return new Result(false, ctx.getString(R.string.save_zip_empty));
        }

        // Back up existing saves before replacing anything
        ch.plum.mewgenics.steam.SteamCloudManager.createRotatingBackupZip(userDir, dir, "pre_zip_import");

        int restored = 0;
        for (int i = 0; i < staged.size(); i++) {
            File tmp = staged.get(i);
            File target = new File(dir, names.get(i));
            new File(target.getPath() + "-wal").delete();
            new File(target.getPath() + "-shm").delete();
            new File(target.getPath() + "-journal").delete();
            if (!tmp.renameTo(target)) {
                target.delete();
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                    continue;
                }
            }
            restored++;
        }
        if (restored == 0) {
            return new Result(false, ctx.getString(R.string.save_err_overwrite));
        }
        return new Result(true, ctx.getString(R.string.save_zip_import_ok, restored));
    }

    /** Restores a local backup or stray .sav file into the chosen slot, saving a rollback copy first. */
    static Result restoreCopy(Context ctx, File srcFile, File userDir, int slotIndex, String backupTag) {
        if (srcFile == null || !srcFile.isFile() || srcFile.length() == 0) {
            return new Result(false, ctx.getString(R.string.save_err_open));
        }
        File dir = savesDir(ctx, userDir);
        dir.mkdirs();
        File target = slotFile(ctx, userDir, slotIndex);
        File tmp = new File(dir, target.getName() + ".restore_tmp");
        File work = new File(ctx.getCacheDir(), target.getName() + ".restore");
        try {
            byte[] magic = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
            try (InputStream in = new FileInputStream(srcFile)) {
                byte[] hdr = new byte[16];
                int hread = readFully(in, hdr);
                if (hread < 16 || !bytesEqual(hdr, magic)) {
                    return new Result(false, ctx.getString(R.string.save_err_not_sqlite));
                }
                try (OutputStream out = new FileOutputStream(tmp)) {
                    out.write(hdr, 0, hread);
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
            MewSave.readableCopy(tmp, work);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(work.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                if (!tableExists(db, "properties") && !tableExists(db, "cats")) {
                    tmp.delete();
                    return new Result(false, ctx.getString(R.string.save_err_no_tables));
                }
                try (Cursor c = db.rawQuery("PRAGMA quick_check(1)", null)) {
                    if (!c.moveToFirst() || !"ok".equals(c.getString(0))) {
                        throw new IOException(c.getCount() > 0 ? c.getString(0) : "quick_check");
                    }
                }
            } catch (Exception e) {
                tmp.delete();
                return new Result(false, ctx.getString(R.string.save_err_db, e.getMessage()));
            }
            if (target.isFile() && target.length() > 0) {
                File bakDir = new File(dir, "backups");
                bakDir.mkdirs();
                String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(new Date());
                File bak = new File(bakDir, target.getName() + "." + backupTag + "_" + ts + ".sav");
                copyFile(target, bak);
                keepLast(bakDir, target.getName() + "." + backupTag + "_", 5);
            }
            new File(target.getPath() + "-wal").delete();
            new File(target.getPath() + "-shm").delete();
            new File(target.getPath() + "-journal").delete();
            if (!tmp.renameTo(target)) {
                target.delete();
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                    return new Result(false, ctx.getString(R.string.save_err_overwrite));
                }
            }
            return new Result(true, ctx.getString(R.string.save_restore_ok, slotIndex + 1, target.getName()));
        } catch (Exception e) {
            tmp.delete();
            return new Result(false, ctx.getString(R.string.save_import_failed, e.getMessage()));
        } finally {
            SQLiteDatabase.deleteDatabase(work);
        }
    }

    /** Saves copied into the app folder by hand outside the active SteamID's saves folder. */
    static java.util.List<Copy> strays(Context ctx, File files) {
        java.util.List<Copy> l = new java.util.ArrayList<>();
        if (files == null || !files.isDirectory()) return l;
        walk(files, savesDir(ctx, Launcher.userDir(ctx)), 0, l);
        l.sort((x, y) -> Long.compare(y.when, x.when));
        return l;
    }

    private static void walk(File dir, File right, int depth, java.util.List<Copy> l) {
        File[] all = depth > 8 || dir.equals(right) ? null : dir.listFiles();
        if (all == null) return;
        for (File f : all) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (f.isDirectory()) {
                if (!n.equals("backups") && !n.equals("jit_cache") && !n.equals("panel")
                        && !n.equals("panel_beta") && !n.equals("mods") && !n.equals("steam")) {
                    walk(f, right, depth + 1, l);
                }
            } else if (n.matches("steamcampaign0[1-3]\\.sav") && f.length() > 0) {
                l.add(new Copy(f, guessSlot(n), f.lastModified(), 0));
            }
        }
    }

    /** One of the copies in the saves' "backups" folder (made by the game or the app). */
    static final class Copy {
        final File file;
        final int slot;
        final long when;
        final int why; // string resource id, or 0 for the game's own automatic backups
        long day = -1, percent = -1, frames = -1; // -1: not read / unreadable
        boolean away;
        Copy(File file, int slot, long when, int why) {
            this.file = file;
            this.slot = slot;
            this.when = when;
            this.why = why;
        }
        boolean readable() { return day >= 0; }
    }

    private static final java.util.regex.Pattern OF_GAME =
            java.util.regex.Pattern.compile("steamcampaign0([1-3])_(\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d)\\.savbackup");
    private static final java.util.regex.Pattern OF_APP =
            java.util.regex.Pattern.compile("steamcampaign0([1-3])\\.sav\\.(pre_import|before_mods|before_return)_(\\d{8})[-_](\\d{6})\\.sav");

    /** Every earlier copy in backups/, newest first, without opening them yet. */
    static java.util.List<Copy> copies(Context ctx, File userDir) {
        java.util.List<Copy> l = new java.util.ArrayList<>();
        File[] all = new File(savesDir(ctx, userDir), "backups").listFiles();
        if (all == null) return l;
        SimpleDateFormat game = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ROOT);
        SimpleDateFormat app = new SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT);
        game.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        for (File f : all) {
            if (!f.isFile() || f.length() == 0) continue;
            java.util.regex.Matcher g = OF_GAME.matcher(f.getName());
            java.util.regex.Matcher a = OF_APP.matcher(f.getName());
            try {
                if (g.matches()) {
                    l.add(new Copy(f, g.group(1).charAt(0) - '1', game.parse(g.group(2)).getTime(), 0));
                } else if (a.matches()) {
                    String tag = a.group(2);
                    int why = "pre_import".equals(tag) ? R.string.copy_import
                            : "before_mods".equals(tag) ? R.string.copy_mods
                            : R.string.copy_return;
                    l.add(new Copy(f, a.group(1).charAt(0) - '1', app.parse(a.group(3) + a.group(4)).getTime(), why));
                }
            } catch (java.text.ParseException ignored) { }
        }
        l.sort((x, y) -> Long.compare(y.when, x.when));
        return l;
    }

    /** Reads day/percent/adventure state of a backup copy safely on a temp copy. */
    static void look(Context ctx, Copy c) {
        File work = new File(ctx.getCacheDir(), "earlier.db");
        try {
            MewSave.readableCopy(c.file, work);
            long day = 0, percent = 0, frames = 0, away = 0;
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(work.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                 Cursor q = db.rawQuery(
                         "select key, data from properties where key in ('current_day', 'save_file_percent', 'savefile_timer', 'on_adventure')",
                         null)) {
                while (q.moveToNext()) {
                    long v = q.getLong(1);
                    switch (q.getString(0)) {
                        case "current_day": day = v; break;
                        case "save_file_percent": percent = v; break;
                        case "savefile_timer": frames = v; break;
                        default: away = v; break;
                    }
                }
            }
            c.percent = percent;
            c.frames = frames;
            c.away = away != 0;
            c.day = Math.max(0, day);
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("MewDroid", "copy " + c.file.getName() + ": " + e);
        } finally {
            SQLiteDatabase.deleteDatabase(work);
        }
    }

    /** Leaves the last `n` files with the given prefix (names end in timestamp, so lex order = age). */
    static void keepLast(File dir, String start, int n) {
        File[] old = dir.listFiles((d, name) -> name.startsWith(start));
        if (old == null || old.length <= n) return;
        java.util.Arrays.sort(old);
        for (int k = 0; k < old.length - n; k++) old[k].delete();
    }

    private static boolean tableExists(SQLiteDatabase db, String name) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", new String[] { name })) {
            return c.moveToFirst();
        }
    }

    private static int readFully(InputStream in, byte[] dst) throws IOException {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n <= 0) break;
            off += n;
        }
        return off;
    }

    private static boolean bytesEqual(byte[] a, byte[] b) {
        if (a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
        return true;
    }

    static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }
}
