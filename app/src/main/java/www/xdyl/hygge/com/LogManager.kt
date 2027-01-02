package www.xdyl.hygge.com

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object LogManager {
    private const val TAG = "NebulaUpdater"

    /** 内存里保留的最大字符数（防止长跑进程把内存撑爆） */
    private const val MAX_MEMORY_CHARS = 400_000

    /** 历史日志保留天数 */
    private const val RETENTION_DAYS = 10
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** 单日日志文件上限 4MB，超出后只保留后一半 */
    private const val MAX_DAY_FILE_BYTES = 4L * 1024 * 1024

    private val lock = Any()
    private val logBuilder = StringBuilder()
    private val systemLogBuffer = StringBuilder()

    /** 每日日志目录：/sdcard/Android/data/<包名>/files/logs */
    @Volatile private var logDir: File? = null

    /** 当前正在写入的日期（yyyy-MM-dd） */
    @Volatile private var activeDay: String = ""
    @Volatile private var dayBytes: Long = 0L

    @Volatile var wifiAdbEnabled: Boolean = false
        set(value) {
            field = value
            if (value) startAutoCollect() else stopAutoCollect()
        }
    @Volatile var deviceIp: String? = null
    @Volatile var devicePort: Int = 5555
    private var collectorThread: Thread? = null

    /**
     * 详细日志开关（含密钥材料、公钥完整性、请求流水）。
     *
     * 复用项目已有的 adb 挑战码机制，**没有任何 UI 入口**：
     *
     *   1) 申请挑战码（写入 /sdcard/NebulaUpdater/nebula_terminal_challenge.txt）
     *      adb shell am broadcast -n www.xdyl.hygge.com/.TerminalUnlockReceiver \
     *        -a www.xdyl.hygge.com.REQ_TERMINAL_CHALLENGE
     *
     *   2) 带挑战码 + 应答码打开（应答码 = sha256(挑战码 + 包名 + salt)）
     *      adb shell am broadcast -n www.xdyl.hygge.com/.TerminalUnlockReceiver \
     *        -a www.xdyl.hygge.com.ENABLE_TOKEN_DEBUG --es c "<挑战码>" --es r "<应答码>"
     *
     * 关闭用 DISABLE_TOKEN_DEBUG，参数同上。
     */
    val verboseEnabled: Boolean
        get() = try {
            App.ctx.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
                .getBoolean("debug_token_log", false)
        } catch (e: Throwable) {
            false
        }

    /** 日志等级 */
    enum class Level(val tag: String) {
        DEBUG("[DEBUG]"),
        INFO("[INFO]"),
        WARN("[WARN]"),
        ERROR("[ERROR]")
    }

    /** 启动时调用：建立每日日志目录 + 归档昨天及更早的日志 + 清理过期 */
    fun init(context: Context) {
        try {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            val dir = File(base, "logs")
            if (!dir.exists()) dir.mkdirs()
            logDir = dir
            rotateAndArchive()
        } catch (t: Throwable) {
            Log.w(TAG, "日志目录初始化失败: ${t.message}")
        }
    }

    /** 兼容旧调用：默认 INFO */
    fun log(msg: String) = log(Level.INFO, msg)

    fun log(level: Level, msg: String) {
        // DEBUG 用于密钥材料与请求流水，默认不记录。
        if (level == Level.DEBUG && !verboseEnabled) return
        when (level) {
            Level.DEBUG -> Log.d(TAG, msg)
            Level.INFO -> Log.i(TAG, msg)
            Level.WARN -> Log.w(TAG, msg)
            Level.ERROR -> Log.e(TAG, msg)
        }
        val now = System.currentTimeMillis()
        // 模块标签：从 "[CHAT] xxx" 这类前缀里抽出来，做成独立的一列，方便过滤
        val module = moduleOf(msg)
        val line = if (module != null)
            "[${stamp(now)} | $now] ${level.tag} [$module] ${msg.removePrefix("[$module]").trimStart()}"
        else
            "[${stamp(now)} | $now] ${level.tag} $msg"
        synchronized(lock) {
            logBuilder.appendLine(line)
            if (logBuilder.length > MAX_MEMORY_CHARS) {
                logBuilder.delete(0, logBuilder.length - MAX_MEMORY_CHARS / 2)
            }
            appendToDailyFile(line, now)
        }
    }

    /** 从消息里提取首个 [XXX] 标签（长度 2..16，且不含空白） */
    private fun moduleOf(msg: String): String? {
        if (!msg.startsWith("[")) return null
        val end = msg.indexOf(']')
        if (end <= 1 || end > 17) return null
        val inner = msg.substring(1, end)
        if (inner.any { it.isWhitespace() }) return null
        return inner
    }

    private val stampFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private fun stamp(ms: Long): String = synchronized(stampFormat) { stampFormat.format(java.util.Date(ms)) }

    private val dayFormat = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private fun dayOf(ms: Long): String = synchronized(dayFormat) { dayFormat.format(java.util.Date(ms)) }

    /** 写入当天日志文件（首次写入时触发跨天归档） */
    private fun appendToDailyFile(line: String, now: Long) {
        val dir = logDir ?: return
        try {
            val today = dayOf(now)
            if (today != activeDay) {
                rotateAndArchive()
                activeDay = today
                dayBytes = File(dir, "$today.log").let { if (it.exists()) it.length() else 0L }
            }
            val f = File(dir, "$today.log")
            if (dayBytes > MAX_DAY_FILE_BYTES) {
                val keep = f.readBytes().let { it.copyOfRange(it.size / 2, it.size) }
                FileOutputStream(f, false).use { it.write(keep) }
                dayBytes = keep.size.toLong()
            }
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            FileOutputStream(f, true).use { it.write(bytes) }
            dayBytes += bytes.size
        } catch (t: Throwable) {
            // 写日志失败绝不能影响业务
        }
    }

    /**
     * 归档 + 清理：
     *   1. 目录里所有「不是今天」的 .log → 压成同名 .zip 后删除 .log
     *   2. 删除超过 10 天的 .zip / .log
     */
    fun rotateAndArchive() {
        val dir = logDir ?: return
        try {
            val today = dayOf(System.currentTimeMillis())
            val files = dir.listFiles() ?: return
            for (f in files) {
                if (f.isFile && f.name.endsWith(".log") && f.nameWithoutExtension != today) {
                    val zip = File(dir, f.nameWithoutExtension + ".zip")
                    if (zipInto(f, zip)) f.delete()
                }
            }
            val cutoff = System.currentTimeMillis() - RETENTION_DAYS * DAY_MS
            for (f in dir.listFiles() ?: emptyArray()) {
                if (f.isFile && f.lastModified() < cutoff) f.delete()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "日志归档失败: ${t.message}")
        }
    }

    /** 把 src 压缩成 zip（内含一个同名条目）。成功返回 true */
    private fun zipInto(src: File, zip: File): Boolean = try {
        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            zos.putNextEntry(ZipEntry(src.name))
            FileInputStream(src).use { fis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    zos.write(buf, 0, n)
                }
            }
            zos.closeEntry()
        }
        true
    } catch (t: Throwable) {
        zip.delete()
        false
    }

    /** 列出历史日志文件（按日期倒序）：zip 与当天 log */
    fun historyFiles(): List<File> {
        val dir = logDir ?: return emptyList()
        return (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && (it.name.endsWith(".zip") || it.name.endsWith(".log")) }
            .sortedByDescending { it.name }
    }

    /** 历史日志目录（供设置页显示路径） */
    fun historyDir(): File? = logDir

    fun d(msg: String) = log(Level.DEBUG, msg)
    fun i(msg: String) = log(Level.INFO, msg)
    fun w(msg: String) = log(Level.WARN, msg)
    fun e(msg: String) = log(Level.ERROR, msg)

    fun e(msg: String, t: Throwable) {
        log(Level.ERROR, "$msg: ${t.javaClass.simpleName}: ${t.message}")
        Log.e(TAG, msg, t)
    }

    fun getFullLog(): String {
        val sb = StringBuilder()
        sb.appendLine("=== NebulaUpdater 应用日志 ===")
        sb.appendLine("时间: ${stamp(System.currentTimeMillis())}")
        if (wifiAdbEnabled && deviceIp != null) {
            sb.appendLine("目标设备: ${deviceIp}:${devicePort}")
        }
        val hist = historyFiles()
        if (hist.isNotEmpty()) {
            sb.appendLine("历史日志目录: ${logDir?.absolutePath ?: "-"}（保留 ${RETENTION_DAYS} 天）")
            sb.appendLine("历史文件: " + hist.joinToString(", ") { it.name })
        }
        sb.appendLine()
        sb.appendLine("=== 本次运行日志 ===")
        sb.append(logBuilder.toString())
        if (wifiAdbEnabled) {
            sb.appendLine()
            val snap = getSystemLog()
            sb.appendLine("=== 系统崩溃日志 (实时抓取) ===")
            sb.append(snap)
            if (systemLogBuffer.isNotEmpty()) {
                sb.appendLine()
                sb.appendLine("=== 系统崩溃日志 (自动收集历史) ===")
                sb.append(systemLogBuffer.toString())
            }
        }
        return sb.toString()
    }

    private fun startAutoCollect() {
        collectorThread?.interrupt()
        collectorThread = Thread {
            systemLogBuffer.clear()
            Log.i(TAG, "自动收集线程已启动")
            while (wifiAdbEnabled) {
                try {
                    val result = getSystemLog()
                    if (result.isNotBlank() && result != "(无系统崩溃记录)" && result != "(无法获取系统日志: )") {
                        systemLogBuffer.appendLine(result)
                        systemLogBuffer.appendLine("---")
                        Log.i(TAG, "自动收集: 捕获到系统日志 ${result.length} 字符")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "自动收集异常: ${e.message}")
                }
                try { Thread.sleep(30_000) } catch (_: InterruptedException) { break }
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
        Log.i(TAG, "系统日志自动收集已启动 (每30秒)")
    }

    private fun stopAutoCollect() {
        collectorThread?.interrupt()
        collectorThread = null
        Log.i(TAG, "系统日志自动收集已停止")
    }

    fun getSystemLog(context: Context? = null): String {
        if (wifiAdbEnabled) {
            val ip = deviceIp ?: try {
                context?.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
                    ?.getString("wifi_adb_ip", null)
            } catch (_: Exception) { null }
            val port = if (devicePort != 5555) devicePort else try {
                context?.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
                    ?.getInt("wifi_adb_port", 5555) ?: 5555
            } catch (_: Exception) { 5555 }

            if (!ip.isNullOrBlank()) {
                try {
                    val adbOutput = AdbClient.exec(ip, port, "logcat -d -v time -t 200")
                    if (adbOutput.isNotBlank()) {
                        val filtered = adbOutput.lines().filter { line ->
                            line.contains("FATAL") || line.contains("NebulaUpdater") || line.contains("xdyl")
                        }
                        return if (filtered.isEmpty()) "(无系统崩溃记录)" else filtered.joinToString("\n")
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "ADB 连接失败: ${e.message}，降级到本地 logcat")
                }
            }
        }
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "200"))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val lines = reader.readLines()
            process.waitFor()
            reader.close()
            val filtered = lines.filter { line ->
                line.contains("FATAL") || line.contains("NebulaUpdater") || line.contains("xdyl")
            }
            if (filtered.isEmpty()) "(无系统崩溃记录)" else filtered.joinToString("\n")
        } catch (e: Exception) {
            "(无法获取系统日志: ${e.message})"
        }
    }

    fun clear() {
        synchronized(lock) {
            logBuilder.clear()
            systemLogBuffer.clear()
        }
        Log.d(TAG, "Log cleared")
    }
}