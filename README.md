# NativeDesk · HyperOS 原生扩展桌面（实验版）

**一个 APK：LSPosed 模块 + 外屏桌面 + Dock。** 基于 [ExtBridge 官方 v3.5.6 源代码](https://github.com/duppjuzo/ExtBridge/tree/ee4eca4b793311d1f41e10fb0c38b0ba3155e369) 移植桌面与 Dock，并改编 [HyperDesktopUnlock v1.12.14](https://github.com/the-marox/HyperDesktopUnlock/tree/38cc39452f6b52da358f7b77c2e2a78e58c882fa) 的桌面解锁逻辑。项目和包名均独立：`io.mikudream.nativedesk`。不是另一个 ExtBridge 构建，不依赖它的守护进程，也不包含无头 DeX、虚拟显示器、ADB 激活或通用输入转发。Dock 的「返回」仅通过 SystemUI 给已确认的物理扩展屏发送固定 BACK 键，不向手机主屏注入。

## 安装与使用

1. 使用支持 DP Alt Mode 的 USB-C 设备、线缆和显示器；目标软件环境是小米系 HyperOS 4 / Android 17 (API 37)，已具备可用的 Root + LSPosed 环境。上游设备兼容性不等于本项目已通过实机验证。
2. 安装 [NativeDesk APK](https://github.com/mikudream/NativeDesk/releases)。不要同时启用 HyperDesktopUnlock 的重复 Hook；停止旧 ExtBridge 的投射服务。无需卸载它们。
3. LSPosed → 启用 NativeDesk → 作用域选 **系统框架（android）**、**系统界面（com.android.systemui）** → 重启。打开 NativeDesk，允许悬浮窗以显示 Dock，可选允许通知。
4. 接入显示器，系统询问时选 **电脑 / Desktop**，不要选镜像。确认好用后可使用系统的记住选择。桌面默认自动打开；若该 ROM 的自动启动接口不匹配，可在 NativeDesk 首页点击已确认的外屏手动打开。
5. 扩展桌面支持应用网格、搜索（含拼音首字母）、壁纸；底部 Dock 的「返回桌面」打开 NativeDesk 应用网格，「返回」用于当前外屏应用的上一级；最近启动的应用可从 Dock 直接打开。右侧显示手机电量/充电、网络类型、媒体音量以及日期时间。不读取 Wi-Fi 名称或请求定位权限。升级后须重启加载新版 SystemUI Hook 才能使用返回键。设备主屏保留原系统桌面。只有原生外屏获系统确认时才可打开；无外屏、镜像、无线投屏或录屏不回退到虚拟显示器。

## 0.1.3：外屏任务、自动隐藏与通知

- **任务**列出同一外屏上当前用户仍在运行的应用，可切回其已有窗口；与最近启动的快捷方式不同。遇到不兼容的系统任务接口时会提示不可用，不尝试搬动主屏任务。
- 手机 NativeDesk 首页可启用 **Dock 闲置后收起**；悬停或点按底部 Dock 小条展开。默认关闭。
- **外屏通知中心不是系统通知栏**。到手机首页点「管理通知使用权」，由用户在系统设置授权后点外屏 Dock 的「通知」。最多显示 12 条，秘密通知不显示，私密通知隐藏正文，锁屏不展示内容；不保存历史，不转发回复/清除动作，不包含系统快捷开关。
- 若要鼠标下拉，在手机首页另行启用 **外屏状态栏下拉**，然后在外屏顶部状态栏**左侧三分之一区域按住鼠标左键向下拖**（至少约 20dp）。该区域在模式有效时保留给 NativeDesk，包括从那里开始的左键单击。其余区域和手机状态栏沿用系统行为。若当前 ROM 不发送匹配的鼠标事件，请使用 Dock「通知」。新 Hook 需重启设备后加载；未授权通知读取/未开启手势时不拦截。

## 与 ExtBridge 的关系

- `DesktopActivity` 以官方 `LauncherActivity.java` 的壁纸图层、搜索和图标卡片为基线；保留 `HyperUi.java` 绘制组件。`DockService` 移植官方 `BridgeService.java` 的胶囊样式、按钮和按压动画。没有使用此前无头 DeX Fork 的实现。
- 应用选择由 `ActivityOptions.setLaunchDisplayId()` 交给 Android。分辨率、光标、可调整窗口及能否在外屏启动某个应用，均由系统及应用决定；本项目不实现 AOSP 窗口装饰。
- LSPosed 端恢复 Computer 选择并处理 ROM 的强制镜像策略。SystemUI 通过受签名权限保护的只读查询核实物理显示器及当前用户的镜像设置；普通应用不需要读取隐藏系统设置。

## 构建与验证

使用 JDK 17+、Android SDK 37.0 / Build Tools 37.0.0 和随仓库提供的 Gradle Wrapper：

```powershell
.\gradlew.bat :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。Xposed API 82 为 `compileOnly`，由 LSPosed 提供。发布 APK 独立签名，不使用任一上游项目的签名，也不会覆盖其应用。

实机验收：插线选电脑，检查手机仍在原桌面、外屏启动 NativeDesk；从网格和 Dock 各打开一个应用，拔线或切镜像后检查 Dock 消失。`adb shell dumpsys display` 可查 `EXTERNAL` 显示 ID，`adb shell dumpsys activity activities` 可查桌面任务所在 ID。不要仅凭系统设置值为 0 判定成功。若系统没有 Computer 按钮，请检查 LSPosed 作用域和模块日志中的 `NativeDesk:`；升级固件可能改变私有接口。需回退时，拔线、在 LSPosed 禁用 NativeDesk 并重启。

许可证：MIT。上游版权与授权全文见 `licenses/`，并随 APK 分发。
