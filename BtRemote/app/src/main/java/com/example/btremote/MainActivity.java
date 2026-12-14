package com.example.btremote;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_PERM = 2001;
    private static final int REQ_DISCOVERABLE = 2002;

    private BluetoothAdapter adapter;
    private BluetoothHidDevice hid;
    private BluetoothDevice connectedDevice;
    private boolean hidRegistered = false;

    private TextView statusText;
    private TextView diagText;
    private TextView logText;
    private Button pairButton;
    private final StringBuilder log = new StringBuilder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        buildUi();
        requestPermissionsIfNeeded();
        startForegroundService();
        askBatteryOptimization();
        if (getIntent() != null && getIntent().getBooleanExtra("from_screen_on", false)) {
            wakeAndShow();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("from_screen_on", false)) {
            wakeAndShow();
        }
    }

    private void wakeAndShow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP,
                        "btremote:wake");
                wl.acquire(3000);
            }
        } catch (Exception ignored) {
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private String buildDiag() {
        android.content.SharedPreferences sp = getSharedPreferences(RemoteService.PREFS, MODE_PRIVATE);
        int n = sp.getInt("sysCount", 0);
        String t = sp.getString("lastTime", "-");
        String act = sp.getString("lastAction", "-");
        String res = sp.getString("lastResult", "-");
        return "【自检】系统亮屏广播收到 " + n + " 次\n"
                + "最近：" + act + " " + t + " → " + res
                + "\n（测试：锁屏→亮屏→回来看这个数字是否+1）";
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (diagText != null) diagText.setText(buildDiag());
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        root.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText("蓝牙遥控器 · 自检版");
        title.setTextSize(17);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        TextView sub = new TextView(this);
        sub.setText("一加 Ace 6T  →  iPhone 16 Pro Max");
        sub.setTextSize(12);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(4), 0, dp(10));
        root.addView(sub);

        diagText = new TextView(this);
        diagText.setTextSize(12);
        diagText.setTextColor(0xFF1B5E20);
        diagText.setBackgroundColor(0xFFE8F5E9);
        diagText.setPadding(dp(10), dp(8), dp(10), dp(8));
        diagText.setText(buildDiag());
        root.addView(diagText);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.bottomMargin = dp(12);
        diagText.setLayoutParams(dlp);

        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackgroundColor(0xFFEEEEEE);
        statusCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        statusText = new TextView(this);
        statusText.setText("未连接");
        statusText.setTextSize(14);
        statusCard.addView(statusText);
        pairButton = new Button(this);
        pairButton.setText("去配对");
        pairButton.setOnClickListener(v -> startPairing());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(8);
        statusCard.addView(pairButton, bp);
        root.addView(statusCard);
        LinearLayout.LayoutParams sc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sc.bottomMargin = dp(22);
        statusCard.setLayoutParams(sc);

        Button next = bigButton("下一首  ▶▶", 0xFF1565C0, 0xFFFFFFFF, dp(300), dp(120));
        next.setOnClickListener(v -> sendKey(0x01, "下一首"));
        root.addView(next);
        LinearLayout.LayoutParams nl = (LinearLayout.LayoutParams) next.getLayoutParams();
        nl.gravity = Gravity.CENTER;
        nl.bottomMargin = dp(18);
        next.setLayoutParams(nl);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);
        Button prev = midButton("◀◀  上一首");
        prev.setOnClickListener(v -> sendKey(0x02, "上一首"));
        Button play = midButton("⏯  播放/暂停");
        play.setOnClickListener(v -> sendKey(0x04, "播放/暂停"));
        row1.addView(prev);
        LinearLayout.LayoutParams g1 = new LinearLayout.LayoutParams(dp(140), dp(70));
        g1.setMargins(0, 0, dp(10), 0);
        prev.setLayoutParams(g1);
        row1.addView(play, new LinearLayout.LayoutParams(dp(140), dp(70)));
        root.addView(row1);
        LinearLayout.LayoutParams r1l = (LinearLayout.LayoutParams) row1.getLayoutParams();
        r1l.bottomMargin = dp(14);
        row1.setLayoutParams(r1l);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER);
        Button vd = midButton("音量 −");
        vd.setOnClickListener(v -> sendKey(0x08, "音量减"));
        Button vu = midButton("音量 +");
        vu.setOnClickListener(v -> sendKey(0x10, "音量加"));
        row2.addView(vd);
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(dp(140), dp(56));
        g2.setMargins(0, 0, dp(10), 0);
        vd.setLayoutParams(g2);
        row2.addView(vu, new LinearLayout.LayoutParams(dp(140), dp(56)));
        root.addView(row2);
        LinearLayout.LayoutParams r2l = (LinearLayout.LayoutParams) row2.getLayoutParams();
        r2l.bottomMargin = dp(20);
        row2.setLayoutParams(r2l);

        TextView hint = new TextView(this);
        hint.setText("按键有震动反馈。锁屏亮屏后可直接操作，无需解锁。\niPhone 需关闭「设置 → 声音与触觉反馈 → 用按钮更改」，音量键才会只控制媒体音量。");
        hint.setTextSize(12);
        hint.setPadding(dp(12), dp(10), dp(12), dp(10));
        hint.setBackgroundColor(0xFFEEEEEE);
        root.addView(hint);
        LinearLayout.LayoutParams hl = (LinearLayout.LayoutParams) hint.getLayoutParams();
        hl.bottomMargin = dp(10);
        hint.setLayoutParams(hl);

        logText = new TextView(this);
        logText.setTextSize(12);
        logText.setText("准备就绪。");
        root.addView(logText);

        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(scroll);
    }

    private Button bigButton(String text, int bg, int fg, int w, int h) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setBackgroundColor(bg);
        b.setTextColor(fg);
        b.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        return b;
    }

    private Button midButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13);
        return b;
    }

    private void appendLog(String s) {
        log.insert(0, s + "\n");
        if (log.length() > 600) log.setLength(600);
        main.post(() -> logText.setText(log.toString()));
    }

    private void requestPermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String[] need = {Manifest.permission.BLUETOOTH_CONNECT};
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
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
        if (ok) {
            initHid();
        } else {
            setStatus("权限未授予", false);
            appendLog("需要「附近的设备」权限才能使用蓝牙");
        }
    }

    private void startForegroundService() {
        try {
            Intent i = new Intent(this, RemoteService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(i);
            } else {
                startService(i);
            }
            sendBroadcast(new Intent(RemoteService.ACTION_SCREEN_ON));
        } catch (Exception e) {
            appendLog("后台服务启动失败：" + e.getMessage());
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
        if (adapter == null) {
            setStatus("无蓝牙适配器", false);
            appendLog("本机没有蓝牙");
            return;
        }
        if (!adapter.isEnabled()) {
            setStatus("蓝牙未开启", false);
            appendLog("请先打开蓝牙");
            return;
        }
        try {
            boolean ok = adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.HID_DEVICE && proxy instanceof BluetoothHidDevice) {
                        hid = (BluetoothHidDevice) proxy;
                        registerHidApp();
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    hid = null;
                    hidRegistered = false;
                }
            }, BluetoothProfile.HID_DEVICE);
            if (!ok) {
                setStatus("HID 角色不可用", false);
                appendLog("系统未受理 HID 角色请求");
            }
        } catch (SecurityException e) {
            setStatus("权限被拒", false);
            appendLog("蓝牙权限被系统拒绝");
        }
    }

    private void registerHidApp() {
        byte[] descriptor = new byte[]{
                0x05, (byte) 0x0C,
                0x09, 0x01,
                (byte) 0xA1, 0x01,
                (byte) 0x85, 0x01,
                0x09, (byte) 0xB5,
                0x09, (byte) 0xB6,
                0x09, (byte) 0xCD,
                0x09, (byte) 0xE9,
                0x09, (byte) 0xEA,
                0x15, 0x00,
                0x25, 0x01,
                0x75, 0x01,
                (byte) 0x95, 0x05,
                (byte) 0x81, 0x02,
                (byte) 0x95, 0x03,
                (byte) 0x81, 0x01,
                (byte) 0xC0
        };
        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                "一加 Ace 6T 遥控器", "媒体播放遥控", "WorkBuddy",
                BluetoothHidDevice.SUBCLASS1_KEYBOARD, descriptor);

        BluetoothHidDevice.Callback cb = new BluetoothHidDevice.Callback() {
            @Override
            public void onAppStatusChanged(BluetoothDevice device, boolean registered) {
                hidRegistered = registered;
                main.post(() -> {
                    if (registered) {
                        appendLog("HID 设备已注册，等待 iPhone 配对");
                    } else {
                        setStatus("未注册", false);
                    }
                });
            }

            @Override
            public void onConnectionStateChanged(BluetoothDevice device, int state) {
                final BluetoothDevice dev = device;
                main.post(() -> {
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        connectedDevice = dev;
                        setStatus("已连接 · " + (dev != null ? dev.getName() : "设备"), true);
                        appendLog("HID 连接已建立");
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        connectedDevice = null;
                        setStatus("未连接", false);
                        appendLog("HID 连接断开");
                    }
                });
            }
        };
        try {
            boolean r = hid.registerApp(sdp, null, null, command -> command.run(), cb);
            hidRegistered = r;
            if (!r) {
                setStatus("HID 注册失败", false);
                appendLog("registerApp 返回 false");
            }
        } catch (SecurityException e) {
            setStatus("权限被拒", false);
            appendLog("registerApp 被权限拒绝");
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
        } catch (Exception e) {
            appendLog("无法开启可被发现：" + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DISCOVERABLE) {
            appendLog("手机可被发现 5 分钟，请在 iPhone 蓝牙设置里选择本机配对");
            Toast.makeText(this, "现在去 iPhone：设置 → 蓝牙 → 选择「一加 Ace 6T 遥控器」", Toast.LENGTH_LONG).show();
        }
    }

    private void sendKey(int bitmask, String name) {
        vibrate();
        if (hid == null || connectedDevice == null) {
            appendLog("未连接，发送失败：" + name);
            Toast.makeText(this, "请先与 iPhone 配对连接", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            byte[] press = new byte[]{(byte) bitmask};
            byte[] release = new byte[]{0x00};
            boolean ok = hid.sendReport(connectedDevice, 1, press);
            if (ok) {
                main.postDelayed(() -> {
                    try {
                        hid.sendReport(connectedDevice, 1, release);
                    } catch (Exception ignored) {
                    }
                }, 60);
                appendLog("已发送：" + name);
            } else {
                appendLog("发送失败：" + name);
            }
        } catch (SecurityException e) {
            appendLog("发送被权限拒绝");
        } catch (Exception e) {
            appendLog("发送异常：" + e.getMessage());
        }
    }

    private void vibrate() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    v.vibrate(35);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void setStatus(String s, boolean connected) {
        main.post(() -> {
            statusText.setText(s);
            statusText.setTextColor(connected ? 0xFF2E7D32 : 0xFFC62828);
            pairButton.setText(connected ? "断开连接" : "去配对");
        });
        if (connected) {
            pairButton.setOnClickListener(v -> disconnect());
        } else {
            pairButton.setOnClickListener(v -> startPairing());
        }
    }

    private void disconnect() {
        if (hid != null && connectedDevice != null) {
            try {
                hid.disconnect(connectedDevice);
            } catch (Exception ignored) {
            }
        }
        connectedDevice = null;
        setStatus("未连接", false);
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
