# EG_SC 调度

当前版本：**1.0**

面向 **骁龙 8 Elite / 8 Elite Gen 5（SM8850 / SM8750 / SM8750P）** 的性能调度模块 + 配置 App。

> 本项目需要 **Root（Magisk / KernelSU / APatch）**，最低 Android 14（API 34），仅适配上述 SoC；其他机型刷入时脚本会直接中止。

## 功能

- **日用调度**：省电 / 均衡 / 性能 / 极速四档，支持 WALT 与 Conservative 两套调度器配置。
- **游戏调度**：通用版与 ColorOS 版两套游戏配置；自动识别前台游戏并接管，支持限频风驰 / 原版增强风驰 / 原版 Walt 调度 / 性能拉满等档位。
- **刷入时接管方式**：刷入模块时按音量键选择「本 App 接管」（EG_SC 按前台应用自动切档）或「Scene 接管」（生成 `/data/powercfg.sh`，由 Scene 切换日用档位，本 App 自动切档停用）。
- **应用规则**：游戏列表、其他应用单独指定模式、全局默认档位；同模式应用之间切换不重复执行调度。
- **自动接管**：常驻服务读取当前前台应用（无障碍窗口识别，忽略小窗 / 画中画 / 输入法 / 系统窗口），按规则切换模式；支持失败重试与开机补写。
- **耗电统计**：模块守护常驻采样（App 未运行时也记录），按应用统计使用时长、功耗、温度与占比，支持历史记录、放电记录与按天轮转日志。
- **刷新率管理**：活动 / 闲置 / 游戏默认 / 指定应用分档，支持出厂阈值以上的超频档位与触摸监听。
- **深度睡眠**：熄屏后按系统 Doze 状态执行 force-idle，支持白名单、闹钟/媒体/通话保护与退出还原。
- **日用静止配置**：无触摸一段时间后自动切换到静止配置，触摸即时恢复当前档位。
- **配置 App**：Compose + Glasmio 液态玻璃底栏，首次引导、权限检查、实时状态通知与耗电/刷新率/深睡页面。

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
    ├── customize.sh           # 刷入脚本（音量键选择游戏配置版本）
    ├── service.sh             # 开机服务
    ├── power_switch.sh        # 调度执行入口
    ├── egsc_guard.sh          # 常驻守护（无障碍自愈 / 调度看护等）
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
- Gradle 9.8+（或直接使用仓库内的 `gradlew`）

```bash
# 1. 指定 Android SDK 路径（该文件已被 .gitignore 忽略）
echo "sdk.dir=/path/to/android-sdk" > app/local.properties

# 2. 编译 release（首次构建需联网拉依赖）
cd app
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/EGSC-release.apk`。

### 签名说明

仓库**不包含**签名密钥。`app/build.gradle.kts` 会在存在 `app/keystore/egsc.keystore` 时使用它签名，否则自动回退到 debug 签名（仅适合自用/测试）。

如需使用自己的密钥：

```bash
mkdir -p app/keystore
cp /path/to/your.keystore app/keystore/egsc.keystore
export EGSC_STORE_PASSWORD="你的store密码"
export EGSC_KEY_ALIAS="你的alias"
export EGSC_KEY_PASSWORD="你的key密码"
```

`app/keystore/`、`*.keystore`、`*.jks` 均已在 `.gitignore` 中忽略，请勿提交。

## 打包模块

```bash
cp app/build/outputs/apk/release/EGSC-release.apk module/EG_SC.apk
cd module
zip -r ../EG_SC.zip . -x "*.DS_Store"
```

刷入 `EG_SC.zip` 即可。刷入时按音量键选择游戏配置版本（通用版 / ColorOS 版），之后可以在 App 控制页随时切换。

## 使用提示

- 首次启动按 App 引导完成 Root 授权、模块检测、通知、电池优化、无障碍保护等步骤。
- 调度配置位于 `module/configs/` 与 `module/configs_game/`，按 SoC 型号分文件；修改前建议备份，刷错配置可能导致卡顿或耗电异常。
- 修改 CPU/GPU 频率、调度器与刷新率存在风险，请确保了解如何卸载模块或恢复原厂配置。
- 模块脚本面向 `mksh` 编写，请保持 POSIX/mksh 兼容。

## 参考与致谢

- [Kin](https://github.com/kktwo2923-creator/Kin)（GPL-3.0）：前台应用识别、耗电采样守护、首次引导等实现思路参考。
- [Scene](https://www.coolapk.com/apk/com.omarea.vtools)：耗电统计口径、图表与窗口监管理念参考。
- [BatteryRecorder](https://github.com/Itosang/BatteryRecorder)：放电记录卡片的统计口径参考。
- [Glasmio](https://github.com/neoruaa/glasmio)、[Backdrop](https://github.com/Kyant0/Backdrop)、[Shapes](https://github.com/Kyant0/Shapes)：界面组件依赖。
- Inter 字体（SIL Open Font License 1.1，许可文本见 `app/res/raw/inter_ofl.txt`）。

## 许可证

本项目以 **GNU General Public License v3.0** 开源，详见 [LICENSE](LICENSE)。
