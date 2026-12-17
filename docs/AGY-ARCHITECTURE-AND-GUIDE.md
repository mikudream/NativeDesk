# NativeDesk 架构与使用说明（v0.2.0-alpha15）

本文档说明 **NativeDesk** 当前版本（`io.mikudream.nativedesk` / `0.2.0-alpha15` / `versionCode = 20`）的目录布局、核心架构、关键机制以及构建校验流程。

---

## 1. 设计定位与安全边界

NativeDesk 将 **HyperOS 4 原生桌面模式解锁**、**EXB 风格物理外屏桌面与控制体系** 以及 **DPX 2.0 零注入高刷控制** 整合在同一安装包中：

- **全程原生输出**：所有桌面与窗口均直接在系统认证的物理外屏（`type == EXTERNAL`、带 `Display.FLAG_PRESENTATION`、无 `FLAG_PRIVATE`）上运行，**不使用 `VirtualDisplay` 虚拟画布**，也**不引入手机通知监听转发与全局手势劫持**。
- **签名权限隔离**：核心系统状态通信受 `io.mikudream.nativedesk.permission.QUERY_DESKTOP`（`signature` 级）保护，并且 `DesktopQuery`、`ModePrompt` 与 `SystemBridge` 在 `system_server` / `com.android.systemui` 侧均校验前台用户与锁屏状态。

---

## 2. 项目目录与模块清单

### 2.1 应用前端与服务层（`app/src/main/java/io/mikudream/nativedesk/`）

| 文件 | 职责说明 |
|---|---|
| `MainActivity.kt` | 手机/平板端 Compose + Miuix `0.9.4` 4 页签控制台（`控制台` / `显示与边栏` / `应用规则` / `设置`），提供外屏状态展示、桌面/镜像模式切换底部面板、单应用规则设置、微件绑定以及设置页底部的实验性 DPX 控制入口。 |
| `DesktopActivity.kt` | 运行在物理外屏上的 Compose + Miuix `SECONDARY_HOME` 启动器，支持同步/自定义壁纸、模糊与亮度调节、应用名称/包名/拼音搜索、分屏选应用模式、右键/长按上下文菜单及顶部状态条。 |
| `MiuixShared.kt` | 共享 Miuix 主题、色彩方案与公共按钮/标签组件定义。 |
| `DockService.java` | 外屏底部 Dock 前台服务（`specialUse`），管理 Dock 条、自动隐藏、运行任务气泡、分屏分隔条与拖拽调整、侧边仪表盘、光标叠层、手机黑屏会话与短断重连逻辑。 |
| `DockRebindState.java` | 纯 Java 8 秒短断宽限窗口状态机（`REBIND_GRACE_MS = 8000`、`REBIND_RETRY_MS = 600`），避免重复抖动无限续期。 |
| `ExbDockPanel.java` | 外屏控制中心面板（Wi-Fi/蓝牙/飞行/节能等快捷开关、虚拟触摸板入口、媒体音量、一键分屏、仪表盘、键鼠焦点切换、手机黑屏/恢复、桌面/镜像展开切换、高刷显示入口）。 |
| `ExternalDashboardPanel.java` | 外屏右侧自定义信息仪表盘（信息卡片、6+1 主题与自定义背景色、System AppWidget 嵌入）。 |
| `DockAppsPanel.java` / `DockTaskBubble.java` / `DockRunningApps.java` / `DockStatusTray.java` / `ExternalTasks.java` / `DeskToolsPanel.java` / `DockMediaPanel.java` / `StageTransitionView.java` | Dock 内置应用抽屉、任务气泡、任务列表、系统托盘、便签与专注计时器、媒体与声音、最小化/还原/分屏阶段动效。 |
| `HandsetBlackoutWindow.java` / `HandsetPanelControl.java` | 手机屏幕全黑遮罩窗口与会话控制器（仅隐藏系统栏与遮黑窗口，不操作硬件屏幕电源与 WakeLock，双击遮罩或点恢复按钮退出）。 |
| `TouchpadActivity.java` / `ExternalInput` 客户端联动 | 内置虚拟触控板（指针移动、点击、滚轮与文本/按键注入，配合外屏 `CursorView`）。 |
| `ControlReceiver.java` | 受签名权限保护的广播控制入口（同时含内部通知快捷动作接收器 `ControlReceiver$Internal`）。 |
| `NativeOutput.java` / `DisplayLease.java` / `NativeDesktopBackend.java` | 物理外屏确认与短期租约管理（拔线或 ID 重用即失效）、目标外屏与桌面启动校验。 |
| `AppModeStore.java` / `AppSearchHelper.java` / `ThemePalette.java` / `HyperUi.java` / `SystemBridgeClient.java` | 单应用打开规则存储、拼音/关键字应用检索、主题配置、矢量图标绘制与系统桥接客户端。 |
| `DpxBridge.java` / `DpxProtocol.java` / `DockDpxPanel.java` / `DpxModeListView.java` | DPX 2.0 零注入桥接、EDID/链路预算协议解析、外屏高刷控制面板以及按位深分组排序的档位列表（含 `softReplug` 与 `setMirrorSettingFallback`）。 |

### 2.2 LSPosed 宿主 Hook 层（`app/src/main/java/io/mikudream/nativedesk/hooks/`）

入口声明位于 `app/src/main/assets/xposed_init`（`io.mikudream.nativedesk.hooks.NativeDeskHooks`），作用进程严格限定为 `android`（`system_server`）与 `com.android.systemui`（Android SDK >= 37，小米/Redmi/POCO 机型）：

| 文件 | 作用进程 | 职责说明 |
|---|---|---|
| `NativeDeskHooks.java` | `android` / `com.android.systemui` | Hook 安装分发器，并在 `system_server` 拦截 `SecondaryDisplayPolicy` 强制重置 `mirror_built_in_display` 及桌面开关。 |
| `DesktopGates.java` | `android` / `com.android.systemui` | 桌面模式与相关系统开关门控。 |
| `StockSecondaryHome.java` | `android` | 接屏启动次屏桌面时将目标导向本应用的 `DesktopActivity`。 |
| `ComputerChoice.java` | `com.android.systemui` | 显示系统连接弹窗中的「电脑模式」按钮并在选择电脑模式后清除 `mirror_built_in_display` 与拉起 `DesktopActivity`。 |
| `ModePrompt.java` | `com.android.systemui` | 绑定系统连接期 `ConnectingDisplayViewModel` pending 租约，响应 `REOPEN_MODE_PICKER` 原生重弹窗请求（锁屏、切换用户或二次添加后自动失效）。 |
| `DesktopQuery.java` | `android` / `com.android.systemui` | 提供物理外屏确认（`QUERY_DESKTOP`）、返回键转发（`BACK_EXTERNAL`）、外屏枚举（`LIST_MODE_MONITORS`）、偏好清除（`RESET_MONITOR`）、直切模式（`SET_MONITOR_MODE`）、任务/快照查询与桌面/分屏动作桥接；在 `system_server` 侧安装焦点守卫与槽位分屏控制器。 |
| `TiledPair.java` / `TileGeometry.java` | `android` | 基于 `WindowContainerTransaction` + `ActivityTaskManager.resizeTask` + `setTaskResizeable(2)` 的槽位式原生分屏控制器（支持双应用分屏、单边待选搭配 `ASSIGN_SPLIT_SLOT`、比例调整 `3:7~7:3`、互换与退出，及冷启动多阶段结算）。 |
| `ExternalStatusBar.java` | `com.android.systemui` | 控制已确认物理扩展屏顶部状态栏的显示/隐藏会话，并在断开或切回镜像时恢复。 |
| `ExternalInput.java` | `com.android.systemui` | 在绑定外屏上通过 `InputManager` 注入键盘、按键、文本与指针事件。 |
| `SystemBridge.java` | `com.android.systemui` | 执行系统快捷开关遥测查询与切换（Wi-Fi、蓝牙、飞行模式、省电）、壁纸与键鼠焦点切换。 |

### 2.3 内置 DPX 2.0 零注入脚本资产（`app/src/main/assets/dpx/`）

随 APK 打包以下 9 个严格 LF 换行的 Shell 脚本（**无 `frida-inject`、无 JS Agent**）：

- `action.sh`、`common.sh`、`module.prop`
- `bin/dpxctl.sh`、`bin/modes.sh`、`bin/diag.sh`、`bin/pace120.sh`、`bin/holdwatch.sh`、`bin/worker.sh`

首次通过 `DpxBridge` 调用时自动同步至 `/data/adb/dpx/nativedesk/` 并共享 `/data/adb/dpx` 状态目录，通过 `vendor.display.hdmi_cfg_idx`、`drm_dp/max_bpp` 与 `drm_dp/hpd` 实现零注入档位切换与守护。

### 2.4 本地验证脚本与测试（`tests/`）

- APK 打包与安全边界脚本：`Check-LeanApk.py`、`Check-PanelWakeApk.py`、`Check-ModePickerApk.py`、`Check-ExtBridgeFeaturesApk.py`
- 宿主机 Java 单测：`DisplayLeaseCheck.java`、`TileGeometryCheck.java`、`DpxBridgeCheck.java`、`DockRebindCheck.java`
- 真机状态辅助读取：`Read-BlackoutBars.ps1`、`Read-HandsetPanelState.ps1`

---

## 3. 核心交互流程

### 3.1 短断与切屏重绑（`DockService` + `DockRebindState`）

1. 当正在承载 Dock 的物理外屏发生 `onDisplayRemoved(id)`，或 `checkOwnership()` / `refresh()` 检测到显示失效时，`DockService` 先立即调用 `detach()` 清理所有叠层视图与黑屏遮罩。
2. 优先扫描系统中是否还有其他有效物理扩展屏（`findFallbackExternal`）；若存在则立即切绑过去。
3. 若暂无其它物理扩展屏，则启动 8 秒重连宽限窗口（通知栏显示“外屏已断开，等待短断重连…”），监听后续 `onDisplayAdded` / `onDisplayChanged` 并在重新上线后自动通过 `NativeOutput.confirm` 恢复 Dock，覆盖 DPX 2.0 软 HPD 瞬断导致 `displayId` 变化的场景。
4. 若 8 秒超时仍未恢复为已确认扩展屏，则执行 `stopDock()` 停止前台服务。

### 3.2 接屏后重选 / 直接切换桌面与镜像模式

1. **手机端入口**：`控制台` 首页状态卡「切换桌面 / 镜像模式」与快捷控制「重选连接模式」；打开 Miuix 底部面板后可勾选「记住此显示器模式」并选择：
   - **重新弹出系统选择窗（免拔线）**：优先尝试 `REOPEN_MODE_PICKER`；若因已连接或曾勾选记住而返回 `no_pending`，自动发送 `RESET_MONITOR` 清零偏好并调用 `DpxBridge.softReplug` 触发软 HPD 重连，使系统连接选择窗立即弹出。
   - **切至电脑模式 / 切至镜像模式**：发送 `SET_MONITOR_MODE`（写入对应 `uniqueId` 偏好及 `mirror_built_in_display` 并调用 `enableConnectedDisplay`）；若 900ms 后模式尚未生效，自动调用 `softReplug` 完成切换。若系统界面 Hook 尚未重启生效，回退至 Root `setMirrorSettingFallback`。
2. **外屏端入口**：外屏控制中心（`ExbDockPanel`）底部行「桌面 / 镜像」按钮展开子菜单，支持一键「切至镜像模式」或「重选连接模式」。

### 3.3 槽位式原生分屏

- 从 Dock 任务气泡、应用列表或控制中心发起分屏，支持指定左侧/右侧（横屏）或上方/下方（竖屏）槽位；若只指定了一个应用，系统先将该任务置于对应半屏，另一侧半屏自动打开 `DesktopActivity` 选应用窗口完成配对（`ASSIGN_SPLIT_SLOT`）。
- 拖动中央分隔条可无级调整或按 `3:7 ~ 7:3` 预设调整比例，并支持一键互换与退出分屏。

---

## 4. 构建、测试与日常排障

### 4.1 构建与校验命令（Windows PowerShell）

```powershell
Set-Location D:\DSH\NativeDesk
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-17'
$env:ANDROID_HOME = 'D:\DSH\Tools\toolchains\android-sdk'

# 构建 Debug APK
.\gradlew.bat :app:assembleDebug --no-daemon

# 4 项 APK 检查
$apk = 'app\build\outputs\apk\debug\app-debug.apk'
python tests\Check-LeanApk.py $apk
python tests\Check-ModePickerApk.py $apk
python tests\Check-PanelWakeApk.py $apk
python tests\Check-ExtBridgeFeaturesApk.py $apk

# 4 项宿主机 Java 单元测试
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

### 4.2 常见问题排查

- **接屏后只看到镜像 / 不出现电脑选项**：检查 LSPosed 是否同时勾选了 **系统框架** 与 **系统界面** 作用域且更新后已重启手机。
- **接屏前已记住镜像，想重新选电脑模式**：在手机端打开 NativeDesk `控制台`，点击「切换桌面 / 镜像模式」，点「重新弹出系统选择窗（免拔线）」或直接「切至电脑模式」。
- **手机黑屏遮罩未消失**：双击手机黑色遮罩任意位置，或在控制中心/手机通知栏点恢复/停止 Dock；锁屏或拔线也会自动撤除遮罩。
- **DPX 提示无 Root 或未就绪**：在 KernelSU / Magisk 为 `NativeDesk` 授予 Root 权限，并在 `设置 -> 实验性功能` 中点「自检与诊断」确认 `drm_dp/hpd` 与 `vendor.display.hdmi_cfg_idx` 状态。
