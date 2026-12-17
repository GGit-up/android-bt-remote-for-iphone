package com.example.btremote;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class AmsController {

    public interface Listener {
        void onStatus(String status);
        void onTrack(String artist, String album, String title);
        void onPlayback(int state, double rate, double elapsed, long receivedAtMs);
        void onDuration(double seconds);
        void onDevicesFound(List<BluetoothDevice> devices);
        void onSeekResult(String message);
    }

    private static final String TAG = "AmsCtl";

    private static final UUID AMS_SERVICE = UUID.fromString("89D3502B-0F36-433A-8EF4-C502AD55F8DC");
    private static final UUID CHAR_REMOTE_CMD = UUID.fromString("9B3C81D8-57B1-4A8A-B8DF-0E56F7CA51C2");
    private static final UUID CHAR_ENTITY_UPDATE = UUID.fromString("2F7CABCE-808D-411F-9A0C-BB92BA96C102");
    private static final UUID CHAR_ENTITY_ATTRIBUTE = UUID.fromString("C6B2F38C-23AB-46D8-A6AB-A3A870BBD5D7");
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB");

    private Context ctx;
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rcChar;
    private BluetoothGattCharacteristic euChar;
    private BluetoothGattCharacteristic eaChar;
    private boolean scanning = false;
    private Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();

    // Apple 规定：Entity Update 通知里 Truncated 置位时，值被 GATT 包截断，
    // 需通过 Entity Attribute 特征写 [entity][attr] 再 read 取全文。GATT 操作必须串行。
    private final ArrayDeque<int[]> fullQueue = new ArrayDeque<>();
    private boolean fullBusy = false;
    private int[] pendingFull = null;

    // 连接/服务发现失败自动重试 + 可取消的扫描结束定时器
    private BluetoothDevice pendingDevice;
    private int connRetry = 0;
    private int discRetry = 0;
    private final Runnable scanDoneRunner = () -> {
        if (!scanning) return;
        stopScan();
        status("扫描完成，共发现 " + found.size() + " 个设备");
    };

    // ============ 拖动进度条：用 AMS Remote Command 跳转 ============
    // iOS 的 SkipForward/SkipBackward 由媒体源决定步长（Apple Music 常为 15 秒），
    // 协议没有"跳到指定秒"的命令，所以采用迭代逼近：发一次跳转 → 读回 elapsed → 再决定。
    private double seekTarget = -1;      // 目标秒数；<0 表示没有进行中的 seek
    private int seekStep = 0;            // 已发命令次数，防止死循环
    private static final int SEEK_MAX_STEPS = 30;
    // iOS Skip 步长由媒体源决定（Apple Music 约 15 秒），停止阈值须≈半步长，
    // 否则误差落在"半步长~步长"之间会跳过头又跳回来，来回震荡停不下来。
    private static final double SEEK_TOLERANCE = 8.0;
    private static final double SKIP_STEP_SEC = 15.0; // iOS 单次 Skip 的典型步长（Apple Music）
    private double seekPrevAbsDiff = -1; // 上一步误差绝对值，用于检测震荡
    private long seekLastElapsedAt = 0;  // 最近一次读回 elapsed 的时间
    private boolean seekStepPending = false; // 已排定下一步，避免重复 post

    // 看门狗：命令发出后若 iOS 没主动推回进度，超时就主动读一次来校准，避免卡住
    private final Runnable seekWatchdog = this::seekWatchdogTick;

    private void seekWatchdogTick() {
        if (seekTarget < 0) return;
        if (System.currentTimeMillis() - seekLastElapsedAt > 1500) {
            refreshNow();                       // 主动读 PlaybackInfo
            seekLastElapsedAt = System.currentTimeMillis();
        }
        main.postDelayed(seekWatchdog, 1500);
    }

    public boolean isSeeking() { return seekTarget >= 0; }

    /**
     * 跳到指定秒数。currentElapsed 由界面按本地计时算出，作为第一次决策依据。
     */
    public void seekTo(double targetSec, double currentElapsed) {
        if (gatt == null || rcChar == null || !isConnected()) {
            seekNotify("请先连接读歌名");
            return;
        }
        if (targetSec < 0) targetSec = 0;
        seekTarget = targetSec;
        seekStep = 0;
        seekStepPending = false;
        seekPrevAbsDiff = -1;
        seekLastElapsedAt = System.currentTimeMillis();
        double diff = targetSec - currentElapsed;
        if (Math.abs(diff) < SEEK_TOLERANCE) {   // 已经很接近，无需动
            finishSeek("已在该位置附近");
            return;
        }
        // 拖到起点附近（目标 < 一个跳过步长）：iOS 对"上一首"命令的标准行为是
        // 播放中先回到本曲开头。直接发一次，避免用 SkipBackward 一步步退或在开头震荡。
        if (targetSec < SKIP_STEP_SEC && diff < 0) {
            seekNotify("正在从头开始…");
            main.removeCallbacks(seekWatchdog);
            main.postDelayed(seekWatchdog, 1600);
            try {
                if (writeRemoteCommand(4)) {    // 4 = PreviousTrack
                    finishSeek("已从头开始");
                } else {
                    finishSeek("跳转命令发送失败");
                }
            } catch (Exception e) {
                finishSeek("跳转失败：" + e.getMessage());
            }
            return;
        }
        seekNotify("正在跳转…");
        main.removeCallbacks(seekWatchdog);
        main.postDelayed(seekWatchdog, 1600);
        pushSeekStep(diff);
    }

    private void pushSeekStep(double diff) {
        if (seekTarget < 0) return;
        double absDiff = Math.abs(diff);
        // 误差比上一步更大 → 说明步长大于预期、在来回震荡，立即收手
        if (seekPrevAbsDiff >= 0 && absDiff >= seekPrevAbsDiff) {
            finishSeek("已靠近目标位置（受步长限制）");
            return;
        }
        if (absDiff < SEEK_TOLERANCE || seekStep >= SEEK_MAX_STEPS) {
            finishSeek(seekStep >= SEEK_MAX_STEPS ? "已尽量靠近目标位置" : "跳转完成");
            return;
        }
        seekPrevAbsDiff = absDiff;
        // AMS RemoteCommandID: SkipForward = 9, SkipBackward = 10
        int cmd = diff > 0 ? 9 : 10;
        try {
            boolean ok = writeRemoteCommand(cmd);
            if (ok) {
                seekStep++;
            } else {
                // writeCharacteristic 返回 false 常因上一条 GATT 操作未结束，稍后重试本步，不算失败
                if (seekStep < SEEK_MAX_STEPS) {
                    main.postDelayed(() -> pushSeekStep(diff), 250);
                    return;
                }
                finishSeek("跳转命令发送失败");
            }
        } catch (Exception e) {
            finishSeek("跳转失败：" + e.getMessage());
        }
    }

    /** 写入 AMS Remote Command 特征（命令 ID 单字节） */
    private boolean writeRemoteCommand(int commandId) {
        if (gatt == null || rcChar == null) return false;
        try {
            rcChar.setValue(new byte[]{(byte) commandId});
            return gatt.writeCharacteristic(rcChar);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 收到 PlaybackInfo 时由 applyPlaybackInfo 调用：若正在 seek，用真实 elapsed 校准并决定下一步。
     */
    private void onSeekPlaybackInfo(double elapsed) {
        if (seekTarget < 0) return;
        seekLastElapsedAt = System.currentTimeMillis();
        double diff = seekTarget - elapsed;
        // 误差已进入半步长范围就收手，避免多跳一次反而过冲
        if (Math.abs(diff) < SEEK_TOLERANCE) {
            finishSeek("跳转完成");
            return;
        }
        // 稍等让 iOS 处理完上一条命令再发下一条，避免连发被合并/丢弃
        if (seekStepPending) return;
        seekStepPending = true;
        final double d = diff;
        main.postDelayed(() -> {
            seekStepPending = false;
            pushSeekStep(d);
        }, 320);
    }

    private void finishSeek(String msg) {
        seekTarget = -1;
        seekStep = 0;
        seekStepPending = false;
        main.removeCallbacks(seekWatchdog);
        seekNotify(msg);
        // 跳完后主动读一次真实进度，校准界面显示
        main.postDelayed(() -> refreshNow(), 200);
    }

    private void seekNotify(String msg) {
        final String m = msg;
        main.post(() -> { if (listener != null) listener.onSeekResult(m); });
    }

    // 手动刷新按钮专用：一次性主动读取全部曲目信息。
    // 仅由用户点 ↻ 触发，没有任何定时器/切歌自动调用，不影响"iOS 是否主动推时长"的验证。
    public void refreshNow() {
        if (gatt == null || eaChar == null) return;
        enqueueUnique(0x02, 0x02); // Track.Title
        enqueueUnique(0x02, 0x00); // Track.Artist
        enqueueUnique(0x02, 0x01); // Track.Album
        enqueueUnique(0x02, 0x03); // Track.Duration
        enqueueUnique(0x00, 0x01); // Player.PlaybackInfo: 状态,速率,已播放秒数
    }

    private void enqueueUnique(int entity, int attr) {
        for (int[] q : fullQueue) {
            if (q[0] == entity && q[1] == attr) return;
        }
        fullQueue.add(new int[]{entity, attr});
        pumpFullValue();
    }

    private final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            BluetoothDevice dev = result.getDevice();
            if (dev == null) return;
            found.put(dev.getAddress(), dev);
            main.post(() -> {
                if (listener != null) listener.onDevicesFound(new ArrayList<>(found.values()));
            });
        }

        @Override
        public void onScanFailed(int errorCode) {
            status("扫描失败，错误码 " + errorCode);
            scanning = false;
        }
    };

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                // 偶发连接失败很常见，自动重试 2 次，而不是一次失败就卡死
                if (connRetry < 2 && pendingDevice != null) {
                    connRetry++;
                    status("连接不稳，正在重试 " + connRetry + "/2…");
                    try { g.close(); } catch (Exception ignored) {}
                    AmsController.this.gatt = null;
                    BluetoothDevice d = pendingDevice;
                    main.postDelayed(() -> connectInternal(d), 800);
                } else {
                    status("连接失败（错误 " + status + "），请确认遥控已连后重试");
                    try { g.close(); } catch (Exception ignored) {}
                    AmsController.this.gatt = null;
                }
                return;
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connRetry = 0;
                discRetry = 0;
                status("已连接，正在发现 AMS 媒体服务…");
                try { g.discoverServices(); } catch (Exception e) {
                    status("服务发现异常，重试中…");
                    retryDiscover(g);
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                status("已断开");
                AmsController.this.gatt = null;
            }
        }

        private void retryDiscover(BluetoothGatt g) {
            if (discRetry < 2 && g != null) {
                discRetry++;
                main.postDelayed(() -> {
                    try { g.discoverServices(); } catch (Exception ignored) {}
                }, 600);
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("服务发现失败（" + status + "）");
                return;
            }
            List<BluetoothGattService> services = g.getServices();
            StringBuilder sb = new StringBuilder();
            if (services != null) {
                for (BluetoothGattService s : services) {
                    sb.append(s.getUuid().toString().substring(0, Math.min(8, s.getUuid().toString().length())))
                      .append(" ");
                }
            }
            Log.d(TAG, "services: " + sb);

            BluetoothGattService svc = g.getService(AMS_SERVICE);
            if (svc == null) {
                // iOS 偶发首次发现不到 AMS 服务，重启服务发现再试 1 次
                if (discRetry < 2) {
                    discRetry++;
                    status("服务未就绪，正在重试…");
                    main.postDelayed(() -> {
                        try { g.discoverServices(); } catch (Exception ignored) {}
                    }, 700);
                } else {
                    status("未找到 AMS 服务，请断开后重连");
                }
                return;
            }
            rcChar = svc.getCharacteristic(CHAR_REMOTE_CMD);
            euChar = svc.getCharacteristic(CHAR_ENTITY_UPDATE);
            eaChar = svc.getCharacteristic(CHAR_ENTITY_ATTRIBUTE);
            if (rcChar == null || euChar == null) {
                status("AMS 特征值缺失");
                return;
            }
            status("AMS 服务就绪，订阅媒体信息…");
            enableNotify(g, euChar);
            main.postDelayed(() -> enableNotify(g, rcChar), 250);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            if (c.getUuid().equals(CHAR_ENTITY_UPDATE)) {
                parseEntityUpdate(c.getValue());
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (c == null) return;
            if (c.getUuid().equals(CHAR_ENTITY_ATTRIBUTE)) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    try { g.readCharacteristic(eaChar); }
                    catch (Exception e) { finishFullValue(); }
                } else {
                    finishFullValue();
                }
            }
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            if (c == null || !c.getUuid().equals(CHAR_ENTITY_ATTRIBUTE)) return;
            int[] req = pendingFull;
            if (status == BluetoothGatt.GATT_SUCCESS && req != null && c.getValue() != null) {
                String val = new String(c.getValue(), StandardCharsets.UTF_8).trim();
                applyFullValue(req[0], req[1], val);
            }
            finishFullValue();
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                status("订阅失败（" + status + "）");
                return;
            }
            if (d.getUuid().equals(CCCD)) {
                BluetoothGattCharacteristic parent = d.getCharacteristic();
                if (parent != null && parent.getUuid().equals(CHAR_ENTITY_UPDATE)) {
                    status("订阅成功，等待媒体信息");
                    subscribe();
                }
            }
        }
    };

    public AmsController(Context ctx) {
        this.ctx = ctx;
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        if (adapter != null) scanner = adapter.getBluetoothLeScanner();
    }

    public void setListener(Listener l) { listener = l; }

    private void status(String s) {
        final String msg = s;
        Log.d(TAG, msg);
        main.post(() -> { if (listener != null) listener.onStatus(msg); });
    }

    public List<BluetoothDevice> getBondedDevices() {
        List<BluetoothDevice> out = new ArrayList<>();
        if (adapter == null) return out;
        try {
            for (BluetoothDevice d : adapter.getBondedDevices()) {
                if (d.getName() != null && !d.getName().isEmpty()) out.add(d);
            }
        } catch (SecurityException e) {
            status("读取已配对设备被拒绝");
        }
        return out;
    }

    public void startScan() {
        if (adapter == null || !adapter.isEnabled()) {
            status("请先开启蓝牙");
            return;
        }
        if (scanner == null) {
            status("本机不支持 BLE 扫描");
            return;
        }
        found.clear();
        stopScan();
        status("扫描中…（下方列出所有发现的设备）");
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        try {
            scanner.startScan(null, settings, scanCb);
            scanning = true;
            main.removeCallbacks(scanDoneRunner);
            main.postDelayed(scanDoneRunner, 8000);
        } catch (SecurityException e) {
            status("扫描权限被拒绝");
        }
    }

    public void stopScan() {
        // 关键：停止扫描时一并取消"扫描完成"定时器，否则它会在连接成功后
        // 到点把按钮文字覆盖成"扫描完成，共发现0个设备"
        main.removeCallbacks(scanDoneRunner);
        if (scanner != null && scanning) {
            try { scanner.stopScan(scanCb); } catch (Exception ignored) {}
            scanning = false;
        }
    }

    public void connect(BluetoothDevice dev) {
        if (dev == null) return;
        stopScan();
        pendingDevice = dev;
        connRetry = 0;
        discRetry = 0;
        status("正在连接 " + dev.getName() + " …");
        connectInternal(dev);
    }

    private void connectInternal(BluetoothDevice dev) {
        if (dev == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                gatt = dev.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = dev.connectGatt(ctx, false, gattCb);
            }
        } catch (SecurityException e) {
            status("连接权限被拒绝");
        }
    }

    private void enableNotify(BluetoothGatt g, BluetoothGattCharacteristic c) {
        try {
            g.setCharacteristicNotification(c, true);
            BluetoothGattDescriptor d = c.getDescriptor(CCCD);
            if (d != null) {
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            } else {
                status("CCCD 描述符缺失");
            }
        } catch (Exception e) {
            status("开启通知失败：" + e.getMessage());
        }
    }

    private void subscribe() {
        if (euChar == null || gatt == null) return;
        try {
            // Player(0): 0=Name 1=PlaybackInfo 2=Volume；Track(2): 0=Artist 1=Album 2=Title 3=Duration
            euChar.setValue(new byte[]{0x00, 0x00, 0x00, 0x01, 0x02});
            gatt.writeCharacteristic(euChar);
            main.postDelayed(() -> {
                if (euChar != null && gatt != null) {
                    try {
                        euChar.setValue(new byte[]{0x02, 0x00, 0x00, 0x01, 0x02, 0x03});
                        gatt.writeCharacteristic(euChar);
                    } catch (Exception ignored) {}
                }
            }, 200);
        } catch (Exception e) {
            status("订阅失败：" + e.getMessage());
        }
    }

    private void queueFullValue(int entity, int attr) {
        fullQueue.add(new int[]{entity, attr});
        pumpFullValue();
    }

    private void pumpFullValue() {
        if (fullBusy || fullQueue.isEmpty() || eaChar == null || gatt == null) return;
        int[] req = fullQueue.poll();
        pendingFull = req;
        fullBusy = true;
        try {
            eaChar.setValue(new byte[]{(byte) req[0], (byte) req[1]});
            if (!gatt.writeCharacteristic(eaChar)) {
                // 上一次 GATT 操作尚未结束，稍后重试
                fullQueue.addFirst(req);
                pendingFull = null;
                fullBusy = false;
                main.postDelayed(this::pumpFullValue, 300);
            }
        } catch (Exception e) {
            finishFullValue();
        }
    }

    private void finishFullValue() {
        pendingFull = null;
        fullBusy = false;
        main.postDelayed(this::pumpFullValue, 120);
    }

    private void applyFullValue(int entity, int attr, String val) {
        if (listener == null) return;
        final String v = val;
        main.post(() -> {
            if (entity == 0x02) {
                if (attr == 0) curArtist = v;
                else if (attr == 1) curAlbum = v;
                else if (attr == 2) curTitle = v;
                else if (attr == 3) {
                    applyDuration(v);
                    return;
                }
                listener.onTrack(curArtist, curAlbum, curTitle);
            } else if (entity == 0x00 && attr == 1) {
                applyPlaybackInfo(v);
            }
        });
    }

    private void applyDuration(String v) {
        try {
            double d = Double.parseDouble(v);
            if (d > 0 && listener != null) listener.onDuration(d);
        } catch (Exception ignored) {}
    }

    private void applyPlaybackInfo(String v) {
        String[] parts = v.split(",");
        int state = 0;
        double rate = 1.0, elapsed = 0;
        try { if (parts.length >= 1) state = Integer.parseInt(parts[0].trim()); } catch (Exception ignored) {}
        try { if (parts.length >= 2) rate = Double.parseDouble(parts[1].trim()); } catch (Exception ignored) {}
        try { if (parts.length >= 3) elapsed = Double.parseDouble(parts[2].trim()); } catch (Exception ignored) {}
        if (listener != null) listener.onPlayback(state, rate, elapsed, System.currentTimeMillis());
        onSeekPlaybackInfo(elapsed);
    }

    private String curArtist = "", curAlbum = "", curTitle = "";

    private void parseEntityUpdate(byte[] data) {
        if (data == null || data.length < 4) return;
        int entity = data[0] & 0xFF;
        int attrId = data[1] & 0xFF;
        int flags = data[2] & 0xFF;
        boolean truncated = (flags & 0x01) != 0;
        String value = new String(data, 3, data.length - 3, StandardCharsets.UTF_8);
        final String val = value.trim();
        Log.d(TAG, "notify entity=" + entity + " attr=" + attrId + " flags=" + flags + " trunc=" + truncated + " val=" + val);

        main.post(() -> {
            if (listener == null) return;
            if (entity == 0x00 && attrId == 1) {
                applyPlaybackInfo(val);
                if (truncated) queueFullValue(entity, attrId);
            } else if (entity == 0x00 && attrId == 0) {
                listener.onStatus("播放器：" + val);
            } else if (entity == 0x02) {
                if (attrId == 0) curArtist = val;
                else if (attrId == 1) curAlbum = val;
                else if (attrId == 2) curTitle = val;
                else if (attrId == 3) {
                    applyDuration(val);
                    if (truncated) queueFullValue(entity, attrId);
                    return;
                }
                listener.onTrack(curArtist, curAlbum, curTitle);
                if (truncated) queueFullValue(entity, attrId);
            }
        });
    }

    public boolean isConnected() { return gatt != null; }

    public void disconnect() {
        stopScan();
        seekTarget = -1;
        seekStep = 0;
        seekStepPending = false;
        main.removeCallbacks(seekWatchdog);
        pendingDevice = null;
        connRetry = 0;
        discRetry = 0;
        fullQueue.clear();
        pendingFull = null;
        fullBusy = false;
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
    }
}
