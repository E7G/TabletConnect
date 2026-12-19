# TabletConnect · 跨端智联

让 Android 平板与手机、电脑协作的独立客户端。基于 [HyperConnectivity](https://github.com/MartianJ666/HyperConnectivity) 适配，采用 Kotlin、Java 和 Jetpack Compose。**非小米官方产品，不依赖 Amadeus 或小窗模块。**

[构建](#从源码构建) · [隐私与权限](PRIVACY.md) · [贡献指南](CONTRIBUTING.md) · [来源与许可](NOTICE.md)

## 功能和边界

| 功能 | 已实现 | 使用条件与限制 |
| --- | --- | --- |
| 设备中心 | 附近发现、同账号验证、记住设备、自动重连、暂停与忘记、快捷磁贴 | 独立应用，不替换系统控制中心。发现设备不等于通过身份验证 |
| 文件互传 | 系统分享入口、批量传输、空文件、下载校验、进度与回执 | 部分对端要求 Wi-Fi Direct。系统权限、网卡和 ROM 能力都会影响互通 |
| 剪贴板 | 文本与文件、接收单张静态图片的入口 | 依赖对端协议；复制图片需主动点击，实际跨应用粘贴仍待兼容测试 |
| 手机窗口与应用接力 | 桌面画面、触控、应用卡片、接力会话内的通知摘要 | 需要手机支持并授权。不等同于系统级全量通知同步或所有应用的原生接力 |
| 电脑协同 | 电脑与平板均可发起键鼠共享，支持移回电脑 | 全局模式依赖系统 HID 工具及单独的高权限授权；不是普通应用的默认能力 |
| 电量与查找 | 电量查询、供电状态、按设备授权响铃与停止 | 远端接电不代表正在充电；显示取决于对端支持。响铃最长 20 秒，不改系统音量 |

以上是代码能力，不是对所有设备的兼容承诺。开源构建与私用构建的包名、签名和默认偏好不同，尚未做独立包全链路实机验收。**不附带原厂媒体库、系统应用、系统补丁或预置账号**，部分依赖厂商组件的路径可能不可用。

## 从源码构建

环境：JDK 21、Android SDK 37.0、Gradle Wrapper 8.14.4、Android 14（API 34）及以上设备。设置 `ANDROID_HOME`，或在仅本机的 `local.properties` 指定 `sdk.dir`。首次构建需访问 Gradle、Google Maven 和 Maven Central。

```bash
git clone https://github.com/E7G/TabletConnect.git
cd TabletConnect
./gradlew :app:assembleDebug
```

Windows PowerShell：

```powershell
.\gradlew.bat :app:assembleDebug
.\checks\tools\test.ps1
.\gradlew.bat :app:assembleRelease
```

调试包在 `app/build/outputs/apk/debug/`。Release 构建默认**未签名**，安装前请用自己的密钥签名。后续升级须保持包名、签名一致并提高版本号。仓库不提供签名文件或私用版 APK。

## 首次连接

1. 在可信网络中打开应用，按需授予附近设备、通知等权限。在自己的设备上确认登录与配对。
2. 等待账号和设备身份验证完成。在系统分享面板选择发送文件，核对目标设备。部分系统需手动允许临时直连。
3. **后台自动收件默认关闭**。如需开启，在互联设置打开「小米互传」；仅已验证的同账号来源、亮屏解锁且权限满足时才允许自动接收。需要直连时还要满足对应设备授权。
4. 不再使用时，暂停连接、撤销指定设备授权或忘记设备。收到的文件留在 Download，请自行管理。

包名为 `io.github.e7g.tabletconnect`。不会读取其他安装的登录状态。不要让两个兼容客户端同时广播或占用同一互联服务。

## 测试

`checks/tools/test.ps1` 使用 JDK 编译并执行 21 组 JVM 测试，覆盖合成账号和证书、发现、通道、文件完整性、键鼠、剪贴板、电量和查找等。包括本机回环与 128 MiB 批量传输测试，需要可用的本地端口与临时存储空间。无需登录真实账号或连接 ADB。测试通过并不证明对端原生服务可用。

## 开源许可

整合版使用 [GNU GPL v3](LICENSE)。上游作者与第三方条款见 [NOTICE.md](NOTICE.md)。品牌和应用名称仅用于说明互操作对象。
