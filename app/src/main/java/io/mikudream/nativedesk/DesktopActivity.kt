package io.mikudream.nativedesk

import android.app.ActivityOptions
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Image as ImageIcon
import top.yukonga.miuix.kmp.icon.extended.Search
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.RadioButtonPreference

/** Dedicated external-display Miuix home with app grid, search, wallpaper, rules & DPX readout. */
class DesktopActivity : ComponentActivity(), DisplayManager.DisplayListener {

    private data class DesktopAppItem(
        val entry: AppSearchHelper.AppEntry,
        val icon: ImageBitmap?,
        val mode: Int,
    )

    companion object {
        private const val PICK_WALLPAPER = 120
        private const val WALL_URI = "wall_uri"
        private const val WALL_MODE = "wall_mode"

        @JvmStatic
        fun valid(ctx: Context, d: Display?): Boolean = NativeDesktopBackend.isActive(ctx, d)

        @JvmStatic
        fun open(ctx: Context, d: Display?): Boolean = NativeDesktopBackend.openHome(ctx, d)

        @JvmStatic
        fun launchApp(ctx: Context, d: Display?, component: ComponentName?): Boolean =
            NativeDesktopBackend.launchApp(ctx, d, component)

        @JvmStatic
        fun launchApp(ctx: Context, d: Display?, component: ComponentName?, overrideMode: Int): Boolean =
            NativeDesktopBackend.launchApp(ctx, d, component, overrideMode)
    }

    private var displays: DisplayManager? = null
    private val main = Handler(Looper.getMainLooper())

    private var target = -1
    private var mAppliedDensityDpi = 0
    private var resumed = false
    private var confirmationPending = false
    private var needsReload = false
    private var dockRequested = false
    private var ownershipGeneration = 0
    private var loadGeneration = 0
    private var wallpaperGeneration = 0
    private var pendingWallpaper: Uri? = null

    private var ownershipVisible by mutableStateOf(false)
    private var resumeAnimPulse by mutableIntStateOf(0)
    private var mQuery by mutableStateOf("")
    private var headerReadout by mutableStateOf("")
    private var wallpaperBitmap by mutableStateOf<ImageBitmap?>(null)
    private var allApps by mutableStateOf<List<DesktopAppItem>>(emptyList())
    private var filteredApps by mutableStateOf<List<DesktopAppItem>>(emptyList())

    private var activeAppDialog by mutableStateOf<DesktopAppItem?>(null)
    private var showAllRulesDialog by mutableStateOf(false)
    private var showWallpaperDialog by mutableStateOf(false)

    private var searchFocusRequester: FocusRequester? = null

    private val ownershipCheck = Runnable { checkOwnership() }
    private val dpxListener = java.util.function.Consumer<DpxProtocol.Snapshot> {
        if (!isFinishing && !isDestroyed) refreshHeader()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = display
        if (d == null || d.displayId <= 0 || !d.isValid) {
            finish()
            return
        }
        target = d.displayId
        displays = getSystemService(DisplayManager::class.java)
        displays?.registerDisplayListener(this, main)
        mAppliedDensityDpi = resources.configuration.densityDpi
        if (savedInstanceState != null) {
            mQuery = savedInstanceState.getString("desktopQuery", "") ?: ""
        }
        if (Build.VERSION.SDK_INT >= 33) {
            runCatching {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                ) { handleDesktopBack() }
            }
        }
        DpxBridge.init(this)
        refreshHeader()

        setContent {
            NativeDeskMiuixTheme(uiThemeMode = 2) {
                DesktopScreen()
            }
        }
    }

    private fun handleDesktopBack() {
        when {
            activeAppDialog != null -> activeAppDialog = null
            showAllRulesDialog -> showAllRulesDialog = false
            showWallpaperDialog -> showWallpaperDialog = false
            mQuery.isNotEmpty() -> mQuery = ""
        }
        applyFilter(mQuery)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("desktopQuery", mQuery)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        needsReload = true
        dockRequested = false
        ownershipVisible = false
        DpxBridge.addSnapshotListener(dpxListener)
        checkOwnership()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) maybeShowDock()
    }

    private fun maybeShowDock() {
        if (!dockRequested && resumed && !confirmationPending && hasWindowFocus()
            && ownershipVisible && onTarget()
        ) {
            dockRequested = true
            DockService.show(this, target)
        }
    }

    private fun checkOwnership() {
        if (!resumed || isFinishing || isDestroyed) return
        val d = display
        if (target <= 0 || d == null || !d.isValid || d.displayId != target) {
            finish()
            return
        }
        if (confirmationPending) return
        if (!valid(this, d)) ownershipVisible = false
        confirmationPending = true
        val gen = ++ownershipGeneration
        NativeOutput.confirm(this, d) { ok ->
            if (gen != ownershipGeneration || !resumed || isFinishing || isDestroyed) return@confirm
            confirmationPending = false
            if (ok != true || !onTarget()) {
                finish()
                return@confirm
            }
            ownershipVisible = true
            pendingWallpaper?.let { uri ->
                saveWallpaper(uri)
                pendingWallpaper = null
                needsReload = true
            }
            if (needsReload) {
                needsReload = false
                resumeAnimPulse++
                refreshHeader()
                DpxBridge.refreshSnapshotIfStale(2500L)
                loadAppsAsync()
                loadWallpaper()
            } else {
                DpxBridge.refreshSnapshotIfStale(5000L)
            }
            maybeShowDock()
            main.removeCallbacks(ownershipCheck)
            main.postDelayed(ownershipCheck, 3000)
        }
    }

    override fun onPause() {
        resumed = false
        ++ownershipGeneration
        confirmationPending = false
        DpxBridge.removeSnapshotListener(dpxListener)
        main.removeCallbacks(ownershipCheck)
        super.onPause()
    }

    override fun onDestroy() {
        DpxBridge.removeSnapshotListener(dpxListener)
        displays?.unregisterDisplayListener(this)
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        checkOwnership()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.densityDpi != 0 && newConfig.densityDpi != mAppliedDensityDpi) {
            recreate()
            return
        }
        refreshHeader()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!onTarget()) return super.onKeyDown(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && mQuery.isNotEmpty()) {
            mQuery = ""
            applyFilter("")
            return true
        }
        val isSlash = keyCode == KeyEvent.KEYCODE_SLASH
        val isCtrlF = keyCode == KeyEvent.KEYCODE_F && event?.isCtrlPressed == true
        val ch = event?.unicodeChar ?: 0
        if (isSlash || isCtrlF) {
            runCatching { searchFocusRequester?.requestFocus() }
            return true
        }
        if (ch >= 0x20 && !Character.isISOControl(ch) && ch < 0xE000) {
            mQuery += ch.toChar()
            applyFilter(mQuery)
            runCatching { searchFocusRequester?.requestFocus() }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Uses Activity.startActivityForResult with launchDisplayId bundle")
    override fun onActivityResult(req: Int, result: Int, data: Intent?) {
        super.onActivityResult(req, result, data)
        if (req != PICK_WALLPAPER || result != RESULT_OK || data?.data == null) return
        val uri = data.data ?: return
        if ("content" != uri.scheme) return
        pendingWallpaper = uri
        checkOwnership()
    }

    private fun saveWallpaper(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            Toast.makeText(this, "无法保存此图片的读取权限", Toast.LENGTH_SHORT).show()
            return
        }
        val sp = getSharedPreferences("desktop", MODE_PRIVATE)
        val prior = sp.getString(WALL_URI, "") ?: ""
        sp.edit().putString(WALL_MODE, "uri").putString(WALL_URI, uri.toString()).apply()
        if (prior.isNotEmpty() && prior != uri.toString()) {
            runCatching {
                contentResolver.releasePersistableUriPermission(Uri.parse(prior), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private fun loadWallpaper() {
        val gen = ++wallpaperGeneration
        val sp = getSharedPreferences("desktop", MODE_PRIVATE)
        val mode = sp.getString(WALL_MODE, "") ?: ""
        val raw = sp.getString(WALL_URI, "") ?: ""
        Thread({
            var image: Drawable? = null
            if ("synced" == mode || (mode.isEmpty() && raw.isEmpty())) {
                val synced = File(cacheDir, "synced_wallpaper.jpg")
                if (synced.isFile && synced.length() > 0) {
                    val bmp = BitmapFactory.decodeFile(synced.path)
                    if (bmp != null) image = BitmapDrawable(resources, bmp)
                }
            }
            if (image == null && "builtin" != mode && raw.isNotEmpty()) {
                try {
                    val src = ImageDecoder.createSource(contentResolver, Uri.parse(raw))
                    val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        val w = info.size.width
                        val h = info.size.height
                        val scale = minOf(1f, 1920f / maxOf(w, h))
                        decoder.setTargetSize(maxOf(1, (w * scale).roundToInt()), maxOf(1, (h * scale).roundToInt()))
                    }
                    image = BitmapDrawable(resources, bmp)
                } catch (_: IOException) {
                } catch (_: RuntimeException) {
                }
            }
            if (image == null) {
                runCatching {
                    image = WallpaperManager.getInstance(this).getBuiltInDrawable(960, 540, true, 0.5f, 0.5f)
                }
            }
            val bmp = drawableToImageBitmap(image, 512)
            main.post {
                if (gen == wallpaperGeneration && !isFinishing && !isDestroyed) {
                    wallpaperBitmap = bmp
                }
            }
        }, "DesktopWallpaper").start()
    }

    private fun refreshHeader() {
        val dpi = resources.configuration.densityDpi
        val dpxReadout = DpxProtocol.formatDisplayReadout(DpxBridge.cachedSnapshot(), dpi)
        if (dpxReadout != null) {
            headerReadout = dpxReadout
            return
        }
        val d = display
        if (d != null) {
            val mode = d.mode
            headerReadout = "${mode.physicalWidth}×${mode.physicalHeight} · ${dpi}dpi · ${d.refreshRate.roundToInt()}Hz"
        }
    }

    private fun loadAppsAsync() {
        val gen = ++loadGeneration
        Thread({
            val loaded = AppSearchHelper.loadLauncherApps(this)
            val built = loaded.map { e ->
                DesktopAppItem(e, drawableToImageBitmap(e.icon, 112), AppModeStore.getMode(this, e.pkg))
            }
            runOnUiThread {
                if (gen != loadGeneration || isFinishing || isDestroyed) return@runOnUiThread
                allApps = built
                applyFilter(mQuery)
            }
        }, "DesktopApps").start()
    }

    private fun applyFilter(raw: String) {
        val q = raw.trim().lowercase(Locale.ROOT)
        val refreshed = allApps.map { it.copy(mode = AppModeStore.getMode(this, it.entry.pkg)) }
        allApps = refreshed
        filteredApps = if (q.isEmpty()) refreshed else refreshed.filter { it.entry.searchBlob.contains(q) }
    }

    private fun refreshAppModes() {
        applyFilter(mQuery)
    }

    private fun launchApp(entry: AppSearchHelper.AppEntry, overrideMode: Int) {
        if (!onTarget()) return
        if (overrideMode < 0) {
            val emptySlot = DockService.getEmptySplitSlotStatic()
            if (emptySlot == 0 || emptySlot == 1) {
                DockService.assignSplitFromUi(this, emptySlot, entry.component)
                return
            }
        }
        if (!launchApp(this, display, entry.component, overrideMode)) {
            Toast.makeText(this, "无法在外屏打开该应用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppInfo(pkg: String) {
        if (!onTarget() || pkg.isEmpty()) return
        try {
            val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i, ActivityOptions.makeBasic().setLaunchDisplayId(target).toBundle())
        } catch (_: RuntimeException) {
            Toast.makeText(this, "无法打开应用详情", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onTarget(): Boolean {
        val d = display
        return target > 0 && d != null && d.displayId == target && valid(this, d)
    }

    override fun onDisplayAdded(id: Int) {}
    override fun onDisplayChanged(id: Int) {
        if (id == target) {
            checkOwnership()
            refreshHeader()
            DpxBridge.refreshSnapshotIfStale(2500L)
        }
    }

    override fun onDisplayRemoved(id: Int) {
        if (id == target) finish()
    }

    // ==================== COMPOSE MIUIX UI ====================

    @Composable
    private fun DesktopScreen() {
        val focusManager = LocalFocusManager.current
        val requester = remember { FocusRequester() }
        searchFocusRequester = requester

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF0B1120), Color(0xFF16213E), Color(0xFF0F172A)),
                    ),
                ),
        ) {
            wallpaperBitmap?.let { bmp ->
                Image(
                    bitmap = bmp,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .scale(1.08f)
                        .blur(24.dp),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0x480A101D), Color(0x5E0B1120), Color(0x78070B14)),
                        ),
                    ),
            )

            if (ownershipVisible) {
                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = Color.Transparent,
                ) { _ ->
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val compact = maxWidth < 660.dp || isInMultiWindowMode
                        val dpW = maxWidth.value - if (compact) 24f else 52f
                        val cols = if (compact) {
                            (dpW / 108f).roundToInt().coerceIn(3, 8)
                        } else {
                            (dpW / 165f).roundToInt().coerceIn(5, 14)
                        }

                        var visible by remember(resumeAnimPulse) { mutableStateOf(false) }
                        LaunchedEffect(resumeAnimPulse) { visible = true }

                        AnimatedVisibility(
                            visible = visible,
                            enter = fadeIn() + scaleIn(initialScale = 0.97f),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(
                                        start = if (compact) 12.dp else 26.dp,
                                        end = if (compact) 12.dp else 26.dp,
                                        top = if (compact) 10.dp else 14.dp,
                                        bottom = if (compact) 58.dp else 62.dp,
                                    ),
                            ) {
                                // Top Miuix glass header
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = if (compact) "NativeDesk" else "NativeDesk 扩展桌面",
                                        color = Color.White,
                                        fontSize = if (compact) 13.5.sp else 15.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        style = TextStyle(
                                            shadow = Shadow(Color(0xAA000000), blurRadius = 8f),
                                        ),
                                    )

                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(38.dp)
                                            .clip(RoundedCornerShape(19.dp))
                                            .background(Color(0x78161922))
                                            .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(19.dp))
                                            .padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = MiuixIcons.Search,
                                            contentDescription = null,
                                            tint = Color(0xFFCBD5E1),
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier.weight(1f),
                                            contentAlignment = Alignment.CenterStart,
                                        ) {
                                            if (mQuery.isEmpty()) {
                                                Text(
                                                    text = if (compact) "搜索应用..." else "搜索应用 / 拼音首字母 / 包名 (回车启动 · 长按或右键改规则)",
                                                    color = Color(0xFFAAB8CC),
                                                    fontSize = 12.5.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            BasicTextField(
                                                value = mQuery,
                                                onValueChange = {
                                                    mQuery = it
                                                    applyFilter(it)
                                                },
                                                singleLine = true,
                                                textStyle = TextStyle(color = Color.White, fontSize = 12.5.sp),
                                                cursorBrush = SolidColor(Color(0xFF0D84FF)),
                                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                                keyboardActions = KeyboardActions(
                                                    onGo = {
                                                        filteredApps.firstOrNull()?.let { launchApp(it.entry, -1) }
                                                    },
                                                ),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .focusRequester(requester),
                                            )
                                        }
                                        if (mQuery.isNotEmpty()) {
                                            Text(
                                                text = "清空",
                                                color = Color(0xFFCBD5E1),
                                                fontSize = 11.5.sp,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .clickable {
                                                        mQuery = ""
                                                        applyFilter("")
                                                        focusManager.clearFocus()
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }

                                    if (!compact) {
                                        HeaderGlassPill("应用规则", MiuixIcons.Tune) {
                                            showAllRulesDialog = true
                                        }
                                        HeaderGlassPill("选择壁纸", MiuixIcons.ImageIcon) {
                                            showWallpaperDialog = true
                                        }
                                        if (headerReadout.isNotEmpty()) {
                                            Box(
                                                modifier = Modifier
                                                    .height(38.dp)
                                                    .clip(RoundedCornerShape(19.dp))
                                                    .background(Color(0x55121A2A))
                                                    .border(1.dp, Color(0x3AFFFFFF), RoundedCornerShape(19.dp))
                                                    .padding(horizontal = 13.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = headerReadout,
                                                    color = Color(0xFFE0F2FE),
                                                    fontSize = 11.5.sp,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }

                                Spacer(Modifier.height(10.dp))

                                if (mQuery.isNotEmpty() && filteredApps.isEmpty()) {
                                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = "未找到匹配的应用，可尝试输入中文、拼音首字母或英文包名",
                                            color = Color(0xFFE2E8F0),
                                            fontSize = 14.sp,
                                            style = TextStyle(shadow = Shadow(Color(0xCC000000), blurRadius = 6f)),
                                        )
                                    }
                                } else {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(cols),
                                        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp),
                                        modifier = Modifier.weight(1f).fillMaxWidth(),
                                    ) {
                                        items(filteredApps, key = { it.entry.component.flattenToString() }) { item ->
                                            DesktopAppCard(
                                                item = item,
                                                compact = compact,
                                                onLaunch = { launchApp(item.entry, -1) },
                                                onOpenMenu = { activeAppDialog = item },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    DesktopDialogsHost()
                }
            }
        }
    }

    @Composable
    private fun HeaderGlassPill(text: String, icon: ImageVector, onClick: () -> Unit) {
        Row(
            modifier = Modifier
                .height(38.dp)
                .clip(RoundedCornerShape(19.dp))
                .background(Color(0x66161922))
                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(19.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = Color(0xFFE2E8F0), modifier = Modifier.size(13.dp))
            Text(text = text, color = Color(0xFFE2E8F0), fontSize = 11.5.sp, maxLines = 1)
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun DesktopAppCard(
        item: DesktopAppItem,
        compact: Boolean,
        onLaunch: () -> Unit,
        onOpenMenu: () -> Unit,
    ) {
        val interaction = remember { MutableInteractionSource() }
        val hovered by interaction.collectIsHoveredAsState()
        val pressed by interaction.collectIsPressedAsState()
        val highlightAlpha = when {
            pressed -> 0.28f
            hovered -> 0.20f
            else -> 0f
        }
        val iconSize = if (compact) 40.dp else 54.dp

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = highlightAlpha))
                .hoverable(interaction)
                .pointerInput(item.entry.component.flattenToString()) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                onOpenMenu()
                            }
                        }
                    }
                }
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onLaunch,
                    onLongClick = onOpenMenu,
                )
                .padding(horizontal = if (compact) 4.dp else 6.dp, vertical = if (compact) 5.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (item.icon != null) {
                Image(
                    bitmap = item.icon,
                    contentDescription = item.entry.label,
                    modifier = Modifier.size(iconSize),
                )
            } else {
                Spacer(Modifier.size(iconSize))
            }
            Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
            Text(
                text = item.entry.label,
                color = Color.White,
                fontSize = if (compact) 10.5.sp else 11.5.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(shadow = Shadow(Color(0xE6000000), blurRadius = 8f)),
            )
            if (item.mode > 0) {
                Spacer(Modifier.height(3.dp))
                val badgeBg = when (item.mode) {
                    AppModeStore.MODE_LAND_FULL -> Color(0xCC0284C7)
                    AppModeStore.MODE_PORT_COMPAT -> Color(0xCCD97706)
                    else -> Color(0xCC7C3AED)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = AppModeStore.badge(item.mode),
                        color = Color.White,
                        fontSize = if (compact) 8.5.sp else 9.5.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }

    @Composable
    private fun DesktopDialogsHost() {
        // 1. Single App Context / Mode Dialog
        val appItem = activeAppDialog
        OverlayDialog(
            show = appItem != null,
            title = appItem?.entry?.label,
            summary = appItem?.entry?.pkg,
            largeScreen = true,
            maxWidth = 420.dp,
            onDismissRequest = { activeAppDialog = null },
        ) {
            if (appItem != null) {
                val e = appItem.entry
                val curMode = AppModeStore.getMode(this@DesktopActivity, e.pkg)
                val port = resources.displayMetrics.heightPixels > resources.displayMetrics.widthPixels

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    BasicComponent(
                        title = "在外屏打开（${AppModeStore.label(curMode)}）",
                        onClick = {
                            activeAppDialog = null
                            launchApp(e, -1)
                        },
                    )
                    BasicComponent(
                        title = if (port) "分屏：放入上屏" else "分屏：放入左屏",
                        onClick = {
                            activeAppDialog = null
                            DockService.assignSplitFromUi(this@DesktopActivity, 0, e.component)
                        },
                    )
                    BasicComponent(
                        title = if (port) "分屏：放入下屏" else "分屏：放入右屏",
                        onClick = {
                            activeAppDialog = null
                            DockService.assignSplitFromUi(this@DesktopActivity, 1, e.component)
                        },
                    )
                    listOf(
                        AppModeStore.MODE_DEFAULT to "默认规则：跟随系统默认",
                        AppModeStore.MODE_LAND_FULL to "默认规则：强制横屏全屏（短剧/视频）",
                        AppModeStore.MODE_PORT_COMPAT to "默认规则：竖屏居中兼容（固定竖屏 App）",
                        AppModeStore.MODE_FREEFORM to "默认规则：始终自由小窗",
                    ).forEach { (mode, title) ->
                        RadioButtonPreference(
                            title = title,
                            selected = mode == curMode,
                            onClick = {
                                AppModeStore.setMode(this@DesktopActivity, e.pkg, mode)
                                refreshAppModes()
                                activeAppDialog = null
                                Toast.makeText(
                                    this@DesktopActivity,
                                    "${e.label} 已设为【${AppModeStore.label(mode)}】",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        )
                    }
                    BasicComponent(
                        title = "查看应用信息",
                        onClick = {
                            activeAppDialog = null
                            openAppInfo(e.pkg)
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    MiuixFullButton(
                        text = "取消",
                        onClick = { activeAppDialog = null },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 2. All App Rules Dialog
        OverlayDialog(
            show = showAllRulesDialog,
            title = "分应用窗口规则",
            summary = "长按或右键桌面图标也可设置",
            largeScreen = true,
            maxWidth = 460.dp,
            onDismissRequest = { showAllRulesDialog = false },
        ) {
            val sorted = remember(allApps, showAllRulesDialog) {
                allApps.sortedWith { a, b ->
                    val ma = if (AppModeStore.getMode(this@DesktopActivity, a.entry.pkg) > 0) 0 else 1
                    val mb = if (AppModeStore.getMode(this@DesktopActivity, b.entry.pkg) > 0) 0 else 1
                    if (ma != mb) ma.compareTo(mb) else a.entry.label.compareTo(b.entry.label, ignoreCase = true)
                }
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                MiuixFullButton(
                    text = "全部恢复【跟随系统默认】",
                    onClick = {
                        AppModeStore.resetAll(this@DesktopActivity)
                        refreshAppModes()
                        showAllRulesDialog = false
                        Toast.makeText(this@DesktopActivity, "已清除全部自定义窗口规则", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                ) {
                    items(sorted, key = { it.entry.component.flattenToString() }) { item ->
                        val mode = AppModeStore.getMode(this@DesktopActivity, item.entry.pkg)
                        BasicComponent(
                            title = item.entry.label,
                            summary = "${item.entry.pkg}  [${AppModeStore.label(mode)}]",
                            onClick = {
                                showAllRulesDialog = false
                                activeAppDialog = item
                            },
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                MiuixFullButton(
                    text = "关闭",
                    onClick = { showAllRulesDialog = false },
                    primary = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 3. Wallpaper Picker Dialog
        OverlayDialog(
            show = showWallpaperDialog,
            title = "外屏壁纸设置",
            largeScreen = true,
            maxWidth = 380.dp,
            onDismissRequest = { showWallpaperDialog = false },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = "同步手机当前壁纸",
                    onClick = {
                        showWallpaperDialog = false
                        SystemBridgeClient.getWallpaper(this@DesktopActivity, true) { jpeg ->
                            if (jpeg == null || jpeg.isEmpty()) {
                                Toast.makeText(this@DesktopActivity, "未能同步手机壁纸，请确认系统界面模块已重启", Toast.LENGTH_SHORT).show()
                                return@getWallpaper
                            }
                            Thread({
                                try {
                                    FileOutputStream(File(cacheDir, "synced_wallpaper.jpg")).use { out ->
                                        out.write(jpeg)
                                    }
                                    getSharedPreferences("desktop", MODE_PRIVATE).edit()
                                        .putString(WALL_MODE, "synced").apply()
                                    main.post {
                                        loadWallpaper()
                                        Toast.makeText(this@DesktopActivity, "已同步手机当前壁纸", Toast.LENGTH_SHORT).show()
                                    }
                                } catch (_: IOException) {
                                }
                            }, "SaveSyncedWallpaper").start()
                        }
                    },
                )
                BasicComponent(
                    title = "从相册选择图片",
                    onClick = {
                        showWallpaperDialog = false
                        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("image/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        try {
                            @Suppress("DEPRECATION")
                            startActivityForResult(pick, PICK_WALLPAPER, ActivityOptions.makeBasic().setLaunchDisplayId(target).toBundle())
                        } catch (_: RuntimeException) {
                            Toast.makeText(this@DesktopActivity, "无法打开图片选择器", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                BasicComponent(
                    title = "恢复系统默认壁纸",
                    onClick = {
                        showWallpaperDialog = false
                        getSharedPreferences("desktop", MODE_PRIVATE).edit()
                            .putString(WALL_MODE, "builtin").remove(WALL_URI).apply()
                        loadWallpaper()
                    },
                )
                Spacer(Modifier.height(10.dp))
                MiuixFullButton(
                    text = "取消",
                    onClick = { showWallpaperDialog = false },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
