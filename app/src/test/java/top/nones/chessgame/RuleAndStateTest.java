package top.nones.chessgame;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

import ChessMove.Rule;
import Info.ChessInfo;
import Info.ChessPiece;
import Info.Pos;

/**
 * 规则层与棋局状态的单元测试（纯 JVM，不依赖 Android 运行时）。
 *
 * <p>覆盖：走子规则（车/炮/马/象/将/飞将）、蹩马腿与塞象眼、将死与困毙、
 * FEN 生成与解析往返、载入 FEN 后派生状态重置、局面哈希一致性与重复局面计数。</p>
 */
public class RuleAndStateTest {

    private static int[][] emptyBoard() {
        return new int[10][9];
    }

    private static int[][] initialBoard() {
        int[][] b = new int[10][9];
        int[] back = {12, 11, 10, 9, 8, 9, 10, 11, 12};
        System.arraycopy(back, 0, b[0], 0, 9);
        b[2][1] = 13;
        b[2][7] = 13;
        for (int x = 0; x < 9; x += 2) {
            b[3][x] = 14;
            b[6][x] = 7;
        }
        b[7][1] = 6;
        b[7][7] = 6;
        int[] blackBack = {5, 4, 3, 2, 1, 2, 3, 4, 5};
        System.arraycopy(blackBack, 0, b[9], 0, 9);
        return b;
    }

    private static boolean contains(List<Pos> moves, int x, int y) {
        for (Pos p : moves) {
            if (p.x == x && p.y == y) return true;
        }
        return false;
    }

    // ---------- 走子规则 ----------

    @Test
    public void initialPosition_redRookBlockedByHorse_hasTwoMoves() {
        int[][] b = initialBoard();
        List<Pos> moves = Rule.PossibleMoves(b, 0, 0, ChessPiece.RED_ROOK);
        // 横向被(1,0)红马挡住，纵向 (0,1)(0,2) 空，(0,3) 是红兵
        assertEquals(2, moves.size());
        assertTrue(contains(moves, 0, 1));
        assertTrue(contains(moves, 0, 2));
    }

    @Test
    public void rookOnEmptyBoard_hasSeventeenMoves() {
        int[][] b = emptyBoard();
        b[4][4] = ChessPiece.RED_ROOK;
        List<Pos> moves = Rule.PossibleMoves(b, 4, 4, ChessPiece.RED_ROOK);
        assertEquals(17, moves.size());
    }

    @Test
    public void cannon_cannotMoveOntoScreen_butCanCaptureBeyondIt() {
        int[][] b = emptyBoard();
        b[4][4] = ChessPiece.RED_CANNON;
        b[3][4] = ChessPiece.RED_PAWN;    // 炮架
        b[2][4] = ChessPiece.BLACK_PAWN;  // 炮架后的目标
        List<Pos> moves = Rule.PossibleMoves(b, 4, 4, ChessPiece.RED_CANNON);
        assertTrue("隔子应能吃子", contains(moves, 4, 2));
        assertFalse("不能落在炮架上", contains(moves, 4, 3));
        // 上 1（吃子） + 下 5 + 左 4 + 右 4
        assertEquals(14, moves.size());
    }

    @Test
    public void knight_legBlocked_removesTwoMoves() {
        int[][] b = emptyBoard();
        b[4][4] = ChessPiece.RED_HORSE;
        assertEquals(8, Rule.PossibleMoves(b, 4, 4, ChessPiece.RED_HORSE).size());

        b[5][4] = ChessPiece.BLACK_PAWN; // 蹩住 (1,2)/(-1,2) 两条腿
        List<Pos> moves = Rule.PossibleMoves(b, 4, 4, ChessPiece.RED_HORSE);
        assertEquals(6, moves.size());
        assertFalse(contains(moves, 5, 6));
        assertFalse(contains(moves, 3, 6));
    }

    @Test
    public void elephant_eyeBlocked_removesMove() {
        int[][] b = emptyBoard();
        b[2][2] = ChessPiece.RED_ELEPHANT;
        assertEquals(4, Rule.PossibleMoves(b, 2, 2, ChessPiece.RED_ELEPHANT).size());

        b[1][1] = ChessPiece.RED_PAWN; // 塞象眼
        List<Pos> moves = Rule.PossibleMoves(b, 2, 2, ChessPiece.RED_ELEPHANT);
        assertEquals(3, moves.size());
        assertFalse(contains(moves, 0, 0));
    }

    @Test
    public void king_canFlyToCaptureEnemyKing_whenFileIsOpen() {
        int[][] b = emptyBoard();
        b[0][4] = ChessPiece.RED_KING;
        b[9][4] = ChessPiece.BLACK_KING;
        List<Pos> moves = Rule.PossibleMoves(b, 4, 0, ChessPiece.RED_KING);
        // 宫内 3 个正交点 + 飞将吃将
        assertEquals(4, moves.size());
        assertTrue(contains(moves, 4, 9));
    }

    @Test
    public void isCheckmate_detectsMateByRooks() {
        int[][] b = emptyBoard();
        b[0][4] = ChessPiece.RED_KING;
        b[9][4] = ChessPiece.BLACK_KING;   // 被 (4,7) 车将军
        b[7][4] = ChessPiece.RED_ROOK;
        b[5][3] = ChessPiece.RED_ROOK;     // 封 (3,9)
        b[5][5] = ChessPiece.RED_ROOK;     // 封 (5,9)
        assertTrue(Rule.isKingDanger(b, false));
        assertTrue(Rule.isCheckmate(b, false));
    }

    @Test
    public void isStalemate_detectsBlockedKingWithoutCheck() {
        int[][] b = emptyBoard();
        b[0][0] = ChessPiece.RED_KING;     // 不与黑将同列，避免飞将
        b[9][4] = ChessPiece.BLACK_KING;
        b[8][0] = ChessPiece.RED_ROOK;     // 封 (4,8)
        b[5][3] = ChessPiece.RED_ROOK;     // 封 (3,9)
        b[5][5] = ChessPiece.RED_ROOK;     // 封 (5,9)
        assertFalse("未被将军", Rule.isKingDanger(b, false));
        assertTrue(Rule.isStalemate(b, false));
    }

    // ---------- 哈希与重复局面 ----------

    @Test
    public void positionHash_usesSingleCharPerCell_noCollision() {
        int[][] a = emptyBoard();
        a[0][0] = ChessPiece.RED_ROOK;      // 12
        int[][] c = emptyBoard();
        c[0][0] = ChessPiece.BLACK_KING;    // 1
        c[0][1] = ChessPiece.BLACK_ADVISOR; // 2
        // 旧实现 append(int) 会把 12 与 "1"+"2" 拼成相同文本，这里必须不同
        assertNotEquals(ChessInfo.positionHashOf(a, true), ChessInfo.positionHashOf(c, true));
    }

    @Test
    public void generatePositionHash_matchesStaticHelper() {
        ChessInfo info = new ChessInfo();
        assertEquals(ChessInfo.positionHashOf(info.piece, info.IsRedGo), info.generatePositionHash());
    }

    @Test
    public void threefoldRepetition_reachesAtThirdRecord() {
        ChessInfo info = new ChessInfo();
        info.resetDerivedState();          // 计数归 1
        assertFalse(info.isThreefoldRepetition());
        info.recordCurrentPosition();      // 2
        assertFalse(info.isThreefoldRepetition());
        info.recordCurrentPosition();      // 3
        assertTrue(info.isThreefoldRepetition());
    }

    @Test
    public void clone_hasIndependentLock() throws Exception {
        ChessInfo info = new ChessInfo();
        ChessInfo copy = (ChessInfo) info.clone();
        assertNotNull(copy.getLock());
        assertNotEquals("克隆体必须重建锁，不能与原件共用", info.getLock(), copy.getLock());
        for (int y = 0; y < 10; y++) {
            assertArrayEquals(info.piece[y], copy.piece[y]);
        }
    }

    // ---------- FEN ----------

    @Test
    public void generateFEN_initialPosition_isStandardXiangqiFen() {
        FENHandler handler = new FENHandler();
        assertEquals(
                "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1",
                handler.generateFEN(new ChessInfo()));
    }

    @Test
    public void fenRoundTrip_preservesBoardAndTurn() {
        FENHandler handler = new FENHandler();
        ChessInfo original = new ChessInfo();
        original.IsRedGo = false;
        String fen = handler.generateFEN(original);
        ChessInfo parsed = handler.fenToChessInfo(fen);
        for (int y = 0; y < 10; y++) {
            assertArrayEquals(original.piece[y], parsed.piece[y]);
        }
        assertFalse(parsed.IsRedGo);
    }

    @Test
    public void fenLoad_resetsPositionHistoryToSingleEntry() {
        FENHandler handler = new FENHandler();
        ChessInfo info = handler.fenToChessInfo(handler.generateFEN(new ChessInfo()));
        String hash = info.generatePositionHash();
        Integer count = info.positionHistory.get(hash);
        assertNotNull(count);
        assertEquals("载入局面后历史计数必须重置为 1", Integer.valueOf(1), count);
    }
}