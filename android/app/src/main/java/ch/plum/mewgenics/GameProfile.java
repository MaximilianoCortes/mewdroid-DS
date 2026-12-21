package ch.plum.mewgenics;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.io.IOException;

/**
 * Branch and data-profile manager (default stable vs beta 1.2.x).
 *
 * Isolates game files, saves/settings, second-screen panel assets, and
 * SHA-256-indexed JIT caches so switching between Default and Beta never
 * corrupts saves or wipes another build's translated ARM64 code.
 */
public final class GameProfile {
    public static final String BRANCH_DEFAULT = "default";
    public static final String BRANCH_BETA = "beta";
    public static final String PREF_BRANCH = "game_branch";

    private static final String PREF_SHA_KEY = "exe_sha_key_";
    private static final String PREF_SHA_VAL = "exe_sha_val_";

    private GameProfile() { }

    public static String activeBranch(Context ctx) {
        String b = ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE)
                .getString(PREF_BRANCH, BRANCH_DEFAULT);
        return BRANCH_BETA.equals(b) ? BRANCH_BETA : BRANCH_DEFAULT;
    }

    public static boolean isBetaBranch(Context ctx) {
        return BRANCH_BETA.equals(activeBranch(ctx));
    }

    public static void setBranch(Context ctx, String branch) {
        String norm = BRANCH_BETA.equals(branch) ? BRANCH_BETA : BRANCH_DEFAULT;
        ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE)
                .edit().putString(PREF_BRANCH, norm).apply();
    }

    public static File importDir(Context ctx) {
        return new File(ctx.getExternalFilesDir(null), isBetaBranch(ctx) ? "game_beta" : "game");
    }

    public static File gameDir(Context ctx) {
        File imp = importDir(ctx);
        if (isBetaBranch(ctx)) return imp;
        if (GameImporter.installed(imp)) return imp;
        File obb = ctx.getObbDir();
        if (obb != null && GameImporter.installed(obb)) return obb;
        return imp;
    }

    public static File userDir(Context ctx) {
        return new File(ctx.getExternalFilesDir(null), isBetaBranch(ctx) ? "user_beta" : "user");
    }

    public static File panelDir(Context ctx) {
        return new File(ctx.getExternalFilesDir(null), isBetaBranch(ctx) ? "panel_beta" : "panel");
    }

    /**
     * SHA-256 of Mewgenics.exe for the active branch, memoized in SharedPreferences by
     * (absolutePath, length, lastModified) so UI checks stay instant.
     */
    public static String exeSha256(Context ctx) {
        File exe = new File(gameDir(ctx), "Mewgenics.exe");
        if (!exe.isFile()) return "";
        String branch = activeBranch(ctx);
        String sig = exe.getAbsolutePath() + "|" + exe.length() + "|" + exe.lastModified();
        SharedPreferences p = ctx.getSharedPreferences(Launcher.PREFS, Context.MODE_PRIVATE);
        if (sig.equals(p.getString(PREF_SHA_KEY + branch, ""))) {
            String cached = p.getString(PREF_SHA_VAL + branch, "");
            if (cached.length() == 64) return cached;
        }
        try {
            String sha = GameImporter.sha256(exe);
            p.edit().putString(PREF_SHA_KEY + branch, sig).putString(PREF_SHA_VAL + branch, sha).apply();
            return sha;
        } catch (IOException e) {
            Log.w("Mewgenics", "exeSha256: " + e);
            return "";
        }
    }

    /** Per-executable SHA-256 JIT cache directory matching runtime/src/w64_jit.c. */
    public static File jitCacheDir(Context ctx) {
        File root = new File(userDir(ctx), "jit_cache");
        String sha = exeSha256(ctx);
        return sha.length() == 64 ? new File(root, sha) : root;
    }

    /** True if running the Beta branch OR a non-1.1.21239 executable (used to lock Cloud auto-push). */
    public static boolean isBetaOrCustomBuild(Context ctx) {
        if (isBetaBranch(ctx)) return true;
        String sha = exeSha256(ctx);
        return !sha.isEmpty() && !GameImporter.EXE_SHA256.equals(sha);
    }
}
