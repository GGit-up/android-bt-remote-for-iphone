package com.example.btremoteb;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothDevice;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public class MainActivity extends Activity implements AmsController.Listener {

    private static final int REQ_PERM = 3001;
    private AmsController ams;
    private TextView statusText;
    private TextView titleText;
    private TextView artistText;
    private TextView hintText;
    private LinearLayout deviceList;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        ams = new AmsController(this);
        ams.setListener(this);
        buildUi();
        requestPerms();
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

        TextView t = new TextView(this);
        t.setText("蓝牙遥控器 · AMS");
        t.setTextSize(17);
        t.setTextColor(fg);
        t.setGravity(Gravity.CENTER);
        root.addView(t);
        TextView st = new TextView(this);
        st.setText("一加 Ace 6T  →  iPhone 16 Pro Max");
        st.setTextSize(12);
        st.setTextColor(sub);
        st.setGravity(Gravity.CENTER);
        st.setPadding(0, dp(4), 0, dp(14));
        root.addView(st);

        LinearLayout trackCard = new LinearLayout(this);
        trackCard.setOrientation(LinearLayout.VERTICAL);
        trackCard.setBackgroundColor(card);
        trackCard.setPadding(dp(16), dp(18), dp(16), dp(18));
        trackCard.setGravity(Gravity.CENTER);
        titleText = new TextView(this);
        titleText.setText("未获取到歌名");
        titleText.setTextSize(16);
        titleText.setTextColor(fg);
        titleText.setGravity(Gravity.CENTER);
        trackCard.addView(titleText);
        artistText = new TextView(this);
        artistText.setText("等待连接…");
        artistText.setTextSize(13);
        artistText.setTextColor(sub);
        artistText.setGravity(Gravity.CENTER);
        artistText.setPadding(0, dp(8), 0, 0);
        trackCard.addView(artistText);
        root.addView(trackCard);
        LinearLayout.LayoutParams tc = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tc.bottomMargin = dp(12);
        trackCard.setLayoutParams(tc);

        statusText = new TextView(this);
        statusText.setText("未连接");
        statusText.setTextSize(12);
        statusText.setTextColor(0xFFEF5350);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 0, 0, dp(10));
        root.addView(statusText);

        Button scan = new Button(this);
        scan.setText("扫描附近蓝牙设备");
        scan.setBackgroundColor(0xFF2A2A2A);
        scan.setTextColor(fg);
        scan.setOnClickListener(v -> ams.startScan());
        LinearLayout.LayoutParams sb = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sb.bottomMargin = dp(8);
        scan.setLayoutParams(sb);
        root.addView(scan);

        TextView devLabel = new TextView(this);
        devLabel.setText("点击设备连接（优先选你的 iPhone）：");
        devLabel.setTextSize(12);
        devLabel.setTextColor(sub);
        devLabel.setPadding(0, 0, 0, dp(6));
        root.addView(devLabel);

        deviceList = new LinearLayout(this);
        deviceList.setOrientation(LinearLayout.VERTICAL);
        deviceList.setBackgroundColor(card);
        deviceList.setPadding(dp(8), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.bottomMargin = dp(16);
        deviceList.setLayoutParams(dlp);
        root.addView(deviceList);

        Button next = darkButton("下一首  ▶▶", true, dp(300), dp(118));
        next.setOnClickListener(v -> tap(AmsController.CMD_NEXT, "下一首"));
        root.addView(next);
        LinearLayout.LayoutParams nl = (LinearLayout.LayoutParams) next.getLayoutParams();
        nl.gravity = Gravity.CENTER;
        nl.bottomMargin = dp(18);
        next.setLayoutParams(nl);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER);
        Button prev = darkButton("◀◀  上一首", false, dp(140), dp(70));
        prev.setOnClickListener(v -> tap(AmsController.CMD_PREV, "上一首"));
        Button play = darkButton("⏯  播放/暂停", false, dp(140), dp(70));
        play.setOnClickListener(v -> tap(AmsController.CMD_PLAY, "播放/暂停"));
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
        vd.setOnClickListener(v -> tap(AmsController.CMD_VOLDOWN, "音量减"));
        Button vu = darkButton("音量 +", false, dp(140), dp(56));
        vu.setOnClickListener(v -> tap(AmsController.CMD_VOLUP, "音量加"));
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
        tip.setText("说明：AMS 走 BLE 通道，与你之前配对的 HID（经典蓝牙）是两条链路。若点 iPhone 后提示连接失败或找不到 AMS 服务，说明 iPhone 未向此连接暴露媒体服务，此路不通。");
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

    private void renderDevices(List<BluetoothDevice> devices) {
        deviceList.removeAllViews();
        for (BluetoothDevice d : devices) {
            Button b = new Button(this);
            String name = d.getName();
            b.setText((name != null ? name : "未知设备") + "  [" + d.getAddress() + "]");
            b.setTextSize(12);
            b.setAllCaps(false);
            b.setBackgroundColor(0xFF333333);
            b.setTextColor(0xFFECEFF4);
            b.setOnClickListener(v -> ams.connect(d));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            b.setLayoutParams(lp);
            deviceList.addView(b);
        }
    }

    private void tap(byte cmd, String name) {
        ams.sendCommand(cmd);
        flash(name + " ✓");
    }

    private void flash(String s) {
        hintText.setText(s);
        hintText.setAlpha(1f);
        hintText.animate().cancel();
        hintText.animate().alpha(0f).setStartDelay(3000).setDuration(500).start();
    }

    @Override
    public void onStatus(String status) {
        statusText.setText(status);
        statusText.setTextColor(ams.isConnected() ? 0xFF66BB6A : 0xFFEF5350);
    }

    @Override
    public void onTrack(String artist, String album, String title) {
        titleText.setText(title == null || title.isEmpty() ? "—" : title);
        String a = (artist == null ? "" : artist);
        String b = (album == null ? "" : album);
        artistText.setText(a + (a.isEmpty() || b.isEmpty() ? "" : " · ") + b);
    }

    @Override
    public void onPlayback(int state) {
    }

    @Override
    public void onDevicesFound(List<BluetoothDevice> devices) {
        renderDevices(devices);
    }

    private void requestPerms() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String[] need = {
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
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
        showBonded();
    }

    private void showBonded() {
        List<BluetoothDevice> bonded = ams.getBondedDevices();
        if (!bonded.isEmpty()) {
            renderDevices(bonded);
            statusText.setText("已列出 " + bonded.size() + " 个已配对设备，点选连接，或点上方扫描");
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_PERM) {
            boolean ok = results.length > 0;
            for (int r : results) if (r != PackageManager.PERMISSION_GRANTED) ok = false;
            if (ok) showBonded();
            else Toast.makeText(this, "需要蓝牙权限才能扫描设备", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (ams != null) ams.disconnect();
        super.onDestroy();
    }
}
