package ch.plum.mewgenics;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** The game's own settings.txt ("key value" lines): what the start menu shows and changes before the game runs. */
final class GameSettings {
    /** The Steam id the runtime reports (steam.c); the game names its folder after it. */
    private static final String FAKE_ID = "76561197960265729";

    static final String LANGUAGE = "current_language", FRAME_CAP = "framerate_cap";
    /** The game's language codes, and each language's own name. */
    static final String[] CODES = { "en", "sp", "fr", "de", "it", "pt-br", "ru", "ko", "ja", "zh-cn" };
    static final String[] NAMES = { "English", "Español", "Français", "Deutsch", "Italiano", "Português (Brasil)",
            "Русский", "한국어", "日本語", "简体中文" };

    private GameSettings() { }

    /** The preferred SteamID's settings.txt if present, else the newest settings.txt, else where the game would create it. */
    static File file(File userDir) {
        return file(userDir, FAKE_ID);
    }

    static File file(File userDir, String preferredSteamId) {
        File base = new File(userDir, "pref/Glaiel Games/Mewgenics"), last = null;
        if (preferredSteamId != null && !preferredSteamId.isEmpty()) {
            File pref = new File(base, preferredSteamId + "/settings.txt");
            if (pref.isFile()) return pref;
        }
        File[] ids = base.listFiles();
        if (ids != null) for (File id : ids) {
            File f = new File(id, "settings.txt");
            if (f.isFile() && (last == null || f.lastModified() > last.lastModified())) last = f;
        }
        String fallbackId = (preferredSteamId != null && !preferredSteamId.isEmpty()) ? preferredSteamId : FAKE_ID;
        return last != null ? last : new File(base, fallbackId + "/settings.txt");
    }

    /** Exact settings.txt path for a specific SteamID (used for writes so a new SteamID never writes into FAKE_ID). */
    static File targetFile(File userDir, String steamId) {
        String id = (steamId != null && !steamId.isEmpty()) ? steamId : FAKE_ID;
        return new File(userDir, "pref/Glaiel Games/Mewgenics/" + id + "/settings.txt");
    }

    static String get(File userDir, String key) {
        return get(userDir, FAKE_ID, key);
    }

    static String get(File userDir, String preferredSteamId, String key) {
        File f = file(userDir, preferredSteamId);
        return getFromFile(f, key);
    }

    private static String getFromFile(File f, String key) {
        if (f == null || !f.isFile()) return null;
        try {
            for (String l : read(f).split("\n"))
                if (l.startsWith(key + " ")) return l.substring(key.length() + 1).trim();
        } catch (IOException e) { Log.w("Mewgenics", "settings.txt: " + e); }
        return null;
    }

    /** Sets one value and leaves every other line alone. */
    static boolean put(File userDir, String key, String value) {
        return put(userDir, FAKE_ID, key, value);
    }

    static boolean put(File userDir, String steamId, String key, String value) {
        return writeKeyToFile(targetFile(userDir, steamId), key, value);
    }

    /** Sets one value in the active SteamID's settings.txt and keeps any other existing profile settings.txt in sync. */
    static boolean putAll(File userDir, String steamId, String key, String value) {
        File primary = targetFile(userDir, steamId);
        boolean ok = writeKeyToFile(primary, key, value);
        File base = new File(userDir, "pref/Glaiel Games/Mewgenics");
        File[] ids = base.listFiles();
        if (ids != null) {
            for (File id : ids) {
                if (!id.isDirectory()) continue;
                File f = new File(id, "settings.txt");
                if (f.isFile() && !f.equals(primary)) writeKeyToFile(f, key, value);
            }
        }
        return ok;
    }

    private static boolean writeKeyToFile(File f, String key, String value) {
        try {
            String txt = Files.notExists(f.toPath()) ? "" : read(f);
            String eol = txt.contains("\r\n") ? "\r\n" : "\n";
            StringBuilder out = new StringBuilder();
            boolean found = false;
            for (String l : txt.isEmpty() ? new String[0] : txt.split("\r?\n")) {
                if (l.startsWith(key + " ")) { l = key + " " + value; found = true; }
                out.append(l).append(eol);
            }
            if (!found) out.append(key).append(' ').append(value).append(eol);
            File dir = f.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            File tmp = new File(dir, "settings.txt.tmp");
            Files.write(tmp.toPath(), out.toString().getBytes(StandardCharsets.ISO_8859_1));
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            Log.w("Mewgenics", "settings.txt: " + e);
            return false;
        }
    }

    /** The game's language; before its first run, the device's if the game has it. */
    static String language(File userDir) {
        return language(userDir, FAKE_ID);
    }

    static String language(File userDir, String preferredSteamId) {
        String v = get(userDir, preferredSteamId, LANGUAGE);
        if (v != null && !v.isEmpty()) return v;
        String l = Locale.getDefault().getLanguage();
        switch (l) {
            case "es": return "sp";
            case "pt": return "pt-br";
            case "zh": return "zh-cn";
            default: for (String c : CODES) if (c.equals(l)) return c;
        }
        return "en";
    }

    /** Before the first run the game has no settings: it starts with what the menu shows. Without prev_steam_language
     *  it would take Steam's language (always English here, see steam.c) as a change and drop the chosen one. */
    static void prepare(File userDir, String frameCap) {
        prepare(userDir, frameCap, FAKE_ID);
    }

    static void prepare(File userDir, String frameCap, String steamId) {
        File f = targetFile(userDir, steamId);
        if (getFromFile(f, LANGUAGE) == null) writeKeyToFile(f, LANGUAGE, language(userDir, steamId));
        if (getFromFile(f, FRAME_CAP) == null) writeKeyToFile(f, FRAME_CAP, frameCap);
        if (getFromFile(f, "prev_steam_language") == null) writeKeyToFile(f, "prev_steam_language", "en");
    }

    /** "End turn" has no key in the game, and the second screen needs one: F5 (SDL scancode 62).
     *  Ensure the active Steam account's settings.txt (and any other profile under pref/) has F5 bound! */
    static void endTurnKey(File userDir) {
        endTurnKey(userDir, FAKE_ID);
    }

    static void endTurnKey(File userDir, String preferredSteamId) {
        ensureEndTurnInFile(file(userDir, preferredSteamId));
        File base = new File(userDir, "pref/Glaiel Games/Mewgenics");
        File[] ids = base.listFiles();
        if (ids != null) {
            for (File id : ids) {
                if (id.isDirectory()) {
                    File f = new File(id, "settings.txt");
                    if (f.isFile()) ensureEndTurnInFile(f);
                }
            }
        }
    }

    private static void ensureEndTurnInFile(File f) {
        String pre = "zcontrolbinding_hendturn_";
        try {
            String txt = f.isFile() ? read(f) : "";
            for (String l : txt.split("\r?\n")) {
                if (l.startsWith(pre + "numbindings ")) {
                    String n = l.substring((pre + "numbindings ").length()).trim();
                    if (!n.isEmpty() && !"0".equals(n)) return;
                }
            }
            String eol = txt.contains("\r\n") ? "\r\n" : "\n";
            StringBuilder out = new StringBuilder();
            boolean f0 = false, f1 = false, f2 = false, fn = false;
            for (String l : txt.split("\r?\n")) {
                if (l.isEmpty()) continue;
                if (l.startsWith(pre + "0_buttonid ")) { l = pre + "0_buttonid 62"; f0 = true; }
                else if (l.startsWith(pre + "0_direction ")) { l = pre + "0_direction 0"; f1 = true; }
                else if (l.startsWith(pre + "0_type ")) { l = pre + "0_type 1"; f2 = true; }
                else if (l.startsWith(pre + "numbindings ")) { l = pre + "numbindings 1"; fn = true; }
                out.append(l).append(eol);
            }
            if (!f0) out.append(pre).append("0_buttonid 62").append(eol);
            if (!f1) out.append(pre).append("0_direction 0").append(eol);
            if (!f2) out.append(pre).append("0_type 1").append(eol);
            if (!fn) out.append(pre).append("numbindings 1").append(eol);
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, "settings.txt.tmp");
            Files.write(tmp.toPath(), out.toString().getBytes(StandardCharsets.ISO_8859_1));
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Log.i("Mewgenics", "end turn key F5 added to " + f.getAbsolutePath());
        } catch (IOException e) {
            Log.w("Mewgenics", "endTurnKey " + f + ": " + e);
        }
    }

    /** Android's locale for a game language code. */
    static Locale locale(String code) { return Locale.forLanguageTag("sp".equals(code) ? "es" : code); }

    static String name(String code) {
        for (int i = 0; i < CODES.length; i++) if (CODES[i].equals(code)) return NAMES[i];
        return code;
    }

    /** One char per byte so whatever the game wrote comes back unchanged. */
    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.ISO_8859_1);
    }
}
