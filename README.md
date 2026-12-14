# 安卓手机蓝牙控制苹果手机播放

用一台安卓手机模拟蓝牙遥控器，控制 iPhone 的音乐播放，并把 iPhone 正在播放的歌名、歌手、专辑、封面和进度同步回安卓端显示。全程**无需 iPhone 越狱、无需安装任何 App、无需 iPhone 端做任何设置**。

## 使用场景

1. **厨房炒菜**：iPhone 有线连接音箱放音乐，人在灶台前忙，手湿手油不便碰手机，用安卓机直接遥控切歌。
2. **骑行**：自行车骑行时 iPhone 太笨重、放兜里，风声呼呼的 Siri 也不灵敏；把轻巧的安卓机固定在车把手上，随时盲操作切歌。
3. **万物皆可遥控**：凡是 iPhone 够不着、手腾不开、戴手套按不准的场景，都能用安卓机上的几个大按钮搞定。

## 它能做什么

- **遥控**：播放/暂停、下一首、上一首、音量 +/−
- **同步显示**：歌名、歌手、专辑、专辑封面
- **播放状态**：▶/⏸ 图标 + 进度条 + 已播放/总时长
- **锁屏可用**：息屏后亮屏，锁屏上直接显示完整遥控大按钮，无需解锁
- **通知栏遥控**：下拉通知栏也能遥控（导航等场景下不用来回切 App）
- **暗黑主题**：省电、夜里不刺眼
- **通用**：界面文字和设备名全部动态读取，不写死任何机型，换任意安卓机都能用

## 原理：两条蓝牙通道

这个方案同时用到经典蓝牙和低功耗蓝牙，各司其职：

| 通道 | 技术 | 作用 |
|---|---|---|
| **A 通道** | 经典蓝牙 HID（`BluetoothHidDevice`） | 遥控。安卓注册成 HID 键盘，iPhone 配对后以为是接了个蓝牙键盘，播放/切歌/音量本质是发键盘码 |
| **B 通道** | BLE + Apple AMS（Apple Media Service） | 读歌名。订阅 iPhone 媒体服务的 Entity Update，拿到歌名/歌手/专辑/时长/播放状态 |

关键媒体键码（HID Usage ID）：

- `0xCD` 播放/暂停
- `0xB5` 下一首
- `0xB6` 上一首
- 音量走 modifier bitmask：`0x08` = 音量+，`0x10` = 音量−

AMS Track 实体属性：`0`=歌手、`1`=专辑、`2`=歌名、`3`=时长；Player 实体 `attr 1` = PlaybackInfo（`状态,速率,已播放秒数`）。

**连接顺序必须是先 A 后 B**：反过来 HID 会注册失败。

### 封面怎么来

AMS 协议里没有 artwork（封面）字段，所以封面是用拿到的 `歌手 / 专辑 / 歌名` 去查公开音乐接口（iTunes Search，失败回退网易云），把图片下载后缓存在本地。查不到就显示灰色占位，不影响遥控。这一步需要安卓端联网。

## 使用方法

1. 安装 APK 到安卓机，按提示授予蓝牙、通知等权限；弹出的「锁屏显示 / 后台弹出界面」授权**一律允许**。
2. 打开 App → 点「遥控去配对」，让 iPhone 在「设置 → 蓝牙」里搜到本机（名字形如「你的安卓机名 遥控器」）并配对。
3. 再点「读歌名 · 连接 iPhone」，等歌名出现。
4. 之后息屏再亮屏，锁屏上直接显示遥控界面；下拉通知栏也能遥控。

> 换设备或改了蓝牙设备名后，iPhone 端需删除旧配对记录重新配对。

## 项目结构

- `BtRemotePureNotify/` — **最终版源码**（推荐从这个工程构建）
  - `AmsController.java` — B 通道：BLE 扫描、GATT 连接、AMS 订阅与解析、长文本截断补全、封面查询
  - `HidController.java` — A 通道：HID 注册与按键报告
  - `RemoteService.java` — 前台服务 + 常驻通知（通知栏遥控按钮）
  - `NotificationActionReceiver.java` — 通知按钮动作转发
  - `MainActivity.java` — 界面、进度推算、封面显示、锁屏显示
  - `app/src/main/res/` — 紫色自适应图标
- 其余 `BtRemote*/`、`HidChecker/` 目录为开发过程中的迭代版本与检测工具，保留作记录。
- 根目录 `蓝牙遥控器-*.apk` 为各阶段构建产物，`蓝牙遥控器-紫色图标版.apk` 是最终交付版。

## 构建

需要 JDK 17、Android SDK 35、Gradle 8.x。工程使用国内镜像源（腾讯云/阿里云），无需代理即可拉依赖。

```bash
cd BtRemotePureNotify
gradle assembleDebug --no-daemon
```

产物在 `app/build/outputs/apk/debug/app-debug.apk`。

> 本仓库不含 `.toolchain/`（本地下载的 JDK/SDK/Gradle，体积约 1.5G），需自行准备构建环境。

## 踩过的坑

- **AVRCP 走不通**：Android 没有公开的 AVRCP Controller API，iOS 也只对音频设备建立 AVRCP，所以改用 HID + AMS。
- **音量方向反了**：HID modifier bitmask 一开始写反，按 + 反而减小音量。
- **ColorOS 拦截后台启动 Activity**：亮屏拉起自定义界面被系统拦截。自检版证实广播收到、`startActivity` 也执行了但界面不弹；最终靠系统弹出的「锁屏显示」授权放行。换包名无效。
- **无法息屏**：`SCREEN_BRIGHT_WAKE_LOCK.acquire(3000)` 和 `setTurnScreenOn(true)` 都会导致按电源键息屏后立刻被顶亮，必须移除；亮屏拉起逻辑也要删干净，否则每次亮屏都会重新激活唤醒状态。
- **长歌名/专辑显示不全**：AMS 通知标志位 bit0=Truncated 表示文本被 GATT 包截断，需通过 Entity Attribute 特征读全文。
- **时长 iOS 推送不稳定**：实测验证后确认 iOS 会主动推送时长，最终版去掉了定时轮询，只在手动点 ↻ 时主动全量读取一次，更省电。
- **图标只剩一个白点**：Android vector drawable 的 `<group>` 不支持 `strokeColor`/`strokeWidth` 等绘制属性，颜色必须写在 `<path>` 上。
