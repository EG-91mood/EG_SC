# EG_SC 调度

**当前版本：1.0**

面向 **骁龙 8 Elite / 8 Elite Gen 5（SM8850 / SM8750 / SM8750P）** 的性能调度模块与配置 App。

EG_SC 由 Magisk / KernelSU / APatch 模块和内置 Android App 组成：模块负责 CPU / GPU 调频、调度器参数、刷新率与常驻守护；App 负责应用规则、游戏配置、耗电统计、刷新率 / 深度睡眠设置和实时状态展示。App 只负责下发配置，刷入模块后即使 App 被杀，调度与守护仍持续生效。

> 需要 Root，Android 14（API 34）及以上；仅适配上述 SoC，其他机型刷入时会直接中止。

## 特性

| 功能 | 说明 |
| --- | --- |
| 日用调度 | 省电 / 均衡 / 性能 / 极速四档，支持 WALT 与 Conservative 两套调度器配置 |
| 游戏调度 | 通用版 / ColorOS 版两套游戏配置，支持限频风驰、原版增强风驰、原版 Walt 调度、性能拉满等档位 |
| 接管方式 | **刷入时选择**：本 App 接管（按前台应用自动切档）或 Scene 接管（生成 `/data/powercfg.sh`，由 Scene 切换档位；前台为游戏时套用游戏配置，其他应用套用日用配置） |
| 应用规则 | 游戏列表、其他应用指定档位、全局默认；同模式应用之间切换不重复执行调度 |
| 自动接管 | 常驻服务识别前台主应用（忽略小窗 / 画中画 / 输入法 / 系统窗口），按应用规则 / 游戏配置 / 全局默认自动切档；支持失败重试与开机补写 |
| 耗电统计 | 模块守护独立采样（App 未运行也记录），按应用统计时长、功耗、温度与占比，支持历史记录、放电记录与 7 天轮转日志 |
| 刷新率管理 | 活动 / 闲置 / 游戏默认 / 指定应用分档，支持出厂阈值以上的超频档位与触摸监听 |
| 深度睡眠 | 熄屏后按系统 Doze 状态执行 force-idle，支持白名单、闹钟 / 媒体 / 通话保护与退出还原 |
| 日用静止 | 无触摸一段时间后自动切换静止配置，触摸即时恢复当前档位 |
| 配置 App | Compose + Glasmio 液态玻璃底栏，首次引导、权限检查、实时状态通知与耗电 / 刷新率 / 深睡页面 |

## 刷入与接管方式

下载 [Releases](../../releases) 中的 `EG_SC_v1.0.zip`，在 Magisk / KernelSU / APatch 中刷入。刷入过程中按音量键选择：

### 1. 游戏配置版本

- 音量上键：通用版
- 音量下键：ColorOS 专用版
- 升级时沿用上次选择；首次刷入未按键默认 ColorOS 专用版

### 2. 调度接管方式

- 音量上键：**本 App 接管**（默认）
  - EG_SC App 根据前台应用、应用规则、游戏配置和全局默认自动切档
  - 清理 `/data/powercfg.sh` 与 `/data/powercfg.json`，避免 Scene 同时切档
- 音量下键：**Scene 接管**
  - 生成 `/data/powercfg.sh` 与 `/data/powercfg.json`，Scene 可通过 `sh /data/powercfg.sh <mode>` 切换 EG_SC 档位：前台为游戏时按游戏配置应用，其他应用按日用配置应用
  - 模式映射：`powersave / balance / performance / fast` 原样应用；`init / auto → balance`；`pedestal → performance`
  - 停用本 App 的自动切档与应用规则；档位切换完全由 Scene 下发，通知与首页显示「Scene 接管」
  - 刷新率管理、耗电统计、深度睡眠、日用静止与 GPU Boost 保持仍照常工作

> 接管方式与游戏配置版本都会持久化在 `/data/adb/EG_SC/`。60 秒未按键则沿用上次选择，首次默认「本 App 接管」。之后重新刷入模块即可随时切换。

App 会在刷入时尝试自动安装（失败则开机后补装），首次启动请按引导完成 Root、通知、电池优化、无障碍保护等授权。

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
    ├── customize.sh           # 刷入脚本（游戏配置版本 + 接管方式）
    ├── service.sh             # 开机服务
    ├── power_switch.sh        # 调度执行入口
    ├── powercfg.sh            # Scene 接管入口模板（复制到 /data/powercfg.sh）
    ├── powercfg.json          # Scene 配置声明（复制到 /data/powercfg.json）
    ├── egsc_guard.sh          # 常驻守护（无障碍自愈 / 看护等）
    ├── egsc_power.sh          # 耗电采样守护
    ├── egsc_refresh.sh        # 刷新率管理
    ├── egsc_idle.sh           # 日用静止配置
    ├── egsc_deepsleep.sh      # 深度睡眠
    ├── configs/               # 日用配置（walt / conservative / idle）
    ├── configs_game/          # 游戏配置（common / coloros）
    └── vtools/util.sh         # 公共写入函数
```

## 构建 App

环境要求：

- JDK 17+
- Android SDK：`platforms;android-37.2`、`build-tools;37.0.0`
- Gradle 9.8+（或直接使用仓库内的 Gradle Wrapper）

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

## 使用提示

- 调度配置位于 `module/configs/` 与 `module/configs_game/`，按 SoC 型号分文件；修改前建议备份。
- 修改 CPU / GPU 频率、调度器与刷新率存在风险，请确保了解如何卸载模块或恢复原厂设置。
- 模块脚本面向 `mksh` 编写，修改时请保持 POSIX / mksh 兼容。
- 若选择 Scene 接管但 Scene 未识别，请确认 `/data/powercfg.sh` 与 `/data/powercfg.json` 存在，并在 Scene 中启用外部配置 / 性能模式；重新刷入模块可随时切回本 App 接管。
- Scene 接管下打开游戏会自动套用游戏配置（未识别为游戏的包请先在 App 应用页加入游戏列表）；普通应用套用日用配置。

## 反馈与贡献

- 问题反馈：请附机型、系统版本、模块版本与复现步骤，提交到 [Issues](../../issues)。
- 欢迎提交 Pull Request；改动前建议先开 Issue 说明思路。

## 参考与致谢

- [Kin](https://github.com/kktwo2923-creator/Kin)（GPL-3.0）：前台应用识别、耗电采样守护、首次引导与 Scene 接管协议参考。
- [Scene](https://www.coolapk.com/apk/com.omarea.vtools)：耗电统计口径、图表与窗口监管理念参考。
- [BatteryRecorder](https://github.com/Itosang/BatteryRecorder)：放电记录统计口径参考。
- [Glasmio](https://github.com/neoruaa/glasmio)、[Backdrop](https://github.com/Kyant0/Backdrop)、[Shapes](https://github.com/Kyant0/Shapes)：界面组件依赖。
- Inter 字体（SIL Open Font License 1.1，许可文本见 `app/res/raw/inter_ofl.txt`）。

## 许可证

本项目以 **GNU General Public License v3.0** 开源，详见 [LICENSE](LICENSE)。
