package top.nones.chessgame;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import Info.ChessInfo;
import Info.InfoSet;
import Info.SavedGame;

/**
 * 对局存档（{@link SavedGame}）的纯 JVM 单元测试。
 *
 * <p>覆盖：棋盘深拷贝与合法性校验、魔数/版本门禁、终局不恢复、
 * 重建 ChessInfo 的棋盘/轮次/计数、局面哈希计数不重复累加、
 * 重建悔棋栈的步数与当前局面一致性。</p>
 */
public class SavedGameTest {

    private static int[][] initialBoard() {
        int[][] b = new int[10][9];
        int[] redBack = {12, 11, 10, 9, 8, 9, 10, 11, 12};
        System.arraycopy(redBack, 0, b[0], 0, 9);
        b[2][1] = 13;
        b[2][7] = 13;
        for (int x = 0; x < 9; x += 2) {
            b[3][x] = 14;
        }
        int[] blackBack = {5, 4, 3, 2, 1, 2, 3, 4, 5};
        System.arraycopy(blackBack, 0, b[9], 0, 9);
        b[7][1] = 6;
        b[7][7] = 6;
        for (int x = 0; x < 9; x += 2) {
            b[6][x] = 7;
        }
        return b;
    }

    private static SavedGame pvmGame() {
        SavedGame g = new SavedGame();
        g.mode = SavedGame.MODE_PVM;
        g.board = SavedGame.copyBoard(initialBoard());
        g.redToMove = true;
        g.status = 1;
        g.savedAt = 1_700_000_000_000L;
        return g;
    }

    @Test
    public void copyBoardReturnsIndependentCopy() {
        int[][] src = initialBoard();
        int[][] copy = SavedGame.copyBoard(src);
        assertNotNull(copy);
        assertNotSame(src, copy);
        assertEquals(src[0][4], copy[0][4]);
        copy[0][4] = 0;
        assertEquals(8, src[0][4]);
    }

    @Test
    public void emptyBoardIsInvalid() {
        assertFalse(SavedGame.isBoardValid(null));
        assertFalse(SavedGame.isBoardValid(new int[10][9]));
    }

    @Test
    public void boardWithoutBothKingsIsInvalid() {
        int[][] noBlackKing = initialBoard();
        noBlackKing[9][4] = 0;
        assertFalse(SavedGame.isBoardValid(noBlackKing));

        int[][] noRedKing = initialBoard();
        noRedKing[0][4] = 0;
        assertFalse(SavedGame.isBoardValid(noRedKing));

        int[][] wrongWidth = initialBoard();
        wrongWidth[5] = new int[8];
        assertFalse(SavedGame.isBoardValid(wrongWidth));
    }

    @Test
    public void validInitialBoardPasses() {
        assertTrue(SavedGame.isBoardValid(initialBoard()));
    }

    @Test
    public void badMagicOrVersionIsRejected() {
        SavedGame g = pvmGame();
        g.magic = 0;
        assertFalse(g.isValid());
        assertFalse(g.isRestorable());

        SavedGame g2 = pvmGame();
        g2.version = SavedGame.VERSION + 1;
        assertFalse(g2.isValid());

        SavedGame g3 = pvmGame();
        g3.mode = 99;
        assertFalse(g3.isValid());
    }

    @Test
    public void finishedGameIsNotRestorable() {
        SavedGame g = pvmGame();
        assertTrue(g.isRestorable());
        g.status = 2;
        assertTrue(g.isValid());
        assertFalse(g.isRestorable());
    }

    @Test
    public void buildChessInfoRestoresBoardTurnAndCounters() {
        SavedGame g = pvmGame();
        g.redToMove = false;
        g.totalMoves = 42;
        g.peaceRound = 7;
        g.hasLastMove = true;
        g.preX = 1;
        g.preY = 2;
        g.curX = 1;
        g.curY = 5;
        g.evalHistory.add(10);
        g.evalHistory.add(-30);

        ChessInfo info = g.buildChessInfo(null);
        assertNotNull(info);
        assertEquals(initialBoard()[3][4], info.piece[3][4]);
        assertEquals(8, info.piece[0][4]);
        assertEquals(1, info.piece[9][4]);
        assertFalse(info.IsRedGo);
        assertEquals(42, info.totalMoves);
        assertEquals(7, info.peaceRound);
        assertEquals(1, info.status);
        assertNotNull(info.prePos);
        assertEquals(1, info.prePos.x);
        assertEquals(5, info.curPos.y);
        assertEquals(2, info.evalHistory.size());
        assertEquals(-30, info.currentEvaluation);
    }

    @Test
    public void buildChessInfoRejectsInvalidBoard() {
        SavedGame g = pvmGame();
        g.board = new int[10][9];
        assertNull(g.buildChessInfo(null));
    }

    @Test
    public void positionHistoryCountsEachStepOnce() {
        SavedGame g = pvmGame();
        int[][] board = initialBoard();
        // 步史里同一局面出现 3 次，当前局面也是它：计数必须是 3，不能因为“当前局面再记一次”变成 4
        for (int i = 0; i < 3; i++) {
            g.steps.add(new SavedGame.Step(SavedGame.copyBoard(board), true));
        }
        ChessInfo info = g.buildChessInfo(null);
        assertNotNull(info);
        String hash = ChessInfo.positionHashOf(board, true);
        assertEquals(Integer.valueOf(3), info.positionHistory.get(hash));
    }

    @Test
    public void positionHistoryRecordsCurrentWhenNoSteps() {
        SavedGame g = pvmGame();
        ChessInfo info = g.buildChessInfo(null);
        assertNotNull(info);
        String hash = ChessInfo.positionHashOf(info.piece, true);
        assertEquals(Integer.valueOf(1), info.positionHistory.get(hash));
    }

    @Test
    public void buildInfoSetRestoresMoveCounters() {
        SavedGame g = pvmGame();
        int[][] b1 = initialBoard();
        b1[3][4] = 0;
        b1[4][4] = 14;
        int[][] b2 = SavedGame.copyBoard(b1);
        b2[6][0] = 0;
        b2[5][0] = 7;
        int[][] b3 = SavedGame.copyBoard(b2);
        b3[0][0] = 0;
        b3[1][0] = 12;
        g.steps.add(new SavedGame.Step(b1, false));
        g.steps.add(new SavedGame.Step(b2, true));
        g.steps.add(new SavedGame.Step(b3, false));
        g.totalMoves = 5;
        g.peaceRound = 4;
        g.board = SavedGame.copyBoard(b3);
        g.redToMove = false;

        InfoSet set = g.buildInfoSet(null, g.buildChessInfo(null));
        assertEquals(3, set.preInfo.size());
        // baseMoves = 5 - (3-1) = 3 → 各步总步数 3/4/5
        assertEquals(3, set.preInfo.get(0).totalMoves);
        assertEquals(4, set.preInfo.get(1).totalMoves);
        assertEquals(5, set.preInfo.get(2).totalMoves);
        // peaceRound 倒推：4-(2-i) → 2/3/4
        assertEquals(2, set.preInfo.get(0).peaceRound);
        assertEquals(3, set.preInfo.get(1).peaceRound);
        assertEquals(4, set.preInfo.get(2).peaceRound);
    }

    @Test
    public void buildInfoSetRestoresEvalHistoryPrefix() {
        SavedGame g = pvmGame();
        int[][] b1 = initialBoard();
        b1[3][4] = 0;
        b1[4][4] = 14;
        int[][] b2 = SavedGame.copyBoard(b1);
        b2[6][0] = 0;
        b2[5][0] = 7;
        int[][] b3 = SavedGame.copyBoard(b2);
        b3[0][0] = 0;
        b3[1][0] = 12;
        g.steps.add(new SavedGame.Step(b1, false));
        g.steps.add(new SavedGame.Step(b2, true));
        g.steps.add(new SavedGame.Step(b3, false));
        g.totalMoves = 3;
        g.evalHistory.add(10);
        g.evalHistory.add(20);
        g.evalHistory.add(30);
        g.board = SavedGame.copyBoard(b3);
        g.redToMove = false;

        InfoSet set = g.buildInfoSet(null, g.buildChessInfo(null));
        assertEquals(1, set.preInfo.get(0).evalHistory.size());
        assertEquals(2, set.preInfo.get(1).evalHistory.size());
        assertEquals(3, set.preInfo.get(2).evalHistory.size());
        assertEquals(10, set.preInfo.get(0).currentEvaluation);
        assertEquals(30, set.preInfo.get(2).currentEvaluation);
    }

    @Test
    public void buildInfoSetRebuildsRecentPositionHistory() {
        SavedGame g = pvmGame();
        int[][] b1 = initialBoard();
        b1[3][4] = 0;
        b1[4][4] = 14;
        int[][] b2 = SavedGame.copyBoard(b1);
        b2[6][0] = 0;
        b2[5][0] = 7;
        // b3 回到 b1 的局面（不同轮次）→ 第三步应看到同一棋盘的两个不同轮次局面
        int[][] b3 = SavedGame.copyBoard(b1);
        g.steps.add(new SavedGame.Step(b1, false));
        g.steps.add(new SavedGame.Step(b2, true));
        g.steps.add(new SavedGame.Step(b3, false));
        g.totalMoves = 3;
        g.board = SavedGame.copyBoard(b3);
        g.redToMove = false;

        InfoSet set = g.buildInfoSet(null, g.buildChessInfo(null));
        ChessInfo third = set.preInfo.get(2);
        String hash = ChessInfo.positionHashOf(b3, false);
        // b1 与 b3 是同一棋盘、同一行棋方：前缀里该局面出现 2 次，
        // 这正是「三次重复」判定需要的计数基线（旧实现只记自身 1 次）
        assertEquals(Integer.valueOf(2), third.positionHistory.get(hash));
    }

    @Test
    public void buildInfoSetDoesNotDuplicateCurrentBoard() {
        SavedGame g = pvmGame();
        int[][] step1 = initialBoard();
        step1[3][4] = 0;
        step1[4][4] = 14;
        g.steps.add(new SavedGame.Step(step1, false));
        g.steps.add(new SavedGame.Step(SavedGame.copyBoard(step1), true));
        // 当前局面 = 步史最后一项
        g.board = SavedGame.copyBoard(step1);
        g.redToMove = true;

        ChessInfo current = g.buildChessInfo(null);
        assertNotNull(current);
        InfoSet set = g.buildInfoSet(null, current);
        // 2 步历史，最后一步即当前局面，不应再多 push 一份
        assertEquals(2, set.preInfo.size());
        assertEquals(current.piece[4][4], set.curInfo.piece[4][4]);
    }

    @Test
    public void buildInfoSetKeepsStepsAndCurrentBoard() {
        SavedGame g = pvmGame();
        int[][] step1 = initialBoard();
        step1[3][4] = 0;
        step1[4][4] = 14;
        int[][] step2 = SavedGame.copyBoard(step1);
        step2[6][0] = 0;
        step2[5][0] = 7;
        g.steps.add(new SavedGame.Step(step1, false));
        g.steps.add(new SavedGame.Step(step2, true));

        ChessInfo current = g.buildChessInfo(null);
        assertNotNull(current);
        InfoSet set = g.buildInfoSet(null, current);
        assertNotNull(set);
        assertNotNull(set.preInfo);
        // 两步历史 + 当前局面
        assertEquals(3, set.preInfo.size());
        assertNotNull(set.curInfo);
        assertEquals(current.piece[3][4], set.curInfo.piece[3][4]);
    }
}