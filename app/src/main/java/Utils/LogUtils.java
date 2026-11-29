package Utils;

import android.content.Context;
import android.util.Log;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * 统一日志工具。
 *
 * <p>文件日志采用「进程内单写者 + 缓冲 + 大小轮转」：
 * 不再为每一行日志打开/关闭一次文件（原实现每行 open/close，属于典型写放大，
 * 且在主线程日志路径上会直接拖慢 UI）。所有写入在 {@link #LOCK} 上串行，
 * 复用同一个 {@link SimpleDateFormat}，单文件超过 {@link #MAX_LOG_BYTES} 后轮转为 .1。</p>
 */
public class LogUtils {
    // 日志标签
    public static final String TAG = "ChineseChess";

    /** 单个日志文件上限 2MB，超过后轮转 */
    private static final long MAX_LOG_BYTES = 2L * 1024 * 1024;
    /** 轮转保留的历史文件数（.1 ~ .3） */
    private static final int MAX_ROTATED_FILES = 3;

    private static final Object LOCK = new Object();

    // 日志文件路径
    private static String logFilePath;

    // 日志文件是否启用
    private static boolean logFileEnabled = true;

    // 复用的写入器与格式化器，只在 LOCK 内访问
    private static BufferedWriter writer;
    private static String writerPath;
    private static long writtenBytes;
    private static final SimpleDateFormat TIME_FORMAT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");

    // 初始化日志工具
    public static void init(Context context) {
        if (context != null) {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) {
                // 外部存储不可用时退回内部私有目录，避免日志系统整体失效
                dir = context.getFilesDir();
            }
            File logDir = new File(dir, "logs");
            if (!logDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                logDir.mkdirs();
            }
            String timeStamp = new SimpleDateFormat("yyyyMMdd").format(new Date());
            String newPath = logDir.getAbsolutePath() + File.separator + "chess_log_" + timeStamp + ".txt";

            synchronized (LOCK) {
                if (!newPath.equals(logFilePath)) {
                    closeWriterLocked();
                    logFilePath = newPath;
                    writtenBytes = 0;
                }
            }

            // 记录初始化信息
            i("LogUtils", "Log system initialized, log file: " + newPath);
        }
    }

    // 启用或禁用日志文件
    public static void setLogFileEnabled(boolean enabled) {
        logFileEnabled = enabled;
        i("LogUtils", "Log file enabled: " + enabled);
    }

    // 获取日志文件路径
    public static String getLogFilePath() {
        return logFilePath;
    }

    // VERBOSE级别的日志
    public static void v(String tag, String message) {
        Log.v(TAG, "[" + tag + "] " + message);
        writeToFile("VERBOSE", tag, message);
    }

    // DEBUG级别的日志
    public static void d(String tag, String message) {
        Log.d(TAG, "[" + tag + "] " + message);
        writeToFile("DEBUG", tag, message);
    }

    // INFO级别的日志
    public static void i(String tag, String message) {
        Log.i(TAG, "[" + tag + "] " + message);
        writeToFile("INFO", tag, message);
    }

    // WARN级别的日志
    public static void w(String tag, String message) {
        Log.w(TAG, "[" + tag + "] " + message);
        writeToFile("WARN", tag, message);
    }

    // ERROR级别的日志
    public static void e(String tag, String message) {
        Log.e(TAG, "[" + tag + "] " + message);
        writeToFile("ERROR", tag, message);
    }

    // ERROR级别的日志，带异常
    public static void e(String tag, String message, Throwable throwable) {
        Log.e(TAG, "[" + tag + "] " + message, throwable);
        String fullMessage = message + "\n" + Log.getStackTraceString(throwable);
        writeToFile("ERROR", tag, fullMessage);
    }

    // 写入日志到文件（单写者、缓冲、轮转）
    private static void writeToFile(String level, String tag, String message) {
        if (!logFileEnabled) {
            return;
        }
        synchronized (LOCK) {
            if (logFilePath == null) {
                return;
            }
            try {
                if (writer == null || !logFilePath.equals(writerPath)) {
                    openWriterLocked();
                }
                if (writer == null) {
                    return;
                }
                String timeStamp = TIME_FORMAT.format(new Date());
                String logLine = timeStamp + " [" + level + "] [" + tag + "] " + message + "\n";
                writer.write(logLine);
                // 逐行 flush：保证崩溃现场不丢最后几行，成本仅为一次 write 系统调用
                writer.flush();
                writtenBytes += logLine.length();

                if (writtenBytes >= MAX_LOG_BYTES) {
                    rotateLocked();
                }
            } catch (IOException e) {
                // 写文件失败不抛出，避免日志反过来影响业务
                closeWriterLocked();
                Log.e(TAG, "Error writing to log file: " + e.getMessage());
            }
        }
    }

    private static void openWriterLocked() {
        try {
            File logFile = new File(logFilePath);
            File parent = logFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                writer = null;
                return;
            }
            writer = new BufferedWriter(new FileWriter(logFile, true));
            writerPath = logFilePath;
            writtenBytes = logFile.length();
        } catch (IOException e) {
            writer = null;
            Log.e(TAG, "Error opening log file: " + e.getMessage());
        }
    }

    /** 大小达到上限时轮转：当前文件 → .1，旧 .1 → .2 …… 最多保留 MAX_ROTATED_FILES 个 */
    private static void rotateLocked() {
        closeWriterLocked();
        File current = new File(logFilePath);
        if (!current.exists()) {
            writtenBytes = 0;
            return;
        }
        // 删除最旧的一个
        File oldest = new File(logFilePath + "." + MAX_ROTATED_FILES);
        if (oldest.exists()) {
            //noinspection ResultOfMethodCallIgnored
            oldest.delete();
        }
        for (int i = MAX_ROTATED_FILES - 1; i >= 1; i--) {
            File from = new File(logFilePath + "." + i);
            File to = new File(logFilePath + "." + (i + 1));
            if (from.exists()) {
                //noinspection ResultOfMethodCallIgnored
                from.renameTo(to);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        current.renameTo(new File(logFilePath + ".1"));
        writtenBytes = 0;
        openWriterLocked();
    }

    private static void closeWriterLocked() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // 关闭失败无补救手段，忽略
            }
            writer = null;
        }
        writerPath = null;
    }

    // 清除日志文件
    public static void clearLogFile() {
        synchronized (LOCK) {
            if (logFilePath == null) {
                return;
            }
            closeWriterLocked();
            File logFile = new File(logFilePath);
            if (logFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                logFile.delete();
            }
            writtenBytes = 0;
        }
        i("LogUtils", "Log file cleared");
    }

    // 获取日志文件大小
    public static long getLogFileSize() {
        if (logFilePath != null) {
            File logFile = new File(logFilePath);
            if (logFile.exists()) {
                long size = logFile.length();
                i("LogUtils", "Log file size: " + size + " bytes");
                return size;
            }
        }
        return 0;
    }

    // 记录AI移动详细信息
    public static void logAIMove(String tag, String message, String fen, String move) {
        String fullMessage = message + " | FEN: " + fen + " | Move: " + move;
        d(tag, fullMessage);
    }

    // 记录棋盘状态
    public static void logBoardState(String tag, int[][] board) {
        StringBuilder sb = new StringBuilder();
        sb.append("Board state:\n");
        for (int y = 9; y >= 0; y--) {
            for (int x = 0; x < 9; x++) {
                sb.append(String.format("%3d", board[y][x]));
            }
            sb.append("\n");
        }
        d(tag, sb.toString());
    }
}