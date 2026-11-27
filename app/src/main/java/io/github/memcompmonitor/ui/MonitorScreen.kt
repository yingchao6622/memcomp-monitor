package io.github.memcompmonitor.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.memcompmonitor.DEBUG_FIELDS
import io.github.memcompmonitor.HISTORY_MAX
import io.github.memcompmonitor.HistoryPoint
import io.github.memcompmonitor.MEMINFO_FIELDS
import io.github.memcompmonitor.VMSTAT_FIELDS
import io.github.memcompmonitor.MonitorViewModel
import io.github.memcompmonitor.PAGE_SIZE
import io.github.memcompmonitor.Snapshot
import io.github.memcompmonitor.Status
import io.github.memcompmonitor.UiState
import io.github.memcompmonitor.formatBytes
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonitorScreen(vm: MonitorViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("memcomp 监视器") },
                actions = { StatusChip(state.status); Spacer(Modifier.width(12.dp)) },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val snap = state.snapshot
            banner(state)?.let { msg -> item { Banner(msg) } }
            item { OverviewCard(snap) }
            item { ChartCard(state, onInterval = vm::setInterval) }
            item { MemoryCard(snap) }
            item { PagingCard(snap, state.vmRates) }
            item { KcompressdCard(snap) }
            item { DebugCard(snap) }
            item { RawCard(snap) }
            item {
                Text(
                    "数据来自 /sys/kernel/mm/memcomp。原始数据和压缩后两项包含已写回 swap 的条目，" +
                        "不等于当前占用的 RAM；约节省 = 原始数据 − 内存占用（zsmalloc 池），仅作参考。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

private fun banner(state: UiState): String? = when (state.status) {
    Status.NO_ROOT -> "没有拿到 root 权限。请在 KernelSU / Magisk / APatch 中给本应用授予超级用户权限，然后重新打开。"
    Status.MISSING -> "没有找到 /sys/kernel/mm/memcomp。当前内核可能没有启用 CONFIG_MEMCOMP，或者 memcomp 初始化失败（可在 dmesg 中搜索 \"memcomp:\"）。"
    Status.ERROR -> "读取失败：" + (state.error ?: "未知错误")
    else -> null
}

@Composable
private fun StatusChip(status: Status) {
    val (text, dot) = when (status) {
        Status.CONNECTING -> "连接中" to MaterialTheme.colorScheme.outline
        Status.LIVE -> "实时" to Color(0xFF2E9E58)
        Status.NO_ROOT -> "无 root" to MaterialTheme.colorScheme.error
        Status.MISSING -> "未检测到" to MaterialTheme.colorScheme.error
        Status.ERROR -> "出错" to MaterialTheme.colorScheme.error
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.Transparent,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Banner(msg: String) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Text(msg, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun OverviewCard(snap: Snapshot?) {
    val cs = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = cs.primaryContainer, contentColor = cs.onPrimaryContainer),
    ) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("压缩概览", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Surface(shape = RoundedCornerShape(8.dp), color = cs.primary, contentColor = cs.onPrimary) {
                    Text(
                        snap?.compressor ?: "–",
                        Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            val divider = cs.onPrimaryContainer.copy(alpha = 0.12f)
            OverviewRow("原始数据大小", formatBytes(snap?.logical), divider, first = true)
            OverviewRow("压缩后大小", formatBytes(snap?.compressed), divider)
            OverviewRow("压缩比", snap?.ratio?.let { String.format(Locale.US, "%.2f : 1", it) } ?: "–", divider)
            OverviewRow("内存占用", formatBytes(snap?.pool), divider)
            Spacer(Modifier.height(4.dp))
            Text(
                "约节省 " + formatBytes(snap?.saved) +
                    (snap?.effectiveRatio?.let { String.format(Locale.US, "（按内存占用算 %.2f : 1）", it) } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onPrimaryContainer.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun OverviewRow(name: String, value: String, divider: Color, first: Boolean = false) {
    if (!first) HorizontalDivider(color = divider)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp)) { content() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChartCard(state: UiState, onInterval: (Long) -> Unit) {
    val options = listOf(1000L to "1s", 2000L to "2s", 5000L to "5s")
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("实时曲线", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            SingleChoiceSegmentedButtonRow {
                options.forEachIndexed { i, (ms, label) ->
                    SegmentedButton(
                        selected = state.intervalMs == ms,
                        onClick = { onInterval(ms) },
                        shape = SegmentedButtonDefaults.itemShape(i, options.size),
                        icon = {},
                    ) { Text(label) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HistoryChart(state.history, Modifier.fillMaxWidth().height(180.dp))
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Legend(MaterialTheme.colorScheme.primary, "原始数据")
            Legend(MaterialTheme.colorScheme.tertiary, "内存占用")
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(color, RoundedCornerShape(3.dp)))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun HistoryChart(history: List<HistoryPoint>, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val cs = MaterialTheme.colorScheme
    val labelStyle = TextStyle(fontSize = 10.sp, color = cs.onSurfaceVariant)
    val grid = cs.outlineVariant.copy(alpha = 0.6f)
    val lineA = cs.primary
    val lineB = cs.tertiary
    Canvas(modifier) {
        val padLeft = 44.dp.toPx()
        val chartH = size.height - 4.dp.toPx()
        val maxV = (history.maxOfOrNull { maxOf(it.logical, it.pool) } ?: 0L).toFloat() * 1.1f
        val top = if (maxV > 0f) maxV else 1f
        for (i in 0..3) {
            val y = chartH - chartH * i / 3f
            drawLine(grid, Offset(padLeft, y), Offset(size.width, y), strokeWidth = 1f)
            val label = formatBytes((top * i / 3f).toLong()).replace(" ", "")
            val layout = measurer.measure(label, labelStyle)
            drawText(layout, topLeft = Offset(0f, (y - layout.size.height).coerceAtLeast(0f)))
        }
        if (history.size < 2) return@Canvas
        val offset = HISTORY_MAX - history.size
        fun x(i: Int) = padLeft + (size.width - padLeft) * (i + offset) / (HISTORY_MAX - 1).toFloat()
        fun y(v: Long) = chartH - chartH * v / top
        fun series(color: Color, pick: (HistoryPoint) -> Long) {
            val line = Path()
            history.forEachIndexed { i, p ->
                if (i == 0) line.moveTo(x(i), y(pick(p))) else line.lineTo(x(i), y(pick(p)))
            }
            val fill = Path().apply {
                addPath(line)
                lineTo(x(history.size - 1), chartH)
                lineTo(x(0), chartH)
                close()
            }
            drawPath(fill, color.copy(alpha = 0.12f))
            drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        series(lineA) { it.logical }
        series(lineB) { it.pool }
    }
}

@Composable
private fun MemoryCard(snap: Snapshot?) {
    val cs = MaterialTheme.colorScheme
    val total = snap?.memTotal
    val avail = snap?.memAvailable
    val pool = snap?.pool
    SectionCard {
        Text("内存", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        val poolFrac = if (total != null && total > 0 && pool != null) (pool.toFloat() / total).coerceIn(0f, 1f) else 0f
        val usedFrac = if (total != null && total > 0 && avail != null)
            ((total - avail - (pool ?: 0)).toFloat() / total).coerceIn(0f, 1f - poolFrac) else 0f
        val p by animateFloatAsState(poolFrac, tween(600), label = "pool")
        val u by animateFloatAsState(usedFrac, tween(600), label = "used")
        Canvas(Modifier.fillMaxWidth().height(12.dp)) {
            val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
            drawRoundRect(cs.surfaceContainerHighest, cornerRadius = r)
            drawRoundRect(cs.tertiary, size = Size(size.width * (p + u), size.height), cornerRadius = r)
            drawRoundRect(cs.primary, size = Size(size.width * p, size.height), cornerRadius = r)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Legend(cs.primary, "memcomp 池")
            Legend(cs.tertiary, "其他已用")
        }
        Spacer(Modifier.height(4.dp))
        val mem = snap?.memInfo.orEmpty()
        val shown = MEMINFO_FIELDS.filter { it.key in mem }
        if (shown.isEmpty()) {
            InfoRow("总内存", formatBytes(total), first = true)
            InfoRow("可用内存", formatBytes(avail))
        } else {
            shown.forEachIndexed { i, f -> InfoRow(f.label, formatBytes(mem[f.key]), first = i == 0) }
        }
        InfoRow(
            "memcomp 占总内存",
            if (total != null && total > 0 && pool != null) String.format(Locale.US, "%.1f%%", pool * 100.0 / total) else "–",
        )
        val st = snap?.swapTotal
        val sf = snap?.swapFree
        InfoRow(
            "Swap 已用 / 总量",
            if (st == null) "–" else if (st == 0L) "未配置" else "${formatBytes(st - (sf ?: 0))} / ${formatBytes(st)}",
        )
    }
}

@Composable
private fun InfoRow(name: String, value: String, first: Boolean = false) {
    if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DebugCard(snap: Snapshot?) {
    SectionCard {
        Text("详细计数器", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        if (snap == null || !snap.hasDebug) {
            Text(
                "内核没有开启 CONFIG_MEMCOMP_DEBUG_STATS，只能读到 stat 和 compressor 两项。" +
                    "开启后这里会显示同值页、不可压缩页、写回 swap 等详细数据。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val rows = DEBUG_FIELDS.mapNotNull { f -> snap.debug[f.file]?.get(f.key)?.let { f to it } }
            rows.forEachIndexed { i, (f, v) ->
                val text = when {
                    f.bool -> if (v != 0L) "是" else "否"
                    f.pages -> String.format(Locale.US, "%,d 页 · %s", v, formatBytes(v * PAGE_SIZE))
                    else -> String.format(Locale.US, "%,d", v)
                }
                InfoRow(f.label, text, first = i == 0)
            }
        }
    }
}

@Composable
private fun RawCard(snap: Snapshot?) {
    var open by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().animateContentSize(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.clickable { open = !open }.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("原始输出", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(if (open) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (open) {
                Spacer(Modifier.height(12.dp))
                Text(
                    snap?.raw ?: "（暂无）",
                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PagingCard(snap: Snapshot?, rates: Map<String, Double>) {
    SectionCard {
        Text("换页与内存压力", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        var first = true
        val psiSome = snap?.psiSome
        val psiFull = snap?.psiFull
        if (psiSome != null) {
            InfoRow("内存压力 some（10 秒均值）", String.format(Locale.US, "%.2f%%", psiSome), first = true)
            first = false
        }
        if (psiFull != null) {
            InfoRow("内存压力 full（10 秒均值）", String.format(Locale.US, "%.2f%%", psiFull), first = first)
            first = false
        }
        val vm = snap?.vmstat.orEmpty()
        VMSTAT_FIELDS.filter { it.key in vm }.forEach { f ->
            val total = vm[f.key] ?: 0L
            val rate = rates[f.key]
            val text = String.format(Locale.US, "%,d", total) +
                (rate?.let { String.format(Locale.US, "  (%.0f/s)", it) } ?: "")
            InfoRow(f.label, text, first = first)
            first = false
        }
        if (first) {
            Text(
                "暂无数据",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "数值为开机以来的累计页数或次数，括号里是当前每秒变化量。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** kcompressd：内核把 kswapd 的压缩批次交给这个线程在别的核上做（Sakura 内核 52 号补丁） */
@Composable
private fun KcompressdCard(snap: Snapshot?) {
    SectionCard {
        Text("kcompressd 异步压缩", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        val pid = snap?.kcompressdPid
        InfoRow("线程", if (pid != null) "运行中 · pid $pid" else "没有找到", first = true)
        val asyncOn = snap?.asyncEnabled
        InfoRow(
            "异步压缩开关",
            when (asyncOn) {
                null -> "–"
                "1" -> "开"
                "0" -> "关"
                "unavailable" -> "不可用"
                else -> asyncOn
            },
        )
        snap?.kcompressdTicks?.let {
            InfoRow("累计 CPU 时间", String.format(Locale.US, "%.1f 秒", it / 100.0))
        }
        val ev = snap?.debug?.get("events").orEmpty()
        val batches = ev["async_batches"]
        if (batches != null) {
            fun avgUs(key: String): String {
                val ns = ev[key] ?: return "–"
                return if (batches > 0) String.format(Locale.US, "%.0f µs", ns / 1000.0 / batches) else "–"
            }
            fun maxUs(key: String): String = ev[key]?.let { String.format(Locale.US, "%.0f µs", it / 1000.0) } ?: "–"
            InfoRow("交给它的批次", String.format(Locale.US, "%,d", batches))
            ev["async_compressible_pages"]?.let { InfoRow("其中要压缩的页", String.format(Locale.US, "%,d 页", it)) }
            InfoRow("每批平均排队", avgUs("async_queue_ns"))
            InfoRow("每批平均压缩", avgUs("async_work_ns") + " · 最长 " + maxUs("async_work_max_ns"))
            InfoRow("kswapd 每批平均等待", avgUs("async_wait_ns") + " · 最长 " + maxUs("async_wait_max_ns"))
            ev["async_queue_fail"]?.let { InfoRow("交接失败（退回同步）", String.format(Locale.US, "%,d", it)) }
            ev["async_pool_empty"]?.let { InfoRow("批次用完（退回同步）", String.format(Locale.US, "%,d", it)) }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (pid == null)
                "当前内核没有 kcompressd 线程。Sakura 内核从带 52 号补丁的版本起会有；" +
                    "旧版本的异步压缩跑在 kswapd 同一个核上的工作队列里。"
            else
                "kswapd 填好一批页就交给 kcompressd 在别的核上压缩，自己接着回收下一批。" +
                    "批次数一直在涨说明它在干活；kswapd 等待时间越短，回收越不容易卡。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
