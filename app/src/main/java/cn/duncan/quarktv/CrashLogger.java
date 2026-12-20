package cn.duncan.quarktv;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 后台崩溃/事件日志，只在应用私有目录写文件，电视界面完全不显示。
 *
 * 位置：/data/data/cn.duncan.quarktv/files/crash.log
 * 拉取：adb shell run-as cn.duncan.quarktv cat files/crash.log
 *   （或 adb shell cat /data/data/cn.duncan.quarktv/files/crash.log，需 root）
 *
 * 捕获未捕获异常（崩溃/闪退）写入堆栈；同时在关键生命周期和播放节点埋点，
 * 下次出问题时按时间线就能定位原因。日志写入失败绝不影响主流程。
 */
public final class CrashLogger {
    private static final String TAG = "KuaKuaTVLog";
    private static final String FILE_NAME = "crash.log";
    private static final int MAX_BYTES = 512 * 1024; // 单文件上限 512KB，超过截断保留最新

    private static File logFile;
    private static final Object LOCK = new Object();
    private static final SimpleDateFormat DF =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA);

    private CrashLogger() { }

    /** 在 Application/Activity 启动时调用一次，安装全局异常捕获 */
    public static void init(Context ctx) {
        try {
            logFile = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
            Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new CrashHandler(prev));
            log("=== APP START ===");
            log("device=" + Build.MODEL + " android=" + Build.VERSION.RELEASE
                    + " api=" + Build.VERSION.SDK_INT);
        } catch (Throwable ignored) {
            Log.e(TAG, "init failed", ignored);
        }
    }

    /** 记录一条事件日志（不显示到界面） */
    public static void log(String msg) {
        try {
            if (logFile == null) return;
            String line = DF.format(new Date()) + "  " + msg + "\n";
            synchronized (LOCK) {
                if (logFile.length() > MAX_BYTES) {
                    // 粗暴截断：保留后半段最新日志
                    java.io.RandomAccessFile raf = new java.io.RandomAccessFile(logFile, "rw");
                    try {
                        long keep = MAX_BYTES / 2;
                        raf.seek(logFile.length() - keep);
                        byte[] buf = new byte[(int) keep];
                        raf.readFully(buf);
                        raf.setLength(0);
                        raf.write(buf);
                    } finally {
                        raf.close();
                    }
                }
                FileWriter fw = new FileWriter(logFile, true);
                try { fw.write(line); } finally { fw.close(); }
            }
            Log.d(TAG, msg);
        } catch (Throwable ignored) {
            // 写日志失败绝不能影响应用
        }
    }

    /** 记录异常堆栈（非致命异常也调用它） */
    public static void logThrowable(String where, Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            pw.println(where);
            t.printStackTrace(pw);
            pw.flush();
            log(sw.toString());
        } catch (Throwable ignored) { }
    }

    private static final class CrashHandler implements Thread.UncaughtExceptionHandler {
        private final Thread.UncaughtExceptionHandler previous;

        CrashHandler(Thread.UncaughtExceptionHandler previous) {
            this.previous = previous;
        }

        @Override
        public void uncaughtException(Thread thread, Throwable ex) {
            try {
                StringWriter sw = new StringWriter();
                PrintWriter pw = new PrintWriter(sw);
                pw.println("=== FATAL CRASH ===");
                pw.println("thread=" + thread.getName());
                pw.println("device=" + Build.MODEL + " api=" + Build.VERSION.SDK_INT);
                ex.printStackTrace(pw);
                pw.flush();
                log(sw.toString());
            } catch (Throwable ignored) {
                // ignore
            }
            // 仍交给系统默认处理器，保证崩溃行为正常（该退就退）
            if (previous != null) {
                try { previous.uncaughtException(thread, ex); } catch (Throwable ignored) { }
            }
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(1);
        }
    }
}
