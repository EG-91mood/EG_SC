# EG_SC 调度

**当前版本：1.0** ｜ 适用于 **骁龙 8 Elite / 8 Elite Gen 5（SM8850 / SM8750 / SM8750P）**

EG_SC 是一套面向 ColorOS / 一加 / OPPO 骁龙 8 Elite 系列机型的性能调度方案，由 **Magisk / KernelSU / APatch 模块** 与 **内置配置 App** 组成：

- **模块**：CPU / GPU 调频、调度器参数、刷新率、深度睡眠、日用静止、耗电采样与常驻守护，开机自启，不依赖 App 存活。
- **App**：首次引导与权限检查、应用规则、游戏配置、全局默认档位、耗电统计、刷新率与深度睡眠设置、实时状态通知。App 只负责下发配置，关闭或被杀后调度与守护继续运行。

> **使用要求**：Root（Magisk / KernelSU / APatch），Android 14（API 34）及以上；仅适配 SM8850 / SM8750 / SM8750P，其他 SoC 刷入时会直接中止。

---

## 功能一览

| 功能 | 说明 |
| --- | --- |
| 日用调度 | 省电 / 均衡 / 性能 / 极速 四档，支持 WALT 与 Conservative 两套调度器配置 |
| 游戏配置 | 通用版 / ColorOS 专用版两套；ColorOS 版包含限频风驰、原版增强风驰、原版 Walt 调度、性能拉满 |
| 风驰接管 | 限频风驰 / 原版增强风驰先放开调度让官方风驰接管；40 秒内检测到 `scx` / `hmbird` 即按原档位接管，超时回退原版 Walt 调度 |
| 应用规则 | 游戏列表、其他应用指定档位、全局默认；同档位切换不重复下发，规则或档位变化时重新执行，失败自动重试 |
| 刷入时选择 | 依次选择 CPU 调速器、游戏配置版本、调度接管方式，60 秒未按键沿用上次 |
| 接管方式 | 本 App 自动接管，或由 Scene 通过 `/data/powercfg.sh` 接管档位 |
| 前台识别 | 按 Scene 窗口判定：过滤系统 / 输入法 / 悬浮层 / 分屏条窗口；状态栏、锁屏、切换过渡及小窗 / 画中画均保持当前主应用 |
| 耗电统计 | 模块守护独立采样（App 未运行也记录），按应用统计时长、功耗、温度、占比，支持放电记录与历史记录 |
| 刷新率管理 | 活动 / 闲置 / 游戏默认 / 指定应用分档，支持超频档位与触摸监听 |
| 深度睡眠 | 熄屏按系统 Doze 状态执行 force-idle，支持白名单、闹钟 / 媒体 / 通话保护与退出还原 |
| 日用静止 | 无触摸一段时间后切换到静止配置，触摸即刻恢复当前档位 |
| 无障碍保护 | 模块守护自动检测并重绑 App 无障碍服务，用于前台识别，无需手动反复开启 |
| 实时通知 | 常驻通知显示当前前台应用、档位、功耗、电量与温度；服务与耗电守护均有保活 |

---

## 刷入指南

从 [Releases](../../releases) 下载 `EG_SC_v1.0.zip`，在 Magisk / KernelSU / APatch 中刷入。刷入过程中按音量键依次选择三项（顺序固定）：

### 1. CPU 调速器

| 按键 | 选择 |
| --- | --- |
| 音量上键 | WALT（首次默认） |
| 音量下键 | Conservative（保守） |

决定日用配置使用哪套调度器参数；刷入后也可在 App 控制页切换。

### 2. 游戏配置版本

| 按键 | 选择 |
| --- | --- |
| 音量上键 | 通用版 |
| 音量下键 | ColorOS 专用版（首次默认） |

### 3. 调度接管方式

| 按键 | 选择 |
| --- | --- |
| 音量上键 | **本 App 接管**（首次默认） |
| 音量下键 | **Scene 接管** |

每项 60 秒未按键会沿用上次选择；三项均保存在 `/data/adb/EG_SC/`，之后重新刷入模块即可切换。

### 刷入后

1. 刷入脚本会尝试自动安装模块内的 `EG_SC.apk`（失败则开机后补装）。
2. 首次打开 App，按引导完成 Root、通知、电池优化、使用情况访问、无障碍保护等授权。
3. 打开应用或游戏，确认通知栏与首页显示的应用与档位符合预期。

---

## 接管方式

### 本 App 接管

- App 按前台应用、应用规则、游戏配置与全局默认自动切档。
- 清理 `/data/powercfg.sh` 与 `/data/powercfg.json`，避免与 Scene 同时切档。
- 选中 GPU Boost 等开关均由调度配置控制。

### Scene 接管

- 生成 `/data/powercfg.sh` 与 `/data/powercfg.json`，Scene 通过 `sh /data/powercfg.sh <mode>` 切换 EG_SC 档位。
- 模式映射：`powersave / balance / performance / fast` 原样应用；`init / auto → balance`；`pedestal → performance`。
- 配置类型：前台为游戏时套用**游戏配置**，普通应用套用**日用配置**；前台判定依次读取 Scene strict 模式的 `top_app`、EG_SC 的 `power_fg.state` / `foreground.state` 与 `vtools.powercfg_app`，并核对游戏列表。
- 停用本 App 的自动切档与应用规则；通知与首页显示「Scene 接管」。
- **游戏配置版本与调速器仍可在本 App 控制页切换**（切换后立即按当前前台应用一次），档位切换继续由 Scene 下发；全局默认档位由 Scene 管理。
- 刷新率管理、耗电统计、深度睡眠、日用静止与 GPU Boost 保持仍照常工作。
- 开机由 `service.sh` 自动补写入口；卸载时清理。

---

## 前台识别（参考 Scene）

- 基于无障碍窗口列表：过滤 `TYPE_SYSTEM`（通知栏/锁屏）、`TYPE_INPUT_METHOD`（输入法）、`TYPE_ACCESSIBILITY_OVERLAY`（悬浮层）、`TYPE_SPLIT_SCREEN_DIVIDER`（分屏条）。
- 过滤后没有 focused/active 应用窗口时保持上一个主应用：下拉状态栏、锁屏、切换过渡、输入法弹出都不会误识别。
- 主应用窗口要求面积 ≥ 屏幕 50%：竖屏取焦点窗口、横屏取最大窗口；触摸小窗 / 浮窗 / 画中画时焦点在小窗口上，仍返回底层全屏主应用。
- 事件时间戳去重 + 300ms 节流 + 尾沿补评，按 windowId 缓存包名；每 2 秒心跳重评，息屏不评估；无障碍事件通知超时为 0，切换即时响应。
- 无障碍服务不可用时回退 Root 焦点探测（`dumpsys window visible-apps`），再回退 UsageStats（只认 RESUMED）。

---

## 耗电统计

- 模块守护 `EG_D` 独立采样（App 未运行也记录）：每 1 秒轻量监视前台与亮屏，稳态 3 秒写一行，前台 / 亮屏变化 1 秒内补采；按天轮转日志，保留 7 天。
- 日志 9 列：`ts_sec,pkg,game,level,raw_ma,volt_mv,temp_dc,charging,screen`；电流单位自动判定（µA / mA）并缓存，双电芯开关开启时电流 ×2。
- App 按应用统计使用时长、屏幕时长、功耗（mAh / W）、温度与占比；自动剔除未知应用与系统窗口；放电记录、按充电周期会话与历史记录均可查看。
- 自动接管服务与耗电守护由 `egsc_guard.sh` 每 30 秒检查并保活，服务或守护被杀后自动拉起。

---

## 配置 App

- 首次引导：Root、模块检测、CPU 调速器提示、使用情况访问、应用列表、通知、电池优化、无障碍保护、隐藏后台卡片。
- 控制页：当前生效模式、全局默认档位、CPU 调速器、游戏配置版本、实时状态。
- 应用页：游戏列表、其他应用指定档位，支持搜索与长按多选。
- 耗电 / 刷新率 / 深度睡眠 / 设置页面。
- 界面基于 Compose + Glasmio 液态玻璃底栏。

---

## 使用说明

- **应用规则**：在 App「应用」页把游戏加入游戏列表，或为其他应用单独指定档位；未指定的应用走全局默认。
- **全局默认档**：控制页选择日用默认档位（省电 / 均衡 / 性能 / 极速）。
- **切换调速器 / 游戏配置版本**：在控制页切换 WALT / Conservative 或通用版 / ColorOS 版，也可重新刷入模块选择；切换后立即按当前前台应用一次。
- **Scene 接管下**：档位由 Scene 下发；若某游戏未被识别为游戏，请先在 App 应用页加入游戏列表；若 Scene 未识别 EG_SC，请确认 `/data/powercfg.sh` 与 `/data/powercfg.json` 存在，并在 Scene 中启用外部配置 / 性能模式。

---

## 兼容性

| 项目 | 要求 |
| --- | --- |
| SoC | SM8850 / SM8750 / SM8750P |
| 系统 | Android 14（API 34）及以上，主要面向 ColorOS / 一加 / OPPO |
| Root | Magisk / KernelSU / APatch |
| 构建 | JDK 17+，Android SDK `platforms;android-37.2`、`build-tools;37.0.0`，Gradle 9.8+ |

---

## 仓库结构

```text
.
├── app/                       # Android App 工程（Gradle 根目录）
│   ├── AndroidManifest.xml
│   ├── build.gradle.kts
│   ├── java/com/egsc/scheduler/
│   ├── res/
│   └── libs/                  # 精简版 glasmio-icons AAR
└── module/                    # Magisk / KernelSU 模块目录
    ├── customize.sh           # 刷入脚本（调速器 + 游戏配置版本 + 接管方式）
    ├── service.sh             # 开机服务
    ├── power_switch.sh        # 调度执行入口
    ├── powercfg.sh            # Scene 接管入口模板（复制到 /data/powercfg.sh）
    ├── powercfg.json          # Scene 配置声明（复制到 /data/powercfg.json）
    ├── egsc_guard.sh          # 常驻守护（无障碍自愈 / 服务保活 / 看护）
    ├── egsc_power.sh          # 耗电采样守护
    ├── egsc_refresh.sh        # 刷新率管理
    ├── egsc_idle.sh           # 日用静止配置
    ├── egsc_deepsleep.sh      # 深度睡眠
    ├── egsc_gpuboost.sh       # GPU Boost 控制
    ├── configs/               # 日用配置（walt / conservative / idle）
    ├── configs_game/          # 游戏配置（common / coloros）
    └── vtools/util.sh         # 公共写入函数
```

---

## 构建 App

```bash
# 1. 指定 Android SDK 路径（该文件已被 .gitignore 忽略）
echo "sdk.dir=/path/to/android-sdk" > app/local.properties

# 2. 编译 release（首次构建需联网拉取依赖）
cd app
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/EGSC-release.apk`。

### 签名说明

仓库**不包含**签名密钥。`app/build.gradle.kts` 在存在 `app/keystore/egsc.keystore` 时使用它签名，否则自动回退到 debug 签名（仅适合自用 / 测试）。

如需使用自己的密钥：

```bash
mkdir -p app/keystore
cp /path/to/your.keystore app/keystore/egsc.keystore
export EGSC_STORE_PASSWORD="你的 store 密码"
export EGSC_KEY_ALIAS="你的 alias"
export EGSC_KEY_PASSWORD="你的 key 密码"
```

`app/keystore/`、`*.keystore`、`*.jks` 已在 `.gitignore` 中忽略，请勿提交。

## 打包模块

```bash
cp app/build/outputs/apk/release/EGSC-release.apk module/EG_SC.apk
cd module
zip -r ../EG_SC.zip . -x "*.DS_Store"
```

刷入 `EG_SC.zip` 即可。

---

## 常见问题

**Q：刷入后不生效？**
确认机型 SoC 为 SM8850 / SM8750 / SM8750P、系统为 Android 14+，并已授予 App Root 权限；查看模块目录下 `variant`、`mode` 与 `/data/adb/EG_SC/` 状态文件。

**Q：Scene 接管下打开游戏还是日用配置？**
先在 App 应用页确认该游戏已加入游戏列表；Scene 需处于 strict 模式或已写入前台状态。EG_SC 的 `powercfg.sh` 会按前台包名选择游戏 / 日用配置。

**Q：耗电统计里某些时间没算到应用上？**
熄屏、未知包名（如系统窗口、输入法）与未被识别的前台时间不会归到具体应用；属正常行为。

**Q：会修改哪些内容？会影响保修吗？**
模块会修改 CPU / GPU 频率、调度器参数、刷新率与 Doze 白名单等系统节点。修改前请备份，并了解如何卸载模块或恢复原厂设置。

---

## 反馈与贡献

- 问题反馈：请附机型、系统版本、模块版本与复现步骤，提交到 [Issues](../../issues)。
- 欢迎提交 Pull Request；改动前建议先开 Issue 说明思路。

## 参考与致谢

- [Kin](https://github.com/kktwo2923-creator/Kin)（GPL-3.0）：前台应用识别、耗电采样守护、首次引导与 Scene 接管协议参考。
- [Scene](https://www.coolapk.com/apk/com.omarea.vtools)：耗电统计口径、窗口判断与界面理念参考。
- [BatteryRecorder](https://github.com/Itosang/BatteryRecorder)：放电记录统计口径参考。
- [Glasmio](https://github.com/neoruaa/glasmio)、[Backdrop](https://github.com/Kyant0/Backdrop)、[Shapes](https://github.com/Kyant0/Shapes)：界面组件依赖。
- Inter 字体（SIL Open Font License 1.1，许可文本见 `app/res/raw/inter_ofl.txt`）。

## 许可证

本项目以 **GNU General Public License v3.0** 开源，详见 [LICENSE](LICENSE)。
