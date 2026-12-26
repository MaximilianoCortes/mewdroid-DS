package ch.plum.mewgenics;

import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Shared SAF log exporter for GitHub issue reports (zero storage permissions, no ADB).
 * Produces a single UTF-8 report containing the diagnostic header, full filtered runtime log
 * (with shutdown teardown spam collapsed), stderr/crash/stopdump excerpts, and recent logcat.
 */
final class LogExporter {
    private static final int EXPORT_MAIN_MAX_BYTES = 2 * 1024 * 1024;
    private static final int EXPORT_AUX_MAX_BYTES = 256 * 1024;
    private static final int COPY_TAIL_MAX_BYTES = 256 * 1024;

    private LogExporter() { }

    static Intent createExportIntent(String filePrefix) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TITLE, filePrefix + "-log-" + ts + ".txt");
        return i;
    }

    static String readFilteredTail(File f, int maxLines) {
        if (f == null || !f.isFile()) return "(no log yet)\n";
        String raw = readTailBytes(f, COPY_TAIL_MAX_BYTES);
        String filtered = collapseTeardownSpam(raw);
        String[] lines = filtered.split("\n");
        int start = Math.max(0, lines.length - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < lines.length; i++) sb.append(lines[i]).append('\n');
        return sb.toString();
    }

    static String buildFullExport(String header, File userDir, String primaryLogName) {
        return buildFullExport(header, userDir, primaryLogName, null, null);
    }

    static String buildFullExport(String header, File userDir, String primaryLogName, File cloudLog) {
        return buildFullExport(header, userDir, primaryLogName, cloudLog, null);
    }

    static String buildFullExport(String header, File userDir, String primaryLogName, File cloudLog, File cacheDir) {
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append(header);
        if (!header.endsWith("\n")) sb.append('\n');

        File primary = new File(userDir, primaryLogName);
        sb.append("\n=== Runtime Log (").append(primaryLogName).append(") ===\n");
        if (primary.isFile() && primary.length() > 0) {
            if (primary.length() > EXPORT_MAIN_MAX_BYTES) {
                sb.append("[truncated to last ").append(EXPORT_MAIN_MAX_BYTES / 1024)
                  .append(" KiB of ").append(primary.length() / 1024).append(" KiB]\n");
            }
            sb.append(collapseTeardownSpam(readTailBytes(primary, EXPORT_MAIN_MAX_BYTES)));
        } else {
            sb.append("(no runtime log yet)\n");
        }

        File stderr = new File(userDir, "stderr.log");
        if (stderr.isFile() && stderr.length() > 0) {
            sb.append("\n=== Stderr Log (stderr.log) ===\n");
            sb.append(collapseTeardownSpam(readTailBytes(stderr, EXPORT_AUX_MAX_BYTES)));
        }

        for (File aux : findAuxDiagFiles(userDir, primaryLogName)) {
            sb.append("\n=== Diagnostic File (").append(aux.getName()).append(") ===\n");
            sb.append(collapseTeardownSpam(readTailBytes(aux, 128 * 1024)));
        }

        sb.append("\n=== Local Saves Inventory ===\n");
        appendSavesInventory(sb, userDir, cacheDir);

        if (cloudLog != null && cloudLog.isFile() && cloudLog.length() > 0) {
            sb.append("\n=== Steam Cloud Sync Log ===\n");
            sb.append(readTailBytes(cloudLog, 64 * 1024));
        }

        String lc = captureRecentLogcat(200);
        if (lc != null && !lc.isEmpty()) {
            sb.append("\n=== Recent Logcat (last 200 lines) ===\n");
            sb.append(lc);
        }
        return sb.toString();
    }

    private static void appendSavesInventory(StringBuilder sb, File userDir, File cacheDir) {
        if (userDir == null) {
            sb.append("(no userDir)\n");
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        File mewBase = new File(userDir, "pref/Glaiel Games/Mewgenics");
        boolean foundAny = false;
        if (mewBase.isDirectory()) {
            File[] ids = mewBase.listFiles();
            if (ids != null) {
                Arrays.sort(ids, (a, b) -> a.getName().compareTo(b.getName()));
                for (File idDir : ids) {
                    if (!idDir.isDirectory()) continue;
                    File savesDir = new File(idDir, "saves");
                    File[] files = savesDir.isDirectory() ? savesDir.listFiles() : null;
                    if (files == null || files.length == 0) continue;
                    Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
                    for (File f : files) {
                        if (!f.isFile()) continue;
                        foundAny = true;
                        sb.append(idDir.getName()).append("/saves/").append(f.getName())
                          .append("  size=").append(f.length()).append(" B")
                          .append("  mtime=").append(fmt.format(new Date(f.lastModified())));
                        if (cacheDir != null && f.getName().toLowerCase(Locale.ROOT).endsWith(".sav") && f.length() >= 16) {
                            MewSave.SlotProgress p = MewSave.peekProgress(f, cacheDir);
                            if (p.parsed) {
                                sb.append("  day=").append(p.day).append(" cats=").append(p.cats);
                                if (p.isUnplayed(f.length())) sb.append(" [unplayed/empty]");
                            } else {
                                sb.append("  [unparsed]");
                            }
                        }
                        sb.append('\n');
                    }
                }
            }
        }
        if (!foundAny) sb.append("(no local save files found)\n");

        File bakDir = new File(userDir, "cloud_backups");
        File[] zips = bakDir.isDirectory() ? bakDir.listFiles() : null;
        if (zips != null && zips.length > 0) {
            Arrays.sort(zips, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            sb.append("Cloud backups:\n");
            for (File z : zips) {
                if (!z.isFile()) continue;
                sb.append("  ").append(z.getName()).append("  size=").append(z.length())
                  .append(" B  mtime=").append(fmt.format(new Date(z.lastModified()))).append('\n');
            }
        }
    }

    static long writeToUri(ContentResolver cr, Uri dst, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        OutputStream os = null;
        try {
            try { os = cr.openOutputStream(dst, "wt"); } catch (Exception ignored) { }
            if (os == null) os = cr.openOutputStream(dst);
            if (os == null) throw new IOException("Could not open destination document");
            os.write(bytes);
            os.flush();
            return bytes.length;
        } finally {
            if (os != null) try { os.close(); } catch (IOException ignored) { }
        }
    }

    private static List<File> findAuxDiagFiles(File userDir, String primaryLogName) {
        List<File> out = new ArrayList<>();
        if (userDir == null || !userDir.isDirectory()) return out;
        File[] files = userDir.listFiles();
        if (files == null) return out;
        Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        for (File f : files) {
            if (!f.isFile() || f.length() == 0) continue;
            String n = f.getName();
            if (n.equals(primaryLogName) || n.equals("stderr.log")) continue;
            String nl = n.toLowerCase(Locale.ROOT);
            boolean match = nl.startsWith("stopdump-")
                    || nl.equals("port-last-trap.txt")
                    || nl.startsWith("crash")
                    || (nl.endsWith(".log") && (nl.contains("dxvk") || nl.contains("driver") || nl.contains("trap")));
            if (match) {
                out.add(f);
                if (out.size() >= 4) break;
            }
        }
        return out;
    }

    private static String readTailBytes(File f, int maxBytes) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            int cap = (int) Math.min(len, (long) maxBytes);
            raf.seek(len - cap);
            byte[] buf = new byte[cap];
            raf.readFully(buf);
            String s = new String(buf, StandardCharsets.UTF_8);
            if (len > cap) {
                int nl = s.indexOf('\n');
                if (nl >= 0 && nl + 1 < s.length()) s = s.substring(nl + 1);
            }
            return s.endsWith("\n") ? s : s + "\n";
        } catch (Exception e) {
            return "(read error: " + e.getMessage() + ")\n";
        }
    }

    static String collapseTeardownSpam(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String[] lines = raw.split("\n");
        StringBuilder sb = new StringBuilder(raw.length());
        int spamRun = 0;
        for (String line : lines) {
            if (isTeardownSpamLine(line)) {
                spamRun++;
                if (spamRun <= 2) sb.append(line).append('\n');
            } else {
                if (spamRun > 2) {
                    sb.append("... [").append(spamRun - 2).append(" repeated teardown lines omitted] ...\n");
                }
                spamRun = 0;
                sb.append(line).append('\n');
            }
        }
        if (spamRun > 2) {
            sb.append("... [").append(spamRun - 2).append(" repeated teardown lines omitted] ...\n");
        }
        return sb.toString();
    }

    private static boolean isTeardownSpamLine(String line) {
        return line.contains("VirtualFree")
                || line.contains("DeleteCriticalSection")
                || line.contains("HeapFree")
                || line.contains("CloseHandle(")
                || line.contains("NtClose(");
    }

    private static String captureRecentLogcat(int maxLines) {
        Process p = null;
        try {
            p = new ProcessBuilder("logcat", "-d", "-t", String.valueOf(maxLines), "-v", "threadtime")
                    .redirectErrorStream(true)
                    .start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 64 * 1024) break;
                }
            }
            p.waitFor(2, TimeUnit.SECONDS);
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (p != null) p.destroy();
        }
    }
}
