package io.github.memcompmonitor

const val MEMCOMP_DIR = "/sys/kernel/mm/memcomp"
const val PAGE_SIZE = 4096L

val READ_SCRIPT = """
d=$MEMCOMP_DIR
if [ ! -d ${'$'}d ]; then echo "##missing"; else
echo "##stat"; cat ${'$'}d/stat
echo "##compressor"; cat ${'$'}d/compressor
if [ -r ${'$'}d/zstd_level ]; then echo "##zstd_level"; cat ${'$'}d/zstd_level; fi
if [ -r ${'$'}d/tiered ]; then echo "##tiered"; cat ${'$'}d/tiered; fi
if [ -r ${'$'}d/async_enabled ]; then echo "##async_enabled"; cat ${'$'}d/async_enabled; fi
if [ -r ${'$'}d/defer_batch_pages ]; then echo "##defer_batch_pages"; cat ${'$'}d/defer_batch_pages; fi
if [ -r ${'$'}d/codec_stats ]; then echo "##codec_stats"; cat ${'$'}d/codec_stats; fi
if [ -d ${'$'}d/zms ]; then
  echo "##zms"
  for f in enabled daily_limit_mb lifetime_limit_mb lifetime_written_mb; do
    if [ -r ${'$'}d/zms/${'$'}f ]; then printf '%s %s\n' "${'$'}f" "${'$'}(cat ${'$'}d/zms/${'$'}f)"; fi
  done
  if [ -r ${'$'}d/zms/stats ]; then echo "##zms_stats"; cat ${'$'}d/zms/stats; fi
fi
if [ -r ${'$'}d/sddc ]; then echo "##memcomp_sddc"; cat ${'$'}d/sddc; fi
for f in events packed_swap_events placement_events admission_events; do
  if [ -r ${'$'}d/${'$'}f ]; then echo "##${'$'}f"; cat ${'$'}d/${'$'}f; fi
done
echo "##ls"; ls ${'$'}d
fi
if [ -r /data/adb/sakura/adaptive/status.kv ]; then
  echo "##adaptive_status"; cat /data/adb/sakura/adaptive/status.kv; echo
fi
echo "##meminfo"; cat /proc/meminfo
echo "##vmstat"; grep -E '^(pswpin|pswpout|pgmajfault|pgfault|workingset_refault_anon|workingset_refault_file|pgsteal_kswapd|pgsteal_direct|allocstall_normal|allocstall_movable) ' /proc/vmstat
echo "##psi"; cat /proc/pressure/memory
echo "##kcompressd"
for p in ${'$'}(grep -lxE 'kcompressd([0-9]+)?' /proc/[0-9]*/comm 2>/dev/null); do
  p=${'$'}{p%/comm}
  awk -v id="${'$'}{p#/proc/}" '{print id, ${'$'}14 + ${'$'}15}' "${'$'}p/stat" 2>/dev/null
done
for f in /sys/block/zram*/sddc_stat; do
  if [ -r ${'$'}f ]; then z=${'$'}{f#/sys/block/}; echo "##sddc:${'$'}{z%%/*}"; cat ${'$'}f; fi
done
""".trimIndent()

data class CodecStat(val name: String, val pages: Long, val origBytes: Long, val compBytes: Long) {
    val ratio: Double? get() = if (compBytes > 0) origBytes.toDouble() / compBytes else null
}

data class KcompressdThread(val pid: Long, val ticks: Long)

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
    /** zram 设备名 -> /sys/block/<zramX>/sddc_stat 的字段（Crystal HybridSwap 内核才有） */
    val sddc: Map<String, Map<String, Long>> = emptyMap(),
    /** /sys/kernel/mm/memcomp/sddc 的字段，按文件里的顺序 */
    val memcompSddc: Map<String, Long> = emptyMap(),
    val raw: String,
    val zstdLevel: Int? = null,
    val tiered: Boolean? = null,
    val asyncEnabled: Boolean? = null,
    val deferBatchPages: Int? = null,
    val kcompressdThreads: List<KcompressdThread> = emptyList(),
    val zms: Map<String, Long> = emptyMap(),
    val zmsStats: Map<String, Long> = emptyMap(),
    val adaptiveStatus: Map<String, String> = emptyMap(),
    val codecStats: List<CodecStat> = emptyList(),
) {
    val ratio: Double? get() = if (logical != null && compressed != null && compressed > 0) logical.toDouble() / compressed else null
    val effectiveRatio: Double? get() = if (logical != null && pool != null && pool > 0) logical.toDouble() / pool else null
    val sddcMetaBytes: Long? get() = if (memcompSddc.isNotEmpty())
        (memcompSddc["slab_bytes"] ?: 0L) + (memcompSddc["index_bytes"] ?: 0L) else null
    val netRatioWithSddc: Double?
        get() {
            val meta = sddcMetaBytes ?: return null
            val total = (pool ?: return null) + meta
            return if (logical != null && total > 0) logical.toDouble() / total else null
        }
    val saved: Long? get() = if (logical != null && pool != null) logical - pool else null
    val hasDebug: Boolean get() = debug.isNotEmpty()
    val hasSddc: Boolean get() = sddc.isNotEmpty()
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
            memcompSddc = keyValues(sections["memcomp_sddc"]),
            sddc = sections.filterKeys { it.startsWith("sddc:") }
                .map { (k, v) -> k.removePrefix("sddc:") to keyValues(v) }
                .filter { it.second.isNotEmpty() }
                .toMap(),
            raw = text.trim(),
            zstdLevel = sections["zstd_level"]?.firstOrNull()?.toIntOrNull(),
            tiered = flag(sections["tiered"]),
            asyncEnabled = flag(sections["async_enabled"]),
            deferBatchPages = sections["defer_batch_pages"]?.firstOrNull()?.toIntOrNull(),
            kcompressdThreads = sections["kcompressd"].orEmpty().mapNotNull { line ->
                val fields = line.split(Regex("\\s+"))
                if (fields.size != 2) return@mapNotNull null
                val pid = fields[0].toLongOrNull() ?: return@mapNotNull null
                val ticks = fields[1].toLongOrNull() ?: return@mapNotNull null
                if (pid <= 0 || ticks < 0) return@mapNotNull null
                KcompressdThread(pid, ticks)
            },
            codecStats = sections["codec_stats"].orEmpty().mapNotNull { line ->
                val fields = line.split(Regex("\\s+"))
                if (fields.size != 4) return@mapNotNull null
                val pages = fields[1].toLongOrNull() ?: return@mapNotNull null
                val orig = fields[2].toLongOrNull() ?: return@mapNotNull null
                val comp = fields[3].toLongOrNull() ?: return@mapNotNull null
                if (pages < 0 || orig < 0 || comp < 0) return@mapNotNull null
                CodecStat(fields[0], pages, orig, comp)
            },
            zms = keyValues(sections["zms"]),
            zmsStats = keyValues(sections["zms_stats"]),
            adaptiveStatus = sections["adaptive_status"].orEmpty().mapNotNull { line ->
                val key = line.substringBefore('=').trim()
                val value = line.substringAfter('=', "").trim()
                if (key.isEmpty() || key.startsWith("#") || value.isEmpty()) null else key to value
            }.toMap(),
        )
    }

    private fun flag(lines: List<String>?): Boolean? = when (lines?.firstOrNull()?.lowercase()) {
        "1", "y", "true", "on" -> true
        "0", "n", "false", "off" -> false
        else -> null
    }

    private fun psi(lines: List<String>?, kind: String): Double? =
        lines?.firstOrNull { it.startsWith(kind) }
            ?.let { Regex("avg10=([0-9.]+)").find(it)?.groupValues?.get(1)?.toDoubleOrNull() }

    /** 解析 "key value"、"key=value" 或 "Key:   value kB" 形式的行 */
    private fun keyValues(lines: List<String>?): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        val re = Regex("^([\\w.()]+)(?:\\s*[:=]\\s*|\\s+)(-?\\d+)")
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
    DebugField("events", "raw_pages", "未压缩页", pages = true),
    DebugField("events", "shmem_pages", "shmem / tmpfs 页", pages = true),
    DebugField("events", "folio_owner_pages", "保留 folio 的页", pages = true),
    DebugField("events", "pending_pages", "待处理页", pages = true),
    DebugField("events", "swapped_entries", "已写回 swap 的条目"),
    DebugField("events", "incompressible", "无法压缩次数"),
    DebugField("events", "compress_fail", "压缩失败"),
    DebugField("events", "zs_fail", "zsmalloc 分配失败"),
    DebugField("events", "comp_ctx_count", "压缩上下文数"),
    DebugField("packed_swap_events", "writeback_pool_pages", "池占用页数", pages = true),
    DebugField("packed_swap_events", "writeback_payloads", "写回 swap 的条目"),
    DebugField("packed_swap_events", "writeback_packed_payloads", "打包写回的条目"),
    DebugField("packed_swap_events", "writeback_gate_open", "允许写回", bool = true),
    DebugField("placement_events", "compress", "尝试压缩次数"),
    DebugField("placement_events", "normal_swap_fallback", "回退到普通 swap"),
)

/**
 * sddc_stat 中要展示的字段。节点格式是每行 "name: value"，字段含义见内核
 * drivers/crystalfrostwork/crystal_hybridswap/sddc/DESIGN.md 第 10 节。
 */
data class SddcField(val key: String, val label: String, val bytes: Boolean = false, val bool: Boolean = false)

data class SddcGroup(val title: String, val fields: List<SddcField>)

val SDDC_GROUPS = listOf(
    SddcGroup("当前占用", listOf(
        SddcField("enabled", "SDDC 运行中", bool = true),
        SddcField("saved_bytes", "当前节省", bytes = true),
        SddcField("refs", "引用对象数"),
        SddcField("ref_bytes", "引用对象大小", bytes = true),
        SddcField("aliases", "完全相同页"),
        SddcField("deltas", "差分页"),
        SddcField("delta_bytes", "差分数据大小", bytes = true),
        SddcField("wb_aliases", "已写回 ZMS 的重复页"),
        SddcField("wb_alias_bytes", "已写回的重复页大小", bytes = true),
        SddcField("wb_deltas", "已写回 ZMS 的差分页"),
        SddcField("wb_delta_bytes", "已写回的差分页大小", bytes = true),
        SddcField("wb_ref_pins", "写回占用的引用"),
        SddcField("wb_ref_pin_bytes", "写回占用的引用大小", bytes = true),
    )),
    SddcGroup("累计效果", listOf(
        SddcField("saved_bytes_total", "累计节省", bytes = true),
        SddcField("alias_attempts", "尝试去重"),
        SddcField("alias_hits", "去重命中"),
        SddcField("delta_attempts", "尝试差分"),
        SddcField("delta_matches", "找到相似页"),
        SddcField("delta_hits", "差分命中"),
        SddcField("delta_no_gain", "差分未节省空间"),
        SddcField("delta_small_rejects", "数据太小，跳过差分"),
        SddcField("released_aliases", "已释放的重复页"),
        SddcField("released_deltas", "已释放的差分页"),
        SddcField("released_saved_bytes", "已释放页面曾节省的空间", bytes = true),
    )),
    SddcGroup("观察队列", listOf(
        SddcField("pending", "待处理"),
        SddcField("pending_max", "待处理峰值"),
        SddcField("queued", "入队"),
        SddcField("coalesced", "合并的重复请求"),
        SddcField("observed", "已处理"),
        SddcField("indexed", "加入候选索引"),
        SddcField("stale", "处理中失效"),
        SddcField("ineligible", "不符合条件"),
        SddcField("dropped", "丢弃"),
        SddcField("worker_runs", "工作线程运行次数"),
    )),
    SddcGroup("失败与校验", listOf(
        SddcField("conversion_failures", "转换失败"),
        SddcField("decode_failures", "解码失败"),
        SddcField("flatten_failures", "写回前还原失败"),
        SddcField("limit_rejects", "达到内存上限后跳过"),
        SddcField("integrity_checks", "完整性校验"),
        SddcField("integrity_failures", "完整性校验失败"),
        SddcField("integrity_skipped", "跳过校验"),
        SddcField("integrity_hash_failures", "哈希校验失败"),
    )),
)

/** memcomp SDDC v2 计数器。未知字段保留原名，_bytes 后缀表示字节数。 */
val MEMCOMP_SDDC_LABELS = mapOf(
    "enabled" to "已启用",
    "eligible" to "参与去重页",
    "candidates" to "命中候选",
    "weak_filtered" to "弱投票预过滤",
    "promoted" to "存为参考母页",
    "aliases" to "完全相同页",
    "delta_attempts" to "尝试相似差分",
    "deltas" to "成功相似差分",
    "delta_bytes" to "差分数据大小",
    "splices" to "母页共享保留",
    "busy" to "繁忙跳过",
    "proof_failures" to "校验失败",
    "slab_bytes" to "元数据结构占用",
    "index_bytes" to "查找索引占用",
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
    VmField("pswpout", "换出页数"),
    VmField("pswpin", "换入页数"),
    VmField("workingset_refault_anon", "匿名页回收后再次访问"),
    VmField("workingset_refault_file", "文件页回收后再次访问"),
    VmField("pgmajfault", "主缺页次数"),
    VmField("pgsteal_kswapd", "kswapd 回收页"),
    VmField("pgsteal_direct", "直接回收页"),
    VmField("allocstall_normal", "内存分配停顿次数"),
)
