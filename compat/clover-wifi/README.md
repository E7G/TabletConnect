# 小米平板 4：小米电脑管家临时直连兼容

这是针对 `clover` 的可选 ROM 源码补丁，**不是提速工具，也不是 APK 的必装依赖**。仅当电脑发起临时直连、平板已收到入组参数但系统拒绝关联时才值得排查。不要用它处理已建立连接后的投屏卡顿或退出状态问题。

| 情形 | 建议 |
| --- | --- |
| 原 ROM 已能连接，或双方使用局域网 | 直接使用应用，不打补丁、不装模块 |
| ROM 维护者能重新编译系统 | 优先按下文将兼容逻辑编进系统。使用者无需安装 KernelSU 或给应用 root 来实现这项 Wi-Fi 兼容 |
| 只能使用原 ROM，且需要此兼容分支 | 可选本地制作严格匹配当前系统的 KernelSU 覆盖包。源码压缩包不能直接安装 |

这只涉及 Wi-Fi 关联。是否能收文件、发起键鼠或投屏，还取决于双方的应用层协议和权限。全局键鼠的 HID 授权与这个模块无关。

## 为什么不直接换一个 APK 接口

应用原本就使用 Android 的 `WifiP2pManager`。部分双模式电脑提供了已配置的临时组，但扫描结果可能只有厂商信息元素而没有标准 P2P 信息元素。上游 supplicant 可能在应用拿到连接前就排除候选，或按对端不接受的格式关联。安装普通 APK 不会改变这一层。

`WifiNetworkSpecifier` 请求的是另一种本地网络，并非同一种 P2P 入组。若要求保留原 Wi-Fi，需要先确认系统支持本地专用第二条 STA 连接。可查 [Android 并发条件](https://source.android.com/docs/core/connect/wifi-sta-sta-concurrency) 和 [WifiManager 的运行时检查](https://developer.android.com/reference/android/net/wifi/WifiManager#isStaConcurrencyForLocalOnlyConnectionsSupported())。只读查看 ROM 配置的示例：

```sh
adb shell cmd overlay lookup com.android.wifi.resources com.android.wifi.resources:bool/config_wifiMultiStaLocalOnlyConcurrencyEnabled
```

在所测 clover ROM 上该值为 `false`。这不代表所有平板 4 都不支持；返回 true 也不保证电脑协议可用。本项目不自动切换主网络，不以普通热点连接冒充原生直连。

## 补丁的范围

- 构建开关默认关闭，只有显式启用并编入 AIDL 支持时才启用兼容判断。
- 限已配置的临时 R1 客户端入组，不用于 WPS、持久组、组主或 R2。检查近期扫描结果、`DIRECT-` 名称、邀请中的 SSID、指定时的 BSSID、厂商信息元素、ESS 和 WPA2-PSK/CCMP 等条件。
- 符合条件时允许没有标准 P2P 信息元素的候选，关联请求采用现有 AP 格式。保留组接口、系统授权、RSN 和密钥验证。厂商标志不是身份凭证，应用仍须验证对端。其他候选沿用原有分支。

## 先在 Linux 主机验证

基线：[LineageOS android_external_wpa_supplicant_8](https://github.com/LineageOS/android_external_wpa_supplicant_8/tree/4d70ee052a9f65038a24ec7ea2f2bb3f92b17277)。需要 Git、tar、GNU make、diff、C 编译器及 Python 3。`TC` 必须是绝对路径。`W` 指向该版本的 Git 工作树；如果你的 ROM 基线不同，请另外准备匹配的测试树，单独评估移植差异。

```sh
TC=/absolute/path/to/TabletConnect/compat/clover-wifi
W=external/wpa_supplicant_8
sh "$TC/check.sh" "$W"
python3 -B "$TC/test_pack.py"
```

`check.sh` 从指定提交导出到临时目录，检查补丁应用和撤销、调用方语法、真实 C 判断函数（默认关闭、启用、无 AIDL），以及模拟 Make 设备开关。不改原工作树。`test_pack.py` 使用合成数据。**这些不是完整 Soong 构建或无线实机验收。**

### 已验证的范围

在一套本地 clover 构建环境中，从上述干净基线应用本补丁，重新生成 AIDL 接口，以 Android 37 ARM64 目标显式启用兼容宏，独立交叉编译并链接了 229 个编译单元。去符号后的产物与同一环境此前实测的挂载版本逐字节相同，也与平板当前可见的服务文件 SHA-256 一致。此结果只核对源码到服务文件的对应关系，**不代表已经构建或启动了免模块 ROM**。交叉编译使用的本地链接库、系统文件和校验值不随源码分发，不同工具链或依赖版本不保证得到相同字节。

另一次对照构建仅关闭兼容宏，229 个编译单元均通过，产物不含兼容分支日志标志，本地打包器也拒绝了该产物。**不要用初版补丁的日志字符串判断开关**：旧版在分支不执行时也可能保留该字符串。请使用当前版本，更新时从干净基线重新应用，不要叠加两个版本。

## 首选：ROM 编译时集成

在匹配的干净 Android 源码树根目录，先确认实际使用源码构建的 vendor supplicant 而非预编译件。下例设备树路径按实际 ROM 调整：

```sh
git -C "$W" apply --check "$TC/pc-ap.patch" &&
git -C "$W" apply "$TC/pc-ap.patch"
cp -n "$TC/clover.mk" device/xiaomi/clover/tabletconnect-wifi.mk
```

在设备的 `BoardConfig.mk` 中、`TARGET_DEVICE` 已设置后加入：

```make
include device/xiaomi/clover/tabletconnect-wifi.mk
```

按该 ROM 原有流程 `source build/envsetup.sh`、`lunch` 选择 clover 目标，再运行：

```sh
m wpa_supplicant
grep -aFq 'P2P: provisioned PC AP mode' "$ANDROID_PRODUCT_OUT/vendor/bin/hw/wpa_supplicant"
```

检查退出码为 0，再按原 ROM 流程完整编译、签名和测试。标志字符串只能确认分支编入，不能确认连接成功。不要单独写入系统分区或覆盖仍在运行的服务。**如已有挂载模块，先禁用并重启，确认不再覆盖，再升级 ROM。**

安装内置补丁的系统后，可对照最终镜像中对应文件与设备可见文件，不需要应用 root。仅连接目标平板时执行：

```sh
sha256sum "$ANDROID_PRODUCT_OUT/vendor/bin/hw/wpa_supplicant"
adb shell sha256sum /vendor/bin/hw/wpa_supplicant
adb shell getprop init.svc.wpa_supplicant
```

预计两份摘要一致，开启 Wi-Fi 后服务为 `running`。摘要相同不能证明没有覆盖模块，仍要独立确认旧模块已停用。

验收时先确认普通 Wi-Fi、原有 P2P 和主网络可用，再从已验证电脑发一份无隐私测试文件，核对接收副本摘要和会话释放。注意区分发现、关联、服务握手和文件落盘。不要公开原始无线日志。

回退：移除 BoardConfig 引用及新增的设备配置，检查 `git -C "$W" apply -R --check "$TC/pc-ap.patch"` 后用 `git -C "$W" apply -R "$TC/pc-ap.patch"` 撤销并重编，或按设备维护者流程恢复已验证的原版签名 ROM。

## 可选：仅供本地使用的 KernelSU 打包工具

仅用于 `24.0-YYYYMMDD-UNOFFICIAL-clover`、API 37、arm64、supplicant 2.12-devel-17、AIDL V5、SELinux Enforcing、KernelSU + Hybrid Mount 这一组合。不自动下载、签名、安装或刷写。不要拿其他机型或不同固件的文件混用。

准备同一 ROM 的未修改原件 `STOCK`、从匹配源码编出的替代件 `BUILT`、对应 WLAN 库的 `NOTICE`、精确的 `ro.lineage.version` 值 `ROM`，以及从可信构建记录核对的两份小写 SHA-256。指定 Git 工作树外的私有目录 `PRIVATE`；需要 `llvm-readelf`。

```sh
python3 "$TC/pack.py" --rom "$ROM" \
  --stock "$STOCK" --stock-sha256 "$STOCK_SHA256" \
  --built "$BUILT" --built-sha256 "$BUILT_SHA256" \
  --notice "$NOTICE" --out "$PRIVATE/clover-local.zip"
```

工具检查文件摘要、ELF 架构、加固标志、动态依赖和补丁标志，安装脚本再核对系统和文件。检查不能保证二进制兼容，也不能证明输入来源。ZIP 包含本地二进制、许可及固件校验值，请勿提交。旧版模块已生效时须先禁用并重启，否则原件校验会失败。安装前应具备可用的恢复途径；异常时在 KernelSU 管理器中禁用 `clover_pc_ap` 并重启。每次升级 ROM 前同样先禁用并重启。

## 来源与许可

本目录独立于 Android 应用，不参与 APK 构建。`pc-ap.patch` 修改上述基线的 C/头文件（[BSD-3-Clause](LICENSE.BSD)）与 Android.bp（Copyright (C) 2021 The Android Open Source Project，[Apache-2.0](LICENSE.Apache-2.0)），新增合成 C 测试沿用 BSD-3-Clause，构建、打包及安装脚本采用 Apache-2.0。保留上游署名。未附带 ROM、固件、厂商库、真机配置或安装包；自行构建时还需遵循所用 ROM 及 WLAN 组件的许可。
