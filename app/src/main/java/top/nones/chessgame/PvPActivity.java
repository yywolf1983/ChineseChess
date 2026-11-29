package top.nones.chessgame;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import CustomView.ChessView;
import Info.ChessInfo;
import Info.InfoSet;
import Utils.LogUtils;

public class PvPActivity extends AppCompatActivity implements View.OnTouchListener, View.OnClickListener {
    private RelativeLayout relativeLayout;
    private PvPActivityInit initModule;
    private PvPActivityGame gameModule;
    private PvPActivityControls controlsModule;
    private PvPActivityRound roundModule;
    private ChessView chessView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            LogUtils.d("PvPActivity", "onCreate called");
            setContentView(R.layout.activity_pvp);
            // 运行时保持屏幕常亮，防止熄屏
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            relativeLayout = (RelativeLayout) findViewById(R.id.relativeLayout);

            // 初始化模块
            Utils.GameSaver.init(this);
            initModule = new PvPActivityInit(this);
            initModule.initialize(savedInstanceState, relativeLayout);

            // 获取初始化的对象
            ChessInfo chessInfo = initModule.getChessInfo();
            InfoSet infoSet = initModule.getInfoSet();
            chessView = initModule.getChessView();

            // 初始化游戏模块
            gameModule = new PvPActivityGame(this, chessInfo, infoSet, chessView);

            // 初始化回合模块
            roundModule = new PvPActivityRound(this, chessInfo, 0);
            gameModule.setRoundView(roundModule);

            // 初始化控制模块
            controlsModule = new PvPActivityControls(this, chessInfo, infoSet, gameModule);

            // 设置触摸监听器
            chessView.setOnTouchListener((view, event) -> {
                try {
                    // 翻转状态下变换触摸坐标，使触摸与视觉一致（仅显示调度，不动数据）
                    MotionEvent ev = chessView.transformTouchForFlip(event);
                    // 先让ChessView处理触摸事件（用于摆棋窗口拖动和棋子点击）
                    boolean handled = chessView.onTouchEvent(ev);
                    if (handled) {
                        if (ev != event) ev.recycle();
                        // 摆棋模式的触摸事件已经由SetupModeView处理
                        return true;
                    }
                    // 否则由Activity处理
                    boolean result = onTouch(view, ev);
                    if (ev != event) ev.recycle();
                    return result;
                } catch (Exception e) {
                    LogUtils.e("PvPActivity", "Error in touch listener", e);
                    return false;
                }
            });

            LogUtils.d("PvPActivity", "onCreate completed");
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onCreate", e);
            // 初始化失败时关闭 Activity，避免进入半初始化状态
            finish();
        }
    }

    @Override
    public boolean onTouch(View view, MotionEvent event) {
        try {
            return gameModule.onTouch(view, event);
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onTouch", e);
            return false;
        }
    }

    @Override
    public void onClick(View view) {
        try {
            controlsModule.onClick(view);
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onClick", e);
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        try {
            long lastClickTime = System.currentTimeMillis();
            if (lastClickTime - PvPActivityInit.getCurClickTime() < PvPActivityInit.getMinClickDelayTime()) {
                return true;
            }
            PvPActivityInit.setCurClickTime(lastClickTime);
            PvPActivityInit.setLastClickTime(lastClickTime);

            if (keyCode == KeyEvent.KEYCODE_BACK) {
                // 直接退出
                finish();
                return true;
            }
            return super.onKeyDown(keyCode, event);
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onKeyDown", e);
            return super.onKeyDown(keyCode, event);
        }
    }

    @Override
    protected void onPause() {
        try {
            // 退出/切后台存档（同步写，保证随后被系统杀掉也能恢复）
            if (gameModule != null) {
                gameModule.saveGameOnPause();
            }
            initModule.onPause();
            super.onPause();
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onPause", e);
        }
    }

    @Override
    protected void onStop() {
        try {
            initModule.onStop();
            super.onStop();
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onStop", e);
        }
    }

    @Override
    protected void onStart() {
        try {
            initModule.onStart();
            super.onStart();
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onStart", e);
        }
    }

    @Override
    protected void onDestroy() {
        try {
            if (initModule != null) {
                initModule.onDestroy();
            }
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onDestroy", e);
        }
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        try {
            super.onActivityResult(requestCode, resultCode, data);
            if (requestCode == 1003 && resultCode == RESULT_OK && data != null) {
                Uri uri = data.getData();
                if (uri != null) {
                    controlsModule.saveChessNotationToUri(uri);
                }
            }
        } catch (Exception e) {
            LogUtils.e("PvPActivity", "Error in onActivityResult", e);
        }
    }

    // Getters for modules to access
    public ChessView getChessView() {
        return chessView;
    }

    public PvPActivityRound getRoundView() {
        return roundModule;
    }
}
