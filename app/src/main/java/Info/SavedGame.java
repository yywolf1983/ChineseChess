package Info;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 对局存档（纯数据 DTO），用于「退出重进继续下棋」。
 *
 * <p>只保存恢复对局必需的数据，不保存任何 View / AI 线程 / MediaPlayer 引用：
 * 棋盘、轮次、最后一步高亮、步史（悔棋栈）、评分曲线、回合计时、模式与摆棋 FEN。
 * 恢复时由棋盘与步史重建 {@link ChessInfo} / {@link InfoSet}，
 * 避免直接序列化整棵对象树（{@code preInfo} 中每步的 positionHistory 会被重复复制，体积可达数 MB）。</p>
 */
public class SavedGame implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 文件魔数，用于区分本应用生成的存档 */
    public static final int MAGIC = 0x43485331; // "CHS1"
    /** 结构版本，结构变更时递增；与存档不一致则忽略 */
    public static final int VERSION = 1;
    /** 模式：人机/双机对局 */
    public static final int MODE_PVM = 1;
    /** 模式：双人对局 */
    public static final int MODE_PVP = 2;

    public int magic = MAGIC;
    public int version = VERSION;
    public int mode;
    public long savedAt;

    // ---- 当前局面（权威）----
    public int[][] board;
    public boolean redToMove;
    /** 1=进行中，2=终局（终局存档不会被恢复） */
    public int status = 1;
    public int winner;
    public int peaceRound;
    public int totalMoves;

    // ---- 最后一步高亮 ----
    public boolean hasLastMove;
    public int preX = -1;
    public int preY = -1;
    public int curX = -1;
    public int curY = -1;

    // ---- 评分曲线（顶层一份，step 内不重复）----
    public List<Integer> evalHistory = new ArrayList<>();

    // ---- 悔棋栈：每步只保存棋盘与轮次 ----
    public List<Step> steps = new ArrayList<>();

    public static class Step implements Serializable {
        private static final long serialVersionUID = 1L;
        public int[][] board;
        public boolean redToMove;

        public Step() {
        }

        public Step(int[][] board, boolean redToMove) {
            this.board = board;
            this.redToMove = redToMove;
        }
    }

    // ---- 运行态 ----
    /** 两方“本回合用时”（沿用 PvMActivity.redTime/blackTime 语义） */
    public long redTimeMs;
    public long blackTimeMs;
    /** 当前回合已用时长；恢复后从该值继续累加 */
    public long turnElapsedMs;

    /** PvM 的 gameMode（0 双人 / 1、2 人机 / 3 双机） */
    public int gameMode;
    /** PvP 的 type */
    public int pvpType;
    /** 摆棋自定义起始局面（FEN），非摆棋为 null */
    public String setupFen;
    public boolean forceVariation;

    public SavedGame() {
    }

    /** 结构/内容是否可用（不含“是否终局”的判断） */
    public boolean isValid() {
        if (magic != MAGIC || version != VERSION) return false;
        if (mode != MODE_PVM && mode != MODE_PVP) return false;
        return isBoardValid(board);
    }

    /** 是否值得恢复（必须仍在进行中） */
    public boolean isRestorable() {
        return isValid() && status == 1;
    }

    /**
     * 棋盘合法性：10×9、值域 0..14、红帅与黑将各恰好一枚。
     * 用于挡住损坏/半截存档，避免恢复出无法继续的棋局。
     */
    public static boolean isBoardValid(int[][] b) {
        if (b == null || b.length != 10) return false;
        int redKings = 0;
        int blackKings = 0;
        for (int y = 0; y < 10; y++) {
            if (b[y] == null || b[y].length != 9) return false;
            for (int x = 0; x < 9; x++) {
                int p = b[y][x];
                if (p < 0 || p > 14) return false;
                if (p == ChessPiece.RED_KING) redKings++;
                else if (p == ChessPiece.BLACK_KING) blackKings++;
            }
        }
        return redKings == 1 && blackKings == 1;
    }

    /** 深拷贝一个棋盘，避免存档持有活动棋盘引用 */
    public static int[][] copyBoard(int[][] src) {
        if (src == null) return null;
        int[][] dst = new int[10][9];
        for (int y = 0; y < 10; y++) {
            System.arraycopy(src[y], 0, dst[y], 0, 9);
        }
        return dst;
    }

    /** 把存档棋盘写入目标棋盘（10×9） */
    public static void copyInto(int[][] dst, int[][] src) {
        if (dst == null || src == null) return;
        for (int y = 0; y < 10 && y < src.length; y++) {
            if (src[y] == null) continue;
            System.arraycopy(src[y], 0, dst[y], 0, Math.min(9, src[y].length));
        }
    }

    // ==================== 重建（PvM / PvP 共用） ====================

    /**
     * 用存档重建可继续对局的 {@link ChessInfo}。
     *
     * <p>只依赖棋盘与步史，不反序列化旧的 ChessInfo 对象树。重建后：
     * positionHistory 按步史重算（而不是沿用初始局面残留），
     * 并保证当前局面至少计 1 次，避免三次重复判定提前或漏判。</p>
     *
     * @return 重建失败（棋盘非法）返回 null
     */
    public ChessInfo buildChessInfo(Setting setting) {
        if (!isBoardValid(board)) return null;
        ChessInfo info = new ChessInfo();
        copyInto(info.piece, board);
        info.IsRedGo = redToMove;
        info.setting = setting;
        info.IsSetupMode = false;
        // 清掉构造时按初始局面记录的哈希 / 攻子数 / 和棋计数，再按恢复后的棋盘重算
        info.resetDerivedState();
        info.peaceRound = Math.max(0, peaceRound);
        info.totalMoves = Math.max(0, totalMoves);
        info.status = status == 2 ? 2 : 1;
        info.winner = winner;
        if (hasLastMove) {
            info.prePos = new Pos(preX, preY);
            info.curPos = new Pos(curX, curY);
        }
        if (evalHistory != null && !evalHistory.isEmpty()) {
            info.evalHistory.clear();
            for (Integer v : evalHistory) {
                info.evalHistory.add(v == null ? 0 : v);
            }
            info.currentEvaluation = info.evalHistory.get(info.evalHistory.size() - 1);
        }
        rebuildPositionHistory(info);
        return info;
    }

    /**
     * positionHistory 重建：resetDerivedState() 只记录了「当前局面」一次，
     * 这里清空后按步史逐条累加，最后保证当前局面至少 1 次。
     */
    private void rebuildPositionHistory(ChessInfo info) {
        if (info.positionHistory == null) return;
        info.positionHistory.clear();
        if (steps != null) {
            for (Step s : steps) {
                if (s == null || !isBoardValid(s.board)) continue;
                addPositionCount(info, ChessInfo.positionHashOf(s.board, s.redToMove));
            }
        }
        String currentHash = ChessInfo.positionHashOf(info.piece, info.IsRedGo);
        Integer count = info.positionHistory.get(currentHash);
        if (count == null) {
            info.positionHistory.put(currentHash, 1);
        }
    }

    private static void addPositionCount(ChessInfo info, String hash) {
        Integer c = info.positionHistory.get(hash);
        info.positionHistory.put(hash, c == null ? 1 : c + 1);
    }

    /** 重建悔棋栈时，为最近多少步补全「前缀」派生状态；更早的步骤只保证棋盘与轮次正确 */
    private static final int PREFIX_REBUILD_STEPS = 40;

    /**
     * 用存档重建悔棋栈，最后一行是当前局面。
     *
     * <p>每步除了棋盘与轮次，还按「在栈中的位置」还原派生状态：
     * {@code totalMoves}（该步的总步数）、{@code peaceRound}（倒推）、
     * {@code evalHistory}（顶层曲线前缀）、{@code positionHistory}（最近 40 步按前缀重算）。
     *
     * <p>否则悔棋一次会把 {@code totalMoves=0}、空曲线与只含自身局面的计数写回活动棋局，
     * 导致回合数归零、三次重复/长将和棋判定失效。</p>
     */
    public InfoSet buildInfoSet(Setting setting, ChessInfo current) {
        InfoSet set = new InfoSet();
        boolean lastStepIsCurrent = false;
        if (steps != null && !steps.isEmpty()) {
            int n = steps.size();
            // 步史可能被截断到 200 手：用当前总步数反推首项对应的步数
            int baseMoves = Math.max(0, totalMoves - (n - 1));
            for (int i = 0; i < n; i++) {
                Step s = steps.get(i);
                if (s == null || !isBoardValid(s.board)) continue;
                try {
                    ChessInfo ci = new ChessInfo();
                    copyInto(ci.piece, s.board);
                    ci.IsRedGo = s.redToMove;
                    ci.setting = setting;
                    ci.IsSetupMode = false;
                    ci.resetDerivedState();

                    ci.totalMoves = baseMoves + i;
                    ci.peaceRound = Math.max(0, peaceRound - (n - 1 - i));
                    ci.evalHistory.clear();
                    if (evalHistory != null) {
                        int upto = Math.min(ci.totalMoves, evalHistory.size());
                        for (int k = 0; k < upto; k++) {
                            Integer v = evalHistory.get(k);
                            ci.evalHistory.add(v == null ? 0 : v);
                        }
                    }
                    ci.currentEvaluation = ci.evalHistory.isEmpty()
                            ? 0 : ci.evalHistory.get(ci.evalHistory.size() - 1);

                    // 最近若干步补全局面计数（前缀重算是 O(k²)，只对近段做，控制主线程成本）
                    if (i >= n - PREFIX_REBUILD_STEPS) {
                        ci.positionHistory.clear();
                        for (int k = 0; k <= i; k++) {
                            Step sk = steps.get(k);
                            if (sk == null || !isBoardValid(sk.board)) continue;
                            addPositionCount(ci, ChessInfo.positionHashOf(sk.board, sk.redToMove));
                        }
                    }
                    set.pushInfo(ci);
                } catch (Throwable ignored) {
                    // 单步重建失败不影响整体恢复
                }
            }
            Step last = steps.get(n - 1);
            // 步史最后一项通常就是当前局面（快照取自 preInfo 栈顶）：
            // 此时不能再 push 一份相同局面，否则悔棋一次只是退到自己的副本（看起来没变化）
            lastStepIsCurrent = last != null && last.redToMove == redToMove
                    && sameBoard(last.board, board);
        }
        if (current != null && !lastStepIsCurrent) {
            try {
                set.pushInfo(current);
            } catch (Throwable ignored) {
                // ignore
            }
        }
        return set;
    }

    private static boolean sameBoard(int[][] a, int[][] b) {
        if (a == null || b == null || a.length != 10 || b.length != 10) return false;
        for (int y = 0; y < 10; y++) {
            if (a[y] == null || b[y] == null) return false;
            for (int x = 0; x < 9; x++) {
                if (a[y][x] != b[y][x]) return false;
            }
        }
        return true;
    }
}