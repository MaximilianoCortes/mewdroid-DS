/* MewDroid Duo, Copyright (C) 2026 espi0207 <https://github.com/espi0207/mewdroid-duo>
 * SPDX-License-Identifier: GPL-3.0-or-later */
package ch.plum.mewgenics;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The mods people have published for this game on GameBanana, to put in from the menu. Nothing is kept or handed out by us: the
 * list and the file come from there each time, with the author's name on it. Only over https, only from their own servers
 * (every hop is looked at), only what their antivirus has passed, and only if the file is the one the list describes.
 */
final class ModLibrary {
    private static final String API = "https://gamebanana.com/apiv11/";
    private static final int[] GAMES = { 24291 };                       // Mewgenics
    private static final int MAX_LIST = 4 << 20, MAX_PICTURE = 2 << 20;
    static final long MAX_FILE = 600L << 20;

    static final class Item { int id; String name, author, page, picture; long date; }
    /** What there is to download of one mod; `file` is null when nothing can be put in from here. */
    static final class Offer { String text, file, md5; int fileId; long size; boolean otherKind; }

    private ModLibrary() { }

    /** https and GameBanana's, without a user, a port or anything else odd. */
    static boolean theirs(URL u) {
        String h = u.getHost().toLowerCase(Locale.ROOT);
        return "https".equals(u.getProtocol()) && u.getUserInfo() == null && (u.getPort() == -1 || u.getPort() == 443) && (h.equals("gamebanana.com") || h.endsWith(".gamebanana.com"));
    }

    private static HttpURLConnection open(String where) throws IOException {
        URL u = new URL(where);
        for (int hop = 0; hop < 6; hop++) {
            if (!theirs(u)) throw new IOException("not theirs: " + u.getHost());
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "MewDroidDuo");
            int code = c.getResponseCode();
            if (code == 200) return c;
            String to = c.getHeaderField("Location");
            c.disconnect();
            if (code < 300 || code > 399 || to == null) throw new IOException("HTTP " + code);
            u = new URL(u, to);
        }
        throw new IOException("goes round");
    }

    private static byte[] small(String where, int most) throws IOException {
        HttpURLConnection c = open(where);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 14];
            for (int n; (n = in.read(b)) > 0; ) { if (o.size() + n > most) throw new IOException("too big"); o.write(b, 0, n); }
            return o.toByteArray();
        } finally { c.disconnect(); }
    }

    /** Words of somebody else's for the screen: one line, no tags, no signs that turn the writing round, and not endless. */
    static String words(String s, int most) {
        if (s == null) return "";
        s = s.replaceAll("<[^>]*>", " ").replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#039;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        s = s.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+", " ").trim();
        return s.codePointCount(0, s.length()) <= most ? s : s.substring(0, s.offsetByCodePoints(0, most - 1)).trim() + "…";
    }

    /** Android's reader calls itself for each level, and an answer with enough of them would close the app. */
    private static JSONObject parse(String s) throws JSONException {
        try { return new JSONObject(s); } catch (StackOverflowError e) { throw new JSONException("too deep"); }
    }

    static List<Item> read(String json) throws JSONException {
        List<Item> out = new ArrayList<>();
        JSONArray a = parse(json).getJSONArray("_aRecords");
        for (int i = 0; i < a.length() && i < 100; i++) {
            JSONObject r = a.optJSONObject(i);
            if (r == null || r.optInt("_idRow") <= 0 || !r.optBoolean("_bHasFiles", true) || r.optBoolean("_bIsObsolete") || r.optBoolean("_bHasContentRatings") || !"show".equals(r.optString("_sInitialVisibility", "show"))) continue;      // nothing for adults only, nothing given up
            Item x = new Item();
            x.id = r.optInt("_idRow");
            x.name = words(r.optString("_sName"), 70);
            JSONObject by = r.optJSONObject("_aSubmitter");
            x.author = by == null ? "" : words(by.optString("_sName"), 40);
            x.page = "https://gamebanana.com/mods/" + x.id;
            x.date = Math.max(r.optLong("_tsDateModified"), r.optLong("_tsDateAdded"));
            JSONObject media = r.optJSONObject("_aPreviewMedia"), first = null;
            JSONArray pics = media == null ? null : media.optJSONArray("_aImages");
            if (pics != null) first = pics.optJSONObject(0);
            if (first != null) {
                String f = first.optString("_sFile220", first.optString("_sFile100", ""));
                if (f.matches("[A-Za-z0-9_.-]{1,80}")) x.picture = first.optString("_sBaseUrl") + "/" + f;
            }
            if (!x.name.isEmpty()) out.add(x);
        }
        return out;
    }

    static List<Item> list() throws IOException, JSONException {
        List<Item> all = new ArrayList<>();
        for (int g : GAMES) all.addAll(read(new String(small(API + "Mod/Index?_nPerpage=50&_aFilters%5BGeneric_Game%5D=" + g, MAX_LIST), "UTF-8")));
        all.sort((a, b) -> Long.compare(b.date, a.date));
        return all;
    }

    static android.graphics.Bitmap picture(Item x) {
        if (x.picture == null) return null;
        try {
            byte[] b = small(x.picture, MAX_PICTURE);
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length, o);
            if (o.outWidth <= 0 || o.outWidth > 2000 || o.outHeight > 2000) return null;
            return android.graphics.BitmapFactory.decodeByteArray(b, 0, b.length);
        } catch (IOException | RuntimeException e) { return null; }
    }

    static Offer readOffer(String json) throws JSONException {
        JSONObject d = parse(json);
        Offer o = new Offer();
        o.text = words(d.optString("_sDescription"), 220);
        if (o.text.isEmpty()) o.text = words(d.optString("_sText"), 220);
        JSONArray files = d.optJSONArray("_aFiles");
        if (d.optBoolean("_bIsTrashed") || d.optBoolean("_bIsWithheld") || d.optBoolean("_bIsPrivate") || files == null) return o;
        long newest = -1;
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null || f.optInt("_idRow") <= 0) continue;
            if (!f.optString("_sFile").toLowerCase(Locale.ROOT).endsWith(".zip")) { o.otherKind = true; continue; }
            boolean clean = "done".equals(f.optString("_sAvState")) && "clean".equals(f.optString("_sAvResult")) && "ok".equals(f.optString("_sAnalysisResult"));
            String md5 = f.optString("_sMd5Checksum").toLowerCase(Locale.ROOT);
            long size = f.optLong("_nFilesize");
            if (!clean || !md5.matches("[0-9a-f]{32}") || size <= 0 || size > MAX_FILE || f.optLong("_tsDateAdded") <= newest) continue;
            newest = f.optLong("_tsDateAdded");
            o.file = words(f.optString("_sFile"), 80); o.md5 = md5; o.size = size; o.fileId = f.optInt("_idRow");
        }
        return o;
    }

    static Offer offer(Item x) throws IOException, JSONException { return readOffer(new String(small(API + "Mod/" + x.id + "/ProfilePage", MAX_LIST), "UTF-8")); }

    interface Progress { void at(int percent); }

    /** Down, checked against the list, opened aside and only then into the mods folder, all in one move. */
    static String install(File mods, Item x, Offer o, Progress p) throws IOException {
        File work = new File(mods.getParentFile(), ".mod-library");
        ModZip.wipe(work);
        try {
            if (!work.mkdirs() || work.getUsableSpace() < o.size + (64L << 20)) throw new ModZip.Bad(ModZip.Bad.Why.BIG, "no room");
            File zip = new File(work, "mod.zip");
            MessageDigest md;
            try { md = MessageDigest.getInstance("MD5"); } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
            HttpURLConnection c = open("https://gamebanana.com/dl/" + o.fileId);
            long n = 0;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(zip)) {
                byte[] b = new byte[1 << 16];
                for (int k; (k = in.read(b)) > 0; ) {
                    if ((n += k) > o.size) throw new ModZip.Bad(ModZip.Bad.Why.BROKEN, "longer than listed");
                    md.update(b, 0, k); out.write(b, 0, k); p.at((int) (n * 80 / o.size));
                }
            } finally { c.disconnect(); }
            StringBuilder hex = new StringBuilder();
            for (byte v : md.digest()) hex.append(String.format(Locale.ROOT, "%02x", v));
            if (n != o.size || !hex.toString().equals(o.md5)) throw new ModZip.Bad(ModZip.Bad.Why.BROKEN, "not the file listed");
            return place(mods, zip, x.name, "gb" + x.id, (d, all) -> p.at(80 + (int) (all > 0 ? d * 19 / all : 0)));
        } finally { ModZip.wipe(work); }
    }

    /** `zip` opened beside it and put in its folder. */
    static String place(File mods, File zip, String name, String mark, ModZip.Progress p) throws IOException {
        File out = new File(zip.getParentFile(), "open");
        boolean windows = ModZip.open(zip, out, p);
        try { return put(mods, zip.getParentFile(), ModZip.mod(out, 7), name, mark); }
        catch (ModZip.Bad e) { throw windows && e.why == ModZip.Bad.Why.NOT_A_MOD ? new ModZip.Bad(ModZip.Bad.Why.PROGRAM, "only a program") : e; }
    }

    /** A mod already opened, into the mods folder in one move; one with the same mark is replaced, and comes back if anything fails. */
    static String put(File mods, File work, File mod, String name, String mark) throws IOException {
        File old = new File(work, "old"), to = Mods.withMark(mods, mark);
        ModZip.wipe(old);
        String f = ModZip.folder(name);
        // a name in letters that a folder cannot have here: something of its own, or two of them would be the same one
        if (name.codePoints().anyMatch(x -> x > 0x24f && Character.isLetter(x))) f += String.format(Locale.ROOT, "-%08x", name.hashCode());
        if (to == null) to = new File(mods, f + "_" + mark);
        File off = new File(mods, "_" + to.getName());                                      // the same one, turned off: it is replaced and stays off
        if (!to.exists() && off.isDirectory()) to = off;
        try (OutputStream o = new FileOutputStream(new File(mod, Mods.NAME))) { o.write(name.getBytes("UTF-8")); }
        if (!mods.isDirectory() && !mods.mkdirs()) throw new IOException("mods");
        if (to.exists() && !to.renameTo(old)) throw new IOException(to.getName());
        if (!mod.renameTo(to)) { if (old.exists()) old.renameTo(to); throw new IOException(to.getName()); }
        ModZip.wipe(old);
        return to.getName();
    }
}
