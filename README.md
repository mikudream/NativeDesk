# NativeDesk · HyperOS 原生扩展桌面（实验版）

一个 APK 同时集成 **LSPosed 系统级桌面解锁**、**原生物理外屏启动器**、**外屏 Dock 与控制中心**、**原生槽位分屏**、**自定义边栏**、**虚拟触控板**与**内置 DPX 2.0 零注入高刷控制**。本项目基于 [ExtBridge 官方 v3.5.6](https://github.com/duppjuzo/ExtBridge/tree/ee4eca4b793311d1f41e10fb0c38b0ba3155e369) 的外屏桌面交互演进，并改编 [HyperDesktopUnlock v1.12.14 / v1.13](https://github.com/the-marox/HyperDesktopUnlock/tree/38cc39452f6b52da358f7b77c2e2a78e58c882fa) 的桌面解锁与重连逻辑；全程直接输出到系统原生物理外屏，不引入 `VirtualDisplay` 虚拟画布投射与手机通知监听。

- 包名：`io.mikudream.nativedesk`
- 当前版本：`0.2.0-alpha15`（`versionCode = 20`）
- 详细架构与使用文档：[架构与使用说明](docs/AGY-ARCHITECTURE-AND-GUIDE.md)｜[历史原生重构记录](docs/NATIVE_REBASE.md)

## 安装与环境

- **目标环境**：支持 DP Alt Mode 的小米系 HyperOS 4 / Android 17 设备（已配置 Root 与 LSPosed）。
- **模块启用**：安装 [发布 APK](https://github.com/mikudream/NativeDesk/releases) 后，在 LSPosed 作用域勾选 **系统框架**（`android`）和 **系统界面**（`com.android.systemui`）并重启设备。
- **权限准备**：授予 NativeDesk 悬浮窗权限；如需使用内置 DPX 高刷控制或免拔线软重插，授予 Root（KernelSU / Magisk）权限；如需在边栏使用日程卡片，授予日历读取权限。请勿同时运行旧 EXB 投射服务或其他重复桌面解锁模块。

## 主要功能

- **Compose + Miuix `0.9.4` 界面**：
  - 手机端 4 页签控制台（`控制台` / `显示与边栏` / `应用规则` / `设置`）与外屏启动器 `DesktopActivity` 均采用 Jetpack Compose + Miuix。
  - 外屏桌面支持壁纸同步或自定义、高斯模糊与亮度调节、顶部硬件输出状态实时显示、应用名称/包名/拼音搜索、鼠标左键直接启动与右键/长按 Miuix 菜单（单应用规则、分屏、壁纸与 Dock 控制）。列表均以组件扁平化键绑定，避免重复键冲突崩溃。
- **原生槽位分屏与单应用规则**：
  - 基于物理外屏 `WINDOWING_MODE_MULTI_WINDOW` 与槽位控制器（`TiledPair` + `DesktopQuery` `ASSIGN_SPLIT_SLOT`）实现左右/上下分屏，支持冷启动自动半屏选应用、拖动分隔条、`3:7 ~ 7:3` 比例预设与一键互换。
  - 支持按包名配置默认打开模式（全屏 / 自由窗口 / 左分屏 / 右分屏）、屏幕方向与 Compat 适配规则（`AppModeStore`），并支持外屏输入法避让。
- **短断与切屏重绑（`DockRebindState` + `DockService`）**：
  - 当物理外屏短暂断开重连（如 DPX 2.0 软 HPD 重握手导致 `displayId` 变化）或切换到另一块物理外屏时，`DockService` 立即清理旧屏浮层并优先切至另一块可用外屏；若暂无其它外屏，则进入 8 秒重连宽限窗口保持前台监听并自动重绑，超时后自动退出，不留僵尸服务。
- **接屏后重选 / 直接切换桌面与镜像模式**：
  - 手机端首页卡片与快捷控制均提供「切换桌面 / 镜像模式」「重选连接模式」入口，外屏控制中心提供「桌面 / 镜像」快捷切换（切至镜像模式 / 重选连接模式）。
  - 支持直接按显示器 `uniqueId` 切换电脑/镜像模式（`SET_MONITOR_MODE`，可选是否记住）、优先重弹系统连接窗口（`ModePrompt`），若错过 pending 时机或已记住偏好，可通过 `RESET_MONITOR` + `DpxBridge.softReplug` 触发免拔线软重插重新选屏。
- **Dock、控制中心与自定义边栏**：
  - 底部 Dock（`DockService`）支持自动隐藏、外屏运行任务气泡切换/最小化动画及应用列表；黑屏与恢复按钮统一保留在控制中心与手机控制台。
  - EXB 控制中心（`ExbDockPanel`）集成快捷开关、音量控制、运行任务、声音与媒体、桌面工具（便签/倒计时）、手机黑屏/恢复、桌面/镜像切换及高刷显示入口。
  - 右侧自定义边栏（`ExternalDashboardPanel`）提供信息卡片、6+1 套主题配色、侧边方向选择与系统 AppWidget 嵌入。
- **手机黑屏遮罩与虚拟触控板**：
  - 手机黑屏采用不抢键盘焦点的全黑遮罩（`HandsetBlackoutWindow`），仅在显示期间隐藏手机端状态栏/导航条；双击黑色区域或点击恢复即可关闭，锁屏、拔线或退出 Dock 时自动清理。
  - 内置虚拟触控板（`TouchpadActivity`）配合外屏软件光标实现单手盲操外屏。
- **外屏状态栏隐藏与广播控制**：
  - 支持在已确认的物理扩展桌面运行期间隐藏外屏顶部状态栏（`ExternalStatusBar`），断开外屏、切换镜像或停止 Dock 后自动恢复。
  - 提供 `ControlReceiver` 广播接口用于脚本或快捷方式自动化控制。
- **实验性功能：内置 DPX 2.0 零注入高刷 / 分辨率控制**：
  - 入口位于 `设置` 页底部「实验性功能」及外屏控制中心「高刷显示」。
  - 内置 [mikudream/dpx](https://github.com/mikudream/dpx) v2.0 零注入脚本引擎（通过高通 `vendor.display.hdmi_cfg_idx`、`drm_dp/max_bpp` 与软 HPD 重握手切档，无 `frida-inject` 与常驻注入钩子），首次运行时自动同步至 `/data/adb/dpx/nativedesk/` 并共享 `/data/adb/dpx` 状态目录；支持按位深分组并按分辨率与刷新率排序的档位切换、实时链路状态刷新与自检。
- **明确不引入项**：`VirtualDisplay` 虚拟画布投射、手机通知监听与转发、全局硬件电源断电与硬件按键拦截。

## 构建与校验

### 构建环境

- **JDK**：17+（设置 `$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'`）
- **Android SDK**：SDK 37.0、Build Tools 37.0.0（设置 `$env:ANDROID_HOME` 或 `local.properties`）
- **构建工具链**：AGP `9.5.2`（Kotlin `2.4.0` + Compose）、Miuix `0.9.4`、Xposed API 82（`compileOnly`）

### 构建 Debug APK

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
$env:ANDROID_HOME = 'D:\DSH\Tools\toolchains\android-sdk'
.\gradlew.bat :app:assembleDebug --no-daemon
```

Linux / macOS：

```bash
./gradlew :app:assembleDebug --no-daemon
```

### 本地自动化校验（共 8 项）

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
$apk = 'app\build\outputs\apk\debug\app-debug.apk'

# 1~4. APK 打包与安全边界检查
python tests\Check-LeanApk.py $apk
python tests\Check-ModePickerApk.py $apk
python tests\Check-PanelWakeApk.py $apk
python tests\Check-ExtBridgeFeaturesApk.py $apk

# 5~8. 宿主机单元测试
New-Item -ItemType Directory -Force -Path app\build\host-checks | Out-Null
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -d app\build\host-checks `
  app\src\main\java\io\mikudream\nativedesk\DpxProtocol.java `
  app\src\main\java\io\mikudream\nativedesk\DisplayLease.java `
  app\src\main\java\io\mikudream\nativedesk\DockRebindState.java `
  app\src\main\java\io\mikudream\nativedesk\hooks\TileGeometry.java `
  tests\DpxBridgeCheck.java tests\DisplayLeaseCheck.java tests\DockRebindCheck.java tests\TileGeometryCheck.java

& "$env:JAVA_HOME\bin\java.exe" -cp app\build\host-checks io.mikudream.nativedesk.DpxBridgeCheck
& "$env:JAVA_HOME\bin\java.exe" -cp app\build\host-checks io.mikudream.nativedesk.DisplayLeaseCheck
& "$env:JAVA_HOME\bin\java.exe" -cp app\build\host-checks io.mikudream.nativedesk.DockRebindCheck
& "$env:JAVA_HOME\bin\java.exe" -cp app\build\host-checks io.mikudream.nativedesk.hooks.TileGeometryCheck
```

### 升级与卸载

- 若仅修改应用层代码（如 Dock / UI / DPX 脚本），`adb install -r` 安装后即可生效；若修改了 `hooks/` 下的 LSPosed 钩子（如 `DesktopQuery`、`TiledPair`、`ModePrompt` 等），升级安装后请**重启一次手机**以重新加载系统框架与 SystemUI Hook。
- 卸载前先断开外接显示器，在 LSPosed 中取消勾选本模块并重启设备。

## 许可证

- 本项目遵循 MIT 协议（见 [LICENSE](LICENSE)）；上游项目版权与许可声明见 `licenses/`，并随 APK `assets/licenses/` 分发。
