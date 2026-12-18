# 更新日志

这个项目是从一个很具体的需求出发、一步步试错迭代出来的：**骑行或做饭时手腾不开，用安卓备用机当蓝牙遥控器盲操作 iPhone 播放**。下面按时间线记录每个版本做了什么、为什么做，以及中间踩过的坑。

---

## 阶段一：可行性验证（12-10 下午）

**目标**：主手机 iPhone 16 Pro Max 放音乐，用安卓备用机一加 Ace 6T 控制播放/暂停、切歌、音量。

**技术选型的关键判断**：
- 不走 AVRCP——普通 App 无法作为音频远端控制端（CT）发 pass-through 指令。
- 走**经典蓝牙 HID**：安卓注册成 HID 多媒体键盘，iPhone 配对后以为是接了蓝牙键盘。媒体键码 `0xCD` 播放暂停、`0xB5` 下一首、`0xB6` 上一首，音量走 Consumer Control `0xE9/0xEA`。
- 关键风险：一加历史上多款机型未实现 `BluetoothHidDevice` profile（Google issue #125169815），必须先实测。

**交付**：
- `HidChecker-检测.apk`（源码 `HidChecker/`）：检测 A = 官方 HID Device 代理 + registerApp；检测 B = BLE 广播 HID 服务 0x1812。A 通过走官方 API，A 失败 B 通过走 BLE HID，都失败才需要考虑 ESP32 硬件。
- 搭建本地构建工具链：本机原本没有 Java/SDK/Gradle，下载便携版到 `.toolchain/`（JDK17 + Android SDK 35 + Gradle 8.7）。Gradle 官方下载被重定向阻断，改腾讯云镜像解决。

**检测结果**：A、B 全部通过，一加 Ace 6T 不存在 HID profile 阉割问题。决策：**只用 A 通道（官方 BluetoothHidDevice）**，B 留作备选。

**第一个可用版本**：`蓝牙遥控器.apk`（源码 `BtRemote/`）——HID 注册/配对/发送/震动反馈 + 前台服务保活 + 锁屏显示大按钮。音量方案配合 iPhone 关闭「用按钮更改」使其只控媒体音量（AMS 需 MFi、AVRCP 绝对音量需冒充音频输出，均不采用）。

---

## 阶段二：真机反馈与通道扩展（12-10 傍晚）

**18:16 真机配对成功、媒体键可用**，但发现两个 bug：
- 音量方向反了：HID 描述符 bit3=音量+、bit4=音量−，代码写反。修正为音量+ `0x08`、音量− `0x10`。
- 锁屏界面不显示：Manifest 声明 `showWhenLocked` 在 ColorOS 不生效。加显式 `setShowWhenLocked/setTurnScreenOn` + 前台服务监听亮屏拉起 + WakeLock 点亮。

**19:16 通知栏遥控 + 暗黑模式 + 短提示**：抽出 `HidController` 单例和 `NotificationActionReceiver`，下拉通知栏 5 按钮遥控（导航时不用来回切 App）；暗黑主题（#121212 底）；按键反馈改 3 秒渐隐短提示。

**歌名回传的技术结论**：A 通道 HID 是单向的，无法回传；iOS 快捷指令没有切歌触发器、跟不上实时；**AMS（BLE GATT + Apple Media Service）是唯一能读歌名的协议**，需要独立 BLE 连接和重新配对。

**19:50–20:02 B 通道从连上到读出歌名**：
- 第一版 B 通道（`BtRemoteB/`）连上但无歌名。查权威 AMS 规范后修了三处协议细节错：命令码整体偏移（Next 实为 3 不是 2）、订阅属性 ID 偏移、通知解析格式错误（应按 `[Entity][Attr][Flags][UTF-8 Value]` 读，不是 `[len][value]`）。
- 修完歌名成功显示（A Different Beat - Boyzone）。
- 用户决策：**两通道并用**——遥控走 A（HID 已验证）、歌名走 B（AMS 已验证），交付 `蓝牙遥控器-双通道版.apk`。

**20:12–20:21 设备列表与连接顺序**：修了"扫描完成但列表空"（合并时丢了已配对设备路径，且 iPhone BLE 广播不带名字被过滤掉）；把设备列表从主界面改成二级弹窗，避免挤掉遥控按钮；界面加上"先连遥控再连歌名"的顺序说明。

---

## 阶段三：锁屏显示之争（12-10 晚上，最曲折的一段）

这段反复最多次，最终结论是**系统授权问题，不是代码问题**。

- **20:32–20:47** 想把歌名同步到锁屏和下拉通知，按用户澄清又改回"锁屏要像第一版那样显示完整遥控大界面"。期间尝试过 fullScreenIntent 来电式弹窗、亮屏广播拉起、区分"是否切走别的 App"等多种方案。
- **21:00–21:09** 对比第一版源码逐行 diff，发现锁屏代码两版完全一致，差异在通知服务配置（channel id 和 IMPORTANCE）。还原配置仍不行。
- **21:16 决定性诊断**：用户把 18:18 的第一版 APK（字节未变、当初确实能弹）重新装回去，现在也不弹了。**彻底排除代码问题**——根因是 ColorOS 的"后台弹出界面"授权跟安装状态绑定，之前让用户"卸载重装"反而清掉了授权。停止改代码，转为引导用户在系统设置里手动开权限。
- **21:27 自检版**：做了一版把"亮屏广播是否收到 / startActivity 是否调用"可视化成计数条，确认广播和服务都正常，是 ColorOS 拦截后台启动 Activity。
- **21:43 换包名版**：让系统当成新 App 重置授权记忆（`com.example.btremote` → `com.example.btremote2`）。**21:56 用户实测：手机重启后系统弹授权窗、点允许，锁屏能显示完整遥控界面了**。问题根因确认。

**息屏回弹**：授权解决后又出现"按电源键息屏，黑一下自动亮回"。两次修复才根治——第一次只去掉 WakeLock 不够，第二次发现 `setTurnScreenOn` 仍会重新激活唤醒状态；最终彻底删除 `screenReceiver` 亮屏广播拉起逻辑，只保留 `setShowWhenLocked`。此后保持原包名不变（换包会丢已获得的授权）。

---

## 阶段四：歌名卡片、封面与播放信息（12-10 深夜 ~ 12-11）

- **22:12 封面版**：AMS 协议没有 artwork 字段（Track 只有 Artist/Album/Title/Duration），改用已有文字联网查封面——iTunes Search API 按「歌手+歌名 → 歌手+专辑 → 歌名」三级查询，取 `artworkUrl100` 换 600×600；内存缓存 24 张 + 失败去重。歌名卡改横向（左封面右文字），下一首按钮放大到 140dp。
- **22:20 多图源 + 放大**：定位封面不显示的主因是代码写死 `country=cn`，中文歌在中国区查不到；去掉地区限制并补网易云备用源。歌名卡放大 1.5 倍。
- **12-11 10:28 三合一**：①息屏回弹再修（去掉 `setTurnScreenOn`）；②长歌名截断修复（AMS Entity Update 的 flags bit0=Truncated，长文本被 GATT 包截断，新增 Entity Attribute 特征补读全文，UI 允许换行）；③播放状态图标 + 进度条（Player.PlaybackInfo = `状态,速率,已播放秒数`，Track.Duration = 总时长，本地按公式每 500ms 推算进度）。
- **10:42 播放框重设计 + 兜底轮询**：进度条从封面右侧窄列改到独立长框占满整行；因 iOS notify 不稳定，加 3 秒主动轮询兜底。
- **10:56–11:12 布局精修**：按用户"优先一屏装下、装不下才滑动"的要求，用 `ScrollView + fillViewport`；底部提示合并成单行（平时显示说明、按键时绿字反馈 3 秒恢复）；下一首按钮从 weight 撑满改为固定 140dp（用户确认的最大值）。

---

## 阶段五：轮询存废与通用化（12-14）

- **19:24** 修了两个偶发问题：扫描结束定时器不可取消导致"已连接却显示扫描完成0个设备"（抽成可取消的 `scanDoneRunner`）；B 通道偶发连不上（GATT/服务发现加自动重试；关键是最关键的兜底轮询只读了播放信息和时长、没读歌名，iOS 不推时歌名永远出不来，补上 Title/Artist/Album）。
- **19:46** 用户确认切歌靠通知就能刷新歌名，删掉 3 秒轮询，改为手动 ↻ 刷新按钮 + 切歌瞬间补读时长。
- **19:52–19:54 纯通知验证版**：为证实"iOS 到底推不推时长"，做了一版完全不主动问询、只靠通知推送的验证版（保留手动刷新按钮但不点）。**用户验证结论：iOS 会主动推时长**，主动轮询确实没必要——这版直接成为日用版（`BtRemotePureNotify/`，纯通知版）。
- **20:34–20:42 App 图标**：嫌默认机器人图标丑，做紫色渐变 + 双机遥控（安卓机 + 信号波 + iPhone 音符）的自适应图标。第一版图标只显示一个白点，根因是矢量图的 `<group>` 不支持 stroke/fill 属性，改为写在每个 `<path>` 上才正常。
- **20:49–20:57 通用化**：第二行机型从写死的"一加 Ace 6T → iPhone 16 Pro Max"改成动态读取本机蓝牙名 → iPhone 蓝牙名；HID 设备名、配对提示也都动态化，全局无写死机型，换任意安卓机都能用。至此界面与设备名完全通用。

**21:30 上传 GitHub**：仓库 `android-bt-remote-for-iphone`（public），README（功能/双通道原理/构建/踩坑全集）+ .gitignore（排除 1.5G 工具链和工作数据），用 GCM 浏览器授权推送。

---

## 阶段六：仓库维护与 Release（12-16）

- README 使用场景从单段骑行场景改成三段式：厨房炒菜 / 骑行 / 万物皆可遥控。
- 清理仓库历史 APK：从 13 个减到 2 个（最终版 + 检测工具），只保留真正需要的文件。
- 建立 GitHub Releases 作为分发入口，每个版本挂可下载 APK。

---

## 版本一览

| 版本 | 日期 | 主要内容 | 下载 |
|---|---|---|---|
| v1.0 | 12-16 | 稳定日用版：双通道遥控 + 歌名/封面 + 锁屏/通知栏 + 暗黑 + 通用化，进度条只读 | [bt-remote-v1.0.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.0/bt-remote-v1.0.apk) |
| v1.1 | 12-16 | 进度条支持拖动跳转（AMS Skip 命令分步逼近，近似定位） | [bt-remote-v1.1-seek.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.1/bt-remote-v1.1-seek.apk) |
| v1.2 | 12-16 | 进度条加小长方形滑块、扩大触控区；修复跳转来回震荡 | [bt-remote-v1.2-slider.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.2/bt-remote-v1.2-slider.apk) |
| v1.3 | 12-16 | 尝试修复轨道消失（XML layer-list，在 SeekBar 上仍未奏效）；补充本更新日志 | [bt-remote-v1.3-trackfix.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.3/bt-remote-v1.3-trackfix.apk) |
| v1.4 | 12-16 | 尝试双层结构（ProgressBar 画轨道 + 透明 SeekBar 交互），滑块与进度末端错位 | [bt-remote-v1.4-trackfix2.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.4/bt-remote-v1.4-trackfix2.apk) |
| v1.5 | 12-16 | 新增自绘 SeekTrackView：轨道/进度/滑块同一坐标系，滑块中心==进度末端==手指落点，彻底对齐 | [bt-remote-v1.5-aligned.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.5/bt-remote-v1.5-aligned.apk) |
| v1.6 | 12-17 | 拖动到歌曲起点附近直接发"从头开始"；红竖线标记拖动目标、进度到位后渐隐；通知栏补齐 5 键并加歌名/歌手、按压反馈、播放状态图标（⏸/▶）；仓库 APK 只保留最终版 | [bt-remote-v1.6.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.6/bt-remote-v1.6.apk) |
| v1.7 | 12-18 | 播放/暂停并入进度条状态图标：图标放大为 46dp 可点击按钮（按压变绿），点它直接切播放/暂停，删除独立播放键；进度条框上下 padding 加大；上一首改为与音量行同宽同高（290×50dp）并居中，下一首仍是最大按钮 | [bt-remote-v1.7.apk](https://github.com/GGit-up/android-bt-remote-for-iphone/releases/download/v1.7/bt-remote-v1.7.apk) |

> v1.0 之前的迭代版本（双通道版、封面版、进度状态版、纯通知验证版、紫色图标版等 APK）保留在工作区目录中作为开发记录，不对外分发。

---

## 技术结论备忘

- **A 通道（经典蓝牙 HID）**：负责遥控。媒体键 + 音量，iPhone 无需越狱、无需装 App、无需设置。
- **B 通道（BLE + Apple AMS）**：负责读歌名/歌手/专辑/时长/播放状态。需单独 BLE 连接，连接顺序必须**先 A 后 B**，反过来 HID 会注册失败。
- **封面**：AMS 无 artwork，用文字查 iTunes/网易云公开接口，需安卓端联网。
- **进度拖动**：Apple 协议没有"跳到指定秒"的指令，只有 SkipForward/SkipBackward（步长由媒体源定，Apple Music 约 15 秒），因此是**近似跳转**，误差约一个步长。
- **ColorOS 锁屏显示**：靠系统授权的"锁屏显示/后台弹窗"，不是代码能强行的；卸载重装会清掉授权，切勿反复重装。
