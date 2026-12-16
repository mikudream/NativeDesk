# NativeDesk · HyperOS 原生扩展桌面（实验版）

一个 APK 同时提供 LSPosed 桌面模式解锁、原生外屏启动器、Dock、原生分屏、自定义边栏、虚拟触控板与实验性 DPX 高刷控制。基于 [ExtBridge 官方 v3.5.6](https://github.com/duppjuzo/ExtBridge/tree/ee4eca4b793311d1f41e10fb0c38b0ba3155e369) 的桌面与交互演进，并改编 [HyperDesktopUnlock v1.12.14](https://github.com/the-marox/HyperDesktopUnlock/tree/38cc39452f6b52da358f7b77c2e2a78e58c882fa) 的系统桌面解锁逻辑；全程直接输出到系统原生物理外屏，不引入 `VirtualDisplay` 虚拟画布与手机通知监听。包名：`io.mikudream.nativedesk`（当前版本 `0.2.0-alpha15`）。

## 安装与环境

- 目标环境：支持 DP Alt Mode 的小米系 HyperOS 4 / Android 17 设备（已配置 Root 与 LSPosed）。
- 安装 [发布 APK](https://github.com/mikudream/NativeDesk/releases) 后，在 LSPosed 作用域勾选**系统框架**和**系统界面**并重启设备。
- 授予悬浮窗权限，连接外接显示器时选择「电脑」。不要同时运行旧 EXB 投射服务或其他重复解锁模块。

## 主要功能

- **Compose + Miuix 界面**：手机端 4 页签控制台（`控制台` / `显示与边栏` / `应用规则` / `设置`）与外屏启动器 `DesktopActivity` 均采用 Jetpack Compose + Miuix `0.9.4`。外屏桌面支持同步或自定义壁纸与模糊调节、顶部实时显示外屏硬件输出状态、应用名称/包名/拼音搜索、鼠标左键直接启动以及右键/长按弹出 Miuix 菜单（规则、分屏、壁纸切换等）。
- **原生多窗口分屏与单应用规则**：基于物理外屏 `WINDOWING_MODE_MULTI_WINDOW` 实现左右分屏，支持拖动分隔条、`3:7 ~ 7:3` 比例预设与一键互换；支持按包名配置启动模式（全屏 / 自由窗口 / 左分屏 / 右分屏）、屏幕方向与 Compat 适配规则（`AppModeStore`），并支持输入法避让。
- **Dock、控制中心与自定义边栏**：
  - 底部 Dock（`DockService`）支持自动隐藏与外屏运行任务气泡切换/关闭（Dock 栏不放置黑屏按钮，黑屏与恢复按钮保留在控制中心与手机控制台）。
  - EXB 控制中心（`ExbDockPanel`）集成运行任务、音量与媒体、便签、专注计时器、手机黑屏/恢复及高刷显示入口。
  - 右侧自定义边栏（`ExternalDashboardPanel`）提供 14 种信息卡片、6+1 套主题配色与系统 AppWidget 嵌入。
- **手机黑屏遮罩与虚拟触控板**：
  - 手机黑屏采用不抢键盘焦点的全黑遮罩（`HandsetBlackoutWindow`），显示期间临时隐藏手机状态栏与底部导航条，双击手机黑色区域或在控制中心点击「恢复」即可移除；锁屏、拔线或停止 Dock 时自动清理。
  - 内置虚拟触控板（`TouchpadActivity`）配合外屏软件光标操作外屏。
- **外屏状态栏隐藏、模式重选与自动化广播**：
  - 支持在已确认的物理扩展桌面且 Dock 运行时隐藏整个外屏顶部状态栏，断开外屏、镜像或停止 Dock 后自动恢复。
  - 在手机端「重新选择桌面 / 镜像模式」可调起系统原有连接选择框，并支持单独清除指定显示器的记住选择。
  - 提供广播控制接口（`ControlReceiver`），用于自动化触发常见桌面与控制操作。
- **实验性功能：Root DPX 高刷 / 分辨率控制**：
  - 手机端入口位于 `设置` 页底部「实验性功能」，外屏入口位于控制中心「高刷显示」。
  - 需设备安装 Root 模块 [mikudream/dpx](https://github.com/mikudream/dpx)（`/data/adb/modules/dpx`）。支持状态读取、按位深分组并按像素与刷新率排序的分辨率/刷新率切换与自检。
- **明确不引入项**：`VirtualDisplay` 虚拟画布投射、手机通知监听与外屏转发、鼠标手势拦截。

## 构建与验收

### 构建环境与命令

- 环境要求：JDK 17+、Android SDK 37.0、Build Tools 37.0.0、AGP `9.5.2`（内置 Kotlin `2.4.0` + Compose）、Miuix `0.9.4`，Xposed API 82 为 `compileOnly`。
- 上游子模块固定版本，仅供代码对照；架构说明见[重构说明](docs/NATIVE_REBASE.md)。
- 构建 Debug APK：
  - Linux / macOS：`./gradlew :app:assembleDebug`
  - Windows：`./gradlew.bat :app:assembleDebug --no-daemon`

### 本地自动化校验

构建完成后可运行 `tests/` 下的 4 项 APK 检查与 3 项宿主机单元测试：

```powershell
# APK 检查
python tests\Check-LeanApk.py app\build\outputs\apk\debug\app-debug.apk
python tests\Check-ModePickerApk.py app\build\outputs\apk\debug\app-debug.apk
python tests\Check-PanelWakeApk.py app\build\outputs\apk\debug\app-debug.apk
python tests\Check-ExtBridgeFeaturesApk.py app\build\outputs\apk\debug\app-debug.apk

# 宿主机单元测试
javac -encoding UTF-8 -d app\build\host-checks `
  app\src\main\java\io\mikudream\nativedesk\DpxProtocol.java `
  app\src\main\java\io\mikudream\nativedesk\DisplayLease.java `
  app\src\main\java\io\mikudream\nativedesk\hooks\TileGeometry.java `
  tests\DpxBridgeCheck.java tests\TileGeometryCheck.java tests\DisplayLeaseCheck.java
java -cp app\build\host-checks io.mikudream.nativedesk.DpxBridgeCheck
java -cp app\build\host-checks io.mikudream.nativedesk.hooks.TileGeometryCheck
java -cp app\build\host-checks io.mikudream.nativedesk.DisplayLeaseCheck
```

### 升级与卸载

- 升级后须重启以卸载旧版 SystemUI / 系统框架 Hook；进入扩展桌面后可检查外屏顶部状态栏隐藏/恢复、Dock 气泡、分屏、自定义边栏与 DPX 读取是否正常。
- 需要卸载时先拔线，在 LSPosed 禁用模块并重启设备。

许可证：MIT；上游版权与许可见 `licenses/` 并随 APK 分发。
