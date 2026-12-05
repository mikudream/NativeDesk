# NativeDesk · HyperOS 原生扩展桌面（实验版）

一个 APK 同时提供 LSPosed 桌面模式解锁、外屏启动器和 Dock。基于 [ExtBridge 官方 v3.5.6](https://github.com/duppjuzo/ExtBridge/tree/ee4eca4b793311d1f41e10fb0c38b0ba3155e369) 的桌面与 Dock，并改编 [HyperDesktopUnlock v1.12.14](https://github.com/the-marox/HyperDesktopUnlock/tree/38cc39452f6b52da358f7b77c2e2a78e58c882fa) 的系统桌面解锁逻辑。包名 `io.mikudream.nativedesk`；不依赖 EXB 守护进程，不创建虚拟屏。

## 安装

目标环境：支持 DP Alt Mode 的小米系 HyperOS 4 / Android 17 设备，已配置 Root 和 LSPosed。安装 [发布 APK](https://github.com/mikudream/NativeDesk/releases)，在 LSPosed 作用域选择**系统框架**和**系统界面**，重启后解锁。允许悬浮窗，接屏时选择「电脑」。不要同时运行旧 EXB 投射服务或其他重复解锁模块。

## 外屏使用

- Dock 的「桌面」「返回」「应用」均以确认为原生扩展屏的显示器为目标。支持搜索名称、包名与拼音，中间仅显示正在外屏运行的窗口，不显示最近启动快捷方式。点运行图标可切回；在「运行任务」里可确认关闭选中的外屏任务（未保存内容可能丢失），不会强制停止整个应用。
- 点击底部 Dock 的状态托盘打开 EXB 控制中心，可进入音量与媒体、运行任务、便签和专注计时器等。可启用 Dock 自动隐藏。
- **手机面板息屏**：手机应用主页保留按钮，外屏入口在底部 Dock。alpha11 起，内屏点亮时显示「息屏」，NativeDesk 息屏后显示「亮屏」。按钮不执行锁定或解锁。针对 Redmi myron 的内置 focaltech_ts，在 NativeDesk 主动息屏且手机仍解锁、外屏桌面仍在运行时，可使用触屏固件的双击信号请求恢复内屏。不模拟电源键，不监听触摸坐标，不解锁，也不更改系统「双击唤醒」设置。未得到匹配信号的机型仍可用 Dock 点亮。须先解锁并连接已确认的物理电脑模式，Dock 运行时使用。只请求关闭内置显示面板，不发送电源键、不锁机、不放置黑色遮罩；点亮是撤回 NativeDesk 的请求、交回系统控制，不会唤醒或解锁已锁定设备。不会延长系统锁屏时间，也不保证覆盖 ROM 的后续电源策略。没有外屏或无法验证独立内屏时不执行。
- **alpha8：隐藏整个外屏顶部状态栏**，不是仅隐藏网速和图标。在手机端 NativeDesk 首页关闭该选项即可恢复。仅在已确认的物理扩展桌面、Dock 会话有效时生效，不改手机主屏。不同 ROM 可能仍给应用预留顶部空间。
- **已移除**：双任务分屏、手机通知监听与外屏展示、鼠标左右下拉通知/控制中心以及手势拦截。恢复系统状态栏后由 HyperOS 处理输入。Dock 前台服务自身的运行通知不等于读取手机通知。

## 构建与验收

使用 JDK 17+、Android SDK 37.0、Build Tools 37.0.0 和 Gradle Wrapper：`./gradlew :app:assembleDebug`。Xposed API 82 为 compileOnly。上游子模块固定版本，仅供代码对照；源码基线见[重构说明](docs/NATIVE_REBASE.md)。

升级后须重启以卸载旧版 SystemUI/系统框架 Hook。进入扩展桌面，检查外屏顶部整条状态栏是否消失、底部 Dock 是否正常、手机状态栏是否保留；关闭开关后检查外屏状态栏恢复。镜像、拔线或 Dock 停止后不保留 NativeDesk 的隐藏请求。需要卸载时先拔线，在 LSPosed 禁用模块并重启。

许可证：MIT；上游版权与许可见 `licenses/` 并随 APK 分发。
