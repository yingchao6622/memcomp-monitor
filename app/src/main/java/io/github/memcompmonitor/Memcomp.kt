package io.github.memcompmonitor

const val MEMCOMP_DIR = "/sys/kernel/mm/memcomp"
const val PAGE_SIZE = 4096L

val READ_SCRIPT = """
d=$MEMCOMP_DIR
if [ ! -d ${'$'}d ]; then echo "##missing"; else
echo "##stat"; cat ${'$'}d/stat
echo "##compressor"; cat ${'$'}d/compressor
for f in events packed_swap_events placement_events admission_events; do
  if [ -r ${'$'}d/${'$'}f ]; then echo "##${'$'}f"; cat ${'$'}d/${'$'}f; fi
done
echo "##ls"; ls ${'$'}d
echo "##async_enabled"; cat ${'$'}d/async_enabled 2>/dev/null
fi
echo "##kcompressd"
p=${'$'}(grep -lx kcompressd /proc/[0-9]*/comm 2>/dev/null | head -n 1)
if [ -n "${'$'}p" ]; then p=${'$'}{p%/comm}; echo "pid ${'$'}{p#/proc/}"; awk '{print "cputicks", ${'$'}14 + ${'$'}15}' ${'$'}p/stat; fi
echo "##meminfo"; cat /proc/meminfo
echo "##vmstat"; grep -E '^(pswpin|pswpout|pgmajfault|pgfault|workingset_refault_anon|workingset_refault_file|pgsteal_kswapd|pgsteal_direct|allocstall_normal|allocstall_movable) ' /proc/vmstat
echo "##psi"; cat /proc/pressure/memory
""".trimIndent()

data class Snapshot(
    val time: Long,
    val present: Boolean,
    val logical: Long?,
    val compressed: Long?,
    val pool: Long?,
    val compressor: String?,
    val memTotal: Long?,
    val memAvailable: Long?,
    val swapTotal: Long?,
    val swapFree: Long?,
    /** /proc/meminfo 全部字段，单位已换成字节 */
    val memInfo: Map<String, Long>,
    /** /proc/vmstat 里与换页相关的累计计数 */
    val vmstat: Map<String, Long>,
    /** /proc/pressure/memory：some/full 的 avg10，单位 % */
    val psiSome: Double?,
    val psiFull: Double?,
    /** 文件名 -> (键 -> 值)，只有开启 CONFIG_MEMCOMP_DEBUG_STATS 时才有 */
    val debug: Map<String, Map<String, Long>>,
    /** /sys/kernel/mm/memcomp/async_enabled：1 / 0 / unavailable */
    val asyncEnabled: String?,
    /** kcompressd 线程的 pid 和累计 CPU 时间（USER_HZ 节拍），没找到线程时为 null */
    val kcompressdPid: Long?,
    val kcompressdTicks: Long?,
    val raw: String,
) {
    val ratio: Double? get() = if (logical != null && compressed != null && compressed > 0) logical.toDouble() / compressed else null
    val effectiveRatio: Double? get() = if (logical != null && pool != null && pool > 0) logical.toDouble() / pool else null
    val saved: Long? get() = if (logical != null && pool != null) logical - pool else null
    val hasDebug: Boolean get() = debug.isNotEmpty()
}

object MemcompParser {
    private val DEBUG_FILES = setOf("events", "packed_swap_events", "placement_events", "admission_events")

    fun parse(text: String, time: Long = System.currentTimeMillis()): Snapshot {
        val sections = LinkedHashMap<String, MutableList<String>>()
        var cur: MutableList<String>? = null
        for (line in text.lineSequence()) {
            if (line.startsWith("##")) {
                cur = mutableListOf<String>().also { sections[line.removePrefix("##").trim()] = it }
            } else if (line.isNotBlank()) {
                cur?.add(line.trim())
            }
        }
        val stat = sections["stat"]?.firstOrNull()?.split(Regex("\\s+"))?.map { it.toLongOrNull() }
        val mem = keyValues(sections["meminfo"])
        val debug = sections.filterKeys { it in DEBUG_FILES }.mapValues { keyValues(it.value) }
        return Snapshot(
            time = time,
            present = "missing" !in sections && "stat" in sections,
            logical = stat?.getOrNull(0),
            compressed = stat?.getOrNull(1),
            pool = stat?.getOrNull(2),
            compressor = sections["compressor"]?.firstOrNull(),
            memTotal = mem["MemTotal"]?.times(1024),
            memAvailable = mem["MemAvailable"]?.times(1024),
            swapTotal = mem["SwapTotal"]?.times(1024),
            swapFree = mem["SwapFree"]?.times(1024),
            memInfo = mem.mapValues { it.value * 1024 },
            vmstat = keyValues(sections["vmstat"]),
            psiSome = psi(sections["psi"], "some"),
            psiFull = psi(sections["psi"], "full"),
            debug = debug,
            asyncEnabled = sections["async_enabled"]?.firstOrNull(),
            kcompressdPid = keyValues(sections["kcompressd"])["pid"],
            kcompressdTicks = keyValues(sections["kcompressd"])["cputicks"],
            raw = text.trim(),
        )
    }

    private fun psi(lines: List<String>?, kind: String): Double? =
        lines?.firstOrNull { it.startsWith(kind) }
            ?.let { Regex("avg10=([0-9.]+)").find(it)?.groupValues?.get(1)?.toDoubleOrNull() }

    /** 解析 "key value" 或 "Key:   value kB" 形式的行 */
    private fun keyValues(lines: List<String>?): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        val re = Regex("^([\\w.()]+):?\\s+(-?\\d+)")
        lines?.forEach { l -> re.find(l)?.let { m -> m.groupValues[2].toLongOrNull()?.let { out[m.groupValues[1]] = it } } }
        return out
    }
}

fun formatBytes(bytes: Long?): String {
    if (bytes == null) return "–"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = kotlin.math.abs(bytes.toDouble())
    var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    val num = when {
        i == 0 || v >= 100 -> String.format(java.util.Locale.US, "%.0f", v)
        v >= 10 -> String.format(java.util.Locale.US, "%.1f", v)
        else -> String.format(java.util.Locale.US, "%.2f", v)
    }
    return (if (bytes < 0) "−" else "") + num + " " + units[i]
}

/** 详细计数器里要展示的条目：文件、键、中文名、是否以页为单位 */
data class DebugField(val file: String, val key: String, val label: String, val pages: Boolean = false, val bool: Boolean = false)

val DEBUG_FIELDS = listOf(
    DebugField("events", "enabled", "已启用", bool = true),
    DebugField("events", "samefill_pages", "同值页（无需存储）", pages = true),
    DebugField("events", "raw_pages", "未压缩存储页", pages = true),
    DebugField("events", "shmem_pages", "shmem / tmpfs 页", pages = true),
    DebugField("events", "folio_owner_pages", "保留 folio 的页", pages = true),
    DebugField("events", "pending_pages", "待处理页", pages = true),
    DebugField("events", "swapped_entries", "已写回 swap 的条目"),
    DebugField("events", "incompressible", "不可压缩事件"),
    DebugField("events", "compress_fail", "压缩失败"),
    DebugField("events", "zs_fail", "zsmalloc 分配失败"),
    DebugField("events", "comp_ctx_count", "压缩上下文数"),
    DebugField("packed_swap_events", "writeback_pool_pages", "池占用页数", pages = true),
    DebugField("packed_swap_events", "writeback_payloads", "写回 swap 的条目"),
    DebugField("packed_swap_events", "writeback_packed_payloads", "打包写回的条目"),
    DebugField("packed_swap_events", "writeback_gate_open", "写回闸门", bool = true),
    DebugField("placement_events", "compress", "压缩尝试"),
    DebugField("placement_events", "normal_swap_fallback", "回退到普通 swap"),
)

/** /proc/meminfo 中要展示的字段 */
data class MemField(val key: String, val label: String)

val MEMINFO_FIELDS = listOf(
    MemField("MemTotal", "总内存"),
    MemField("MemAvailable", "可用内存"),
    MemField("MemFree", "空闲内存"),
    MemField("Buffers", "Buffers"),
    MemField("Cached", "页缓存 Cached"),
    MemField("SwapCached", "Swap 缓存"),
    MemField("Active", "活跃 Active"),
    MemField("Inactive", "非活跃 Inactive"),
    MemField("Active(anon)", "活跃匿名页"),
    MemField("Inactive(anon)", "非活跃匿名页"),
    MemField("Active(file)", "活跃文件页"),
    MemField("Inactive(file)", "非活跃文件页"),
    MemField("AnonPages", "匿名页 AnonPages"),
    MemField("Mapped", "已映射 Mapped"),
    MemField("Shmem", "共享内存 Shmem"),
    MemField("Dirty", "脏页 Dirty"),
    MemField("Slab", "Slab"),
    MemField("SReclaimable", "  可回收 Slab"),
    MemField("SUnreclaim", "  不可回收 Slab"),
    MemField("KernelStack", "内核栈"),
    MemField("PageTables", "页表"),
    MemField("VmallocUsed", "Vmalloc 已用"),
    MemField("CmaTotal", "CMA 总量"),
    MemField("CmaFree", "CMA 空闲"),
)

data class VmField(val key: String, val label: String)

val VMSTAT_FIELDS = listOf(
    VmField("pswpout", "换出页 pswpout"),
    VmField("pswpin", "换入页 pswpin"),
    VmField("workingset_refault_anon", "匿名页回填 refault"),
    VmField("workingset_refault_file", "文件页回填 refault"),
    VmField("pgmajfault", "主缺页 majfault"),
    VmField("pgsteal_kswapd", "kswapd 回收页"),
    VmField("pgsteal_direct", "直接回收页"),
    VmField("allocstall_normal", "分配卡顿 allocstall"),
)
