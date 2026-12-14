package com.example.hidchecker;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothHidDeviceAppSdpSettings;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public class MainActivity extends Activity {

    private static final int REQ_PERMISSIONS = 1001;
    private static final long WAIT_SECONDS = 6;

    private TextView output;
    private final StringBuilder report = new StringBuilder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("蓝牙 HID 能力检测");
        title.setTextSize(20);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("检测本机能否充当蓝牙键盘/遥控器（用于遥控 iPhone 音乐）");
        subtitle.setTextSize(13);
        subtitle.setPadding(0, dp(8), 0, dp(14));
        root.addView(subtitle);

        output = new TextView(this);
        output.setTextSize(13);
        output.setTextIsSelectable(true);
        output.setPadding(dp(12), dp(12), dp(12), dp(12));
        output.setBackgroundColor(0xFFF2F2F2);
        root.addView(output, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(12), 0, 0);

        Button run = new Button(this);
        run.setText("开始检测");
        run.setOnClickListener(v -> startCheck());
        buttons.addView(run, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button copy = new Button(this);
        copy.setText("复制结果");
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("HID 检测结果", report.toString()));
            Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
        });
        buttons.addView(copy, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(buttons);

        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(scroll);

        append("准备就绪。点击「开始检测」。\n");
        append("说明：本 App 只做能力探测，不会修改系统设置，也不会对外发送任何数据。\n");
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density);
    }

    private void append(String text) {
        report.append(text);
        main.post(() -> {
            output.setText(report.toString());
            ((ScrollView) output.getParent().getParent()).fullScroll(ScrollView.FOCUS_DOWN);
        });
    }

    private void startCheck() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            String[] needed = {
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_SCAN
            };
            boolean allGranted = true;
            for (String p : needed) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false;
                }
            }
            if (!allGranted) {
                requestPermissions(needed, REQ_PERMISSIONS);
                return;
            }
        }
        runDetection();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            boolean ok = grantResults.length > 0;
            for (int r : grantResults) {
                if (r != PackageManager.PERMISSION_GRANTED) ok = false;
            }
            if (ok) runDetection();
            else append("\n[错误] 权限未授予，无法读取蓝牙状态。请在系统设置里允许本 App 的「附近的设备」权限。\n");
        }
    }

    private void runDetection() {
        report.setLength(0);
        append("=== 设备信息 ===\n");
        append("厂商/型号：" + Build.MANUFACTURER + " " + Build.MODEL + "\n");
        append("系统版本：Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")\n");
        append("时间：" + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date()) + "\n\n");

        worker.execute(() -> {
            BluetoothAdapter adapter = null;
            try {
                BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
                adapter = bm != null ? bm.getAdapter() : null;
            } catch (Throwable t) {
                append("[异常] 获取 BluetoothAdapter 失败：" + t + "\n");
            }

            if (adapter == null) {
                append("[失败] 本机没有蓝牙适配器。\n");
                finishReport();
                return;
            }
            append("[通过] 本机有蓝牙适配器：" + adapter.getName() + "\n");

            boolean enabled;
            try {
                enabled = adapter.isEnabled();
            } catch (SecurityException e) {
                append("[错误] 缺少 BLUETOOTH_CONNECT 权限。\n");
                finishReport();
                return;
            }
            append(enabled ? "[通过] 蓝牙已开启。\n" : "[警告] 蓝牙未开启，部分检测会失败。请先打开蓝牙再测。\n");

            checkHidDeviceProfile(adapter);
            checkBleAdvertising(adapter);
            finishReport();
        });
    }

    private void checkHidDeviceProfile(BluetoothAdapter adapter) {
        append("\n=== 检测 A：官方 BluetoothHidDevice 角色 ===\n");
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            append("[失败] 系统低于 Android 9，不支持该 API。\n");
            return;
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<BluetoothProfile> proxyRef = new AtomicReference<>();
        BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    proxyRef.set(proxy);
                    latch.countDown();
                }
            }

            @Override
            public void onServiceDisconnected(int profile) {
                if (profile == BluetoothProfile.HID_DEVICE) latch.countDown();
            }
        };

        boolean requested;
        try {
            requested = adapter.getProfileProxy(this, listener, BluetoothProfile.HID_DEVICE);
        } catch (SecurityException e) {
            append("[失败] 获取 HID 代理被系统拒绝（权限问题）。\n");
            return;
        } catch (Throwable t) {
            append("[失败] getProfileProxy 异常：" + t + "\n");
            return;
        }

        if (!requested) {
            append("[失败] getProfileProxy 返回 false，系统未受理 HID 角色请求。\n");
            return;
        }

        try {
            latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        BluetoothProfile proxy = proxyRef.get();
        if (proxy == null) {
            append("[失败] 等待 " + WAIT_SECONDS + " 秒未拿到 HID Device 代理 —— 这是典型的「厂商未实现 HID 角色」表现。\n");
            return;
        }
        append("[通过] 拿到 HID Device 代理：" + proxy.getClass().getSimpleName() + "\n");

        if (!(proxy instanceof BluetoothHidDevice)) {
            append("[失败] 代理类型异常，不是 BluetoothHidDevice。\n");
            return;
        }

        BluetoothHidDevice hid = (BluetoothHidDevice) proxy;
        registerHidApp(hid);
        try {
            adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy);
        } catch (Throwable ignored) {
        }
    }

    private void registerHidApp(BluetoothHidDevice hid) {
        byte[] descriptor = new byte[]{
                0x05, (byte) 0x0C,
                0x09, 0x01,
                (byte) 0xA1, 0x01,
                (byte) 0x85, 0x01,
                0x09, (byte) 0xB5,
                0x09, (byte) 0xB6,
                0x09, (byte) 0xCD,
                0x15, 0x00,
                0x25, 0x01,
                0x75, 0x01,
                (byte) 0x95, 0x03,
                (byte) 0x81, 0x02,
                0x75, 0x05,
                (byte) 0x95, 0x01,
                (byte) 0x81, 0x01,
                (byte) 0xC0
        };

        BluetoothHidDeviceAppSdpSettings sdp = new BluetoothHidDeviceAppSdpSettings(
                "HID Checker",
                "Media keys test",
                "WorkBuddy",
                BluetoothHidDevice.SUBCLASS1_KEYBOARD,
                descriptor
        );

        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean registered = new AtomicBoolean(false);
        BluetoothHidDevice.Callback callback = new BluetoothHidDevice.Callback() {
            @Override
            public void onAppStatusChanged(BluetoothDevice pluggedDevice, boolean isRegistered) {
                registered.set(isRegistered);
                latch.countDown();
            }

            @Override
            public void onConnectionStateChanged(BluetoothDevice device, int state) {
            }
        };

        boolean result;
        try {
            result = hid.registerApp(sdp, null, null, command -> command.run(), callback);
        } catch (SecurityException e) {
            append("[失败] registerApp 被权限拒绝。\n");
            return;
        } catch (Throwable t) {
            append("[失败] registerApp 异常：" + t + "\n");
            return;
        }

        append("registerApp() 返回：" + result + "\n");
        try {
            latch.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        append(registered.get()
                ? "[通过] HID 应用注册成功 —— 本机可以当作蓝牙键盘/媒体遥控器。\n"
                : "[失败] HID 应用未注册成功 —— 官方 HID 角色即使有代理也不可用。\n");

        try {
            hid.unregisterApp();
        } catch (Throwable ignored) {
        }
    }

    private void checkBleAdvertising(BluetoothAdapter adapter) {
        append("\n=== 检测 B：BLE 广播（HID over GATT 备选路线）===\n");
        BluetoothLeAdvertiser advertiser;
        try {
            advertiser = adapter.getBluetoothLeAdvertiser();
        } catch (SecurityException e) {
            append("[失败] 获取 BLE 广播器被权限拒绝。\n");
            return;
        } catch (Throwable t) {
            append("[失败] 获取 BLE 广播器异常：" + t + "\n");
            return;
        }

        if (advertiser == null) {
            append("[失败] 本机不支持 BLE 广播，备选路线不可用。\n");
            return;
        }
        append("[通过] 本机支持 BLE 广播器。\n");

        AdvertiseSettings settings = new AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .setTimeout(0)
                .build();

        AdvertiseData data = new AdvertiseData.Builder()
                .addServiceUuid(new ParcelUuid(UUID.fromString("00001812-0000-1000-8000-00805F9B34FB")))
                .setIncludeDeviceName(true)
                .build();

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> resultText = new AtomicReference<>("无回调");
        AdvertiseCallback cb = new AdvertiseCallback() {
            @Override
            public void onStartSuccess(AdvertiseSettings settingsInEffect) {
                resultText.set("[通过] HID 服务 (0x1812) 广播成功 —— BLE HID 路线可用。");
                latch.countDown();
            }

            @Override
            public void onStartFailure(int errorCode) {
                resultText.set("[失败] 广播启动失败，错误码 " + errorCode + "：" + explainAdvError(errorCode));
                latch.countDown();
            }
        };

        try {
            advertiser.startAdvertising(settings, data, cb);
        } catch (SecurityException e) {
            append("[失败] startAdvertising 被权限拒绝。\n");
            return;
        } catch (Throwable t) {
            append("[失败] startAdvertising 异常：" + t + "\n");
            return;
        }

        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        append(resultText.get() + "\n");

        try {
            advertiser.stopAdvertising(cb);
        } catch (Throwable ignored) {
        }
    }

    private String explainAdvError(int code) {
        switch (code) {
            case AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED:
                return "已经在广播中";
            case AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE:
                return "广播数据过大";
            case AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED:
                return "硬件不支持该广播模式";
            case AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR:
                return "内部错误";
            case AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS:
                return "广播实例已满";
            default:
                return "未知错误";
        }
    }

    private void finishReport() {
        append("\n=== 结论判读 ===\n");
        append("A 通过：走官方 BluetoothHidDevice，直接写 App 发媒体键即可。\n");
        append("A 失败 + B 通过：走 BLE HID（GATT）方案，不依赖厂商 HID 角色实现。\n");
        append("A、B 都失败：手机不适合做遥控器，建议改用 ESP32 等独立硬件。\n");
        append("\n提示：iPhone 端需要在「设置 > 蓝牙」里把本机配对为键盘类设备。\n");
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
