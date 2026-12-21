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

    /** The newest settings.txt, or where the game would create it. */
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

    static String get(File userDir, String key) {
        File f = file(userDir);
        if (!f.isFile()) return null;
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
        File f = file(userDir, steamId);
        try {
            String txt = f.isFile() ? read(f) : "";
            String eol = txt.contains("\r\n") ? "\r\n" : "\n";
            StringBuilder out = new StringBuilder();
            boolean found = false;
            for (String l : txt.split("\r?\n")) {
                if (l.isEmpty()) continue;
                if (l.startsWith(key + " ")) { l = key + " " + value; found = true; }
                out.append(l).append(eol);
            }
            if (!found) out.append(key).append(' ').append(value).append(eol);
            File dir = f.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
            File tmp = new File(dir, "settings.txt.tmp");
            Files.write(tmp.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            Log.w("Mewgenics", "settings.txt: " + e);
            return false;
        }
    }

    /** The game's language; before its first run, the device's if the game has it. */
    static String language(File userDir) {
        String v = get(userDir, LANGUAGE);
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
        if (get(userDir, LANGUAGE) == null) put(userDir, steamId, LANGUAGE, language(userDir));
        if (get(userDir, FRAME_CAP) == null) put(userDir, steamId, FRAME_CAP, frameCap);
        if (get(userDir, "prev_steam_language") == null) put(userDir, steamId, "prev_steam_language", "en");
    }

    /** "End turn" has no key in the game, and the second screen needs one: F5 (SDL scancode 62). Before the first run
     *  the lines do not exist yet; the game keeps the ones it finds and adds the rest. */
    static void endTurnKey(File userDir) {
        String pre = "zcontrolbinding_hendturn_", n = get(userDir, pre + "numbindings");
        if (n != null && !"0".equals(n)) return;
        boolean ok = put(userDir, pre + "0_buttonid", "62") && put(userDir, pre + "0_direction", "0")
                && put(userDir, pre + "0_type", "1") && put(userDir, pre + "numbindings", "1");
        Log.i("Mewgenics", ok ? "end turn key F5 added" : "end turn key not added");
    }

    /** Android's locale for a game language code. */
    static Locale locale(String code) { return Locale.forLanguageTag("sp".equals(code) ? "es" : code); }

    static String name(String code) {
        for (int i = 0; i < CODES.length; i++) if (CODES[i].equals(code)) return NAMES[i];
        return code;
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
