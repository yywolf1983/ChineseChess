package top.nones.chessgame;

import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.core.content.ContextCompat;

import ChessMove.Rule;
import CustomView.ChessView;
import top.nones.chessgame.PvPActivityRound;
import Info.ChessInfo;
import Info.InfoSet;
import Info.SaveInfo;
import Info.Setting;
import Utils.LogUtils;

public class PvPActivityInit {
    private static final int MIN_CLICK_DELAY_TIME = 100;
    private static long curClickTime = 0L;
    private static long lastClickTime = 0L;
    private static MediaPlayer backMusic;
    private static MediaPlayer selectMusic;
    private static MediaPlayer clickMusic;
    private static MediaPlayer captureMusic;
    private static MediaPlayer checkMusic;
    private static MediaPlayer winMusic;
    private static Setting setting;
    
    private AppCompatActivity activity;
    private RelativeLayout relativeLayout;
    private ChessInfo chessInfo;
    private InfoSet infoSet;
    private ChessView chessView;
    private PvPActivityRound roundView;

    public PvPActivityInit(AppCompatActivity activity) {
        this.activity = activity;
    }

    public void initialize(Bundle savedInstanceState, RelativeLayout layout) {
        this.relativeLayout = layout;
        // 先初始化设置：恢复存档时 ChessInfo.setting 需要已有值
        initSetting();
        initChessInfo();
        initMusic();
        initRoundView();
        initChessView();
        initButtonGroup();
        addFlipButton();
        // 菜单按钮在 initRoundView 中加入，会被后加入的 chessView 覆盖，这里提到顶层
        android.view.View bm = activity.findViewById(R.id.btn_menu);
        if (bm != null) bm.bringToFront();
    }

    private void initChessInfo() {
        // 优先恢复上次未下完的双人对局（退出/被杀后重进继续）
        long restoreStart = System.currentTimeMillis();
        try {
            Utils.GameSaver.init(activity);
            Info.SavedGame saved = Utils.GameSaver.load(Info.SavedGame.MODE_PVP);
            if (saved != null) {
                ChessInfo restored = saved.buildChessInfo(setting);
                if (restored != null) {
                    chessInfo = restored;
                    infoSet = saved.buildInfoSet(setting, restored);
                    // 恢复"被将军"状态（棋盘提示与音效判定都读这个标志）
                    try {
                        chessInfo.IsChecked = ChessMove.Rule.isKingDanger(chessInfo.piece, chessInfo.IsRedGo);
                        chessInfo.lastMoveWasCheck = chessInfo.IsChecked;
                    } catch (Throwable ignored) {
                        // 规则判断异常不影响恢复
                    }
                    LogUtils.i("PvPActivityInit", "已恢复双人对局: 步史=" + saved.steps.size()
                            + " 轮次=" + (saved.redToMove ? "红" : "黑")
                            + " 耗时=" + (System.currentTimeMillis() - restoreStart) + "ms");
                    return;
                }
            }
        } catch (Throwable t) {
            LogUtils.w("PvPActivityInit", "恢复双人对局失败，改用新局: " + t.getMessage());
        }
        // 没有可恢复存档：使用新的游戏状态
        chessInfo = new ChessInfo();
        infoSet = new InfoSet();
        try {
            infoSet.pushInfo(chessInfo);
        } catch (CloneNotSupportedException e) {
            LogUtils.e("PvPActivityInit", "操作失败", e);
        }
    }

    private void initSetting() {
        if (setting == null) {
            setting = new Setting(activity.getSharedPreferences("setting", AppCompatActivity.MODE_PRIVATE));
        }
    }

    private void initMusic() {
        // 使用 ApplicationContext，避免静态 MediaPlayer 持有 Activity 导致内存泄漏
        android.content.Context appContext = activity.getApplicationContext();
        backMusic = MediaPlayer.create(appContext, R.raw.background);
        if (backMusic != null) {
            backMusic.setLooping(true);
            backMusic.setVolume(0.2f, 0.2f);
        }
        selectMusic = MediaPlayer.create(appContext, R.raw.select);
        if (selectMusic != null) {
            selectMusic.setVolume(1.0f, 1.0f);
        }
        clickMusic = MediaPlayer.create(appContext, R.raw.click);
        if (clickMusic != null) {
            clickMusic.setVolume(1.0f, 1.0f);
        }
        captureMusic = MediaPlayer.create(appContext, R.raw.capture);
        if (captureMusic != null) {
            captureMusic.setVolume(1.0f, 1.0f);
        }
        checkMusic = MediaPlayer.create(appContext, R.raw.checkmate);
        if (checkMusic != null) {
            checkMusic.setVolume(1.0f, 1.0f);
        }
        winMusic = MediaPlayer.create(appContext, R.raw.win);
        if (winMusic != null) {
            winMusic.setVolume(1.0f, 1.0f);
        }
    }

    /** 释放所有静态 MediaPlayer 资源，在 Activity onDestroy 时调用 */
    public static void releaseMusic() {
        try { if (backMusic != null) { backMusic.release(); backMusic = null; } } catch (Exception ignored) {}
        try { if (selectMusic != null) { selectMusic.release(); selectMusic = null; } } catch (Exception ignored) {}
        try { if (clickMusic != null) { clickMusic.release(); clickMusic = null; } } catch (Exception ignored) {}
        try { if (captureMusic != null) { captureMusic.release(); captureMusic = null; } } catch (Exception ignored) {}
        try { if (checkMusic != null) { checkMusic.release(); checkMusic = null; } } catch (Exception ignored) {}
        try { if (winMusic != null) { winMusic.release(); winMusic = null; } } catch (Exception ignored) {}
    }

    private void initRoundView() {
        roundView = new PvPActivityRound(activity, chessInfo, 0);
        relativeLayout.addView(roundView);

        RelativeLayout.LayoutParams paramsRound = (RelativeLayout.LayoutParams) roundView.getLayoutParams();
        paramsRound.addRule(RelativeLayout.CENTER_IN_PARENT);
        paramsRound.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        paramsRound.setMargins(0, 0, 0, 0); // 贴屏幕顶部，不留空隙
        paramsRound.height = RelativeLayout.LayoutParams.WRAP_CONTENT; // 使用内部实测高度，避免硬凑150dp留白
        roundView.setLayoutParams(paramsRound);
        roundView.setId(R.id.roundView);

        // 顶部 round 区域放置「菜单」胶囊按钮（汉堡图标 + 「菜单」文字 + 下拉箭头）
        try {
            float density = activity.getResources().getDisplayMetrics().density;
            android.widget.LinearLayout btnMenu = Utils.TopChipFactory.createMenuChip(activity);
            btnMenu.setId(R.id.btn_menu);
            btnMenu.setContentDescription("菜单");
            // 左上角、贴近屏幕左缘；停留在 round 信息条顶部区域内（不进入棋盘）
            android.widget.RelativeLayout.LayoutParams mp =
                    new android.widget.RelativeLayout.LayoutParams(
                            android.widget.RelativeLayout.LayoutParams.WRAP_CONTENT,
                            (int) (Utils.TopChipFactory.CHIP_HEIGHT_DP * density));
            mp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_TOP);
            mp.addRule(android.widget.RelativeLayout.ALIGN_PARENT_LEFT);
            // 按改造前的 42dp 图标按钮垂直居中换算，避免改矮后位置偏上
            mp.setMargins((int) (4 * density), Utils.TopChipFactory.topFromIconTop(2, density), 0, 0);
            btnMenu.setLayoutParams(mp);
            relativeLayout.addView(btnMenu);
            } catch (Exception e) {
                LogUtils.e("PvPActivityInit", "添加菜单按钮失败: " + e.getMessage());
            }
    }

    private void initChessView() {
        chessView = new ChessView(activity, chessInfo);
        relativeLayout.addView(chessView);

        RelativeLayout.LayoutParams paramsChess = (RelativeLayout.LayoutParams) chessView.getLayoutParams();
        paramsChess.addRule(RelativeLayout.BELOW, R.id.roundView);
        paramsChess.width = RelativeLayout.LayoutParams.MATCH_PARENT;
        paramsChess.height = RelativeLayout.LayoutParams.WRAP_CONTENT;
        // 左右不留边距，棋盘铺满屏幕宽度
        paramsChess.setMargins(0, 0, 0, 0);
        chessView.setLayoutParams(paramsChess);
        chessView.setId(R.id.chessView);
    }

    private void initButtonGroup() {
        LinearLayout buttonGroup = (LinearLayout) activity.getLayoutInflater().inflate(R.layout.button_group, relativeLayout, false);
        buttonGroup.setId(R.id.button_group);
        relativeLayout.addView(buttonGroup);

        RelativeLayout.LayoutParams paramsV = (RelativeLayout.LayoutParams) buttonGroup.getLayoutParams();
        paramsV.addRule(RelativeLayout.BELOW, R.id.chessView);
        paramsV.addRule(RelativeLayout.CENTER_HORIZONTAL);
        paramsV.width = RelativeLayout.LayoutParams.MATCH_PARENT;
        paramsV.height = RelativeLayout.LayoutParams.WRAP_CONTENT;
        paramsV.setMargins(0, 0, 0, 0); // 按钮组贴棋盘，不留空隙
        buttonGroup.setLayoutParams(paramsV);
        
        // 设置按钮监听器
        setupButtonListeners(buttonGroup);

        // 顶部「菜单」按钮：下拉菜单包含 新局/保存/加载/设置/模式切换
        android.view.View btnMenu = activity.findViewById(R.id.btn_menu);
        if (btnMenu != null) {
            btnMenu.setOnClickListener(v -> {
                // 自定义下拉菜单（ListPopupWindow）：宽度紧凑可控、图标可见、有分隔线
                final int[] iconRes = {R.drawable.ic_new_game, R.drawable.ic_load,
                        R.drawable.ic_save, R.drawable.ic_settings};
                final int[] actionIds = {R.id.btn_retry, R.id.btn_load,
                        R.id.btn_save, R.id.btn_settings};
                final String[] titles = {"新局", "加载", "保存", "设置"};
                final int ICON_TINT = 0xFFE6B36A; // 暖金，深色背景上更醒目

                final float dens = activity.getResources().getDisplayMetrics().density;
                // 下拉菜单内容短（图标+2字），固定窄宽更紧凑；模式菜单因含双图标+4字名保持 168dp
                final int compactW = (int) (120 * dens);

                final android.widget.ArrayAdapter<String> adapter =
                        new android.widget.ArrayAdapter<String>(activity, 0, titles) {
                            @Override
                            public android.view.View getView(int position,
                                                             android.view.View convertView,
                                                             android.view.ViewGroup parent) {
                                if (convertView == null) {
                                    convertView = android.view.LayoutInflater.from(activity)
                                            .inflate(R.layout.popup_menu_item, parent, false);
                                }
                                ImageView iv = convertView.findViewById(R.id.iv_icon);
                                TextView tv = convertView.findViewById(R.id.tv_title);
                                tv.setText(titles[position]);
                                iv.setImageDrawable(tintMenuIcon(activity,
                                        iconRes[position], ICON_TINT));
                                return convertView;
                            }
                        };

                final androidx.appcompat.widget.ListPopupWindow lpw =
                        new androidx.appcompat.widget.ListPopupWindow(activity);
                lpw.setAnchorView(v);
                lpw.setModal(true);
                lpw.setWidth(compactW);
                lpw.setAdapter(adapter);
                lpw.setBackgroundDrawable(
                        activity.getResources().getDrawable(R.drawable.popup_menu_bg));
                // 垂直紧贴触发按钮（负值上移），与模式菜单弹出位置基准一致，避免整体偏下
                lpw.setVerticalOffset((int) (-4 * dens));
                lpw.setOnItemClickListener((parent, view, position, id) -> {
                    android.view.View target = buttonGroup.findViewById(actionIds[position]);
                    if (target != null) target.performClick();
                    lpw.dismiss();
                });
                lpw.show();
                // 加暖色分隔线，使各菜单项区分明显
                android.widget.ListView lv = lpw.getListView();
                if (lv != null) {
                    lv.setDivider(new android.graphics.drawable.ColorDrawable(0x557A6040));
                    lv.setDividerHeight((int) (1 * dens));
                }
            });
        }
    }
    
    // 递归设置按钮监听器，处理嵌套布局
    private void setupButtonListeners(ViewGroup viewGroup) {
        for (int i = 0; i < viewGroup.getChildCount(); i++) {
            View child = viewGroup.getChildAt(i);
            if (child instanceof Button) {
                // 直接是Button
                Button btn = (Button) child;
                btn.setOnClickListener((View.OnClickListener) activity);
            } else if (child instanceof ViewGroup) {
                // 是ViewGroup，递归处理
                setupButtonListeners((ViewGroup) child);
            }
        }
    }

    // 添加翻转棋盘按钮（棋盘右下角外侧，半透明圆形）
    private void addFlipButton() {
        if (activity == null || chessView == null || relativeLayout == null) return;

        int sizeDp = 44;
        float density = activity.getResources().getDisplayMetrics().density;
        int sizePx = (int) (sizeDp * density + 0.5f);
        int paddingPx = (int) (10 * density + 0.5f);

        ImageView flipButton = new ImageView(activity);
        flipButton.setImageResource(R.drawable.ic_flip);
        flipButton.setBackgroundResource(R.drawable.bg_flip_button);
        flipButton.setPadding(paddingPx, paddingPx, paddingPx, paddingPx);
        flipButton.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
            flipButton.setElevation(4 * density);
        }
        flipButton.setOnClickListener(v -> {
            if (chessView != null) {
                chessView.toggleFlip();
            }
        });
        relativeLayout.addView(flipButton);

        RelativeLayout.LayoutParams flipParams = new RelativeLayout.LayoutParams(sizePx, sizePx);
        flipParams.addRule(RelativeLayout.ABOVE, R.id.button_group);
        flipParams.addRule(RelativeLayout.ALIGN_PARENT_RIGHT);
        flipParams.setMargins(0, 0,
                (int) (12 * density + 0.5f),
                (int) (-18 * density + 0.5f));
        flipButton.setLayoutParams(flipParams);
    }

    // Getters
    public ChessInfo getChessInfo() {
        return chessInfo;
    }

    public InfoSet getInfoSet() {
        return infoSet;
    }

    public ChessView getChessView() {
        return chessView;
    }

    public PvPActivityRound getRoundView() {
        return roundView;
    }

    public static MediaPlayer getBackMusic() {
        return backMusic;
    }

    public static MediaPlayer getSelectMusic() {
        return selectMusic;
    }

    public static MediaPlayer getClickMusic() {
        return clickMusic;
    }

    public static MediaPlayer getCaptureMusic() {
        return captureMusic;
    }

    public static MediaPlayer getCheckMusic() {
        return checkMusic;
    }

    public static MediaPlayer getWinMusic() {
        return winMusic;
    }

    public static Setting getSetting() {
        return setting;
    }

    public static int getMinClickDelayTime() {
        return MIN_CLICK_DELAY_TIME;
    }

    public static long getCurClickTime() {
        return curClickTime;
    }

    public static void setCurClickTime(long curClickTime) {
        PvPActivityInit.curClickTime = curClickTime;
    }

    public static long getLastClickTime() {
        return lastClickTime;
    }

    public static void setLastClickTime(long lastClickTime) {
        PvPActivityInit.lastClickTime = lastClickTime;
    }

    public void onStart() {
        playMusic(backMusic);
    }

    public void onPause() {
        stopMusic(backMusic);
    }

    public void onStop() {
        // 旧的双人存档（ChessInfo_pvp.bin / InfoSet_pvp.bin）已废弃：
        // 现在统一走 Utils.GameSaver 的 files/save/pvp.bin，且全仓没有读取方。
        // 这里改为空实现，避免每次切后台都序列化整棵对象树（含 positionHistory，体积可达 MB 级）。
    }

    public void onDestroy() {
        releaseMusic();
    }

    private void playMusic(MediaPlayer mediaPlayer) {
        if (mediaPlayer != null && !mediaPlayer.isPlaying()) {
            try {
                mediaPlayer.start();
            } catch (Exception e) {
                LogUtils.e("PvPActivityInit", "操作失败", e);
            }
        }
    }

    private void stopMusic(MediaPlayer mediaPlayer) {
        if (mediaPlayer != null && mediaPlayer.isPlaying()) {
            try {
                mediaPlayer.pause();
                mediaPlayer.seekTo(0);
            } catch (Exception e) {
                LogUtils.e("PvPActivityInit", "操作失败", e);
            }
        }
    }

    public static void playEffect(MediaPlayer mediaPlayer) {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.seekTo(0);
                mediaPlayer.start();
            } catch (Exception e) {
                LogUtils.e("PvPActivityInit", "操作失败", e);
            }
        }
    }

    /** 给菜单图标着色（暖金），在深色背景上更醒目；返回 mutate 后的 drawable */
    private static android.graphics.drawable.Drawable tintMenuIcon(android.content.Context ctx,
                                                                    int resId, int color) {
        android.graphics.drawable.Drawable d = androidx.core.content.ContextCompat
                .getDrawable(ctx, resId).mutate();
        DrawableCompat.setTint(d, color);
        return d;
    }
}
