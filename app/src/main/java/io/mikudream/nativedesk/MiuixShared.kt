package io.mikudream.nativedesk

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

private const val DPX_TAB_ALL = -1

@Composable
fun NativeDeskMiuixTheme(
    uiThemeMode: Int,
    content: @Composable () -> Unit,
) {
    val schemeMode = when (uiThemeMode) {
        1 -> ColorSchemeMode.Light
        2 -> ColorSchemeMode.Dark
        else -> ColorSchemeMode.System
    }
    val controller = remember(schemeMode) { ThemeController(colorSchemeMode = schemeMode) }
    MiuixTheme(controller = controller, content = content)
}

fun drawableToImageBitmap(drawable: Drawable?, sizePx: Int = 96): ImageBitmap? {
    if (drawable == null) return null
    if (drawable is BitmapDrawable) {
        val bmp = drawable.bitmap
        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            return bmp.asImageBitmap()
        }
    }
    val w = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(sizePx * 2) ?: sizePx
    val h = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(sizePx * 2) ?: sizePx
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bitmap.asImageBitmap()
}

@Composable
fun MiuixStatusBadge(
    text: String,
    bgColor: Color,
    fgColor: Color = Color.White,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(bgColor)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fgColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MiuixFullButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    danger: Boolean = false,
    accentColor: Color? = null,
) {
    val colors = when {
        accentColor != null -> ButtonDefaults.buttonColors(
            color = accentColor,
            contentColor = Color.White,
        )
        danger -> ButtonDefaults.buttonColors(
            color = Color(0x22FF453A),
            contentColor = Color(0xFFFF453A),
        )
        primary -> ButtonDefaults.buttonColorsPrimary()
        else -> ButtonDefaults.buttonColors()
    }
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        cornerRadius = 14.dp,
        minHeight = 44.dp,
        colors = colors,
        insideMargin = PaddingValues(horizontal = 10.dp, vertical = 11.dp),
    ) {
        Text(
            text = text,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MiuixSegmentedBar(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    TabRowWithContour(
        tabs = tabs,
        selectedTabIndex = selectedIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0)),
        onTabSelected = onSelect,
        maxWidth = 220.dp,
        colors = TabRowDefaults.tabRowColors(
            backgroundColor = MiuixTheme.colorScheme.secondaryContainer,
            selectedBackgroundColor = MiuixTheme.colorScheme.primary,
            contentColor = MiuixTheme.colorScheme.onSecondaryContainer,
            selectedContentColor = MiuixTheme.colorScheme.onPrimary,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
internal fun MiuixDpxModePicker(
    snapshot: DpxProtocol.Snapshot,
    columns: Int,
    modifier: Modifier = Modifier,
    onSelect: (DpxProtocol.ModeItem) -> Unit,
) {
    val sections = remember(snapshot) { DpxProtocol.groupModesByBitDepth(snapshot.modes) }
    if (sections.isEmpty()) {
        Text(
            text = if (snapshot.connected) "未读取到 EDID 模式列表" else "无外屏模式数据",
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            fontSize = 13.sp,
            modifier = modifier.padding(vertical = 8.dp),
        )
        return
    }

    val defaultBpp = remember(sections, snapshot.currentBpp) {
        sections.firstOrNull { it.hasCurrent || (snapshot.currentBpp > 0 && it.bpp == snapshot.currentBpp) }?.bpp
            ?: sections.first().bpp
    }
    var userPickedTab by remember { mutableStateOf(false) }
    var selectedBpp by remember(defaultBpp) { mutableIntStateOf(defaultBpp) }
    if (userPickedTab && selectedBpp != DPX_TAB_ALL && sections.none { it.bpp == selectedBpp }) {
        selectedBpp = defaultBpp
    }
    val expandedLegacy = remember { mutableStateMapOf<Int, Boolean>() }

    Column(modifier = modifier.fillMaxWidth()) {
        val tabBppValues = remember(sections) {
            buildList {
                sections.forEach { add(it.bpp) }
                if (sections.size > 1) add(DPX_TAB_ALL)
            }
        }
        val tabLabels = remember(sections, columns) {
            buildList {
                sections.forEach { sec ->
                    val dot = if (sec.hasCurrent) "● " else ""
                    if (columns <= 3) {
                        add("${dot}${sec.bitDepth()}-bit")
                    } else {
                        add("${dot}${sec.bitDepth()}-bit (${sec.bpp}bpp)")
                    }
                }
                if (sections.size > 1) add(if (columns <= 3) "全部" else "全部位深")
            }
        }
        val activeTabIdx = tabBppValues.indexOf(selectedBpp).coerceAtLeast(0)
        MiuixSegmentedBar(
            tabs = tabLabels,
            selectedIndex = activeTabIdx,
            onSelect = { idx ->
                userPickedTab = true
                selectedBpp = tabBppValues.getOrElse(idx) { defaultBpp }
            },
        )

        Spacer(Modifier.height(10.dp))

        val visibleSections = sections.filter { selectedBpp == DPX_TAB_ALL || it.bpp == selectedBpp }
        visibleSections.forEachIndexed { idx, sec ->
            if (idx > 0) Spacer(Modifier.height(10.dp))

            val capMhz = DpxProtocol.budgetMhzForBpp(snapshot, sec.bpp)
            val metaText = buildString {
                if (capMhz > 0) append("上限 ").append(capMhz).append(" MHz · ")
                append(sec.usableCount).append('/').append(sec.totalCount).append(" 可用")
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiuixStatusBadge(
                    text = "${sec.bitDepth()}-bit",
                    bgColor = if (sec.bitDepth() == 10) Color(0xFF9333EA) else MiuixTheme.colorScheme.primary,
                )
                Text(
                    text = "${sec.bpp}bpp 色彩深度",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 7.dp),
                )
                Text(
                    text = metaText,
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            Spacer(Modifier.height(4.dp))

            val isLegacyExpanded = expandedLegacy[sec.bpp] == true
            val groupsToShow = if (isLegacyExpanded) sec.primaryGroups + sec.legacyGroups else sec.primaryGroups
            groupsToShow.forEach { group ->
                DpxResolutionGroupCard(
                    group = group,
                    columns = columns,
                    onSelect = onSelect,
                )
                Spacer(Modifier.height(8.dp))
            }

            if (sec.legacyGroups.isNotEmpty()) {
                TextButton(
                    text = if (isLegacyExpanded) "收起低分辨率" else "展开其余 ${sec.legacyGroups.size} 组低分辨率（<720p）",
                    onClick = { expandedLegacy[sec.bpp] = !isLegacyExpanded },
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                )
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun DpxResolutionGroupCard(
    group: DpxProtocol.ResolutionGroup,
    columns: Int,
    onSelect: (DpxProtocol.ModeItem) -> Unit,
) {
    val cardColors = if (group.hasCurrent) {
        CardDefaults.defaultColors(
            color = MiuixTheme.colorScheme.primary.copy(alpha = 0.09f),
            contentColor = MiuixTheme.colorScheme.onSurface,
        )
    } else {
        CardDefaults.defaultColors(
            color = MiuixTheme.colorScheme.surfaceContainer,
            contentColor = MiuixTheme.colorScheme.onSurface,
        )
    }
    val borderColor = if (group.hasCurrent) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        MiuixTheme.colorScheme.outline.copy(alpha = 0.45f)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, borderColor, RoundedCornerShape(CardDefaults.CornerRadius)),
        colors = cardColors,
        insideMargin = PaddingValues(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = group.resolutionLabel(),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            val tag = group.tag()
            if (tag.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .padding(start = 7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MiuixTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = tag,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = if (group.hasCurrent) "当前输出" else "${group.modes.size} 档刷新率",
                fontSize = 11.sp,
                fontWeight = if (group.hasCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = if (group.hasCurrent) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        Spacer(Modifier.height(8.dp))

        val cols = columns.coerceAtLeast(2)
        val rows = group.modes.chunked(cols)
        rows.forEachIndexed { rIdx, rowModes ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (c in 0 until cols) {
                    val mode = rowModes.getOrNull(c)
                    if (mode != null) {
                        DpxRateChip(
                            mode = mode,
                            modifier = Modifier.weight(1f),
                            onClick = { onSelect(mode) },
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
            if (rIdx < rows.lastIndex) Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun DpxRateChip(
    mode: DpxProtocol.ModeItem,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val bgColor = when {
        mode.isCurrent -> MiuixTheme.colorScheme.primary
        mode.inBudget -> MiuixTheme.colorScheme.secondaryContainer
        else -> MiuixTheme.colorScheme.surfaceContainerHighest
    }
    val hzColor = when {
        mode.isCurrent -> MiuixTheme.colorScheme.onPrimary
        mode.inBudget -> MiuixTheme.colorScheme.onSecondaryContainer
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val metaColor = when {
        mode.isCurrent -> MiuixTheme.colorScheme.onPrimary.copy(alpha = 0.88f)
        !mode.inBudget -> Color(0xFFFF453A)
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    val metaText = when {
        mode.isCurrent -> "● 当前"
        !mode.inBudget -> "超预算"
        mode.pclkKhz > 0 -> "${(mode.pclkKhz / 1000f).roundToInt()} MHz"
        else -> "可切换"
    }

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 46.dp)
            .alpha(if (mode.inBudget || mode.isCurrent) 1f else 0.55f)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(
                width = 1.dp,
                color = if (mode.isCurrent) Color.Transparent else MiuixTheme.colorScheme.outline.copy(alpha = 0.35f),
                shape = RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "${mode.hz}Hz",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = hzColor,
            maxLines = 1,
        )
        Text(
            text = metaText,
            fontSize = 9.5.sp,
            fontWeight = if (mode.isCurrent) FontWeight.SemiBold else FontWeight.Normal,
            color = metaColor,
            maxLines = 1,
        )
    }
}
