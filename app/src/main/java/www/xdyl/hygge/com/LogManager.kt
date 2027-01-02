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
     *        -a www.xdyl.hygge.com.ENABLE_DEBUG_LOG --es c "<挑战码>" --es r "<应答码>"
     *
     * 关闭用 DISABLE_DEBUG_LOG，参数同上。
     *
     * 为什么不用 UI 开关：详细日志会包含密钥材料，做成界面开关等于任何拿到手机的人
     * 点一下就能导出私钥，端到端加密的保护就被拆掉了。挑战码 30 分钟过期、
     * 且需要持有 adb 权限才拿得到，这才是密钥诊断该有的门槛。
     */
    /** 全局唯一的 debug 开关（pref key: debug_log） */
    val verboseEnabled: Boolean
        get() = try {
            val sp = App.ctx.getSharedPreferences("xdyl_settings", Context.MODE_PRIVATE)
            if (sp.contains("debug_log")) sp.getBoolean("debug_log", false)
            else {
                // 兼容旧键 debug_token_log，读到后迁移到 debug_log
                val legacy = sp.getBoolean("debug_token_log", false)
                if (legacy) sp.edit().putBoolean("debug_log", true).remove("debug_token_log").apply()
                legacy
            }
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
            Log.w(TAG, "log dir init failed: ${t.message}")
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
        // log4j 风格，对齐 Minecraft latest.log：[HH:mm:ss] [main/LEVEL]: message
        val line = "[${stamp(now)}] [main/${level.name}]: $msg"
        synchronized(lock) {
            logBuilder.appendLine(line)
            if (logBuilder.length > MAX_MEMORY_CHARS) {
                logBuilder.delete(0, logBuilder.length - MAX_MEMORY_CHARS / 2)
            }
            appendToDailyFile(line, now)
        }
    }


    private val stampFormat = java.text.SimpleDateFormat("HH:mm:ss", Locale.US)
    private fun stamp(ms: Long): String = synchronized(stampFormat) { stampFormat.format(java.util.Date(ms)) }
    private val fullStampFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private fun fullStamp(ms: Long): String = synchronized(fullStampFormat) { fullStampFormat.format(java.util.Date(ms)) }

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
            Log.w(TAG, "log rotate failed: ${t.message}")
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
        sb.appendLine("=== NebulaUpdater application log ===")
        sb.appendLine("time: ${fullStamp(System.currentTimeMillis())}")
        if (wifiAdbEnabled && deviceIp != null) {
            sb.appendLine("adb device: ${deviceIp}:${devicePort}")
        }
        val hist = historyFiles()
        if (hist.isNotEmpty()) {
            sb.appendLine("history dir: ${logDir?.absolutePath ?: "-"} (keep ${RETENTION_DAYS} days)")
            sb.appendLine("history files: " + hist.joinToString(", ") { it.name })
        }
        sb.appendLine()
        sb.appendLine("=== this run ===")
        sb.append(logBuilder.toString())
        if (wifiAdbEnabled) {
            sb.appendLine()
            val snap = getSystemLog()
            sb.appendLine("=== system crash log (live) ===")
            sb.append(snap)
            if (systemLogBuffer.isNotEmpty()) {
                sb.appendLine()
                sb.appendLine("=== system crash log (auto-collected) ===")
                sb.append(systemLogBuffer.toString())
            }
        }
        return sb.toString()
    }

    private fun startAutoCollect() {
        collectorThread?.interrupt()
        collectorThread = Thread {
            systemLogBuffer.clear()
            Log.i(TAG, "auto-collect thread started")
            while (wifiAdbEnabled) {
                try {
                    val result = getSystemLog()
                    if (result.isNotBlank() && result != "(no system crash log)" && result != "(无法获取系统日志: )") {
                        systemLogBuffer.appendLine(result)
                        systemLogBuffer.appendLine("---")
                        Log.i(TAG, "auto-collect: captured ${result.length} chars")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "auto-collect error: ${e.message}")
                }
                try { Thread.sleep(30_000) } catch (_: InterruptedException) { break }
            }
        }.also {
            it.isDaemon = true
            it.start()
        }
        Log.i(TAG, "system log auto-collect started (every 30s)")
    }

    private fun stopAutoCollect() {
        collectorThread?.interrupt()
        collectorThread = null
        Log.i(TAG, "system log auto-collect stopped")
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
                        return if (filtered.isEmpty()) "(no system crash log)" else filtered.joinToString("\n")
                    }
                } catch (e: Exception) {
                    Log.d(TAG, "adb connect failed: ${e.message}, fallback to local logcat")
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
            if (filtered.isEmpty()) "(no system crash log)" else filtered.joinToString("\n")
        } catch (e: Exception) {
            "(cannot read system log: ${e.message})"
        }
    }

    fun clear() {
        synchronized(lock) {
            logBuilder.clear()
            systemLogBuffer.clear()
        }
        Log.d(TAG, "log cleared")
    }
}