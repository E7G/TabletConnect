# 第三方依赖与资源

| 项目 | 用途 | 说明 |
| --- | --- | --- |
| Miuix | 原生界面组件 | `top.yukonga.miuix.kmp:miuix-ui-android:0.9.4`，上游：https://github.com/compose-miuix-ui/miuix |
| AndroidX / Compose | Activity、生命周期及 Compose 基础组件 | 通过 Google Maven / Maven Central 解析；许可信息以各依赖分发内容为准 |
| Kotlin | Kotlin 与 Compose 编译插件 | 由 Gradle 插件仓库解析，保留上游许可 |
| Gradle Wrapper | 可复现的构建启动入口 | Wrapper 二进制及脚本由 Gradle 官方任务生成，遵循 Gradle 的上游许可 |
| CatShare | 文件互传的互操作参考 | https://github.com/kmod-midori/CatShare ，上游 MIT；本仓库未包含其完整源码副本 |
| 小米原厂媒体库 | 妙享视频运行时 | 外部本地依赖，不随源码仓库提供；自行使用时需确认相应授权 |

`res/` 中的应用标识和 Quastars 标志由项目维护者提供。短信、微信、QQ 等入口图片是用于辨认对应应用的第三方资源，不表示这些应用或其所有者认可本项目。第三方名称、商标和图标的权利归各自所有者。

源码仓库不包含原厂应用 APK、反编译工程、签名密钥、账号 Token 或设备证书。JNI 包名及方法用于与本地媒体运行库对接，不表示官方身份。
