package Utils;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import Info.SavedGame;

/**
 * 对局存档抽屉：异步 + 原子写入、损坏自愈、按模式分档。
 *
 * <p>设计要点：
 * <ul>
 *   <li>写盘永远不在主线程（{@link #saveAsync}），仅 {@code onPause} 这种“可能被杀”的时机用
 *       {@link #saveSync} 保证落盘；</li>
 *   <li>原子替换：先写 {@code *.tmp} 再 {@code fd.sync()} 后 rename，进程被杀不会留下半截存档；</li>
 *   <li>请求合并：连续落子只保留最后一次快照，避免写放大；</li>
 *   <li>任何异常只记日志，绝不影响对局本身；{@link #setEnabled(boolean)} 可整体关闭。</li>
 * </ul>
 */
public final class GameSaver {
    private static final String DIR_NAME = "save";
    private static final String TAG = "GameSaver";

    public static final int MODE_PVM = SavedGame.MODE_PVM;
    public static final int MODE_PVP = SavedGame.MODE_PVP;

    private static volatile boolean enabled = true;
    private static Context appContext;
    private static ExecutorService executor;

    private static final AtomicBoolean WRITING = new AtomicBoolean(false);
    private static final AtomicReference<Pending> PENDING = new AtomicReference<>();
    /** 所有写盘串行化：避免「落子的异步写」与「onPause 的同步写」同时操作同一个 .tmp 文件 */
    private static final Object WRITE_LOCK = new Object();

    private static final class Pending {
        final int mode;
        final SavedGame game;

        Pending(int mode, SavedGame game) {
            this.mode = mode;
            this.game = game;
        }
    }

    private GameSaver() {
    }

    public static void init(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        if (executor == null) {
            executor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "game-saver");
                t.setDaemon(true);
                return t;
            });
        }
    }

    /** 紧急开关：关闭后不再读写存档（便于出问题时一键降级） */
    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    private static File saveDir() {
        File dir = new File(appContext.getFilesDir(), DIR_NAME);
        if (!dir.exists() && !dir.mkdirs()) {
            LogUtils.w(TAG, "创建存档目录失败: " + dir.getAbsolutePath());
        }
        return dir;
    }

    private static File fileFor(int mode) {
        return new File(saveDir(), mode == MODE_PVP ? "pvp.bin" : "pvm.bin");
    }

    /** 异步保存：连续调用会合并为最后一次快照 */
    public static void saveAsync(int mode, SavedGame game) {
        if (!enabled || game == null || appContext == null) return;
        PENDING.set(new Pending(mode, game));
        if (!WRITING.compareAndSet(false, true)) {
            return; // 已有写线程在跑，它会取到最新的 pending
        }
        executor.execute(() -> {
            try {
                while (true) {
                    Pending p = PENDING.getAndSet(null);
                    if (p == null) break;
                    try {
                        atomicWrite(fileFor(p.mode), p.game);
                        LogUtils.d(TAG, "存档已写入: mode=" + p.mode + ", steps=" + p.game.steps.size());
                    } catch (Throwable t) {
                        LogUtils.w(TAG, "写入存档失败: " + t.getMessage());
                    }
                }
            } finally {
                WRITING.set(false);
            }
        });
    }

    /** 同步保存：仅用于 onPause 等可能被系统杀掉的时机 */
    public static boolean saveSync(int mode, SavedGame game) {
        if (!enabled || game == null || appContext == null) return false;
        try {
            atomicWrite(fileFor(mode), game);
            return true;
        } catch (Throwable t) {
            LogUtils.w(TAG, "同步写入存档失败: " + t.getMessage());
            return false;
        }
    }

    /** 读取并存档校验；不可用时自动删档并返回 null */
    public static SavedGame load(int mode) {
        if (!enabled || appContext == null) return null;
        File file = fileFor(mode);
        if (!file.exists() || file.length() <= 0) return null;
        try (ObjectInputStream in = new ObjectInputStream(
                new BufferedInputStream(new FileInputStream(file)))) {
            Object o = in.readObject();
            if (!(o instanceof SavedGame)) {
                LogUtils.w(TAG, "存档类型不符，已清理");
                clear(mode);
                return null;
            }
            SavedGame game = (SavedGame) o;
            if (!game.isRestorable() || game.mode != mode) {
                LogUtils.w(TAG, "存档不可恢复（version/board/status/mode 校验失败），已清理");
                clear(mode);
                return null;
            }
            return game;
        } catch (Throwable t) {
            // 损坏、版本不兼容、EOF、OOM 全兜住：不能因为存档问题影响启动
            LogUtils.w(TAG, "读取存档失败，已清理: " + t.getMessage());
            clear(mode);
            return null;
        }
    }

    /** 清档：新局、终局、加载棋谱时调用 */
    public static void clear(int mode) {
        if (appContext == null) return;
        try {
            File f = fileFor(mode);
            if (f.exists() && !f.delete()) {
                LogUtils.w(TAG, "删除存档失败: " + f.getAbsolutePath());
            }
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            if (tmp.exists()) tmp.delete();
        } catch (Throwable t) {
            LogUtils.w(TAG, "清理存档异常: " + t.getMessage());
        }
    }

    /** 等待异步写盘完成（最多 timeoutMs），用于退出前兜底 */
    public static void flush(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0, timeoutMs);
        while (WRITING.get() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void atomicWrite(File target, SavedGame game) throws IOException {
        // 异步写与 onPause 同步写可能同时发生，必须串行化，否则两个流写同一个 .tmp 会互相截断
        synchronized (WRITE_LOCK) {
            File dir = target.getParentFile();
            if (dir != null && !dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File tmp = new File(dir, target.getName() + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                ObjectOutputStream oos = new ObjectOutputStream(fos);
                oos.writeObject(game);
                oos.flush();
                fos.getFD().sync(); // 落盘后再 rename，避免掉电/被杀留下半截文件
            }
            if (!tmp.renameTo(target)) {
                // 部分 ROM 上 rename 覆盖已存在文件会失败，退化为“先删后改名”
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                if (!tmp.renameTo(target)) {
                    throw new IOException("rename failed: " + tmp + " -> " + target);
                }
            }
        }
    }
}