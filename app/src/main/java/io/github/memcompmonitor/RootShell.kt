package io.github.memcompmonitor

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

/**
 * 一个常驻的 shell 进程（优先 su），避免每次轮询都重新申请 root，
 * 也就不会每隔几秒弹一次"已授予 root"的提示。
 */
class RootShell {
    private var process: Process? = null
    private var writer: OutputStreamWriter? = null
    private var reader: BufferedReader? = null

    /** 当前 shell 是否以 root 运行；未启动时为 null。 */
    var isRoot: Boolean? = null
        private set

    @Synchronized
    fun run(script: String): String {
        ensureStarted()
        val marker = "__MEMCOMP_END_" + UUID.randomUUID().toString().replace("-", "")
        val w = writer ?: throw IllegalStateException("shell not started")
        val r = reader ?: throw IllegalStateException("shell not started")
        try {
            w.write("{\n$script\n} 2>/dev/null\necho $marker\n")
            w.flush()
            val sb = StringBuilder()
            while (true) {
                val line = r.readLine() ?: throw IllegalStateException("shell exited")
                if (line == marker) break
                sb.append(line).append('\n')
            }
            return sb.toString()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun ensureStarted() {
        if (process != null) return
        // 先尝试 su；被拒绝或没有 su 时退回普通 sh（多半读不到，界面会提示）
        if (!tryStart(listOf("su"), expectRoot = true)) {
            if (!tryStart(listOf("sh"), expectRoot = false)) {
                throw IllegalStateException("cannot start shell")
            }
        }
    }

    private fun tryStart(cmd: List<String>, expectRoot: Boolean): Boolean {
        return try {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val w = OutputStreamWriter(p.outputStream)
            val r = BufferedReader(InputStreamReader(p.inputStream))
            w.write("id -u\necho __MEMCOMP_READY\n")
            w.flush()
            var uid: String? = null
            while (true) {
                val line = r.readLine() ?: break
                if (line == "__MEMCOMP_READY") {
                    process = p; writer = w; reader = r
                    isRoot = uid == "0"
                    if (expectRoot && uid != "0") {
                        close(); return false
                    }
                    return true
                }
                if (line.trim().all { it.isDigit() } && line.isNotBlank()) uid = line.trim()
            }
            p.destroy()
            false
        } catch (e: Exception) {
            false
        }
    }

    @Synchronized
    fun close() {
        try { writer?.write("exit\n"); writer?.flush() } catch (_: Exception) {}
        try { process?.destroy() } catch (_: Exception) {}
        process = null; writer = null; reader = null
        isRoot = null
    }
}
