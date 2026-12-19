# 第三方声明 / Third-party notices

Amadeus 是 [AIXINJUELUOAI/NativeComplements](https://github.com/AIXINJUELUOAI/NativeComplements) 的 fork，遵循 Apache-2.0 协议。本文件在保留上游声明的基础上，补充 Amadeus 的修改说明。

---

## Amadeus 的修改

相对于上游 NativeComplements，Amadeus 做出了以下修改（2026-12）：

- **管理界面重做**：主页、设置、识屏、小窗、关于等页面改为 Material 3 Expressive 风格的 Compose 界面；精简导航为「主页 / 设置」两项。
- **加入长按识屏模块**：长按识别图片与文字，支持系统原生与模块内置两种方案、灵敏度与时长调节、建议按钮、排除应用等。识屏相关代码来自作者早前的独立项目 FlymeImgPick（`com.pixelos.flymeimgpick`），作者将其并入本项目，同样以 Apache-2.0 提供。
- **小窗交互调整**：类澎湃小窗——小白条上划进入小窗、触发限制、诊断与恢复等入口调整；小窗二级菜单精简。项目定位为类澎湃小窗，采用 AOSP 标准 freeform 接口实现，非任何厂商私有类。
- **标识与图标**：应用名改为 Amadeus，版本改为 1.0，图标更换（图标版权见下方「图标素材」一节）。
- **构建 flavor**：使用 `window` flavor 产出。

除上述修改外，主体代码沿用上游实现，未打包任何反编译的 framework 类或修改后的 framework jar。

---

## 上游声明（摘录，完整版见上游仓库 NOTICE.md）

### 项目来源
- NativeComplements：`https://github.com/AIXINJUELUOAI/NativeComplements`，Apache License 2.0。

### 小窗几何与手势参数
部分小窗（freeform）尺寸常量与手势阈值的**设计思路**参考以下开源项目；本项目代码为独立重写，未打包其反编译类或修改后的 framework jar。

- SunOS-Project/android_sun-sdk（The Nameless-AOSP Project），Apache-2.0
  `https://github.com/SunOS-Project/android_sun-sdk`
  参考内容：mini 窗缩放比例、9:16 画布比例、横屏反向缩放系数、320ms 模式切换时长、拖拽把手几何（114dp / 4.8dp / 16dp）、上划手势阈值、SurfaceControl 变换与圆角提交方式。
- android_frameworks_base（AOSP），Apache-2.0
  参考内容：系统级 freeform、任务与输入焦点、后台转场等只读接口行为。

### 图标素材
- Google Material Symbols Rounded（filled 24px Android vectors），Apache-2.0
  `https://github.com/google/material-design-icons`
- AOSP SystemUI 图标向量（ic_flashlight_off、ic_statusbar_airplanemode 等），Apache-2.0
  `https://android.googlesource.com/platform/frameworks/base`

### 其他引用
- Iconify（GPL-3.0）：仅参考其公开的滑块取值范围，未包含任何 Iconify 代码、资源或素材。
- HyperNavBar Rules（MIT，Copyright (c) 2025 Ianzb）：早期版本曾使用其规则模板，当前版本已移除，不再分发相关数据与转换器。
- libxposed API 101.0.1：仅编译期依赖（compile-only）。

上游完整的逐版本声明、PR 致谢与来源链接，见：
`https://github.com/AIXINJUELUOAI/NativeComplements/blob/main/NOTICE.md`

---

## 图标素材说明

应用图标由项目作者使用 AI 工具生成，不使用第三方素材。

---

Apache License 2.0：`https://www.apache.org/licenses/LICENSE-2.0`
本项目 LICENSE 文件与上游保持一致。

## 小米互联协议兼容参考

电脑直连的成员能力位及组客户端协商消息参考 [HyperClix](https://github.com/ZeroFormStudio/HyperClix) 的公开协议实现（MIT）。Android 组连接、应用权限、会话授权与下载校验由本项目实现。

MIT License

Copyright (c) 2026 linglitel

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
