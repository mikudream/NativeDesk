# 0.2.0-alpha1 · EXB 前端 / 系统原生输出

原生输出重构最初在 `refactor/extbridge-native` 独立验证，alpha12 起已同步至 `main`。历史标签 `v0.1.4` 保持不变。固定官方 `duppjuzo/ExtBridge` 提交 `ee4eca4b793311d1f41e10fb0c38b0ba3155e369` 为 `upstream/ExtBridge` Git 子模块；运行 `git submodule update --init` 即可对照全部官方源码。子模块不打包，尤其不编译其 Shell 守护进程、libadb 或虚拟屏生成逻辑。

| 官方源码基线 | 此分支实际采用的路径 |
|---|---|
| `LauncherActivity.java`（blob `b275900`） | 从原版重新生成 `DesktopActivity`，保留壁纸叠层、应用列表/网格、按键搜索、生命周期、窗口布局；替换 `BridgeClient` 启动、壁纸访问和桌面确认。移除依赖虚拟屏的应用规则与分屏强制策略。 |
| `BridgeService.java`（blob `ff2acdc`），`buildDockOverlay` / `buildWin11PanelOverlay` | 左侧桌面/返回/启动器、中间外屏任务条、右侧状态托盘。点击托盘打开控制中心，再次点击或点击外部关闭。声音、工具、运行任务可从该菜单打开。alpha8 起不读取或展示手机通知，没有外屏顶部鼠标下拉入口。Wi-Fi、蓝牙、节能等入口打开系统设置，不假装直接切换特权状态。 |
| `HyperUi.java`（blob `34b5af5`） | 沿用图标与组件，保留原作者 MIT 声明；EXB 其他模块可在子模块核对，但不等于全部接入。 |

**显示器归系统所有。** `NativeDesktopBackend` 集中校验物理外屏、选择目标、打开 HOME/启动普通应用。`NativeOutput` 读取已验证外屏的短期许可，`DisplayLease` 在拔线或同一 ID 重用时废弃延迟返回的旧结果。桌面页面和 Dock 退出只清理自己的 Activity、Surface 上的窗口与回调，不释放硬件显示器，不回退到 0 屏，不设置强制分辨率或写主屏手势坐标。

**手机手势兼容实验：** 在已验证的 Redmi OS4.0.6.0 上，接屏时小米 `SecondaryDisplayLauncher` 曾占用外屏 HOME；手势日志中的手机区域也变成了外屏尺寸。新版尝试在系统准备启动这个特定次屏 HOME 时，将目标换成本应用的 `SECONDARY_HOME`。仅匹配当前已解锁用户的本地物理外屏（允许承载任务），查询不到精确组件时保留原行为。不会更改手机默认 HOME 或删除已有任务。是否修复手势须插屏 A/B 验证，未宣称已修复。

**尚未启用：** 上游手机触控板的识别代码可复用，但原版依赖守护进程注入事件和自绘光标。原生外屏的指针移动、点击、滚动以及断开后不落到手机，尚未经验证，不提供无效按钮。alpha8 已移除分屏试验及比例/换位相关操作；原版 `VirtualDisplay`、投射变换和模式强制逻辑有意不移植。

## 实机验收顺序

1. 拔线后更新，在现有 LSPosed 系统框架/SystemUI 作用域下重启并解锁。无外屏时控制台应等待，手机仍为原桌面。
2. 接屏选择电脑。查 `adb shell dumpsys display` 确认外屏类型 EXTERNAL，不出现 EXB 创建的扩展虚拟屏。检查桌面、Dock 和右侧控制中心。
3. 从 EXB 启动器打开计算器，检查 `adb shell dumpsys activity activities` 的外屏任务分区。若 HyperOS 阻止后台弹出，请在应用权限中单独授权。
4. 手机在同一页面分别从左右边缘、底部滑动；再次拔线，对照手机手势表现。测试不需要切换手机默认桌面或坐标。
5. 切回镜像或拔线。Dock 和弹窗应撤下，主屏与系统设置应保持正常。不接受单一 Binder 返回值作为热插拔验证。

0.1.4 的源码和签名 APK 仍可取用；Android 通常阻止版本号降级，必要时先备份便签等数据再卸载，不能保证旧 APK 无损覆盖。
