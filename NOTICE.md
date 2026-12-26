# 项目来源及改动声明

TabletConnect contributors · 2026 · 本项目为经修改的独立 Android 应用，整体按 GNU GPL v3 分发。源文件中的原有声明及第三方许可继续适用于对应部分。

- [HyperConnectivity](https://github.com/MartianJ666/HyperConnectivity/tree/bd9481576a16acc52a3546a7c715598b8985f08a)（GPL-3.0）：账号、互传、手机窗口、界面等的适配基础。见 [GPL 原文](LICENSE) 和 [上游第三方说明](licenses/HyperConnectivity-NOTICES.md)。
- [HyperClix](https://github.com/ZeroFormStudio/HyperClix/tree/4954d0adf03f790a4d55f21755813d9610dfbbbd)（MIT）：参考设备分类、发现、组客户端协商以及剪贴板等互操作行为。[原始许可和署名](licenses/HyperClix-MIT.txt)。
- 此前项目的 Android 工程基础和独立拆分历史涉及 Amadeus / [NativeComplements](https://github.com/AIXINJUELUOAI/NativeComplements)。保留 [历史声明](licenses/Amadeus-NOTICE.md) 与 [Apache-2.0](licenses/Apache-2.0.txt)。该声明中的小窗、识屏等不是本仓库功能。
- 其他互传兼容性参考：[NekoDrop](https://github.com/zheznanohana/nekodrop)、[Lindrop](https://github.com/majian01/Lindrop)。不随本项目提供这些项目的安装包。
- Gradle Wrapper 由 Gradle 8.14.4 生成；其脚本保留原始版权和 Apache-2.0 许可声明。AndroidX、Compose、Kotlin 等依赖通过构建系统解析，适用各自许可。

相对上游，本版改用 Material 3 和独立包名，调整了同账号连接、传输、媒体兼容路径、输入设备协同与权限管理，加入模拟测试。开源版采用通用名称和自绘矢量预设图标，替换私用配置及测试数据，不含上游字标或第三方应用位图。上游文档用于署名和溯源，并非当前应用的实际依赖清单。

独立的 [clover Wi-Fi 兼容源码](compat/clover-wifi/README.md) 不参与 APK 构建，包含针对 LineageOS wpa_supplicant 的修改；上游署名、BSD-3-Clause 与 Apache-2.0 条款见该目录。

项目未获小米或其他品牌背书。厂商系统服务、账号、商标及专有运行库的相关权利不随本项目授权。
