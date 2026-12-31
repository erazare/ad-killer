package dev.dgaf.autoblocker;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Tiny append-only log kept in the app's private files dir. Keith reads it in the
 *  main activity; it is the primary feedback channel for test reports. */
public final class LogStore {

    private static final String FILE_NAME = "adkiller.log";
    private static final int MAX_LINES = 400;
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);

    private LogStore() {}

    public static synchronized void log(Context ctx, String msg) {
        String line = FMT.format(new Date()) + "  " + msg;
        android.util.Log.i("AdKiller", msg);
        File f = new File(ctx.getFilesDir(), FILE_NAME);
        try (FileWriter w = new FileWriter(f, true)) {
            w.write(line);
            w.write("\n");
        } catch (IOException ignored) {
        }
        trim(ctx);
    }

    private static void trim(Context ctx) {
        File f = new File(ctx.getFilesDir(), FILE_NAME);
        List<String> lines = readAll(f);
        if (lines.size() > MAX_LINES) {
            try (FileWriter w = new FileWriter(f, false)) {
                for (String s : lines.subList(lines.size() - MAX_LINES, lines.size())) {
                    w.write(s);
                    w.write("\n");
                }
            } catch (IOException ignored) {
            }
        }
    }

    public static synchronized String read(Context ctx) {
        List<String> lines = readAll(new File(ctx.getFilesDir(), FILE_NAME));
        if (lines.isEmpty()) return "(no log entries yet)";
        StringBuilder sb = new StringBuilder();
        for (String s : lines) sb.append(s).append("\n");
        return sb.toString();
    }

    public static synchronized void clear(Context ctx) {
        File f = new File(ctx.getFilesDir(), FILE_NAME);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static List<String> readAll(File f) {
        List<String> out = new ArrayList<>();
        if (!f.exists()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String s;
            while ((s = r.readLine()) != null) out.add(s);
        } catch (IOException ignored) {
        }
        return out;
    }
}
