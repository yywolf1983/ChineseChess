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
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import Info.SavedGame;

/**
 * 对局存档抽屉：异步 + 原子写入、损坏自愈、按模式分档。
 *
 * <p>写一致性由三层保证：
 * <ul>
 *   <li><b>代号（generation）</b>：{@link #clear} 时递增，已排队但尚未落盘的旧快照在写入前被丢弃，
 *       解决「清档后异步写把旧对局写回」的竞态；</li>
 *   <li><b>提交序号（seq）</b>：每次提交分配递增序号，只允许更高序号的快照落盘，
 *       避免异步旧快照覆盖 onPause 的同步新快照；</li>
 *   <li><b>写锁 + 丢写窗口修复</b>：所有落盘在 {@link #WRITE_LOCK} 内串行；写线程退出前二次确认
 *       {@link #PENDING}，释放标记后再兜底重启，确保最后一次提交一定被写出。</li>
 * </ul>
 *
 * <p>其余边界：单档上限 {@link #MAX_SAVE_BYTES}（超限视为损坏直接清理），
 * 存档有效期 {@link #MAX_AGE_MS}（避免数天前的残局被恢复），
 * rename 失败时用 {@code .bak} 回滚而不是先删除旧档。</p>
 */
public final class GameSaver {
    private static final String DIR_NAME = "save";
    private static final String TAG = "GameSaver";

    /** 单个存档体积上限：正常 200 手约 40–80KB，超过 2MB 视为损坏 */
    private static final long MAX_SAVE_BYTES = 2L * 1024 * 1024;
    /** 存档有效期：超过 7 天的残局不再恢复 */
    private static final long MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000;

    public static final int MODE_PVM = SavedGame.MODE_PVM;
    public static final int MODE_PVP = SavedGame.MODE_PVP;

    private static volatile boolean enabled = true;
    private static volatile Context appContext;
    private static volatile ExecutorService executor;

    private static final AtomicBoolean WRITING = new AtomicBoolean(false);
    private static final AtomicReference<Pending> PENDING = new AtomicReference<>();
    /** 清档代号：clear 时递增，过期快照在落盘前被丢弃 */
    private static final AtomicLong GENERATION = new AtomicLong(0);
    /** 提交序号：保证同步写与异步写按提交顺序落盘 */
    private static final AtomicLong SEQ = new AtomicLong(0);
    /** 已成功落盘的最大序号 */
    private static final AtomicLong WRITTEN_SEQ = new AtomicLong(0);

    /** 所有写盘串行化：避免「落子的异步写」与「onPause 的同步写」同时操作同一个 .tmp 文件 */
    private static final Object WRITE_LOCK = new Object();

    private static final class Pending {
        final int mode;
        final SavedGame game;
        final long generation;
        final long seq;

        Pending(int mode, SavedGame game, long generation, long seq) {
            this.mode = mode;
            this.game = game;
            this.generation = generation;
            this.seq = seq;
        }
    }

    private GameSaver() {
    }

    public static void init(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        if (executor == null) {
            synchronized (GameSaver.class) {
                if (executor == null) {
                    executor = Executors.newSingleThreadExecutor(r -> {
                        Thread t = new Thread(r, "game-saver");
                        t.setDaemon(true);
                        return t;
                    });
                }
            }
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
        Context ctx = appContext;
        if (ctx == null) return null;
        File dir = new File(ctx.getFilesDir(), DIR_NAME);
        if (!dir.exists() && !dir.mkdirs()) {
            LogUtils.w(TAG, "创建存档目录失败: " + dir.getAbsolutePath());
        }
        return dir;
    }

    private static File fileFor(int mode) {
        File dir = saveDir();
        if (dir == null) return null;
        return new File(dir, mode == MODE_PVP ? "pvp.bin" : "pvm.bin");
    }

    /** 异步保存：连续调用会合并为最后一次快照 */
    public static void saveAsync(int mode, SavedGame game) {
        if (!enabled || game == null || appContext == null) return;
        ExecutorService ex = executor;
        if (ex == null) return;
        PENDING.set(new Pending(mode, game, GENERATION.get(), SEQ.incrementAndGet()));
        if (!WRITING.compareAndSet(false, true)) {
            return; // 已有写线程在跑，它会取到最新的 pending
        }
        try {
            ex.execute(GameSaver::drain);
        } catch (Throwable t) {
            // 线程池已关闭等极端情况：释放标记，避免后续写入被永久阻塞
            WRITING.set(false);
            LogUtils.w(TAG, "提交异步写任务失败: " + t.getMessage());
        }
    }

    /** 同步保存：仅用于 onPause 等可能被系统杀掉的时机；返回是否真正落盘 */
    public static boolean saveSync(int mode, SavedGame game) {
        if (!enabled || game == null || appContext == null) return false;
        // 同步写也分配序号：排队中的旧快照不会覆盖它
        Pending p = new Pending(mode, game, GENERATION.get(), SEQ.incrementAndGet());
        return writeIfFresh(p);
    }

    /**
     * 写线程主体：把 PENDING 里的快照全部写掉。
     *
     * <p>退出前与释放 WRITING 之后各确认一次 PENDING，覆盖「set 与 getAndSet 交错」以及
     * 「释放标记瞬间又有新提交」两个窗口，避免最后一次落子丢失。</p>
     */
    private static void drain() {
        try {
            while (true) {
                Pending p = PENDING.getAndSet(null);
                if (p == null) {
                    if (PENDING.get() != null) continue; // 与 saveAsync 的 set 竞态
                    break;
                }
                writeIfFresh(p);
            }
        } finally {
            WRITING.set(false);
            if (PENDING.get() != null && WRITING.compareAndSet(false, true)) {
                ExecutorService ex = executor;
                if (ex != null) {
                    try {
                        ex.execute(GameSaver::drain);
                    } catch (Throwable t) {
                        WRITING.set(false);
                    }
                } else {
                    WRITING.set(false);
                }
            }
        }
    }

    /** 只写「代号未过期且序号更新」的快照；返回是否真正落盘 */
    private static boolean writeIfFresh(Pending p) {
        if (p == null || p.game == null) return false;
        if (p.generation != GENERATION.get()) {
            // 清档发生在提交之后：这份快照属于上一局，丢弃，不能把旧对局写回来
            return false;
        }
        if (p.seq <= WRITTEN_SEQ.get()) {
            // 已有更新的快照落盘（例如 onPause 的同步写），旧快照不再覆盖
            return false;
        }
        File file = fileFor(p.mode);
        if (file == null) return false;
        try {
            atomicWrite(file, p.game);
            WRITTEN_SEQ.set(p.seq);
            LogUtils.d(TAG, "存档已写入: mode=" + p.mode + ", steps="
                    + (p.game.steps == null ? 0 : p.game.steps.size()));
            return true;
        } catch (Throwable t) {
            LogUtils.w(TAG, "写入存档失败: " + t.getMessage());
            return false;
        }
    }

    /** 读取并存档校验；不可用时自动删档并返回 null */
    public static SavedGame load(int mode) {
        if (!enabled || appContext == null) return null;
        File file = fileFor(mode);
        if (file == null || !file.exists()) return null;
        long length = file.length();
        if (length <= 0 || length > MAX_SAVE_BYTES) {
            LogUtils.w(TAG, "存档体积异常(" + length + "B)，已清理");
            clear(mode);
            return null;
        }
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
            if (game.savedAt > 0 && System.currentTimeMillis() - game.savedAt > MAX_AGE_MS) {
                LogUtils.i(TAG, "存档已过期（保存于 " + game.savedAt + "），已清理");
                clear(mode);
                return null;
            }
            // 读档成功：以当前进度重新开始序号，避免与上一进程的序号比较出错
            WRITTEN_SEQ.set(0);
            return game;
        } catch (Throwable t) {
            // 损坏、版本不兼容、EOF、OOM 全兜住：不能因为存档问题影响启动
            LogUtils.w(TAG, "读取存档失败，已清理: " + t.getMessage());
            clear(mode);
            return null;
        }
    }

    /** 清档：新局、终局、加载棋谱时调用。会作废所有已排队但未落盘的旧快照 */
    public static void clear(int mode) {
        if (!enabled || appContext == null) return;
        synchronized (WRITE_LOCK) {
            // 先作废旧快照，再删文件：否则删完文件后旧快照可能被写回
            GENERATION.incrementAndGet();
            PENDING.set(null);
            File f = fileFor(mode);
            if (f == null) return;
            deleteQuietly(f);
            deleteQuietly(new File(f.getParentFile(), f.getName() + ".tmp"));
            deleteQuietly(new File(f.getParentFile(), f.getName() + ".bak"));
        }
    }

    private static void deleteQuietly(File file) {
        if (file == null || !file.exists()) return;
        try {
            if (!file.delete()) {
                LogUtils.w(TAG, "删除失败: " + file.getAbsolutePath());
            }
        } catch (Throwable t) {
            LogUtils.w(TAG, "删除异常: " + t.getMessage());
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
                // 部分 ROM 上 rename 覆盖已存在文件会失败：先把旧档改名为 .bak，
                // 再尝试改名；两次都失败时回滚旧档，绝不先删除唯一副本。
                File bak = new File(dir, target.getName() + ".bak");
                deleteQuietly(bak);
                if (target.exists() && !target.renameTo(bak)) {
                    throw new IOException("备份旧存档失败: " + target);
                }
                if (!tmp.renameTo(target)) {
                    if (bak.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        bak.renameTo(target);
                    }
                    throw new IOException("rename failed: " + tmp + " -> " + target);
                }
                deleteQuietly(bak);
            }
        }
    }
}