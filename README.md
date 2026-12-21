# TCL 语音输入助手 (`TclVoiceInput`)

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Android API](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-green.svg)](AndroidManifest.xml)
[![No Root](https://img.shields.io/badge/Root-Not%20Required-brightgreen.svg)](#快速安装)
[![APK Size](https://img.shields.io/badge/APK-~73KB-orange.svg)](#快速安装)

专为 **TCL / 雷鸟智能电视** 打造的**免 Root** 遥控器语音输入劫持小工具。

用遥控器方向键在电视上一个个选字太折磨？本工具**直接复用 TCL 原厂蓝牙遥控器的麦克风与系统自带的语音识别能力（`com.tcl.walleve`）**，当你把光标移动到任意输入框、电视软件自绘首字母搜索键盘或 YouTube TV 时，按住遥控器【语音键】说话即可将识别文本直接输入进去——**彻底拦截并阻止原厂系统的语音搜索页弹窗与语音播报**。

---

## 目录

- [适用设备与系统要求](#适用设备与系统要求)
- [核心功能点](#核心功能点)
- [已实测验证应用](#已实测验证应用)
- [工作原理](#工作原理)
- [快速安装（推荐）](#快速安装推荐)
- [从源码编译](#从源码编译)
- [应用内设置与实时测试](#应用内设置与实时测试)
- [常见问题（FAQ）](#常见问题faq)
- [一键卸载与还原](#一键卸载与还原)
- [项目结构与开源协议](#项目结构与开源协议)

---

## 适用设备与系统要求

### 1. 已实测通过机型
| 项目 | 实测环境 |
| --- | --- |
| **电视机型** | **TCL Q9K**（`tcl_mt5879_cn` / MT9653 平台） |
| **系统版本** | Android 11（API 30），未 Root，SELinux `Enforcing` |
| **遥控器** | TCL 原厂蓝牙语音遥控器（`BT_RC802A_C1`） |
| **系统语音组件** | `com.tcl.walleve`（TCL 小T / 科大讯飞灵犀语音内核） |
| **默认输入法** | 原厂搜狗输入法 TV 版（无需更换） |

### 2. 理论兼容设备范围
只要满足以下全部条件的电视，理论上均可直接适配使用：
- **品牌/系列**：国行 **TCL**、**雷鸟（FFALCON）** 智能电视（如 Q9K / Q10K / T7K / X11 / 鹤6 / 鹤7 / 鹏6 / 鹏7 等搭载 MT9653、MT9652、T982 等芯片平台、灵控桌面或经典桌面的机型）；
- **系统版本**：Android 8.0 及以上（`minSdkVersion = 26`）；
- **硬件要求**：配对有原厂蓝牙语音遥控器；
- **系统服务**：保留并启用了系统内置语音引擎 **`com.tcl.walleve`**（不可卸载或彻底冻结）。

### 3. 不适用设备
- ❌ 非 TCL / 雷鸟品牌电视（如索尼、海信、小米、创维等，语音引擎协议不同）；
- ❌ 海外版纯 Google TV / Android TV 固件（使用 Google Assistant 而非 `com.tcl.walleve`）；
- ❌ 已通过精简脚本卸载或永久禁用 `com.tcl.walleve` 的系统。

### 4. 一条命令检测你的电视是否兼容
开启电视 ADB 远程调试并连接后，运行：

```bash
adb shell pm path com.tcl.walleve
adb shell dumpsys activity broadcasts | grep -E "com.tcl.walleve.action.asrmode|com.iflytek.xiri.ime.view"
```

只要第一条命令返回 `package:/...Walleve.apk`，且启动一次语音服务后能看到 `com.tcl.walleve` 的广播接收器，即说明兼容本工具。

---

## 核心功能点

1. **原厂硬件零浪费、免 Root 极轻量（~73 KB）**
   - 直接复用 TCL 原厂蓝牙遥控器麦克风与高精度中文语音识别，无需额外购买外接麦克风，无需 Root，无后台常驻高耗电服务。
   - **无需替换默认输入法**，继续保留系统原厂搜狗输入法 TV 版。

2. **四种拦截模式（遥控器一键切换）**
   - **模式 A（默认，全局静默劫持）**：光标在**输入框/搜索键盘/YouTube** 内按住语音键 → 仅做纯语音转文字并填入，不弹原厂搜索页；光标在**非输入区域**按住语音键 → **完全静默**（不弹窗、不联网识别、不误触原厂语音搜索）。
   - **模式 A+（框外复制剪贴板）**：始终拦截原厂搜索；在非输入框处按住语音键说话，自动将识别结果复制到系统剪贴板方便粘贴。
   - **模式 B（框外恢复原厂搜索）**：输入框内做语音打字，离开输入框后自动恢复 TCL 原厂语音助手功能。
   - **模式 C（框内打字 + 全局语音指令，v1.1.0 新增）**：始终拦截原厂语音搜索；光标在输入框内照常语音打字，光标在**非输入框区域**按住语音键说话时，本地解析执行自定义语音指令：
     - **`myMusic` 搜歌播放**：如“播放周杰伦的歌曲”“播放林俊杰的江南”“来一首稻香”，自动直达搜索页输入并点击最佳匹配播放（全程不弹软键盘遮挡）。
     - **`我的电视` 直播换台**：如“观看CCTV-5”“观看CCTV-5+”“看央视新闻”“观看湖南卫视”“看翡翠台”，直接调用本地配置接口（`127.0.0.1:10481/api/configs`）结合实时直播源列表瞬切频道（支持央视/卫视常见别名与 `CCTV-5` / `CCTV-5+` 边界区分）。
     - **应用启动与媒体/系统控制**：如“打开米家”“打开我的电视”“打开YouTube”“暂停”“继续播放”“下一首”“上一首”“调大音量”“调小音量”“静音”“返回桌面”。

3. **四层通用注入引擎，覆盖电视上几乎所有输入形态**
   - **Tier 1 · 桥接输入法（可选）**：内置极简 `VoiceBridgeImeService`（支持退格、清空、确认/搜索、一键切回搜狗），适合极少数只接受 `InputConnection` 的特殊应用。
   - **Tier 2 · YouTube TV 原生中文直搜**：针对 OpenGL/Cobalt 渲染、没有原生 `EditText` 的 **YouTube TV**（`com.amazon.firetv.youtube` / `com.google.android.youtube.tv`），直接调用其内置协议 `youtube://search?query=<中文>`，**应用内原地跳转搜索结果页**（无黑屏重启）。
   - **Tier 3 · 标准 / WebView 输入框直写**：兼容原生 Android `EditText` 以及 Chromium WebView 搜索框（如**红果TV**），直接触发前端实时联想下拉列表；写入失败时自动降级为剪贴板粘贴。
   - **Tier 4 · 自绘 A-Z 首字母键盘自动转拼音连点**：针对国内大量影视 App 自绘的 A-Z 首字母键盘（如**看看影视**），内置覆盖 **20,870 个常用/生僻汉字的离线拼音首字母查找表**（`res/raw/pinyin_initials.bin`，仅 20 KB，针对热门影视多音字优化），说“流浪地球”自动转换并依次点击 `L → L → D → Q`；开启覆盖模式时自动先点击「清空」按钮再输入。

4. **抗语音条焦点抢占锁（物理遥控器稳定核心）**
   - 按住实体遥控器语音键时，原厂 `Walleve` 语音悬浮条会临时抢走底层 `EditText` 焦点。本工具监听 `com.iflytek.xiri2.allActivity.QUERY` 起麦事件并检测语音条窗口，在整段说话期间锁死状态，松键识别回传瞬间自动恢复原输入框焦点并写入，杜绝松键卡顿和拦截失效。

5. **实用细节与安全守护**
   - 自动去除识别结果的句末标点（如“流浪地球。”→“流浪地球”，可开关）。
   - 支持**覆盖模式**（清空旧词再输入）与**追加模式**切换。
   - 内置电视遥控器 D-pad 友好的管理界面：**实时状态面板 + 内置实时语音测试输入框 + 实时注入诊断日志**。
   - `install.sh` 自动保留电视上原有的第三方无障碍服务（如第三方桌面守护服务），不会覆盖清空；开机自动重新同步状态。

---

## 已实测验证应用

| 应用名称 | 包名 | 输入形态 | 实测语音示例 | 实测效果 |
| --- | --- | --- | --- | --- |
| **TCL 语音输入助手（内置测试框）** | `com.wangts.tclvoiceinput` | 标准原生 `EditText` | “流浪地球” / “庆余年” | 框内松键即刻写入，无原厂搜索页；移出焦点后按语音键完全静默 |
| **看看影视** | `com.kkys.tv1` | 自绘 A-Z 首字母搜索键盘（`VodSearchActivity`） | “流浪地球” → `LLDQ`<br>“庆余年” → 清空 + `QYN` | 自动识别键盘，先点「清空」再逐键模拟点击首字母，实时刷新片单 |
| **红果TV** | `rocks.aston.hongguotv.mpv` | Chromium WebView 输入框（`search-input`） | “重生” | 直接填入中文并立即触发网页联想搜索列表，无需换输入法 |
| **YouTube TV** | `com.amazon.firetv.youtube` | Cobalt OpenGL 渲染界面 | “黑神话悟空” | 应用内原地跳转中文搜索结果页，无重启动画 |
| **myMusic** | `com.github.mytv.music` | 模式 C 全局语音指令（Jetpack Compose TV） | “播放周杰伦的歌曲”<br>“播放林俊杰的江南” | 任意界面（含冷启动与已有结果页）自动跳转搜索、无软键盘遮挡填入并点击最佳匹配自动播放 |
| **我的电视** | `top.yogiczy.mytv.tv` | 模式 C 全局语音指令（本地配置 API 瞬切） | “观看CCTV-5” / “观看CCTV-5+”<br>“观看湖南卫视” / “看央视新闻” | 自动拉取并缓存当前直播源频道索引，冷/热态均可在 1 秒内精准切台，无需触控手势 |

> 其余遵循标准 Android `EditText`、WebView 或常见 A-Z 自绘首字母键盘布局的电视软件（如常见聚合影视、网盘 TV、浏览器、音乐 App 等）均可**开箱即用、免单独适配**。

---

## 工作原理

本工具无需 Hook 系统进程，完全基于 `com.tcl.walleve` 内部公开广播协议与 Android `AccessibilityService` 协同实现：

```mermaid
flowchart TD
    A["无障碍服务实时监测前台窗口与输入焦点"] --> B{"当前是否在输入场景?<br/>(EditText / WebView / A-Z键盘 / YouTube)"}
    B -- "否 (模式 A)" --> C["发送 ime.view (visible=true)<br/>NearFieldJni 跳过起麦 → 框外完全静默"]
    B -- "是" --> D["按序发送:<br/>1. ime.view (visible=false) 卸载 ImeManger 浮层<br/>2. action.asrmode 激活 TestModeContext"]
    D --> E["用户按住遥控器语音键说话<br/>收到 xiri2.allActivity.QUERY → 锁定 visible=false 防焦点抢占"]
    E --> F["松开语音键 → Walleve 原厂 ASR 识别完成<br/>TestModeContext 拦截 SessionEnd 并吞掉 NLP/搜索/TTS"]
    F --> G["Walleve 发出 com.tcl.test.sqa.asr (sqa_asr)"]
    G --> H{"四层注入引擎分发"}
    H --> H1["Tier 1: 桥接输入法 commitText"]
    H --> H2["Tier 2: YouTube youtube://search?query=..."]
    H --> H3["Tier 3: EditText / WebView ACTION_SET_TEXT"]
    H --> H4["Tier 4: 汉字转拼音首字母 → 自动清空并点击 A-Z 键"]
```

**TCL 系统防拦截关键机制**：
TCL 系统自带的 `TclAppBootManagerImpl` 默认会阻止第三方 App 绑定无障碍服务（日志表现为 `forbid bind service`）。通过标准 ADB 授予自定义 AppOps 权限 `APP_AUTO_START` 与 `APP_ASSOC_START` 并加入 Doze 白名单，即可稳定常驻且重启自动生效。

---

## 快速安装（推荐）

### 前置准备
1. 在 TCL 电视上开启 **ADB 远程调试**（不同固件入口略有差异，通常在「设置 → 系统 → 关于本机 → 连续按确定/方向键开启开发者模式 → 打开 ADB 调试」或使用 TCL 工程模式开启），并记下电视的局域网 IP（例如 `192.168.1.100`）。
2. 在电脑上准备好 `adb` 工具（Android Platform-Tools）。

### 方式一：使用预编译 APK + 一键脚本安装（最简单）
1. 从本仓库的 **[Releases](../../releases)** 页面下载最新的 `TclVoiceInput-v1.1.0.apk`。
2. 克隆或下载本仓库中的 [`install.sh`](install.sh)，在终端执行：

```bash
chmod +x install.sh
./install.sh 192.168.1.100 --apk ./TclVoiceInput-v1.1.0.apk
```

> 默认会将 `tcl_app_walleve_farfield_switch` 设为 `false`（保持关闭远场“小T小T”唤醒，仅用遥控器近场按键）。如果你希望保留远场唤醒，执行时加上 `--keep-farfield` 参数即可。

### 方式二：手动 ADB 命令安装（Windows / macOS / Linux 通用）
如果你只下载了 APK 文件，也可以依次手动执行以下 ADB 命令（将 `192.168.1.100` 替换为你的电视 IP）：

```bash
# 1. 连接电视并安装 APK
adb connect 192.168.1.100:5555
adb -s 192.168.1.100:5555 install -r TclVoiceInput-v1.1.0.apk

# 2. 授予 TCL 自启、关联启动、悬浮窗及省电白名单（防止系统拦断无障碍服务）
adb -s 192.168.1.100:5555 shell appops set com.wangts.tclvoiceinput SYSTEM_ALERT_WINDOW allow
adb -s 192.168.1.100:5555 shell appops set com.wangts.tclvoiceinput APP_AUTO_START allow
adb -s 192.168.1.100:5555 shell appops set com.wangts.tclvoiceinput APP_ASSOC_START allow
adb -s 192.168.1.100:5555 shell dumpsys deviceidle whitelist +com.wangts.tclvoiceinput

# 3. 开启无障碍服务（注意：请先查询现有值并在末尾用冒号追加，避免覆盖其他无障碍服务）
adb -s 192.168.1.100:5555 shell settings get secure enabled_accessibility_services
# 假设原输出为 A:B，则执行：
adb -s 192.168.1.100:5555 shell "settings put secure enabled_accessibility_services 'A:B:com.wangts.tclvoiceinput/com.wangts.tclvoiceinput.VoiceHijackAccessibilityService'"
adb -s 192.168.1.100:5555 shell settings put secure accessibility_enabled 1
```

---

## 从源码编译

本项目采用**零 Gradle、零第三方依赖**的纯原生 Java + Android SDK 架构，编译仅需 2 秒：

### 依赖环境
- JDK 8 或 JDK 17（`javac`、`java`、`keytool`）
- Android SDK（包含 `build-tools` 如 `30.0.3` 及 `platforms/android-30/android.jar`）
- `zip`、`adb`

### 编译与部署

```bash
git clone https://github.com/airflowshu/tcl-voice-input.git
cd tcl-voice-input

# 若未设置环境变量，可按需指定 JAVA_HOME 和 ANDROID_HOME
export ANDROID_HOME=~/Android/Sdk

# 1. 编译并自动签名（输出 build/TclVoiceInput-debug.apk）
./build.sh

# 2. 一键推送安装到电视
./install.sh <你的电视IP>
```

---

## 应用内设置与实时测试

1. 打开「TCL 语音输入助手」，查看右上角的服务状态。首次使用时，选择「无障碍设置」，启用「TCL 语音输入劫持服务」。若语音引擎不可用，先确认电视已安装并启用原厂语音引擎，再选「重新同步」。
2. 用方向键选中试写框，按住遥控器语音键说“流浪地球”，松开后查看框内文字。首页可以切换覆盖或追加、保留或去掉句末标点。「清空试写」会清除文字并将焦点移回输入框。
3. 按下方向键离开试写框。默认模式 A 在框外保持静默。其他模式的框外行为可在「设置与日志」查看和切换。
4. 进入「设置与日志」可以调整 YouTube TV 直搜和气泡提示，查看当前焦点和识别记录。向右移动到日志区后，用上下键翻阅。按返回键回到首页，焦点会停在「设置与日志」。

<details>
<summary>查看试写首页和设置页</summary>

以下截图来自 Android TV 模拟器。模拟器没有 TCL 原厂语音引擎，日志中的片名来自模拟识别结果。

![首次打开助手时，焦点停在无障碍设置](docs/images/tv-test.png)

![左侧为设置，右侧为实时识别与写入日志](docs/images/tv-settings.png)

</details>

---

## 常见问题（FAQ）

**Q1：为什么按住语音键后还是弹出了原厂搜索页？**
- 请先打开「TCL 语音输入助手」检查无障碍服务是否为 `运行中 ✓`。
- 若显示未开启，请重新执行 `./install.sh <电视IP>` 确保已授予 `APP_AUTO_START` 与 `APP_ASSOC_START`（TCL 系统会拦截未放行自启的第三方无障碍服务）。
- 可点击页面左下角「重同步语音引擎」按钮手动刷新一次 `Walleve` 状态。

**Q2：为什么在某些 App 的搜索框里说中文，最后输入的是拼音首字母？**
- 说明该 App 使用的是自绘 A-Z 键盘（如看看影视、多数 TV 版聚合影视），界面本身只支持按首字母检索，工具已自动帮你做了汉字转拼音首字母并逐个模拟点击。

**Q3：电视重启后需要重新连电脑运行脚本吗？**
- **不需要**。只要通过 `install.sh` 正确授予了 `APP_AUTO_START` / `APP_ASSOC_START` 并写入 `enabled_accessibility_services`，重启后系统会自动重新绑定无障碍服务，且 `BootReceiver` 会在开机后延迟重同步两次状态确保生效。

**Q4：拼音首字母码表 `res/raw/pinyin_initials.bin` 是什么格式？**
- 固定大小 20,992 字节，按码点线性对应 Unicode 中日韩统一表意文字 `U+4E00` ～ `U+9FFF`（索引 `codepoint - 0x4E00`），每字节存一个大写 ASCII 字母（`A`–`Z`）或 `0x00`，读取耗时不到 1ms。

---

## 一键卸载与还原

如需卸载并完整恢复 TCL 原厂语音搜索体验，执行仓库附带的 [`uninstall.sh`](uninstall.sh)：

```bash
chmod +x uninstall.sh
./uninstall.sh <你的电视IP>
```

脚本会自动向 `Walleve` 发送还原广播（`ime.view visible=false` + `action.normal`）、安全移除本工具的无障碍注册项（不破坏其他服务）并卸载 App。

---

## 项目结构与开源协议

```text
tcl-voice-input/
├── AndroidManifest.xml
├── build.sh                                 # 零 Gradle 一键编译签名脚本
├── install.sh                               # 一键 ADB 安装与 TCL 权限配置脚本
├── uninstall.sh                             # 一键卸载与原厂语音还原脚本
├── LICENSE                                  # MIT License
├── README.md
├── res/
│   ├── drawable/                            # 图标、TV Banner 与遥控器焦点样式
│   ├── raw/pinyin_initials.bin              # 20,870 汉字离线拼音首字母查找表 (20KB)
│   ├── values/
│   └── xml/                                 # 无障碍服务与桥接输入法配置
└── src/com/wangts/tclvoiceinput/
    ├── MainActivity.java                    # TV 遥控器友好设置页 + 实时测试台
    ├── VoiceHijackAccessibilityService.java # 焦点感知、抗抢占锁、四层注入引擎与语音指令分发
    ├── VoiceCommandParser.java              # 本地中文全局语音指令与电视频道/别名解析器
    ├── VoiceCommandExecutor.java            # myMusic 搜播、我的电视本地 API 瞬切与应用/媒体控制执行器
    ├── WalleveController.java               # TCL Walleve 语音引擎状态机与广播控制
    ├── VoiceBridgeImeService.java           # 可选配轻量级桥接输入法
    ├── PinyinHelper.java                    # 离线汉字转拼音首字母工具
    ├── BootReceiver.java                    # 开机/升级后延迟重同步
    └── Prefs.java                           # 配置持久化与实时日志环形缓冲
```

### 免责声明
本项目仅用于个人设备交互体验优化与 Android 无障碍/广播机制学习研究，不修改系统分区文件、不采集或上传任何用户语音与隐私数据。使用前请了解风险，按需使用。

### 开源协议
本项目基于 [MIT License](LICENSE) 开源。
