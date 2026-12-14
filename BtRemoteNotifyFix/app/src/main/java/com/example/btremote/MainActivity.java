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
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity implements HidController.Listener, AmsController.Listener {

    private static final int REQ_PERM = 2001;
    private static final int REQ_DISCOVERABLE = 2002;

    private BluetoothAdapter adapter;
    private boolean hidRegistered = false;
    private AmsController ams;

    private TextView statusText;
    private TextView hintText;
    private Button pairButton;
    private TextView titleText;
    private TextView artistText;
    private TextView amsStatusText;
    private AlertDialog deviceDialog;
    private ListView deviceListView;
    private ArrayAdapter<String> deviceAdapter;
    private final List<BluetoothDevice> deviceValues = new ArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());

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
        HidController.get().init(this);
        HidController.get().setListener(this);
        ams = new AmsController(this);
        ams.setListener(this);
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
        if (intent != null && intent.getBooleanExtra("from_screen_on", false)) wakeAndShow();
    }

    private void wakeAndShow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock wl = pm.newWakeLock(
                        PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "btremote:wake");
                wl.acquire(3000);
            }
        } catch (Exception ignored) {}
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        int bg = 0xFF121212, card = 0xFF1E1E1E, fg = 0xFFECEFF4, sub = 0xFF9AA0A6;
        getWindow().getDecorView().setBackgroundColor(bg);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        int p = dp(20);
        root.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText("蓝牙遥控器");
        title.setTextSize(17);
        title.setTextColor(fg);
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        TextView subT = new TextView(this);
        subT.setText("一加 Ace 6T  →  iPhone 16 Pro Max");
        subT.setTextSize(12);
        subT.setTextColor(sub);
        subT.setGravity(Gravity.CENTER);
        subT.setPadding(0, dp(4), 0, dp(14));
        root.addView(subT);

        LinearLayout trackCard = new LinearLayout(this);
        trackCard.setOrientation(LinearLayout.VERTICAL);
        trackCard.setBackgroundColor(card);
        trackCard.setPadding(dp(14), dp(16), dp(14), dp(16));
        trackCard.setGravity(Gravity.CENTER);
        titleText = new TextView(this);
        titleText.setText("歌名未连接");
        titleText.setTextSize(16);
        titleText.setTextColor(fg);
        titleText.setGravity(Gravity.CENTER);
        trackCard.addView(titleText);
        artistText = new TextView(this);
        artistText.setText("点下方按钮连接 iPhone 读取歌名");
        artistText.setTextSize(12);
        artistText.setTextColor(sub);
        artistText.setGravity(Gravity.CENTER);
        artistText.setPadding(0, dp(6), 0, 0);
        trackCard.addView(artistText);
        amsStatusText = new TextView(this);
        amsStatusText.setTextSize(11);
        amsStatusText.setTextColor(sub);
        amsStatusText.setGravity(Gravity.CENTER);
        amsStatusText.setPadding(0, dp(6), 0, 0);
        trackCard.addView(amsStatusText);
        root.addView(trackCard);
        LinearLayout.LayoutParams tc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tc.bottomMargin = dp(10);
        trackCard.setLayoutParams(tc);

        Button amsConnect = new Button(this);
        amsConnect.setText("连接 iPhone 读歌名");
        amsConnect.setBackgroundColor(0xFF2A2A2A);
        amsConnect.setTextColor(fg);
        amsConnect.setOnClickListener(v -> showDeviceDialog());
        LinearLayout.LayoutParams ac = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ac.bottomMargin = dp(6);
        amsConnect.setLayoutParams(ac);
        root.addView(amsConnect);

        Button notifRefresh = new Button(this);
        notifRefresh.setText("刷新通知栏遥控");
        notifRefresh.setBackgroundColor(0xFF2A2A2A);
        notifRefresh.setTextColor(fg);
        notifRefresh.setOnClickListener(v -> {
            RemoteService.refresh(this);
            Toast.makeText(this, "已重新发送通知栏遥控", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams nr = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nr.bottomMargin = dp(6);
        notifRefresh.setLayoutParams(nr);
        root.addView(notifRefresh);

        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackgroundColor(card);
        statusCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        statusText = new TextView(this);
        statusText.setText("遥控未连接");
        statusText.setTextSize(14);
        statusText.setTextColor(0xFFEF5350);
        statusCard.addView(statusText);
        pairButton = new Button(this);
        pairButton.setText("遥控去配对");
        pairButton.setBackgroundColor(0xFF2A2A2A);
        pairButton.setTextColor(fg);
        pairButton.setOnClickListener(v -> startPairing());
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(8);
        statusCard.addView(pairButton, bp);
        root.addView(statusCard);
        LinearLayout.LayoutParams sc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sc.bottomMargin = dp(18);
        statusCard.setLayoutParams(sc);

        Button next = darkButton("下一首  ▶▶", true, dp(300), dp(118));
        next.setOnClickListener(v -> tap(0x01, "下一首"));
        root.addView(next);
        LinearLayout.LayoutParams nl = (LinearLayout.LayoutParams) next.getLayoutParams();
        nl.gravity = Gravity.CENTER;
        nl.bottomMargin = dp(18);
        next.setLayoutParams(nl);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);
        Button prev = darkButton("◀◀  上一首", false, dp(140), dp(70));
        prev.setOnClickListener(v -> tap(0x02, "上一首"));
        Button play = darkButton("⏯  播放/暂停", false, dp(140), dp(70));
        play.setOnClickListener(v -> tap(0x04, "播放/暂停"));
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
        Button vd = darkButton("音量 −", false, dp(140), dp(56));
        vd.setOnClickListener(v -> tap(0x10, "音量减"));
        Button vu = darkButton("音量 +", false, dp(140), dp(56));
        vu.setOnClickListener(v -> tap(0x08, "音量加"));
        row2.addView(vd);
        LinearLayout.LayoutParams g2 = new LinearLayout.LayoutParams(dp(140), dp(56));
        g2.setMargins(0, 0, dp(10), 0);
        vd.setLayoutParams(g2);
        row2.addView(vu, new LinearLayout.LayoutParams(dp(140), dp(56)));
        root.addView(row2);
        LinearLayout.LayoutParams r2l = (LinearLayout.LayoutParams) row2.getLayoutParams();
        r2l.bottomMargin = dp(18);
        row2.setLayoutParams(r2l);

        TextView tip = new TextView(this);
        tip.setText("连接顺序：先把「遥控」连上，再点上方按钮读歌名（反过来可能连不上遥控）。\n下拉通知栏也能遥控。iPhone 需关闭「设置 → 声音与触觉反馈 → 用按钮更改」，音量键才只控媒体音量。");
        tip.setTextSize(12);
        tip.setTextColor(sub);
        tip.setPadding(dp(12), dp(10), dp(12), dp(10));
        tip.setBackgroundColor(card);
        root.addView(tip);

        hintText = new TextView(this);
        hintText.setTextSize(13);
        hintText.setTextColor(0xFF66BB6A);
        hintText.setGravity(Gravity.CENTER);
        hintText.setAlpha(0f);
        root.addView(hintText);

        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(scroll);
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
            hintText.setAlpha(1f);
            hintText.animate().cancel();
            hintText.animate().alpha(0f).setStartDelay(3000).setDuration(500).start();
        });
    }

    @Override
    public void onConnection(boolean connected, String name) {
        main.post(() -> {
            statusText.setText(connected ? ("遥控已连接 · " + name) : "遥控未连接");
            statusText.setTextColor(connected ? 0xFF66BB6A : 0xFFEF5350);
            pairButton.setText(connected ? "断开遥控" : "遥控去配对");
            pairButton.setOnClickListener(v -> {
                if (HidController.get().isConnected()) disconnect();
                else startPairing();
            });
        });
    }

    @Override
    public void onRegistered(boolean registered) {
        main.post(() -> { if (!registered) statusText.setText("HID 未注册"); });
    }

    @Override
    public void onTrack(String artist, String album, String title) {
        main.post(() -> {
            String t = title == null ? "" : title;
            String a = artist == null ? "" : artist;
            String b = album == null ? "" : album;
            titleText.setText(t.isEmpty() ? "—" : t);
            String sub = a + (a.isEmpty() || b.isEmpty() ? "" : " · ") + b;
            artistText.setText(sub);
            amsStatusText.setText("");
            // 歌名同步到常驻通知：发广播给服务重建前台通知（锁屏 + 下拉都显示）
            Intent nt = new Intent(RemoteService.ACTION_TRACK);
            nt.setPackage(getPackageName());
            nt.putExtra(RemoteService.EXTRA_TITLE, t);
            nt.putExtra(RemoteService.EXTRA_ARTIST, sub);
            sendBroadcast(nt);
        });
    }

    @Override
    public void onPlayback(int state) {
    }

    @Override
    public void onStatus(String status) {
        main.post(() -> amsStatusText.setText(status));
    }

    @Override
    public void onDevicesFound(List<BluetoothDevice> devices) {
        main.post(() -> {
            for (BluetoothDevice d : devices) addDevice(d);
            refreshDialog();
        });
    }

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
            sendBroadcast(new Intent(RemoteService.ACTION_SCREEN_ON));
        } catch (Exception ignored) {}
    }

    private void askBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                try {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception ignored) {}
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
                        "一加 Ace 6T 遥控器", "媒体播放遥控", "WorkBuddy",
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
        } catch (Exception ignored) {}
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DISCOVERABLE) {
            Toast.makeText(this, "去 iPhone：设置 → 蓝牙 → 选择「一加 Ace 6T 遥控器」", Toast.LENGTH_LONG).show();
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
        HidController.get().setListener(null);
        if (ams != null) ams.disconnect();
        super.onDestroy();
    }
}
