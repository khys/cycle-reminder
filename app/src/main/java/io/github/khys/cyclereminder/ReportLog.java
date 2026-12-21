package io.github.khys.cyclereminder;

import android.Manifest;
import android.app.AlarmManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** On-device event/crash log plus the report text sent via ReportSender.
 * 機微データの除外: 本文にはタスク名・同期ファイル名・同期ファイルの
 * 中身を含めない (件数・状態・エラー分類のみ)。イベントログにも
 * タスク名を書かないこと。送信は「レポートを送信」ボタンと、
 * 未送信クラッシュ記録の次回起動時自動送信のみ。 */
public final class ReportLog {
    private static final String EVENTS = "events.log";
    private static final String CRASH = "crash.log";
    private static final String PENDING = "pending-report.txt";
    private static final String STATE_PREFS = "report_state";
    private static final int MAX_EVENT_LINES = 200;
    private static final int MAX_CRASH_CHARS = 32 * 1024;

    private ReportLog() {}

    private static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN)
                .format(new Date());
    }

    public static synchronized void log(Context ctx, String event) {
        try {
            String text = read(ctx, EVENTS) + stamp() + " " + event + "\n";
            String[] lines = text.split("\n");
            if (lines.length > MAX_EVENT_LINES) {
                StringBuilder sb = new StringBuilder();
                for (int i = lines.length - MAX_EVENT_LINES; i < lines.length; i++) {
                    sb.append(lines[i]).append('\n');
                }
                text = sb.toString();
            }
            write(ctx, EVENTS, text);
        } catch (Exception ignored) {
            // Logging must never break the app.
        }
    }

    public static synchronized void recordCrash(Context ctx, Thread thread,
                                                Throwable error) {
        try {
            StringWriter sw = new StringWriter();
            error.printStackTrace(new PrintWriter(sw));
            String text = read(ctx, CRASH)
                    + "---- " + stamp() + " thread=" + thread.getName() + "\n"
                    + sw + "\n";
            if (text.length() > MAX_CRASH_CHARS) {
                text = text.substring(text.length() - MAX_CRASH_CHARS);
            }
            write(ctx, CRASH, text);
            state(ctx).edit().putBoolean("crashUnsent", true).apply();
        } catch (Exception ignored) {
        }
    }

    // ---- 送信状態 (診断カード表示・再送・クラッシュ自動送信用) ----

    private static SharedPreferences state(Context ctx) {
        return ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
    }

    /** 未送信のクラッシュ記録があるか。既存インストールで crash.log
     * だけある場合も未送信として扱う (初回だけ prefs が無い)。 */
    public static boolean hasUnsentCrash(Context ctx) {
        SharedPreferences sp = state(ctx);
        if (sp.contains("crashUnsent")) return sp.getBoolean("crashUnsent", false);
        return !read(ctx, CRASH).isEmpty();
    }

    /** 送信結果を記録する。成功時は未送信クラッシュと再送待ちを消す
     * (本文にクラッシュ記録が含まれるため)。失敗時は同じ本文を
     * 再送待ちとして保存する。 */
    public static synchronized void recordSendResult(Context ctx, boolean ok,
                                                     String message,
                                                     String kind, String body) {
        SharedPreferences.Editor e = state(ctx).edit()
                .putLong("lastSendAt", System.currentTimeMillis())
                .putBoolean("lastSendOk", ok)
                .putString("lastSendMessage", message == null ? "" : message);
        if (ok) {
            e.putBoolean("crashUnsent", false).remove("pendingKind");
            try {
                new File(ctx.getFilesDir(), PENDING).delete();
            } catch (Exception ignored) {
            }
        } else {
            e.putString("pendingKind", kind);
            try {
                write(ctx, PENDING, body == null ? "" : body);
            } catch (Exception ignored) {
            }
        }
        e.apply();
    }

    public static long lastSendAt(Context ctx) {
        return state(ctx).getLong("lastSendAt", 0);
    }

    public static boolean lastSendOk(Context ctx) {
        return state(ctx).getBoolean("lastSendOk", false);
    }

    public static String lastSendMessage(Context ctx) {
        return state(ctx).getString("lastSendMessage", "");
    }

    /** 再送待ちの本文。無ければ null。 */
    public static String pendingBody(Context ctx) {
        String body = read(ctx, PENDING);
        return body.isEmpty() ? null : body;
    }

    public static String pendingKind(Context ctx) {
        String kind = state(ctx).getString("pendingKind", null);
        return kind == null || kind.isEmpty() ? "manual" : kind;
    }

    private static String read(Context ctx, String name) {
        File f = new File(ctx.getFilesDir(), name);
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 256 * 1024)];
            int n = in.read(buf);
            return n <= 0 ? "" : new String(buf, 0, n, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void write(Context ctx, String name, String text)
            throws Exception {
        try (FileOutputStream out =
                     new FileOutputStream(new File(ctx.getFilesDir(), name))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static String buildReport(Context ctx, CycleLogic.Data data,
                                     String lastSyncLine) {
        StringBuilder sb = new StringBuilder();
        sb.append("周期リマインダー レポート\n");
        // 機微データ除外の明記: タスク名・同期ファイル名/中身は含めない。
        sb.append("note: task names and sync file name/contents are not included\n");
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            long code = Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
            sb.append("version: ").append(pi.versionName)
              .append(" (").append(code).append(")\n");
        } catch (Exception ignored) {
        }
        sb.append("package: ").append(ctx.getPackageName()).append('\n');
        sb.append("device: ").append(Build.MANUFACTURER).append(' ')
          .append(Build.MODEL).append('\n');
        sb.append("android: ").append(Build.VERSION.RELEASE)
          .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        if (data != null) {
            int records = 0;
            for (CycleLogic.TaskData t : data.tasks) {
                records += t.completions.size();
            }
            sb.append("tasks: ").append(data.tasks.size())
              .append(" completions: ").append(records).append('\n');
        }
        sb.append("sync: ").append(lastSyncLine).append('\n');
        boolean notif = Build.VERSION.SDK_INT < 33
                || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
        boolean exact = true;
        if (Build.VERSION.SDK_INT >= 31) {
            AlarmManager am = (AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            exact = am != null && am.canScheduleExactAlarms();
        }
        sb.append("permissions: notifications=").append(notif)
          .append(" exactAlarm=").append(exact).append('\n');
        String crash = read(ctx, CRASH);
        sb.append("\n[crash]\n").append(crash.isEmpty() ? "(none)\n" : crash);
        String events = read(ctx, EVENTS);
        sb.append("\n[events]\n").append(events.isEmpty() ? "(none)\n" : events);
        return sb.toString();
    }
}
