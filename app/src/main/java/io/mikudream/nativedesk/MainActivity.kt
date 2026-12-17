package io.mikudream.nativedesk

import android.Manifest
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Home
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Phone
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.ScreenMirroring
import top.yukonga.miuix.kmp.icon.extended.Search
import top.yukonga.miuix.kmp.icon.extended.SearchDevice
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** Phone & tablet Miuix console for NativeDesk. Never projects a VirtualDisplay. */
class MainActivity : ComponentActivity(), DisplayManager.DisplayListener {

    private data class ConfirmedScreen(val display: Display, val id: Int, val name: String)
    private data class MonitorChoice(
        val id: Int,
        val uniqueId: String,
        val name: String,
        val pref: Int,
        val currentMirror: Int,
        val label: String,
    )
    private data class WidgetChoice(val info: AppWidgetProviderInfo, val label: String)
    private data class AppRuleRow(val entry: AppSearchHelper.AppEntry, val icon: ImageBitmap?, val mode: Int)

    companion object {
        const val EXTRA_OPEN_MODE_PICKER = "open_mode_picker"
        private val TAB_TITLES = listOf("控制台", "显示与边栏", "应用规则", "设置")
        private val TOUCHPAD_SPEEDS = floatArrayOf(1.0f, 1.6f, 2.3f, 3.2f)
        private val CUSTOM_BG_SWATCHES = intArrayOf(
            0xFF0F172A.toInt(), 0xFF1E1B4B.toInt(), 0xFF064E3B.toInt(),
            0xFF4C0519.toInt(), 0xFF18181B.toInt(), 0xFF172554.toInt(),
        )
        private const val REQ_BIND_WIDGET = 3001
        private const val REQ_CONFIG_WIDGET = 3002
        private const val REQ_CALENDAR = 3003
    }

    private lateinit var dm: DisplayManager
    private lateinit var widgetHost: AppWidgetHost
    private val main = Handler(Looper.getMainLooper())
    private val appLoader: ExecutorService = Executors.newSingleThreadExecutor()

    private var generation = 0
    private var resumed = false
    private var pickerGeneration = 0
    private var pickerTimeout: Runnable? = null
    private var pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingWidgetInfo: AppWidgetProviderInfo? = null

    private var currentTab by mutableIntStateOf(0)
    private var uiThemeMode by mutableIntStateOf(0)
    private var overlayAllowed by mutableStateOf(false)
    private var calendarAllowed by mutableStateOf(false)
    private val confirmedScreens = mutableStateListOf<ConfirmedScreen>()
    private var activeDisplay by mutableStateOf<Display?>(null)
    private var activeDisplayId by mutableIntStateOf(Display.INVALID_DISPLAY)

    private var splitActive by mutableStateOf(false)
    private var dashboardOpen by mutableStateOf(false)
    private var dashboardSide by mutableIntStateOf(0)
    private var dashboardTheme by mutableStateOf(ThemePalette.THEME_KEYS[0])
    private var customBgColor by mutableIntStateOf(CUSTOM_BG_SWATCHES[0])
    private var enabledCards by mutableStateOf<List<String>>(emptyList())
    private var widgetRatioIdx by mutableIntStateOf(1)
    private var widgetLabel by mutableStateOf("当前未绑定桌面微件（仪表盘顶部微件槽将提示选择）。")
    private var dockHideStatusBar by mutableStateOf(true)
    private var dockAutoHide by mutableStateOf(false)
    private var dockShowCursor by mutableStateOf(true)
    private var blackoutMinBrightness by mutableStateOf(true)
    private var touchpadSpeedIdx by mutableIntStateOf(1)

    // Handset blackout reactive state
    private var blackoutReady by mutableStateOf(false)
    private var blackoutShowing by mutableStateOf(false)

    // Mode picker flow state
    private var pickerBusy by mutableStateOf(false)
    private var pickerStatus by mutableStateOf("连接物理显示器后，可随时切换电脑/镜像模式或重选。")
    private var monitorChoices by mutableStateOf<List<MonitorChoice>?>(null)
    private var modeSheetTarget by mutableStateOf<MonitorChoice?>(null)
    private var rememberModeChoice by mutableStateOf(false)
    private var reopenConfirmTarget by mutableStateOf<MonitorChoice?>(null)
    private var pendingModePickerLaunch = false

    // DPX state (simplified: status, selfcheck, mode picker only)
    private var dpxSnapshot by mutableStateOf<DpxProtocol.Snapshot?>(null)
    private var dpxQueriedOnce = false
    private var dpxBusy by mutableStateOf(false)
    private var dpxLogText by mutableStateOf("需要为 NativeDesk 授权 KernelSU/Root 后方可使用。")
    private var showDpxSheet by mutableStateOf(false)
    private var selfCheckDialogMsg by mutableStateOf<String?>(null)

    // Widget picker sheet
    private var widgetChoices by mutableStateOf<List<WidgetChoice>?>(null)

    // App rules
    private val allAppRows = mutableListOf<AppRuleRow>()
    private var filteredAppRows by mutableStateOf<List<AppRuleRow>>(emptyList())
    private var appsLoaded by mutableStateOf(false)
    private var appQuery by mutableStateOf("")
    private var editingAppRule by mutableStateOf<AppRuleRow?>(null)

    private val refreshDisplaysRunnable = Runnable { refreshDisplaysAndPermissions() }
    private val panelListener = Runnable { syncHandsetBlackout() }
    private val dpxCacheListener = java.util.function.Consumer<DpxProtocol.Snapshot> { snap ->
        if (!isFinishing && !isDestroyed) {
            dpxSnapshot = snap
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt("tab", 0).coerceIn(0, 3)
        }
        dm = getSystemService(DisplayManager::class.java)
        widgetHost = AppWidgetHost(this, ExternalDashboardPanel.WIDGET_HOST_ID)
        DpxBridge.init(this)
        pendingModePickerLaunch = intent?.getBooleanExtra(EXTRA_OPEN_MODE_PICKER, false) == true
        loadPreferencesState()
        loadAppsAsync()

        setContent {
            NativeDeskMiuixTheme(uiThemeMode = uiThemeMode) {
                MainConsoleScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_MODE_PICKER, false)) {
            pendingModePickerLaunch = true
            if (resumed) {
                pendingModePickerLaunch = false
                intent.removeExtra(EXTRA_OPEN_MODE_PICKER)
                main.post { listModeMonitors() }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", currentTab)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        dm.registerDisplayListener(this, main)
        HandsetPanelControl.addListener(panelListener)
        DpxBridge.addSnapshotListener(dpxCacheListener)
        loadPreferencesState()
        syncHandsetBlackout()
        refreshDisplaysAndPermissions()
        DpxBridge.refreshSnapshotIfStale(3000L)
        if (pendingModePickerLaunch) {
            pendingModePickerLaunch = false
            intent?.removeExtra(EXTRA_OPEN_MODE_PICKER)
            main.post { listModeMonitors() }
        }
    }

    override fun onPause() {
        resumed = false
        if (pickerBusy) endPicker("请检查系统连接窗口。需要重试时，请重新选择显示器。")
        ++generation
        main.removeCallbacks(refreshDisplaysRunnable)
        HandsetPanelControl.removeListener(panelListener)
        DpxBridge.removeSnapshotListener(dpxCacheListener)
        dm.unregisterDisplayListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        appLoader.shutdownNow()
        super.onDestroy()
    }

    override fun onDisplayAdded(id: Int) = scheduleDisplayRefresh(id)
    override fun onDisplayChanged(id: Int) = scheduleDisplayRefresh(id)
    override fun onDisplayRemoved(id: Int) = scheduleDisplayRefresh(id)

    private fun scheduleDisplayRefresh(id: Int) {
        if (!resumed || id <= Display.DEFAULT_DISPLAY) return
        if (!main.hasCallbacks(refreshDisplaysRunnable)) {
            main.postDelayed(refreshDisplaysRunnable, 100)
        }
    }

    @Deprecated("AppWidget binding uses legacy startActivityForResult flow cleanly")
    override fun onActivityResult(req: Int, result: Int, data: Intent?) {
        super.onActivityResult(req, result, data)
        if (req == REQ_BIND_WIDGET) {
            val wid = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId) ?: pendingWidgetId
            if (result == RESULT_OK && wid > 0) {
                finishWidgetBind(ThemePalette.getWidgetId(this), wid, pendingWidgetInfo)
            } else if (wid > 0) {
                runCatching { widgetHost.deleteAppWidgetId(wid) }
                pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
                pendingWidgetInfo = null
            }
        } else if (req == REQ_CONFIG_WIDGET) {
            val wid = data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId) ?: pendingWidgetId
            if (result == RESULT_OK && wid > 0) {
                ThemePalette.setWidgetId(this, wid)
            } else if (wid > 0) {
                runCatching { widgetHost.deleteAppWidgetId(wid) }
            }
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            pendingWidgetInfo = null
            refreshWidgetLabel()
            DockService.refreshDashboardFromUi(this)
        }
    }

    @Deprecated("Uses Activity.requestPermissions directly without FragmentActivity dependency")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CALENDAR) refreshDisplaysAndPermissions()
    }

    // ==================== STATE SYNC ====================

    private fun loadPreferencesState() {
        val dock = DockService.dockPreferences(this)
        uiThemeMode = ThemePalette.getUiThemeMode(this)
        dashboardSide = ThemePalette.getDashboardSide(this)
        dashboardTheme = ThemePalette.getDashboardThemeId(this)
        customBgColor = ThemePalette.getCustomBg(this)
        enabledCards = ThemePalette.getEnabledCards(this)
        widgetRatioIdx = ThemePalette.getWidgetRatio(this)
        dockHideStatusBar = dock.getBoolean(DockService.HIDE_STATUS_BAR, true)
        dockAutoHide = dock.getBoolean("autohide", false)
        dockShowCursor = dock.getBoolean(DockService.PREF_SHOW_CURSOR, true)
        blackoutMinBrightness = dock.getBoolean(DockService.PREF_BLACKOUT_MIN_BRIGHTNESS, true)
        touchpadSpeedIdx = dock.getInt("touchpad_speed_idx", 1).coerceIn(0, TOUCHPAD_SPEEDS.lastIndex)
        refreshWidgetLabel()
        refreshSplitAndDashUi()
    }

    private fun syncHandsetBlackout() {
        val session = HandsetPanelControl.currentSession()
        blackoutReady = session != null && session.available()
        blackoutShowing = session != null && session.showing()
    }

    private fun toggleHandsetBlackout() {
        val session = HandsetPanelControl.currentSession()
        if (session != null && session.available()) {
            if (!session.setShowing(!blackoutShowing)) {
                Toast.makeText(this, "手机遮罩操作未成功，请检查悬浮窗权限和外屏连接", Toast.LENGTH_SHORT).show()
            }
            HandsetPanelControl.changed()
        } else {
            Toast.makeText(this, "请解锁手机，并在物理扩展屏上打开 Dock", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshDisplaysAndPermissions() {
        val gen = ++generation
        overlayAllowed = Settings.canDrawOverlays(this)
        calendarAllowed = checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        confirmedScreens.clear()
        activeDisplay = null
        activeDisplayId = Display.INVALID_DISPLAY

        for (d in dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            NativeOutput.confirm(this, d) { ok ->
                if (!ok || gen != generation || isDestroyed || isFinishing) return@confirm
                if (activeDisplay == null) {
                    activeDisplay = d
                    activeDisplayId = d.displayId
                }
                confirmedScreens.add(ConfirmedScreen(d, d.displayId, d.name))
            }
        }
        refreshSplitAndDashUi()
    }

    private fun refreshSplitAndDashUi() {
        splitActive = DockService.isSplitActiveStatic()
        dashboardOpen = DockService.isDashboardOpenStatic()
    }

    private fun openExternalDesktop(d: Display) {
        NativeOutput.confirm(this, d) { ready ->
            if (!ready || !DesktopActivity.open(this, d)) {
                Toast.makeText(this, "外屏已断开或系统拒绝启动", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ==================== DPX BRIDGE ====================

    private fun refreshDpxUi() {
        if (dpxBusy) return
        dpxQueriedOnce = true
        DpxBridge.querySnapshot { snap ->
            if (isFinishing || isDestroyed) return@querySnapshot
            dpxSnapshot = snap
        }
    }

    private fun runDpxAction(pendingMsg: String, invoker: (java.util.function.Consumer<DpxBridge.ActionResult>) -> Unit) {
        if (dpxBusy) return
        dpxBusy = true
        dpxLogText = pendingMsg
        invoker { res ->
            if (isFinishing || isDestroyed) return@invoker
            dpxBusy = false
            dpxLogText = if (res.output.isEmpty()) {
                if (res.ok) "操作完成" else "失败 exit=${res.exitCode}"
            } else res.output
            refreshDpxUi()
        }
    }

    private fun runDpxSelfCheck() {
        if (dpxBusy) return
        dpxBusy = true
        dpxLogText = "正在执行 dpxctl.sh selfcheck…"
        DpxBridge.selfCheck { res ->
            if (isFinishing || isDestroyed) return@selfCheck
            dpxBusy = false
            val msg = if (res.output.isEmpty()) "exit=${res.exitCode}" else res.output
            dpxLogText = msg
            selfCheckDialogMsg = msg
        }
    }

    // ==================== APP WIDGET BINDING ====================

    private fun refreshWidgetLabel() {
        val wid = ThemePalette.getWidgetId(this)
        if (wid <= 0) {
            widgetLabel = "当前未绑定桌面微件（仪表盘顶部微件槽将提示选择）。"
            return
        }
        val info = AppWidgetManager.getInstance(this).getAppWidgetInfo(wid)
        widgetLabel = if (info == null) {
            "微件 ID #$wid（系统未返回提供方信息，可重新选择）"
        } else {
            val lbl = info.loadLabel(packageManager)
            "已绑定微件：${lbl ?: info.provider.className}"
        }
    }

    private fun openWidgetPicker() {
        val awm = AppWidgetManager.getInstance(this)
        val providers = awm.getInstalledProviders()
        if (providers.isNullOrEmpty()) {
            Toast.makeText(this, "未找到可用的系统桌面微件", Toast.LENGTH_SHORT).show()
            return
        }
        val pm = packageManager
        widgetChoices = providers.map { p ->
            val pkg = p.provider.packageName
            val appName = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)) }.getOrNull() ?: pkg
            val wName = p.loadLabel(pm) ?: p.provider.shortClassName
            WidgetChoice(p, "$appName · $wName")
        }
    }

    private fun bindWidgetProvider(info: AppWidgetProviderInfo) {
        val oldId = ThemePalette.getWidgetId(this)
        val newId = widgetHost.allocateAppWidgetId()
        pendingWidgetId = newId
        pendingWidgetInfo = info
        val awm = AppWidgetManager.getInstance(this)
        if (awm.bindAppWidgetIdIfAllowed(newId, info.provider)) {
            finishWidgetBind(oldId, newId, info)
            return
        }
        SystemBridgeClient.grantWidgetBind(this) { granted ->
            if (isFinishing || isDestroyed) return@grantWidgetBind
            if (granted == true && awm.bindAppWidgetIdIfAllowed(newId, info.provider)) {
                finishWidgetBind(oldId, newId, info)
            } else {
                val bind = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, newId)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(bind, REQ_BIND_WIDGET)
                } catch (_: RuntimeException) {
                    widgetHost.deleteAppWidgetId(newId)
                    pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
                    Toast.makeText(this, "无法发起微件绑定授权", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun finishWidgetBind(oldId: Int, newId: Int, info: AppWidgetProviderInfo?) {
        if (oldId > 0 && oldId != newId) runCatching { widgetHost.deleteAppWidgetId(oldId) }
        if (info?.configure != null) {
            val cfg = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
                .setComponent(info.configure)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, newId)
            try {
                pendingWidgetId = newId
                @Suppress("DEPRECATION")
                startActivityForResult(cfg, REQ_CONFIG_WIDGET)
                return
            } catch (_: RuntimeException) {
            }
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingWidgetInfo = null
        ThemePalette.setWidgetId(this, newId)
        refreshWidgetLabel()
        DockService.refreshDashboardFromUi(this)
    }

    private fun unbindWidget() {
        val oldId = ThemePalette.getWidgetId(this)
        if (oldId > 0) runCatching { widgetHost.deleteAppWidgetId(oldId) }
        ThemePalette.setWidgetId(this, -1)
        refreshWidgetLabel()
        DockService.refreshDashboardFromUi(this)
    }

    // ==================== APP RULES ====================

    private fun loadAppsAsync() {
        appLoader.execute {
            val entries = runCatching { AppSearchHelper.loadLauncherApps(applicationContext) }.getOrDefault(emptyList())
            val built = entries.map { e ->
                AppRuleRow(e, drawableToImageBitmap(e.icon, 96), AppModeStore.getMode(this, e.pkg))
            }
            main.post {
                if (isFinishing || isDestroyed) return@post
                allAppRows.clear()
                allAppRows.addAll(built)
                appsLoaded = true
                applyAppFilter()
            }
        }
    }

    private fun applyAppFilter() {
        val q = appQuery.trim().lowercase(Locale.ROOT)
        filteredAppRows = allAppRows
            .map { it.copy(mode = AppModeStore.getMode(this, it.entry.pkg)) }
            .filter {
                q.isEmpty()
                    || it.entry.label.lowercase(Locale.ROOT).contains(q)
                    || it.entry.pkg.lowercase(Locale.ROOT).contains(q)
            }
            .sortedWith { a, b ->
                val ma = if (a.mode > 0) 0 else 1
                val mb = if (b.mode > 0) 0 else 1
                if (ma != mb) ma.compareTo(mb) else a.entry.label.compareTo(b.entry.label, ignoreCase = true)
            }
    }

    // ==================== MODE PICKER IPC ====================

    private fun modeRequest(op: String): Intent =
        Intent("io.mikudream.nativedesk.$op")
            .setPackage("com.android.systemui")
            .putExtra("issued", SystemClock.elapsedRealtime())

    private fun pickerActive(token: Int): Boolean =
        resumed && !isFinishing && !isDestroyed && token == pickerGeneration

    private fun endPicker(message: String) {
        ++pickerGeneration
        pickerTimeout?.let { main.removeCallbacks(it); pickerTimeout = null }
        monitorChoices = null
        modeSheetTarget = null
        reopenConfirmTarget = null
        pickerBusy = false
        pickerStatus = message
    }

    private fun sendModeRequest(request: Intent, pending: String, reply: (Int, String?, Bundle?) -> Unit) {
        val token = ++pickerGeneration
        pickerBusy = true
        pickerStatus = pending
        val timeout = Runnable {
            if (pickerActive(token)) endPicker("系统未及时回应，无法确认结果。请检查外屏与系统窗口后重试。")
        }
        pickerTimeout = timeout
        main.postDelayed(timeout, 6000)
        try {
            sendOrderedBroadcast(
                request,
                null,
                object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, ignored: Intent?) {
                        if (!pickerActive(token)) return
                        main.removeCallbacks(timeout)
                        pickerTimeout = null
                        try {
                            reply(resultCode, resultData, getResultExtras(false))
                        } catch (_: RuntimeException) {
                            endPicker("无法读取系统回应，请重试。")
                        }
                    }
                },
                main,
                RESULT_CANCELED,
                null,
                null,
            )
        } catch (_: RuntimeException) {
            endPicker("无法联系系统界面。请检查 LSPosed 作用域并重试。")
        }
    }

    private fun listModeMonitors() {
        if (!resumed || pickerBusy) return
        sendModeRequest(modeRequest("LIST_MODE_MONITORS"), "正在查询已连接的物理外屏…") { code, _, b ->
            if (code != RESULT_OK || b == null) {
                endPicker("无法查询物理外屏。请检查系统界面模块是否已启用并重启。")
                return@sendModeRequest
            }
            val ids = b.getIntArray("displayIds")
            val prefs = b.getIntArray("preferences")
            val uids = b.getStringArray("uniqueIds")
            val names = b.getStringArray("names")
            val mirrorSetting = b.getInt("mirrorSetting", -1)
            if (ids == null || prefs == null || uids == null || names == null
                || ids.size != prefs.size || ids.size != uids.size || ids.size != names.size
            ) {
                endPicker("系统外屏列表格式无效，请重试。")
                return@sendModeRequest
            }
            if (ids.isEmpty()) {
                endPicker("未发现已连接的物理外屏。请先连接显示器，再点按「切换桌面 / 镜像模式」。")
                return@sendModeRequest
            }
            val built = mutableListOf<MonitorChoice>()
            for (n in ids.indices) {
                val uid = uids[n]
                if (ids[n] <= 0 || uid.isNullOrEmpty()) {
                    endPicker("系统未提供可核对的显示器标识，请重试。")
                    return@sendModeRequest
                }
                val pref = when (prefs[n]) {
                    1 -> "已记住电脑"
                    2 -> "已记住镜像"
                    0 -> "每次询问"
                    else -> "偏好未知"
                }
                val dispName = names[n]?.takeIf { it.isNotEmpty() } ?: "外屏"
                built.add(MonitorChoice(ids[n], uid, dispName, prefs[n], mirrorSetting, "$dispName (#${ids[n]}) · $pref"))
            }
            pickerBusy = false
            if (built.size == 1) {
                val mon = built[0]
                rememberModeChoice = mon.pref in 1..2
                modeSheetTarget = mon
                pickerStatus = "已连接：${mon.label}"
            } else {
                pickerStatus = "请选择要切换模式或重新询问的物理显示器。"
                monitorChoices = built
            }
        }
    }

    private fun reopenOrSoftReplug(choice: MonitorChoice) {
        modeSheetTarget = null
        sendModeRequest(
            modeRequest("REOPEN_MODE_PICKER")
                .putExtra("displayId", choice.id)
                .putExtra("uniqueId", choice.uniqueId),
            "正在请求系统连接窗口…",
        ) { code, result, _ ->
            if (code == RESULT_OK) {
                endPicker("已显示系统模式选择窗口。请在该窗口选择桌面或镜像。")
                return@sendModeRequest
            }
            if ("unsupported" != result && "no_pending" != result) {
                endPicker("未能确认系统窗口已显示。请检查显示器连接后重试。")
                return@sendModeRequest
            }
            sendModeRequest(
                modeRequest("RESET_MONITOR")
                    .putExtra("displayId", choice.id)
                    .putExtra("uniqueId", choice.uniqueId),
                "正在清除记住选择并触发免拔线重连…",
            ) { rCode, rResult, rb ->
                val ok = rCode == RESULT_OK && "0" == rResult && rb != null && choice.uniqueId == rb.getString("uniqueId")
                if (!ok) {
                    pickerBusy = false
                    pickerStatus = "当前无法直接重开系统选择框。"
                    reopenConfirmTarget = choice
                    return@sendModeRequest
                }
                pickerBusy = true
                pickerStatus = "已清除记住选择，正在触发 DP 软重插…"
                DpxBridge.softReplug { res ->
                    if (isFinishing || isDestroyed) return@softReplug
                    if (res.ok) {
                        endPicker("已重置为每次询问并触发软重插，系统连接选择窗口即将弹出。")
                        main.postDelayed({ if (!isFinishing && !isDestroyed) refreshDisplaysAndPermissions() }, 1800)
                    } else {
                        val reason = res.output.lines().firstOrNull { it.isNotBlank() }.orEmpty()
                        endPicker("已清除记住选择，但无法软重插（$reason）。请拔插一次显示器后选择桌面或镜像。")
                    }
                }
            }
        }
    }

    private fun switchMonitorMode(choice: MonitorChoice, targetMode: Int, remember: Boolean) {
        modeSheetTarget = null
        val modeLabel = if (targetMode == 1) "电脑模式" else "镜像模式"
        sendModeRequest(
            modeRequest("SET_MONITOR_MODE")
                .putExtra("displayId", choice.id)
                .putExtra("uniqueId", choice.uniqueId)
                .putExtra("mode", targetMode)
                .putExtra("remember", remember),
            "正在切换至$modeLabel…",
        ) { code, _, _ ->
            if (code == RESULT_OK) {
                val checkToken = ++pickerGeneration
                pickerBusy = true
                pickerStatus = "已下发${modeLabel}，正在确认显示状态…"
                main.postDelayed({
                    if (!pickerActive(checkToken)) return@postDelayed
                    val d = dm.getDisplay(choice.id)
                    NativeOutput.confirm(this, d) { confirmed ->
                        if (!pickerActive(checkToken)) return@confirm
                        val transitioned = (targetMode == 1 && confirmed) || (targetMode == 2 && !confirmed)
                        if (transitioned) {
                            endPicker(if (targetMode == 1) "已切换为电脑模式（扩展桌面）。" else "已切换为镜像模式。")
                            refreshDisplaysAndPermissions()
                        } else {
                            pickerStatus = "正在通过 DP 软重插应用$modeLabel…"
                            DpxBridge.softReplug { res ->
                                if (isFinishing || isDestroyed) return@softReplug
                                if (res.ok) {
                                    endPicker("已切换并触发软重插，正在进入$modeLabel…")
                                    main.postDelayed({ if (!isFinishing && !isDestroyed) refreshDisplaysAndPermissions() }, 2000)
                                } else {
                                    endPicker("已写入${modeLabel}偏好，请拔插一次显示器生效。")
                                }
                            }
                        }
                    }
                }, 900)
                return@sendModeRequest
            }
            pickerBusy = true
            pickerStatus = "系统界面模块暂未就绪，正在尝试 Root 回退切换$modeLabel…"
            DpxBridge.setMirrorSettingFallback(targetMode == 2, true) { res ->
                if (isFinishing || isDestroyed) return@setMirrorSettingFallback
                val firstLine = res.output.lines().firstOrNull { it.isNotBlank() }.orEmpty()
                if (res.ok) {
                    endPicker("已尝试切换至${modeLabel}（$firstLine；若需完整每屏记忆请更新模块后重启手机）。")
                    main.postDelayed({ if (!isFinishing && !isDestroyed) refreshDisplaysAndPermissions() }, 2000)
                } else {
                    endPicker("无法切换至${modeLabel}（$firstLine）。请确认已启用模块并重启手机。")
                }
            }
        }
    }

    private fun reopenMode(choice: MonitorChoice) {
        monitorChoices = null
        sendModeRequest(
            modeRequest("REOPEN_MODE_PICKER")
                .putExtra("displayId", choice.id)
                .putExtra("uniqueId", choice.uniqueId),
            "正在请求系统连接窗口…",
        ) { code, result, _ ->
            if (code == RESULT_OK) {
                endPicker("已显示系统模式选择窗口。请在该窗口选择桌面或镜像。")
                return@sendModeRequest
            }
            if ("unsupported" != result && "no_pending" != result) {
                endPicker("未能确认系统窗口已显示。请检查显示器连接后重试。")
                return@sendModeRequest
            }
            pickerBusy = false
            pickerStatus = "当前无法直接打开系统连接窗口。"
            reopenConfirmTarget = choice
        }
    }

    private fun resetMode(choice: MonitorChoice) {
        reopenConfirmTarget = null
        sendModeRequest(
            modeRequest("RESET_MONITOR")
                .putExtra("displayId", choice.id)
                .putExtra("uniqueId", choice.uniqueId),
            "正在核对显示器偏好…",
        ) { code, result, b ->
            val ok = code == RESULT_OK && "0" == result && b != null && choice.uniqueId == b.getString("uniqueId")
            endPicker(
                if (ok) "已确认此显示器设为每次询问。请解锁手机，拔插此显示器后选择桌面或镜像。"
                else "未能确认此显示器的偏好已清除，请重新查询。",
            )
        }
    }

    private fun selectTab(idx: Int) {
        currentTab = idx
        if (idx == 0) refreshSplitAndDashUi()
        if (idx == 3 && !dpxQueriedOnce) refreshDpxUi()
    }

    // ==================== COMPOSE MIUIX UI ====================

    @Composable
    private fun MainConsoleScreen() {
        val scrollBehavior = MiuixScrollBehavior()
        LaunchedEffect(currentTab) {
            scrollBehavior.state.heightOffset = 0f
        }
        val tabIcons = remember {
            listOf(MiuixIcons.Home, MiuixIcons.Tune, MiuixIcons.GridView, MiuixIcons.Settings)
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isTablet = maxWidth >= 600.dp

            Row(modifier = Modifier.fillMaxSize()) {
                if (isTablet) {
                    NavigationRail {
                        TAB_TITLES.forEachIndexed { idx, label ->
                            NavigationRailItem(
                                selected = currentTab == idx,
                                onClick = { selectTab(idx) },
                                icon = tabIcons[idx],
                                label = label,
                            )
                        }
                    }
                }

                Scaffold(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    topBar = {
                        TopAppBar(
                            title = if (currentTab == 0) "NativeDesk" else TAB_TITLES[currentTab],
                            largeTitle = if (currentTab == 0) "NativeDesk 控制台" else TAB_TITLES[currentTab],
                            subtitle = if (currentTab == 0) "HyperOS 原生扩展桌面" else "",
                            scrollBehavior = scrollBehavior,
                        )
                    },
                    bottomBar = {
                        if (!isTablet) {
                            NavigationBar {
                                TAB_TITLES.forEachIndexed { idx, label ->
                                    NavigationBarItem(
                                        selected = currentTab == idx,
                                        onClick = { selectTab(idx) },
                                        icon = tabIcons[idx],
                                        label = label,
                                    )
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .nestedScroll(scrollBehavior.nestedScrollConnection),
                    ) {
                        when (currentTab) {
                            0 -> ConsoleTab()
                            1 -> DisplayTab()
                            2 -> AppRulesTab()
                            else -> SettingsTab()
                        }
                    }

                    MainDialogsHost()
                }
            }
        }
    }

    @Composable
    private fun ContentCard(
        modifier: Modifier = Modifier,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(16.dp),
            content = content,
        )
    }

    @Composable
    private fun ConsoleTab() {
        val overlayStr = "Dock 悬浮窗：${if (overlayAllowed) "已允许" else "未允许"}"
        val dpxReadout = DpxProtocol.formatDisplayReadout(dpxSnapshot, 0)
        val firstScreen = confirmedScreens.firstOrNull()

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Hero Status Card
            ContentCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "物理扩展输出",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (firstScreen != null) "${firstScreen.name} (#${firstScreen.id})" else "等待显示器接入",
                            fontSize = 12.5.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    MiuixStatusBadge(
                        text = if (confirmedScreens.isNotEmpty()) "扩展桌面就绪" else "等待扩展屏",
                        bgColor = if (confirmedScreens.isNotEmpty()) Color(0xFF30D158) else Color(0xFF64748B),
                    )
                }

                Spacer(Modifier.height(10.dp))

                val statusText = if (firstScreen != null) {
                    val modeLine = dpxReadout ?: run {
                        val m = firstScreen.display.mode
                        "${m.physicalWidth}×${m.physicalHeight} · ${firstScreen.display.refreshRate.roundToInt()}Hz"
                    }
                    "已识别物理扩展屏：${firstScreen.name} (#${firstScreen.id})\n$modeLine · $overlayStr"
                } else {
                    "正在等待系统确认物理扩展屏（需已启用模块作用域、重启并选择电脑模式）。\n$overlayStr"
                }
                Text(
                    text = statusText,
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 19.sp,
                )

                confirmedScreens.forEach { scr ->
                    Spacer(Modifier.height(12.dp))
                    MiuixFullButton(
                        text = "打开外屏桌面 · ${scr.name} (#${scr.id})",
                        onClick = { openExternalDesktop(scr.display) },
                        primary = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(Modifier.height(12.dp))
                MiuixFullButton(
                    text = "切换桌面 / 镜像模式",
                    onClick = ::listModeMonitors,
                    enabled = !pickerBusy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                MiuixFullButton(
                    text = "刷新显示状态",
                    onClick = {
                        refreshDisplaysAndPermissions()
                        refreshDpxUi()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // Quick Actions Card
            SmallTitle(text = "快捷控制")
            ContentCard {
                val quickRows = listOf(
                    listOf(
                        Triple("打开桌面", MiuixIcons.ScreenMirroring, true),
                        Triple("虚拟触摸板", MiuixIcons.SearchDevice, false),
                    ),
                    listOf(
                        Triple(
                            if (blackoutShowing) "手机屏幕：恢复" else "手机屏幕：黑屏",
                            MiuixIcons.Phone,
                            false,
                        ),
                        Triple("重选连接模式", MiuixIcons.Refresh, false),
                    ),
                    listOf(
                        Triple("切换输入焦点", MiuixIcons.Tune, false),
                        Triple("侧边仪表盘", MiuixIcons.Info, false),
                    ),
                )

                quickRows.forEachIndexed { rIdx, pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEachIndexed { cIdx, (label, icon, primary) ->
                            val enabled = !(rIdx == 1 && cIdx == 0 && !blackoutReady)
                            QuickActionTile(
                                title = label,
                                icon = icon,
                                primary = primary,
                                enabled = enabled,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    when {
                                        rIdx == 0 && cIdx == 0 -> {
                                            val t = activeDisplay
                                            if (t == null) {
                                                Toast.makeText(this@MainActivity, "未确认物理扩展屏，请先接屏并选择电脑模式", Toast.LENGTH_SHORT).show()
                                            } else {
                                                openExternalDesktop(t)
                                            }
                                        }
                                        rIdx == 0 && cIdx == 1 -> {
                                            if (activeDisplayId <= 0) {
                                                Toast.makeText(this@MainActivity, "请先连接物理扩展屏并进入电脑模式", Toast.LENGTH_SHORT).show()
                                            } else {
                                                NativeDesktopBackend.openTouchpad(this@MainActivity, activeDisplayId)
                                            }
                                        }
                                        rIdx == 1 && cIdx == 0 -> toggleHandsetBlackout()
                                        rIdx == 1 && cIdx == 1 -> listModeMonitors()
                                        rIdx == 2 && cIdx == 0 -> {
                                            if (DockService.activeDisplayId() <= 0 && activeDisplayId <= 0) {
                                                Toast.makeText(this@MainActivity, "外屏未连接", Toast.LENGTH_SHORT).show()
                                            } else {
                                                DockService.switchInputFromUi(this@MainActivity)
                                            }
                                        }
                                        else -> {
                                            DockService.toggleDashboardFromUi(this@MainActivity)
                                            main.postDelayed(::refreshSplitAndDashUi, 120)
                                        }
                                    }
                                },
                            )
                        }
                    }
                    if (rIdx < quickRows.lastIndex) Spacer(Modifier.height(10.dp))
                }

                Spacer(Modifier.height(12.dp))
                val blackoutNote = when {
                    !blackoutReady -> "请解锁手机，并在物理扩展屏上打开 Dock"
                    blackoutShowing -> "已显示黑色遮罩；双击手机屏幕或点按恢复按钮即可移除"
                    else -> "手机未遮黑；黑屏不会关闭屏幕电源"
                }
                Text(
                    text = blackoutNote,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = pickerStatus,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 17.sp,
                )
            }

            // Split & Dock Card
            SmallTitle(text = "分屏与扩展状态")
            ContentCard {
                Text(
                    text = if (splitActive) {
                        "分屏进行中（可在外屏拖动分隔条、切换比例 3:7~7:3 或对调）。"
                    } else {
                        "当前未开启分屏。可在外屏气泡菜单或所有应用中指定左右/上下分屏。"
                    },
                    fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 18.sp,
                )
                if (splitActive) {
                    Spacer(Modifier.height(12.dp))
                    MiuixFullButton(
                        text = "退出当前分屏",
                        onClick = {
                            DockService.exitSplitFromUi(this@MainActivity)
                            main.postDelayed(::refreshSplitAndDashUi, 150)
                        },
                        accentColor = Color(0xFFFF9F0A),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(10.dp))
                MiuixFullButton(
                    text = "停止外屏 Dock 服务",
                    onClick = {
                        DockService.stopFromUi(this@MainActivity)
                        Toast.makeText(this@MainActivity, "已请求停止外屏 Dock 服务", Toast.LENGTH_SHORT).show()
                    },
                    danger = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable
    private fun QuickActionTile(
        title: String,
        icon: ImageVector,
        primary: Boolean,
        enabled: Boolean,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        val bg = when {
            !enabled -> MiuixTheme.colorScheme.disabledSecondaryVariant
            primary -> MiuixTheme.colorScheme.primary
            else -> MiuixTheme.colorScheme.secondaryVariant
        }
        val fg = when {
            !enabled -> MiuixTheme.colorScheme.disabledOnSecondaryVariant
            primary -> MiuixTheme.colorScheme.onPrimary
            else -> MiuixTheme.colorScheme.onSecondaryVariant
        }
        Card(
            modifier = modifier.defaultMinSize(minHeight = 52.dp),
            cornerRadius = 14.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            colors = CardDefaults.defaultColors(color = bg, contentColor = fg),
            pressFeedbackType = if (enabled) PressFeedbackType.Sink else PressFeedbackType.None,
            showIndication = enabled,
            onClick = if (enabled) onClick else null,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                Text(
                    text = title,
                    color = fg,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    @Composable
    private fun DisplayTab() {
        val dock = DockService.dockPreferences(this)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. Sidebar Dashboard Switch & Side
            SmallTitle(text = "外屏侧边仪表盘")
            ContentCard {
                Text(
                    text = "当前仪表盘：${if (dashboardOpen) "已在物理外屏展开" else "已收起（侧边随时可唤出）"}",
                    fontSize = 12.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(12.dp))
                MiuixFullButton(
                    text = "开启 / 关闭外屏侧边仪表盘",
                    onClick = {
                        DockService.toggleDashboardFromUi(this@MainActivity)
                        main.postDelayed(::refreshSplitAndDashUi, 120)
                    },
                    primary = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "停靠位置",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                MiuixSegmentedBar(
                    tabs = listOf("停靠左侧", "停靠右侧"),
                    selectedIndex = if (dashboardSide == 1) 0 else 1,
                    onSelect = { idx ->
                        val next = if (idx == 0) 1 else 0
                        dashboardSide = next
                        ThemePalette.setDashboardSide(this@MainActivity, next)
                    },
                )
            }

            // 2. Dashboard 6+1 Theme
            SmallTitle(text = "仪表盘配色主题（6 + 1）")
            ContentCard {
                val keys = ThemePalette.THEME_KEYS
                val titles = ThemePalette.THEME_TITLES
                for (rowStart in keys.indices step 3) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (col in 0 until 3) {
                            val idx = rowStart + col
                            if (idx < keys.size) {
                                val key = keys[idx]
                                MiuixFullButton(
                                    text = titles[idx],
                                    onClick = {
                                        dashboardTheme = key
                                        ThemePalette.setDashboardThemeId(this@MainActivity, key)
                                        DockService.refreshDashboardFromUi(this@MainActivity)
                                    },
                                    primary = key == dashboardTheme,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    if (rowStart + 3 < keys.size) Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "自定义底色：",
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    CUSTOM_BG_SWATCHES.forEach { argb ->
                        val selected = argb == customBgColor && "custom" == dashboardTheme
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.outline,
                                    shape = CircleShape,
                                )
                                .clickable {
                                    customBgColor = argb
                                    dashboardTheme = "custom"
                                    ThemePalette.setCustomBg(this@MainActivity, argb)
                                    ThemePalette.setDashboardThemeId(this@MainActivity, "custom")
                                    DockService.refreshDashboardFromUi(this@MainActivity)
                                },
                        )
                    }
                }
            }

            // 3. 14 Dashboard Cards
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 28.dp, end = 20.dp, top = 8.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "仪表盘功能卡片（14项）",
                    style = MiuixTheme.textStyles.subtitle,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "恢复默认",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            val defs = ThemePalette.DEFAULT_CARDS.split(",")
                            enabledCards = defs
                            ThemePalette.setEnabledCards(this@MainActivity, defs)
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                insideMargin = PaddingValues(0.dp),
            ) {
                ThemePalette.CARD_KEYS.forEachIndexed { idx, key ->
                    CheckboxPreference(
                        title = ThemePalette.CARD_TITLES[idx],
                        checked = enabledCards.contains(key),
                        onCheckedChange = { checked ->
                            val next = enabledCards.toMutableList()
                            if (checked && !next.contains(key)) next.add(key)
                            else if (!checked) next.remove(key)
                            enabledCards = next
                            ThemePalette.setEnabledCards(this@MainActivity, next)
                        },
                    )
                }
            }

            // 4. AppWidget + Ratio
            SmallTitle(text = "桌面微件（AppWidget）与显示比例")
            ContentCard {
                Text(
                    text = widgetLabel,
                    fontSize = 12.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MiuixFullButton(
                        text = "选择 / 更换微件",
                        onClick = ::openWidgetPicker,
                        primary = true,
                        modifier = Modifier.weight(1f),
                    )
                    MiuixFullButton(
                        text = "解绑微件",
                        onClick = ::unbindWidget,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "微件槽位比例",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                val ratios = ThemePalette.WIDGET_RATIO_LABELS
                for (rowStart in ratios.indices step 3) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (col in 0 until 3) {
                            val idx = rowStart + col
                            if (idx < ratios.size) {
                                MiuixFullButton(
                                    text = ratios[idx],
                                    onClick = {
                                        widgetRatioIdx = idx
                                        ThemePalette.setWidgetRatio(this@MainActivity, idx)
                                    },
                                    primary = idx == widgetRatioIdx,
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    if (rowStart + 3 < ratios.size) Spacer(Modifier.height(8.dp))
                }
            }

            // 5. Dock & Blackout Behavior
            SmallTitle(text = "外屏 Dock 与黑屏交互")
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                insideMargin = PaddingValues(0.dp),
            ) {
                SwitchPreference(
                    title = "隐藏物理扩展桌面的系统状态栏",
                    checked = dockHideStatusBar,
                    onCheckedChange = {
                        dockHideStatusBar = it
                        dock.edit().putBoolean(DockService.HIDE_STATUS_BAR, it).apply()
                    },
                )
                SwitchPreference(
                    title = "Dock 闲置 2.8 秒后自动收起",
                    summary = "悬停或触碰外屏底边唤醒",
                    checked = dockAutoHide,
                    onCheckedChange = {
                        dockAutoHide = it
                        dock.edit().putBoolean("autohide", it).apply()
                    },
                )
                SwitchPreference(
                    title = "使用虚拟触摸板时在外屏显示指针光标",
                    checked = dockShowCursor,
                    onCheckedChange = {
                        dockShowCursor = it
                        dock.edit().putBoolean(DockService.PREF_SHOW_CURSOR, it).apply()
                    },
                )
                SwitchPreference(
                    title = "手机黑屏期间自动将本机亮度调至最低",
                    summary = "退出黑屏时自动恢复原有亮度",
                    checked = blackoutMinBrightness,
                    onCheckedChange = {
                        blackoutMinBrightness = it
                        dock.edit().putBoolean(DockService.PREF_BLACKOUT_MIN_BRIGHTNESS, it).apply()
                    },
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable
    private fun AppRulesTab() {
        val customCount = remember(filteredAppRows, appsLoaded) {
            AppModeStore.getAllModes(this@MainActivity).size
        }
        val summaryText = buildString {
            append(if (customCount == 0) "当前所有应用遵循系统默认" else "已自定义 $customCount 个应用规则（含 Compat 覆写）")
            if (appsLoaded) append(" · 共 ${filteredAppRows.size} 个可启动应用")
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ContentCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "分应用窗口与 Compat 规则",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "全部恢复默认",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                AppModeStore.resetAll(this@MainActivity)
                                applyAppFilter()
                                Toast.makeText(this@MainActivity, "已清除全部自定义窗口规则并还原 Compat 覆写", Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = summaryText,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(10.dp))

                // Clean vertically centered search pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = MiuixIcons.Search,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (appQuery.isEmpty()) {
                            Text(
                                text = "搜索应用名称或包名…",
                                fontSize = 14.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = appQuery,
                            onValueChange = {
                                appQuery = it
                                applyAppFilter()
                            },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MiuixTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                            ),
                            cursorBrush = SolidColor(MiuixTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (appQuery.isNotEmpty()) {
                        Icon(
                            imageVector = MiuixIcons.Close,
                            contentDescription = "清空",
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .clickable {
                                    appQuery = ""
                                    applyAppFilter()
                                }
                                .padding(3.dp),
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
            ) {
                items(filteredAppRows, key = { it.entry.component.flattenToString() }) { row ->
                    val badgeColor = when (row.mode) {
                        AppModeStore.MODE_LAND_FULL -> Color(0xFF0284C7)
                        AppModeStore.MODE_PORT_COMPAT -> Color(0xFFD97706)
                        AppModeStore.MODE_FREEFORM -> Color(0xFF7C3AED)
                        else -> MiuixTheme.colorScheme.secondaryContainer
                    }
                    val badgeTextColor = if (row.mode == AppModeStore.MODE_DEFAULT) {
                        MiuixTheme.colorScheme.onSecondaryContainer
                    } else Color.White

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        pressFeedbackType = PressFeedbackType.Sink,
                        showIndication = true,
                        onClick = { editingAppRule = row },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (row.icon != null) {
                                Image(
                                    bitmap = row.icon,
                                    contentDescription = row.entry.label,
                                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)),
                                )
                            } else {
                                Spacer(Modifier.size(40.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = row.entry.label,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = row.entry.pkg,
                                    fontSize = 11.5.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            MiuixStatusBadge(
                                text = AppModeStore.badge(row.mode),
                                bgColor = badgeColor,
                                fgColor = badgeTextColor,
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SettingsTab() {
        val prefs = DockService.dockPreferences(this)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SmallTitle(text = "外观与触控")
            ContentCard {
                Text(
                    text = "控制台外观主题",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "支持手动切换深浅外观或跟随系统夜间模式",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(10.dp))
                MiuixSegmentedBar(
                    tabs = listOf("跟随系统", "澎湃浅色", "澎湃深色"),
                    selectedIndex = uiThemeMode,
                    onSelect = { mode ->
                        uiThemeMode = mode
                        ThemePalette.setUiThemeMode(this@MainActivity, mode)
                    },
                )

                Spacer(Modifier.height(16.dp))

                Text(
                    text = "虚拟触摸板默认指针速度",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "可在触摸板右上 / 快捷栏随时微调",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(10.dp))
                MiuixSegmentedBar(
                    tabs = TOUCHPAD_SPEEDS.map { "${it}x" },
                    selectedIndex = touchpadSpeedIdx,
                    onSelect = { idx ->
                        touchpadSpeedIdx = idx
                        prefs.edit().putInt("touchpad_speed_idx", idx).apply()
                    },
                )
            }

            SmallTitle(text = "权限状态")
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                insideMargin = PaddingValues(0.dp),
            ) {
                ArrowPreference(
                    title = "Dock 悬浮窗权限",
                    summary = "用于在外屏渲染 Dock、仪表盘与分屏分割线",
                    endActions = {
                        MiuixStatusBadge(
                            text = if (overlayAllowed) "已允许" else "未授权",
                            bgColor = if (overlayAllowed) Color(0xFF30D158) else Color(0xFFFF453A),
                        )
                    },
                    onClick = {
                        try {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                        } catch (_: RuntimeException) {
                            Toast.makeText(this@MainActivity, "请在系统设置中授予悬浮窗权限", Toast.LENGTH_LONG).show()
                        }
                    },
                )
                ArrowPreference(
                    title = "日历日程读取权限",
                    summary = "用于信息仪表盘日程卡显示今日安排",
                    endActions = {
                        MiuixStatusBadge(
                            text = if (calendarAllowed) "已授权" else "未授权",
                            bgColor = if (calendarAllowed) Color(0xFF30D158) else Color(0xFF64748B),
                        )
                    },
                    onClick = {
                        requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), REQ_CALENDAR)
                    },
                )
            }

            SmallTitle(text = "LSPosed 与自动化广播说明")
            ContentCard {
                Text(
                    text = """
                        1. 在 LSPosed 启用 NativeDesk，作用域仅勾选「系统框架 (android)」与「系统界面 (com.android.systemui)」，完成后重启。
                        2. 请勿同时启用其他桌面解锁模块或运行虚拟画布投射服务。
                        3. 插入支持 DP 的显示器时选择「电脑」，物理扩展桌面与原生分屏 / Compat 将自动接管。
                        4. 自动化广播（am broadcast -a ...）：
                           • io.mikudream.nativedesk.ACTION_OPEN_DESKTOP
                           • io.mikudream.nativedesk.ACTION_TOGGLE_BLACKOUT
                           • io.mikudream.nativedesk.ACTION_TOGGLE_DOCK
                           • io.mikudream.nativedesk.ACTION_TOGGLE_DASHBOARD
                           • io.mikudream.nativedesk.ACTION_TOGGLE_SPLIT / ACTION_EXIT_SPLIT
                           • io.mikudream.nativedesk.ACTION_SPLIT_RATIO --ei ratio 60 / ACTION_SWAP_SPLIT
                           • io.mikudream.nativedesk.ACTION_LAUNCH_APP --es pkg <包名>
                    """.trimIndent(),
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 18.sp,
                )
            }

            // Experimental Root DPX Card
            val snap = dpxSnapshot
            val canPickDpx = !dpxBusy && snap != null && snap.rootAvailable && snap.moduleInstalled && snap.connected && snap.modes.isNotEmpty()
            SmallTitle(text = "实验性功能")
            ContentCard {
                val (badgeLabel, badgeColor) = when {
                    snap == null -> "未查询" to Color(0xFF64748B)
                    !snap.rootAvailable -> "无 Root" to Color(0xFFFF453A)
                    !snap.moduleInstalled -> "未就绪" to Color(0xFF64748B)
                    snap.holdOn -> "保持中" to Color(0xFF30D158)
                    snap.connected -> "已连接" to MiuixTheme.colorScheme.primary
                    else -> "未接屏" to Color(0xFF64748B)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "外屏分辨率与高刷（DPX 2.0）",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MiuixStatusBadge(
                        text = "实验性",
                        bgColor = Color(0x33FF9F0A),
                        fgColor = Color(0xFFFF9F0A),
                    )
                    MiuixStatusBadge(text = badgeLabel, bgColor = badgeColor)
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    text = "内置 DPX 2.0 零注入引擎（无需 Frida 与外置模块，仅需 Root 授权；切换会触发约 1 秒软 HPD 重连），仅建议在已验证 HyperOS 固件上使用。",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 17.sp,
                )

                Spacer(Modifier.height(8.dp))

                val summaryText = when {
                    snap == null -> "点击「刷新 DPX 状态」检测 Root 权限并同步内置 DPX 2.0 运行环境。"
                    !snap.rootAvailable -> "未获取到 Root (su) 权限。请在 KernelSU 中授权 NativeDesk 后点刷新。"
                    !snap.moduleInstalled -> "内置 DPX 2.0 脚本尚未就绪，请点击「刷新 DPX 状态」重试。"
                    !snap.connected -> {
                        val ver = snap.moduleVersion.ifEmpty { "DPX" }.let { if (it == "DPX") "DPX" else "DPX $it" }
                        "$ver · 未检测到外接 DP 流（${snap.error.ifEmpty { "no_display" }}）" +
                            if (snap.holdOn) "\n遗留保持目标：${snap.holdTarget}" else ""
                    }
                    else -> {
                        val ver = snap.moduleVersion.ifEmpty { "DPX" }.let { if (it == "DPX") "DPX" else "DPX $it" }
                        val cur = if (snap.currentMode.isEmpty()) "未知" else "${snap.currentMode} · ${if (snap.currentBpp == 30) 10 else 8}bit"
                        buildString {
                            append(ver).append(" · 当前流：").append(cur)
                            if (snap.lanes > 0) {
                                append("\n链路：").append(snap.lanes).append(" lane × ").append(snap.linkRateMbps)
                                    .append(" Mbps（上限 ").append(snap.cap24Mhz).append('/').append(snap.cap30Mhz).append(" MHz）")
                            }
                            if (snap.limitSummary.isNotEmpty()) append("\n限制：").append(snap.limitSummary)
                            if (snap.holdOn) append("\n保持目标：").append(snap.holdTarget)
                        }
                    }
                }
                Text(
                    text = summaryText,
                    fontSize = 12.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 18.sp,
                )

                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MiuixFullButton(
                        text = "刷新 DPX 状态",
                        onClick = ::refreshDpxUi,
                        enabled = !dpxBusy,
                        modifier = Modifier.weight(1f),
                    )
                    MiuixFullButton(
                        text = "自检与诊断",
                        onClick = ::runDpxSelfCheck,
                        enabled = !dpxBusy,
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(10.dp))

                MiuixFullButton(
                    text = "选择分辨率 / 刷新率 / 位深",
                    onClick = { showDpxSheet = true },
                    primary = true,
                    enabled = canPickDpx,
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(Modifier.height(8.dp))
                Text(
                    text = dpxLogText,
                    fontSize = 11.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    lineHeight = 16.sp,
                )
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable
    private fun MainDialogsHost() {
        // 1. DPX Mode Picker OverlayBottomSheet
        val snap = dpxSnapshot
        OverlayBottomSheet(
            show = showDpxSheet && snap != null,
            title = "选择分辨率与刷新率",
            onDismissRequest = { showDpxSheet = false },
        ) {
            if (snap != null) {
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                    val cur = if (snap.currentMode.isEmpty()) "未知"
                    else "${snap.currentMode.replace('x', '×')} · ${if (snap.currentBpp == 30) 10 else 8}bit"
                    val summary = buildString {
                        append("当前：").append(cur)
                        if (snap.cap24Mhz > 0 || snap.cap30Mhz > 0) {
                            append("  |  链路预算 8bit ").append(snap.cap24Mhz)
                                .append(" / 10bit ").append(snap.cap30Mhz).append(" MHz")
                        }
                    }
                    Text(
                        text = summary,
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(bottom = 10.dp),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        MiuixDpxModePicker(snapshot = snap, columns = 3) { m ->
                            if (!m.inBudget) {
                                Toast.makeText(this@MainActivity, "该档位超出当前 DP 链路像素时钟预算", Toast.LENGTH_SHORT).show()
                            } else {
                                showDpxSheet = false
                                runDpxAction("正在切换至 ${m.shortLabel()}…") { cb ->
                                    DpxBridge.applyMode(m.width, m.height, m.hz, m.bpp, cb)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    MiuixFullButton(
                        text = "取消",
                        onClick = { showDpxSheet = false },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 2. DPX Self-Check Result OverlayDialog
        OverlayDialog(
            show = selfCheckDialogMsg != null,
            title = "DPX 模块自检结果",
            onDismissRequest = { selfCheckDialogMsg = null },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = selfCheckDialogMsg ?: "",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                )
                Spacer(Modifier.height(14.dp))
                MiuixFullButton(
                    text = "知道了",
                    onClick = { selfCheckDialogMsg = null },
                    primary = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 3. App Rule Picker OverlayDialog
        val appRow = editingAppRule
        OverlayDialog(
            show = appRow != null,
            title = appRow?.entry?.label,
            summary = appRow?.entry?.pkg,
            onDismissRequest = { editingAppRule = null },
        ) {
            if (appRow != null) {
                val modes = listOf(
                    AppModeStore.MODE_DEFAULT,
                    AppModeStore.MODE_LAND_FULL,
                    AppModeStore.MODE_PORT_COMPAT,
                    AppModeStore.MODE_FREEFORM,
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    modes.forEach { mode ->
                        RadioButtonPreference(
                            title = AppModeStore.label(mode),
                            selected = mode == appRow.mode,
                            onClick = {
                                AppModeStore.setMode(this@MainActivity, appRow.entry.pkg, mode)
                                applyAppFilter()
                                editingAppRule = null
                            },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    MiuixFullButton(
                        text = "取消",
                        onClick = { editingAppRule = null },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 4. Widget Picker OverlayDialog
        val widgets = widgetChoices
        OverlayDialog(
            show = widgets != null,
            title = "选择要嵌入侧边栏的微件",
            onDismissRequest = { widgetChoices = null },
        ) {
            if (widgets != null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        widgets.forEach { w ->
                            BasicComponent(
                                title = w.label,
                                onClick = {
                                    widgetChoices = null
                                    bindWidgetProvider(w.info)
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    MiuixFullButton(
                        text = "取消",
                        onClick = { widgetChoices = null },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 5. Mode Monitor List OverlayDialog
        val monitors = monitorChoices
        val mToken = pickerGeneration
        OverlayDialog(
            show = monitors != null,
            title = "选择物理显示器",
            onDismissRequest = { if (pickerActive(mToken)) endPicker("已取消。") },
        ) {
            if (monitors != null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    monitors.forEach { mon ->
                        BasicComponent(
                            title = mon.label,
                            onClick = {
                                if (pickerActive(mToken)) {
                                    monitorChoices = null
                                    rememberModeChoice = mon.pref in 1..2
                                    modeSheetTarget = mon
                                    pickerStatus = "已选定：${mon.label}"
                                }
                            },
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    MiuixFullButton(
                        text = "取消",
                        onClick = { if (pickerActive(mToken)) endPicker("已取消。") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 5b. Connected Monitor Mode Switcher OverlayBottomSheet
        val sheetMon = modeSheetTarget
        val sToken = pickerGeneration
        OverlayBottomSheet(
            show = sheetMon != null,
            title = "切换外屏连接模式",
            onDismissRequest = {
                if (pickerActive(sToken)) {
                    modeSheetTarget = null
                    endPicker("已取消。")
                }
            },
        ) {
            if (sheetMon != null) {
                val curModeDesc = when (sheetMon.currentMirror) {
                    0 -> "电脑模式"
                    1 -> "镜像模式"
                    else -> if (confirmedScreens.any { it.id == sheetMon.id }) "电脑模式" else "未确认 / 镜像"
                }
                val prefDesc = when (sheetMon.pref) {
                    1 -> "已记住电脑"
                    2 -> "已记住镜像"
                    0 -> "每次询问"
                    else -> "未知"
                }
                Column(modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
                    Text(
                        text = "${sheetMon.name} (#${sheetMon.id}) · 当前：$curModeDesc · 偏好：$prefDesc",
                        fontSize = 12.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    SwitchPreference(
                        title = "记住此显示器模式",
                        summary = "关闭时下次插屏仍询问桌面或镜像",
                        checked = rememberModeChoice,
                        onCheckedChange = { rememberModeChoice = it },
                    )
                    Spacer(Modifier.height(12.dp))
                    MiuixFullButton(
                        text = "重新弹出系统选择窗（免拔线）",
                        onClick = { if (pickerActive(sToken)) reopenOrSoftReplug(sheetMon) },
                        primary = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MiuixFullButton(
                            text = "切至电脑模式",
                            onClick = { if (pickerActive(sToken)) switchMonitorMode(sheetMon, 1, rememberModeChoice) },
                            modifier = Modifier.weight(1f),
                        )
                        MiuixFullButton(
                            text = "切至镜像模式",
                            onClick = { if (pickerActive(sToken)) switchMonitorMode(sheetMon, 2, rememberModeChoice) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    MiuixFullButton(
                        text = "仅清除记住选择（手动拔插）",
                        onClick = {
                            if (pickerActive(sToken)) {
                                modeSheetTarget = null
                                resetMode(sheetMon)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    MiuixFullButton(
                        text = "取消",
                        onClick = {
                            if (pickerActive(sToken)) {
                                modeSheetTarget = null
                                endPicker("已取消。")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 6. Mode Reset Confirmation OverlayDialog
        val resetTarget = reopenConfirmTarget
        val rToken = pickerGeneration
        OverlayDialog(
            show = resetTarget != null,
            title = "改为下次连接时询问？",
            summary = if (resetTarget != null) {
                "系统无法直接重新显示选择窗口。是否仅清除「${resetTarget.label}」的连接选择？不会切换当前模式；之后需要拔插此显示器。"
            } else null,
            onDismissRequest = { if (pickerActive(rToken)) endPicker("已取消。") },
        ) {
            if (resetTarget != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MiuixFullButton(
                        text = "取消",
                        onClick = { if (pickerActive(rToken)) endPicker("已取消。") },
                        modifier = Modifier.weight(1f),
                    )
                    MiuixFullButton(
                        text = "清除并询问",
                        onClick = { if (pickerActive(rToken)) resetMode(resetTarget) },
                        primary = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
