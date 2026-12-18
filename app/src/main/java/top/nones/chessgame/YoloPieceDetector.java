package top.nones.chessgame;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.Log;

import org.tensorflow.lite.Interpreter;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * YOLOv5 棋子检测器（TFLite）。
 *
 * 模型：assets/yolov5n_xq_fp16.tflite（YOLOv5n，640×640，FP16 权重）
 * 输入：NHWC float32，RGB（不是 BGR），[0,1] 归一化，letterbox 灰 114 填充
 * 输出：[1, 25200, 20]，每行 = cx, cy, w, h（640 域，已 sigmoid）+ obj + 15 类分
 *
 * 类别表（与 VinXiangQi 训练定义一致）：
 *   0-6 黑方: 马 象 士 将 车 炮 卒
 *   7-13 红方: 车 马 士 帅 相 炮 兵
 *   14: 整体棋盘框
 *
 * 解码/NMS/过滤移植自 chess-dike 的 YoloPostprocessor + DetectionBoardMapper，
 * 网格锚点优先复用 pose 模型的棋盘角点（实拍场景更稳），其次 YOLO board 框。
 *
 * 输出网格约定：int[10][9]，row 0 = 画面顶部 = 黑方一侧（与 ONNX 分类模型一致）。
 */
public class YoloPieceDetector {
    private static final String TAG = "YoloPieceDetector";

    private static final String MODEL_FILE = "yolov5n_xq_fp16.tflite";
    private static final int MODEL_INPUT = 640;
    private static final int ANCHORS = 25200;
    private static final int DIMS = 20;
    private static final int NUM_CLASSES = 15;
    private static final int LABEL_BOARD = 14;

    /** labelId -> ChessInfo 棋子 id（0-6 黑方, 7-13 红方） */
    private static final int[] LABEL_TO_PIECE = {
        4, 3, 2, 1, 5, 6, 7,          // 黑: 马n 象b 士a 将k 车r 炮c 卒p
        12, 11, 9, 8, 10, 13, 14      // 红: 车R 马N 士A 帅K 相B 炮C 兵P
    };

    private final Interpreter interpreter;
    private final ByteBuffer inputBuffer;
    private final float[] outputData;
    private Bitmap squareBitmap;   // 640×640 letterbox 目标位图（复用减少 GC）
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);

    public YoloPieceDetector(Context context) throws IOException {
        ByteBuffer modelBuf = loadModel(context);
        Interpreter.Options options = new Interpreter.Options();
        options.setNumThreads(4);
        this.interpreter = new Interpreter(modelBuf, options);
        this.inputBuffer = ByteBuffer.allocateDirect(4 * 3 * MODEL_INPUT * MODEL_INPUT)
                .order(ByteOrder.nativeOrder());
        this.outputData = new float[ANCHORS * DIMS];
        Log.d(TAG, "YOLO detector initialized");
    }

    private ByteBuffer loadModel(Context context) throws IOException {
        java.io.InputStream is = context.getAssets().open(MODEL_FILE);
        try {
            byte[] buf = new byte[is.available()];
            int off = 0;
            while (off < buf.length) {
                int n = is.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            ByteBuffer buffer = ByteBuffer.allocateDirect(off).order(ByteOrder.nativeOrder());
            buffer.put(buf, 0, off);
            buffer.rewind();
            return buffer;
        } finally {
            is.close();
        }
    }

    /**
     * 检测棋子并映射到 9×10 网格。
     *
     * @param frame       原图
     * @param keypoints   pose 模型棋盘四角 [A0左上, A8右上, J0左下, J8右下]（原图坐标），可为 null
     * @param confThreshold 置信度阈值（补子场景用低阈值 0.25，主检测用 0.6）
     * @return int[10][9]（row0=画面顶部=黑方），失败返回 null
     */
    public synchronized int[][] detectPieces(Bitmap frame, float[][] keypoints, double confThreshold) {
        if (frame.isRecycled()) return null;

        Letterbox lb = renderInput(frame);
        if (lb == null) return null;

        long t0 = System.currentTimeMillis();
        inputBuffer.rewind();
        interpreter.run(inputBuffer, outputData);
        long inferMs = System.currentTimeMillis() - t0;

        List<Detection> dets = decode(outputData, lb, frame.getWidth(), frame.getHeight(),
                confThreshold, 0.45);
        Log.d(TAG, "yolo: infer=" + inferMs + "ms dets=" + dets.size());

        int[][] grid = mapToGrid(dets, keypoints, frame.getWidth(), frame.getHeight());
        if (grid == null) {
            Log.w(TAG, "yolo: mapping failed");
            return null;
        }
        return grid;
    }

    // ========== 预处理 ==========

    /** letterbox：等比缩放居中，灰 114 填充，返回缩放参数 */
    private Letterbox renderInput(Bitmap frame) {
        int fw = frame.getWidth();
        int fh = frame.getHeight();
        if (fw <= 0 || fh <= 0) return null;

        double scale = Math.min((double) MODEL_INPUT / fw, (double) MODEL_INPUT / fh);
        int nw = Math.max(1, (int) Math.round(fw * scale));
        int nh = Math.max(1, (int) Math.round(fh * scale));
        double padX = (MODEL_INPUT - nw) / 2.0;
        double padY = (MODEL_INPUT - nh) / 2.0;

        if (squareBitmap == null) {
            squareBitmap = Bitmap.createBitmap(MODEL_INPUT, MODEL_INPUT, Bitmap.Config.ARGB_8888);
        }
        Canvas canvas = new Canvas(squareBitmap);
        canvas.drawColor(Color.rgb(114, 114, 114));
        RectF dst = new RectF((float) padX, (float) padY,
                (float) (padX + nw), (float) (padY + nh));
        canvas.drawBitmap(frame, null, dst, paint);

        // ARGB -> RGB float [0,1]，NHWC 一次写入输入缓冲
        int[] px = new int[MODEL_INPUT * MODEL_INPUT];
        squareBitmap.getPixels(px, 0, MODEL_INPUT, 0, 0, MODEL_INPUT, MODEL_INPUT);
        inputBuffer.rewind();
        for (int p : px) {
            inputBuffer.putFloat(((p >> 16) & 0xFF) / 255f);  // R
            inputBuffer.putFloat(((p >> 8) & 0xFF) / 255f);   // G
            inputBuffer.putFloat((p & 0xFF) / 255f);         // B
        }
        inputBuffer.rewind();
        return new Letterbox(scale, padX, padY);
    }

    private static class Letterbox {
        final double scale, padX, padY;
        Letterbox(double scale, double padX, double padY) {
            this.scale = scale; this.padX = padX; this.padY = padY;
        }
    }

    // ========== 解码 ==========

    private static class Detection {
        int labelId;
        double score, cx, cy, w, h;
    }

    /**
     * 解码 [25200,20] -> 置信度过滤 -> 类别感知 NMS -> 比例/尺寸一致性过滤。
     * 移植自 chess-dike YoloPostprocessor.decode。
     */
    private List<Detection> decode(float[] output, Letterbox lb, int frameW, int frameH,
            double confThreshold, double iouThreshold) {
        List<Detection> raws = new ArrayList<>(256);
        for (int i = 0; i < ANCHORS; i++) {
            int base = i * DIMS;
            double obj = output[base + 4];
            if (obj < confThreshold) continue;

            int bestCls = -1;
            double bestScore = 0;
            for (int c = 0; c < NUM_CLASSES; c++) {
                double s = obj * output[base + 5 + c];
                if (s > bestScore) { bestScore = s; bestCls = c; }
            }
            if (bestCls < 0 || bestScore < confThreshold) continue;

            Detection d = new Detection();
            d.labelId = bestCls;
            d.score = bestScore;
            // 640 域 -> 原帧域
            d.cx = (output[base + 0] - lb.padX) / lb.scale;
            d.cy = (output[base + 1] - lb.padY) / lb.scale;
            d.w = output[base + 2] / lb.scale;
            d.h = output[base + 3] / lb.scale;
            raws.add(d);
        }
        if (raws.isEmpty()) return raws;

        // 类别感知 NMS
        raws.sort((a, b) -> Double.compare(b.score, a.score));
        List<Detection> keep = new ArrayList<>();
        for (Detection r : raws) {
            boolean overlapped = false;
            for (Detection k : keep) {
                if (k.labelId != r.labelId) continue;
                if (iou(r, k) > iouThreshold) { overlapped = true; break; }
            }
            if (!overlapped) keep.add(r);
        }

        // 棋子宽高比过滤 + 尺寸一致性过滤（board 框不参与）
        List<Detection> pieces = new ArrayList<>();
        double medianW = 0, medianH = 0;
        List<Double> ws = new ArrayList<>(), hs = new ArrayList<>();
        for (Detection d : keep) {
            if (d.labelId == LABEL_BOARD) continue;
            if (d.w <= 0) continue;
            double ratio = d.w / d.h;
            if (ratio < 0.7 || ratio > 1.3) continue;
            pieces.add(d); ws.add(d.w); hs.add(d.h);
        }
        if (!pieces.isEmpty()) {
            medianW = median(ws);
            medianH = median(hs);
        }
        List<Detection> out = new ArrayList<>();
        for (Detection d : keep) {
            if (d.labelId == LABEL_BOARD) { out.add(d); continue; }
            if (d.w >= medianW * 0.55 && d.w <= medianW * 1.6
                    && d.h >= medianH * 0.55 && d.h <= medianH * 1.6) {
                out.add(d);
            }
        }
        return out;
    }

    private double iou(Detection a, Detection b) {
        double ix1 = Math.max(a.cx - a.w / 2, b.cx - b.w / 2);
        double iy1 = Math.max(a.cy - a.h / 2, b.cy - b.h / 2);
        double ix2 = Math.min(a.cx + a.w / 2, b.cx + b.w / 2);
        double iy2 = Math.min(a.cy + a.h / 2, b.cy + b.h / 2);
        double iw = Math.max(0, ix2 - ix1);
        double ih = Math.max(0, iy2 - iy1);
        double inter = iw * ih;
        if (inter <= 0) return 0;
        double areaA = a.w * a.h;
        double areaB = b.w * b.h;
        return inter / (areaA + areaB - inter);
    }

    private double median(List<Double> values) {
        if (values.isEmpty()) return 0;
        List<Double> s = new ArrayList<>(values);
        s.sort(null);
        int n = s.size();
        return (n % 2 == 1) ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2.0;
    }

    // ========== 网格映射 ==========

    /**
     * 检测框 -> 9×10 网格。锚点优先级：pose 角点 > YOLO board 框 > 棋子包围盒(需≥20子)。
     * 移植自 chess-dike DetectionBoardMapper.map。
     */
    private int[][] mapToGrid(List<Detection> dets, float[][] keypoints, int frameW, int frameH) {
        List<Detection> pieces = new ArrayList<>();
        Detection boardDet = null;
        for (Detection d : dets) {
            if (d.labelId == LABEL_BOARD) {
                if (boardDet == null || d.score > boardDet.score) boardDet = d;
            } else {
                pieces.add(d);
            }
        }
        if (pieces.size() < 3) return null;

        // 锚点 1：pose 模型的棋盘四角
        double bx0 = 0, by0 = 0, bx1 = 0, by1 = 0;
        boolean anchored = false;
        if (keypoints != null && keypoints.length >= 4) {
            // 顺序: A0(左上), A8(右上), J0(左下), J8(右下)
            bx0 = keypoints[0][0]; by0 = keypoints[0][1];
            bx1 = keypoints[3][0]; by1 = keypoints[3][1];
            double ratio = (bx1 - bx0) / (by1 - by0);
            if (ratio > 0.7 && ratio < 1.3 && (bx1 - bx0) > 0 && (by1 - by0) > 0) {
                anchored = true;
            } else {
                Log.w(TAG, "yolo: pose corners aspect abnormal (" + ratio + ")，回退 board 框");
            }
        }

        // 锚点 2：YOLO board 框
        if (!anchored && boardDet != null) {
            double x0 = boardDet.cx - boardDet.w / 2;
            double y0 = boardDet.cy - boardDet.h / 2;
            double x1 = boardDet.cx + boardDet.w / 2;
            double y1 = boardDet.cy + boardDet.h / 2;
            double avgW = 0;
            for (Detection p : pieces) avgW += p.w;
            avgW /= pieces.size();
            double ratio = (x1 - x0) / (y1 - y0);
            if (ratio > 0.7 && ratio < 1.3 && (x1 - x0) >= avgW * 7 && (y1 - y0) >= avgH(pieces) * 8) {
                bx0 = x0; by0 = y0; bx1 = x1; by1 = y1;
                anchored = true;
            }
        }

        // 锚点 3：棋子中心包围盒（至少 20 子才可信，移植自 chess-dike 兜底逻辑）
        if (!anchored) {
            if (pieces.size() < 20) return null;
            double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE;
            double minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
            for (Detection p : pieces) {
                minX = Math.min(minX, p.cx); maxX = Math.max(maxX, p.cx);
                minY = Math.min(minY, p.cy); maxY = Math.max(maxY, p.cy);
            }
            double w = maxX - minX, h = maxY - minY;
            if (w <= 0 || h <= 0 || (w / h) < 0.7 || (w / h) > 1.3) return null;
            // 最小棋子间距应与包围盒跨度相容（近似 8列9行等距网格）
            double minDist = Double.MAX_VALUE;
            for (int i = 0; i < pieces.size(); i++) {
                for (int j = i + 1; j < pieces.size(); j++) {
                    double dx = pieces.get(i).cx - pieces.get(j).cx;
                    double dy = pieces.get(i).cy - pieces.get(j).cy;
                    double d = Math.sqrt(dx * dx + dy * dy);
                    if (d < minDist) minDist = d;
                }
            }
            if (h < minDist * 8.0 || w < minDist * 7.0) return null;
            bx0 = minX; by0 = minY; bx1 = maxX; by1 = maxY;
            anchored = true;
        }
        if (!anchored) return null;

        double gridW = (bx1 - bx0) / 8.0;
        double gridH = (by1 - by0) / 9.0;
        if (gridW <= 0 || gridH <= 0) return null;

        int[][] cells = new int[10][9];
        double[] cellScore = new double[10 * 9];
        int dropped = 0;
        for (Detection p : pieces) {
            int col = (int) Math.round((p.cx - bx0) / gridW);
            int row = (int) Math.round((p.cy - by0) / gridH);
            if (col < 0 || col > 8 || row < 0 || row > 9) { dropped++; continue; }
            int idx = row * 9 + col;
            if (cells[row][col] != 0 && cellScore[idx] >= p.score) { dropped++; continue; }
            cells[row][col] = LABEL_TO_PIECE[p.labelId];
            cellScore[idx] = p.score;
        }
        Log.d(TAG, "yolo: mapped pieces=" + countPieces(cells) + " dropped=" + dropped);
        return cells;
    }

    private double avgH(List<Detection> pieces) {
        double sum = 0;
        for (Detection p : pieces) sum += p.h;
        return pieces.isEmpty() ? 0 : sum / pieces.size();
    }

    private int countPieces(int[][] cells) {
        int n = 0;
        for (int y = 0; y < 10; y++) for (int x = 0; x < 9; x++) if (cells[y][x] != 0) n++;
        return n;
    }

    /** 释放资源 */
    public synchronized void close() {
        if (interpreter != null) {
            interpreter.close();
        }
        if (squareBitmap != null && !squareBitmap.isRecycled()) {
            squareBitmap.recycle();
            squareBitmap = null;
        }
        Log.d(TAG, "YOLO detector closed");
    }
}
