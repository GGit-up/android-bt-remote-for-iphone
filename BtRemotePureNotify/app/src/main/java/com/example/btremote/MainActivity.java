package com.example.btremote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements HidController.Listener, AmsController.Listener {

    private static final int REQ_PERM = 2001;
    private static final int REQ_DISCOVERABLE = 2002;

    private BluetoothAdapter adapter;
    private boolean hidRegistered = false;
    private AmsController ams;

    private TextView hintText;
    private TextView subTitleText;
    private String iphoneBtName = "";
    private static final String TIP_TEXT = "先连遥控，再点「读歌名」连 iPhone。下拉通知栏也能遥控。";
    private final Runnable hintReset = () -> {
        if (hintText != null) {
            hintText.setText(TIP_TEXT);
            hintText.setTextColor(0xFF9AA0A6);
        }
    };
    private Button pairButton;
    private Button amsConnect;
    private TextView titleText;
    private TextView artistText;
    private ImageView coverImage;
    private ColorDrawable coverPlaceholder;
    private TextView playStateIcon;
    private SeekBar progressBar;
    private TextView elapsedText;
    private TextView durationText;
    private boolean seekingByUser = false;   // 用户正在拖动，暂停自动刷新以免打架

    // 播放进度：AMS PlaybackInfo = 状态,速率,已播放秒数；Duration = 总时长秒数
    private int playingState = 0;
    private double playbackRate = 1.0;
    private double elapsedBase = 0;
    private long elapsedRecvAt = 0;
    private double durationSec = 0;

    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            refreshProgress();
            main.postDelayed(this, 500);
        }
    };

    private void refreshProgress() {
        if (progressBar == null) return;
        double e = elapsedBase;
        if (playingState == 1 && elapsedRecvAt > 0) {
            e = elapsedBase + (System.currentTimeMillis() - elapsedRecvAt) / 1000.0 * playbackRate;
        }
        if (e < 0) e = 0;
        if (durationSec > 0 && e > durationSec) e = durationSec;
        // 用户正在拖动时，进度条位置交给手指，自动刷新只更新左侧时间（拖动回调里也会更新）
        if (!seekingByUser) {
            if (durationSec > 0) progressBar.setProgress((int) (e / durationSec * 1000));
            else progressBar.setProgress(0);
            elapsedText.setText(fmtTime(e));
        }
        durationText.setText(durationSec > 0 ? fmtTime(durationSec) : "--:--");
    }

    private String fmtTime(double sec) {
        int s = (int) sec;
        int m = s / 60;
        int ss = s % 60;
        return String.format("%02d:%02d", m, ss);
    }

    private AlertDialog deviceDialog;
    private ListView deviceListView;
    private ArrayAdapter<String> deviceAdapter;
    private final List<BluetoothDevice> deviceValues = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

    // 封面查询：内存缓存 + 失败去重，避免切歌反复请求
    private final ExecutorService coverExecutor = Executors.newSingleThreadExecutor();
    private final Map<String, Bitmap> coverCache = new LinkedHashMap<String, Bitmap>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
            return size() > 24;
        }
    };
    private final Set<String> coverFailed = new HashSet<>();
    private String lastCoverKey = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 只声明锁屏可见，不主动点亮、也不从亮屏广播拉起界面：
        // 那两个动作会让 ColorOS 重新激活唤醒状态，导致按电源键息屏被立刻顶回。
        // Activity 留在前台即可，息屏后再亮屏会直接显示在锁屏上。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        }
        HidController.get().init(this);
        HidController.get().setListener(this);
        ams = new AmsController(this);
        ams.setListener(this);
        buildUi();
        main.post(progressTick);
        requestPermissionsIfNeeded();
        startForegroundService();
        askBatteryOptimization();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        int bg = 0xFF121212, card = 0xFF1E1E1E, fg = 0xFFECEFF4, sub = 0xFF9AA0A6;
        getWindow().getDecorView().setBackgroundColor(bg);

        // 自适应：外层 ScrollView + fillViewport。装得下时内容被撑满整屏、不需要滚动；
        // 装不下（如底部提示溢出）时自动可滚动，保证没有内容被裁掉。
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        int p = dp(12);
        root.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText("蓝牙遥控器");
        title.setTextSize(16);
        title.setTextColor(fg);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        subTitleText = new TextView(this);
        updateSubTitle();
        subTitleText.setTextSize(11);
        subTitleText.setTextColor(sub);
        subTitleText.setGravity(Gravity.CENTER);
        subTitleText.setPadding(0, dp(2), 0, dp(8));
        root.addView(subTitleText);

        // 歌名 + 封面卡片：横向，左边封面，右边文字，整体加大
        LinearLayout trackCard = new LinearLayout(this);
        trackCard.setOrientation(LinearLayout.HORIZONTAL);
        trackCard.setBackgroundColor(card);
        trackCard.setPadding(dp(12), dp(12), dp(12), dp(12));
        trackCard.setMinimumHeight(dp(140));
        coverPlaceholder = new ColorDrawable(0xFF2A2A2A);
        coverImage = new ImageView(this);
        coverImage.setBackgroundColor(0xFF2A2A2A);
        coverImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverImage.setImageDrawable(coverPlaceholder);
        LinearLayout.LayoutParams cip = new LinearLayout.LayoutParams(dp(120), dp(120));
        cip.rightMargin = dp(12);
        cip.gravity = Gravity.CENTER_VERTICAL;
        coverImage.setLayoutParams(cip);
        trackCard.addView(coverImage);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setGravity(Gravity.CENTER_VERTICAL);

        // 歌名：允许长歌名完整换行，不再单行截断
        titleText = new TextView(this);
        titleText.setText("歌名未连接");
        titleText.setTextSize(19);
        titleText.setTextColor(fg);
        titleText.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        titleText.setSingleLine(false);
        titleText.setMaxLines(3);
        textCol.addView(titleText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        artistText = new TextView(this);
        artistText.setText("点右侧「读歌名」连接 iPhone");
        artistText.setTextSize(13);
        artistText.setTextColor(sub);
        artistText.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        artistText.setPadding(0, dp(6), 0, 0);
        artistText.setSingleLine(false);
        artistText.setMaxLines(3);
        textCol.addView(artistText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        trackCard.addView(textCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(trackCard);
        LinearLayout.LayoutParams tc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tc.bottomMargin = dp(8);
        trackCard.setLayoutParams(tc);

        // 播放状态 + 进度条：独立长框，放在封面/歌名卡片下方，占满整行
        LinearLayout playerBox = new LinearLayout(this);
        playerBox.setOrientation(LinearLayout.VERTICAL);
        playerBox.setBackgroundColor(card);
        playerBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        // 第一行：状态图标 + 已播放 / 总时长
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        playStateIcon = new TextView(this);
        playStateIcon.setText("⏸");
        playStateIcon.setTextSize(18);
        playStateIcon.setTextColor(0xFF66BB6A);
        playStateIcon.setPadding(0, 0, dp(10), 0);
        statusRow.addView(playStateIcon, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        elapsedText = new TextView(this);
        elapsedText.setText("00:00");
        elapsedText.setTextSize(13);
        elapsedText.setTextColor(fg);
        statusRow.addView(elapsedText, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView sep = new TextView(this);
        sep.setText(" / ");
        sep.setTextSize(13);
        sep.setTextColor(sub);
        statusRow.addView(sep);
        durationText = new TextView(this);
        durationText.setText("--:--");
        durationText.setTextSize(13);
        durationText.setTextColor(sub);
        statusRow.addView(durationText);
        playerBox.addView(statusRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        progressBar = new SeekBar(this);
        progressBar.setMax(1000);
        progressBar.setProgress(0);
        // 自定义外观：纤细的灰色轨道 + 绿色进度，和一个小长方形滑块（参考常见播放器）
        progressBar.setProgressDrawable(buildSeekTrack());
        progressBar.setThumb(buildSeekThumb());
        progressBar.setThumbOffset(dp(4));   // 滑块两端不越界
        progressBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int value, boolean fromUser) {
                if (!fromUser || durationSec <= 0) return;
                // 拖动时实时预览目标时间
                elapsedText.setText(fmtTime(value / 1000.0 * durationSec));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                seekingByUser = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                seekingByUser = false;
                if (durationSec <= 0 || ams == null || !ams.isConnected()) {
                    hintText.setText("请先连接读歌名再拖动进度");
                    hintText.setTextColor(0xFFEF5350);
                    main.removeCallbacks(hintReset);
                    main.postDelayed(hintReset, 2500);
                    refreshProgress();
                    return;
                }
                double target = sb.getProgress() / 1000.0 * durationSec;
                // 当前播放位置：用本地计时推算，作为第一步决策依据
                double now = elapsedBase;
                if (playingState == 1 && elapsedRecvAt > 0) {
                    now = elapsedBase + (System.currentTimeMillis() - elapsedRecvAt) / 1000.0 * playbackRate;
                }
                if (now < 0) now = 0;
                ams.seekTo(target, now);
            }
        });
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(26));
        pbp.topMargin = dp(6);
        progressBar.setLayoutParams(pbp);
        playerBox.addView(progressBar);
        root.addView(playerBox);
        LinearLayout.LayoutParams pbBox = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbBox.bottomMargin = dp(10);
        playerBox.setLayoutParams(pbBox);

        // 两个连接按钮并排，状态文字直接显示在按钮上
        LinearLayout rowConnect = new LinearLayout(this);
        rowConnect.setOrientation(LinearLayout.HORIZONTAL);
        pairButton = new Button(this);
        pairButton.setText("遥控未连接 · 去配对");
        pairButton.setBackgroundColor(0xFF2A2A2A);
        pairButton.setTextColor(fg);
        pairButton.setTextSize(11);
        pairButton.setSingleLine(true);
        pairButton.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pairButton.setOnClickListener(v -> {
            if (HidController.get().isConnected()) disconnect();
            else startPairing();
        });
        LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        rbp.rightMargin = dp(5);
        pairButton.setLayoutParams(rbp);
        rowConnect.addView(pairButton);

        amsConnect = new Button(this);
        amsConnect.setText("读歌名 · 连接 iPhone");
        amsConnect.setBackgroundColor(0xFF2A2A2A);
        amsConnect.setTextColor(fg);
        amsConnect.setTextSize(11);
        amsConnect.setSingleLine(true);
        amsConnect.setEllipsize(android.text.TextUtils.TruncateAt.END);
        amsConnect.setOnClickListener(v -> showDeviceDialog());
        LinearLayout.LayoutParams rap = new LinearLayout.LayoutParams(0, dp(44), 1f);
        rap.leftMargin = dp(5);
        amsConnect.setLayoutParams(rap);
        rowConnect.addView(amsConnect);

        // 手动刷新：验证期间不要点它；只有"iOS 推了时长"想留这版当日用时才用它兜底
        Button refreshBtn = new Button(this);
        refreshBtn.setText("↻");
        refreshBtn.setTextSize(15);
        refreshBtn.setBackgroundColor(0xFF2A2A2A);
        refreshBtn.setTextColor(0xFF66BB6A);
        refreshBtn.setPadding(0, 0, 0, 0);
        refreshBtn.setOnClickListener(v -> {
            if (ams == null || !ams.isConnected()) {
                hintText.setText("请先连接读歌名");
                hintText.setTextColor(0xFFEF5350);
                main.removeCallbacks(hintReset);
                main.postDelayed(hintReset, 2500);
                return;
            }
            ams.refreshNow();
            hintText.setText("↻ 正在刷新…");
            hintText.setTextColor(0xFF66BB6A);
            main.removeCallbacks(hintReset);
            main.postDelayed(hintReset, 2500);
        });
        LinearLayout.LayoutParams rfr = new LinearLayout.LayoutParams(dp(46), dp(44));
        rfr.leftMargin = dp(5);
        refreshBtn.setLayoutParams(rfr);
        rowConnect.addView(refreshBtn);
        root.addView(rowConnect);
        LinearLayout.LayoutParams rc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rc.bottomMargin = dp(12);
        rowConnect.setLayoutParams(rc);

        // 下一首：固定 140dp（用户确认的最大值），不再用 weight 撑满，避免音量键被顶到最底部
        Button next = darkButton("下一首  ▶▶", true,
                ViewGroup.LayoutParams.MATCH_PARENT, dp(140));
        next.setOnClickListener(v -> tap(0x01, "下一首"));
        root.addView(next);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(140));
        nl.leftMargin = dp(4);
        nl.rightMargin = dp(4);
        nl.gravity = Gravity.CENTER;
        nl.bottomMargin = dp(10);
        next.setLayoutParams(nl);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);
        Button prev = darkButton("◀◀  上一首", false, dp(140), dp(62));
        prev.setOnClickListener(v -> tap(0x02, "上一首"));
        Button play = darkButton("⏯  播放/暂停", false, dp(140), dp(62));
        play.setOnClickListener(v -> tap(0x04, "播放/暂停"));
        row1.addView(prev);
        LinearLayout.LayoutParams g1 = new LinearLayout.LayoutParams(dp(140), dp(62));
        g1.setMargins(0, 0, dp(10), 0);
        prev.setLayoutParams(g1);
        row1.addView(play, new LinearLayout.LayoutParams(dp(140), dp(62)));
        root.addView(row1);
        LinearLayout.LayoutParams r1l = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r1l.gravity = Gravity.CENTER;
        r1l.bottomMargin = dp(10);
        row1.setLayoutParams(r1l);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER);
        Button vd = darkButton("音量 −", false, dp(140), dp(50));
        vd.setOnClickListener(v -> tap(0x10, "音量减"));
        Button vu = darkButton("音量 +", false, dp(140), dp(50));
        vu.setOnClickListener(v -> tap(0x08, "音量加"));
        row2.addView(vd);
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(dp(140), dp(50));
        g2.setMargins(0, 0, dp(10), 0);
        vd.setLayoutParams(g2);
        row2.addView(vu, new LinearLayout.LayoutParams(dp(140), dp(50)));
        root.addView(row2);
        LinearLayout.LayoutParams r2l = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2l.gravity = Gravity.CENTER;
        r2l.bottomMargin = dp(10);
        row2.setLayoutParams(r2l);

        // 底部信息只占一行：平时显示连接说明，按键时临时变成按键反馈，3 秒后恢复说明
        hintText = new TextView(this);
        hintText.setText(TIP_TEXT);
        hintText.setTextSize(11);
        hintText.setTextColor(sub);
        hintText.setGravity(Gravity.CENTER);
        hintText.setPadding(dp(8), dp(4), dp(8), dp(2));
        root.addView(hintText);

        // 交给 ScrollView：装得下时 fillViewport 撑满整屏不滚动，装不下时自动可滚动
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(scroll);
    }

    // 进度条外观：轨道纤细（居中 6dp），上下留出透明区把触摸高度撑到 26dp 便于手指拖动
    private Drawable buildSeekTrack() {
        int trackH = dp(6);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0xFF3A3A3A);
        bg.setCornerRadius(trackH / 2f);

        GradientDrawable prog = new GradientDrawable();
        prog.setShape(GradientDrawable.RECTANGLE);
        prog.setColor(0xFF66BB6A);
        prog.setCornerRadius(trackH / 2f);

        ClipDrawable progressClip = new ClipDrawable(prog, Gravity.START, ClipDrawable.HORIZONTAL);
        ClipDrawable secondaryClip = new ClipDrawable(
                new ColorDrawable(0x00000000), Gravity.START, ClipDrawable.HORIZONTAL);

        LayerDrawable ld = new LayerDrawable(new Drawable[]{bg, secondaryClip, progressClip});
        ld.setId(0, android.R.id.background);
        ld.setId(1, android.R.id.secondaryProgress);
        ld.setId(2, android.R.id.progress);
        // 控件高 26dp，轨道只占中间 6dp：上下各缩进 10dp，保证触摸区大但视觉纤细
        int vInset = dp(10);
        ld.setLayerInset(0, 0, vInset, 0, vInset);
        ld.setLayerInset(1, 0, vInset, 0, vInset);
        ld.setLayerInset(2, 0, vInset, 0, vInset);
        return ld;
    }

    // 小长方形滑块：宽 6dp 高 20dp、圆角、浅色，像常见播放器的拖拽把手
    private Drawable buildSeekThumb() {
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.RECTANGLE);
        thumb.setSize(dp(6), dp(20));
        thumb.setCornerRadius(dp(3));
        thumb.setColor(0xFFECEFF4);
        return thumb;
    }

    private Button darkButton(String text, boolean primary, int w, int h) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(primary ? 16 : 13);
        b.setBackgroundColor(primary ? 0xFF1976D2 : 0xFF2A2A2A);
        b.setTextColor(primary ? 0xFFFFFFFF : 0xFFECEFF4);
        b.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        return b;
    }

    private void tap(int mask, String name) {
        HidController.get().sendKey(mask, name);
    }

    @Override
    public void onKey(String label) {
        main.post(() -> {
            hintText.setText(label + "  ✓");
            hintText.setTextColor(0xFF66BB6A);
            hintText.removeCallbacks(hintReset);
            hintText.postDelayed(hintReset, 3000);
        });
    }

    @Override
    public void onConnection(boolean connected, String name) {
        main.post(() -> {
            if (connected) {
                String n = name == null ? "" : name;
                iphoneBtName = n;   // 记下 iPhone 蓝牙名，刷新第二行
                updateSubTitle();
                if (n.length() > 10) n = n.substring(0, 10) + "…";
                pairButton.setText("遥控已连接 · " + n);
                pairButton.setTextColor(0xFF66BB6A);
            } else {
                String n = name == null ? "" : name;
                if (!n.contains("权限")) {
                    iphoneBtName = "";   // 断开后第二行回到 iPhone 占位
                    updateSubTitle();
                }
                if (n.contains("权限")) pairButton.setText("遥控权限未授予");
                else pairButton.setText("遥控未连接 · 去配对");
                pairButton.setTextColor(0xFFECEFF4);
            }
        });
    }

    @Override
    public void onRegistered(boolean registered) {
        main.post(() -> {
            if (!registered) {
                pairButton.setText("HID 未注册 · 重试");
                pairButton.setTextColor(0xFFEF5350);
            }
        });
    }

    @Override
    public void onTrack(String artist, String album, String title) {
        main.post(() -> {
            String t = title == null ? "" : title;
            String a = artist == null ? "" : artist;
            String b = album == null ? "" : album;
            titleText.setText(t.isEmpty() ? "—" : t);
            String sub = a + (a.isEmpty() || b.isEmpty() ? "" : " · ") + b;
            artistText.setText(sub.isEmpty() ? "未知歌手 / 专辑" : sub);
            loadCover(a, b, t);
            // 歌名同步到常驻通知（不动通知样式，只更新文字）
            Intent nt = new Intent(RemoteService.ACTION_TRACK);
            nt.setPackage(getPackageName());
            nt.putExtra(RemoteService.EXTRA_TITLE, t);
            nt.putExtra(RemoteService.EXTRA_ARTIST, sub);
            sendBroadcast(nt);
        });
    }

    @Override
    public void onPlayback(int state, double rate, double elapsed, long receivedAtMs) {
        main.post(() -> {
            playingState = state;
            playbackRate = rate;
            elapsedBase = elapsed;
            elapsedRecvAt = receivedAtMs;
            if (playStateIcon != null) {
                // 0=暂停 1=播放 2=快退 3=快进
                playStateIcon.setText(state == 1 ? "▶" : (state == 0 ? "⏸" : "⏩"));
                playStateIcon.setTextColor(state == 1 ? 0xFF66BB6A : 0xFFFFCA28);
            }
            refreshProgress();
        });
    }

    @Override
    public void onDuration(double seconds) {
        main.post(() -> {
            durationSec = seconds;
            refreshProgress();
        });
    }

    @Override
    public void onStatus(String status) {
        main.post(() -> {
            String s = status == null ? "" : status;
            if (s.length() > 18) s = s.substring(0, 18) + "…";
            amsConnect.setText(s.isEmpty() ? "读歌名 · 连接 iPhone" : s);
        });
    }

    @Override
    public void onSeekResult(String message) {
        main.post(() -> {
            String m = message == null ? "" : message;
            hintText.setText("进度跳转：" + m);
            hintText.setTextColor(0xFF66BB6A);
            hintText.removeCallbacks(hintReset);
            hintText.postDelayed(hintReset, 3000);
        });
    }

    @Override
    public void onDevicesFound(List<BluetoothDevice> devices) {
        main.post(() -> {
            for (BluetoothDevice d : devices) addDevice(d);
            refreshDialog();
        });
    }

    /* ---------------- 封面查询：iTunes Search API + 缓存 ---------------- */

    private void loadCover(String artist, String album, String title) {
        String key = artist + "|" + album + "|" + title;
        if (key.equals(lastCoverKey)) return;
        lastCoverKey = key;

        Bitmap cached = coverCache.get(key);
        if (cached != null) {
            coverImage.setImageBitmap(cached);
            return;
        }
        coverImage.setImageDrawable(coverPlaceholder);
        if (coverFailed.contains(key)) return;

        coverExecutor.execute(() -> {
            String url = findArtworkUrl(artist, album, title);
            Bitmap bmp = url == null ? null : downloadBitmap(url);
            if (bmp == null) coverFailed.add(key);
            else coverCache.put(key, bmp);
            final Bitmap result = bmp;
            main.post(() -> {
                if (key.equals(lastCoverKey)) {
                    if (result != null) coverImage.setImageBitmap(result);
                    else coverImage.setImageDrawable(coverPlaceholder);
                }
            });
        });
    }

    private String findArtworkUrl(String artist, String album, String title) {
        String a = trim(artist), b = trim(album), t = trim(title);
        String[] queries = {trim(a + " " + t), t, trim(a + " " + b), b};

        // 1) iTunes：不要锁 country=cn，中文歌在中国区商店经常查不到
        String[] countries = {"", "hk", "us"};
        for (String q : queries) {
            if (q.isEmpty()) continue;
            for (String country : countries) {
                String art = itunesArtwork(q, "song", country);
                if (art != null) return art;
            }
        }
        for (String q : queries) {
            if (q.isEmpty()) continue;
            String art = itunesArtwork(q, "album", "hk");
            if (art != null) return art;
        }

        // 2) 网易云备用：搜索拿歌曲 id，再查详情取 album.picUrl
        for (String q : queries) {
            if (q.isEmpty()) continue;
            String art = neteaseArtwork(q);
            if (art != null) return art;
        }
        return null;
    }

    private String itunesArtwork(String term, String entity, String country) {
        try {
            String u = "https://itunes.apple.com/search?term="
                    + URLEncoder.encode(term, "UTF-8")
                    + "&entity=" + entity + "&limit=3";
            if (!country.isEmpty()) u += "&country=" + country;
            JSONObject root = new JSONObject(httpGet(u));
            JSONArray arr = root.optJSONArray("results");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String art = arr.getJSONObject(i).optString("artworkUrl100", "");
                    if (!art.isEmpty()) return art.replace("100x100bb", "600x600bb");
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String neteaseArtwork(String term) {
        try {
            String u = "https://music.163.com/api/search/get?s="
                    + URLEncoder.encode(term, "UTF-8") + "&type=1&limit=3";
            JSONObject root = new JSONObject(httpGet(u));
            JSONObject result = root.optJSONObject("result");
            JSONArray songs = result == null ? null : result.optJSONArray("songs");
            if (songs == null || songs.length() == 0) return null;

            StringBuilder ids = new StringBuilder("[");
            int n = Math.min(3, songs.length());
            for (int i = 0; i < n; i++) {
                if (i > 0) ids.append(",");
                ids.append(songs.getJSONObject(i).optLong("id", 0));
            }
            ids.append("]");
            String du = "https://music.163.com/api/song/detail/?ids="
                    + URLEncoder.encode(ids.toString(), "UTF-8");
            JSONObject droot = new JSONObject(httpGet(du));
            JSONArray ds = droot.optJSONArray("songs");
            if (ds != null) {
                for (int i = 0; i < ds.length(); i++) {
                    JSONObject alb = ds.getJSONObject(i).optJSONObject("album");
                    String pic = alb == null ? "" : alb.optString("picUrl", "");
                    if (!pic.isEmpty()) return pic;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private String httpGet(String urlStr) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(urlStr).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestMethod("GET");
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) BtRemote/1.0");
        c.setRequestProperty("Referer", "https://music.163.com/");
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(c.getInputStream(), "UTF-8"))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }

    private Bitmap downloadBitmap(String urlStr) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) BtRemote/1.0");
            c.setRequestProperty("Referer", "https://music.163.com/");
            return BitmapFactory.decodeStream(c.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /* ---------------- 设备列表 ---------------- */

    private void addDevice(BluetoothDevice d) {
        if (d == null) return;
        for (BluetoothDevice e : deviceValues) {
            if (e.getAddress().equals(d.getAddress())) return;
        }
        deviceValues.add(d);
    }

    private String label(BluetoothDevice d) {
        String name = d.getName();
        return (name != null && !name.isEmpty() ? name : "未命名设备") + "  [" + d.getAddress() + "]";
    }

    private void showDeviceDialog() {
        deviceValues.clear();
        for (BluetoothDevice d : ams.getBondedDevices()) addDevice(d);
        ams.startScan();

        deviceAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(0xFFECEFF4);
                }
                return v;
            }
        };
        deviceListView = new ListView(this);
        deviceListView.setBackgroundColor(0xFF1E1E1E);
        deviceListView.setDividerHeight(dp(1));
        deviceListView.setAdapter(deviceAdapter);
        deviceListView.setOnItemClickListener((parent, view, position, id) -> {
            BluetoothDevice picked = deviceValues.get(position);
            if (deviceDialog != null) deviceDialog.dismiss();
            ams.connect(picked);
        });
        refreshDialog();

        deviceDialog = new AlertDialog.Builder(this)
                .setTitle("选择 iPhone 读取歌名")
                .setMessage("先点列表里的 iPhone 连接读歌名；连接前请确保遥控已连上")
                .setView(deviceListView)
                .setNegativeButton("取消", null)
                .create();
        deviceDialog.setOnDismissListener(d -> ams.stopScan());
        deviceDialog.show();
    }

    private void refreshDialog() {
        if (deviceAdapter == null) return;
        deviceAdapter.clear();
        for (BluetoothDevice d : deviceValues) deviceAdapter.add(label(d));
        deviceAdapter.notifyDataSetChanged();
    }

    /* ---------------- 蓝牙 / 权限 ---------------- */

    private void requestPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String[] need = {
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
            };
            boolean all = true;
            for (String p : need) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) all = false;
            }
            if (!all) {
                requestPermissions(need, REQ_PERM);
                return;
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_PERM);
                return;
            }
        }
        initHid();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_PERM) return;
        boolean ok = results.length > 0;
        for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
        if (ok) initHid();
        else onConnection(false, "权限未授予");
    }

    private void startForegroundService() {
        try {
            Intent i = new Intent(this, RemoteService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
            else startService(i);
        } catch (Exception ignored) {
        }
    }

    private void askBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                try {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void initHid() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        if (adapter == null) { onConnection(false, "无蓝牙"); return; }
        if (!adapter.isEnabled()) { onConnection(false, "蓝牙未开启"); return; }
        try {
            boolean ok = adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.HID_DEVICE
                            && proxy instanceof android.bluetooth.BluetoothHidDevice) {
                        android.bluetooth.BluetoothHidDevice hid =
                                (android.bluetooth.BluetoothHidDevice) proxy;
                        HidController.get().setHid(hid);
                        registerHidApp(hid);
                    }
                }
                @Override
                public void onServiceDisconnected(int profile) {
                    HidController.get().setHid(null);
                    hidRegistered = false;
                }
            }, BluetoothProfile.HID_DEVICE);
            if (!ok) onRegistered(false);
        } catch (SecurityException e) {
            onConnection(false, "权限被拒");
        }
    }

    // 第二行：本机蓝牙名 → iPhone 蓝牙名（本机名随时可得，iPhone 名连上 A 通道后填入）
    private void updateSubTitle() {
        if (subTitleText == null) return;
        String left = localDeviceName();
        String right = (iphoneBtName == null || iphoneBtName.trim().isEmpty()) ? "iPhone" : iphoneBtName.trim();
        subTitleText.setText(left + "  →  " + right);
    }

    // 取当前安卓机自己的蓝牙名，供设备名与配对提示共用；换任何手机都自动跟着变
    private String localDeviceName() {
        try {
            android.bluetooth.BluetoothAdapter ba = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (ba != null) {
                String n = ba.getName();
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Exception ignored) {
        }
        return "安卓手机";
    }

    private void registerHidApp(android.bluetooth.BluetoothHidDevice hid) {
        byte[] descriptor = new byte[]{
                0x05, (byte) 0x0C, 0x09, 0x01, (byte) 0xA1, 0x01,
                (byte) 0x85, 0x01,
                0x09, (byte) 0xB5, 0x09, (byte) 0xB6, 0x09, (byte) 0xCD,
                0x09, (byte) 0xE9, 0x09, (byte) 0xEA,
                0x15, 0x00, 0x25, 0x01, 0x75, 0x01,
                (byte) 0x95, 0x05, (byte) 0x81, 0x02,
                (byte) 0x95, 0x03, (byte) 0x81, 0x01,
                (byte) 0xC0
        };
        android.bluetooth.BluetoothHidDeviceAppSdpSettings sdp =
                new android.bluetooth.BluetoothHidDeviceAppSdpSettings(
                        localDeviceName() + " 遥控器", "媒体播放遥控", "WorkBuddy",
                        android.bluetooth.BluetoothHidDevice.SUBCLASS1_KEYBOARD, descriptor);

        android.bluetooth.BluetoothHidDevice.Callback cb =
                new android.bluetooth.BluetoothHidDevice.Callback() {
            @Override
            public void onAppStatusChanged(android.bluetooth.BluetoothDevice device, boolean registered) {
                hidRegistered = registered;
                onRegistered(registered);
            }
            @Override
            public void onConnectionStateChanged(android.bluetooth.BluetoothDevice device, int state) {
                if (state == BluetoothProfile.STATE_CONNECTED) {
                    HidController.get().setDevice(device);
                    onConnection(true, device != null ? String.valueOf(device.getName()) : "设备");
                } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    HidController.get().setDevice(null);
                    onConnection(false, "未连接");
                }
            }
        };
        try {
            hidRegistered = hid.registerApp(sdp, null, null, command -> command.run(), cb);
            if (!hidRegistered) onRegistered(false);
        } catch (SecurityException e) {
            onRegistered(false);
        }
    }

    private void startPairing() {
        if (!hidRegistered) {
            Toast.makeText(this, "HID 尚未就绪，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300);
            startActivityForResult(i, REQ_DISCOVERABLE);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DISCOVERABLE) {
            Toast.makeText(this, "去 iPhone：设置 → 蓝牙 → 选择「" + localDeviceName() + " 遥控器」", Toast.LENGTH_LONG).show();
        }
    }

    private void disconnect() {
        HidController.get().disconnect();
        onConnection(false, "未连接");
    }

    @Override
    public void onBackPressed() {
        // 不销毁界面，只退到后台；保证亮屏时能立刻拉回锁屏显示
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(progressTick);
        coverExecutor.shutdownNow();
        HidController.get().setListener(null);
        if (ams != null) ams.disconnect();
        super.onDestroy();
    }
}
