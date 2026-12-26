package com.example.core.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.example.BuildConfig
import com.example.core.hardware.DeviceHardwareProfile
import com.example.core.inference.GgufInspectionResult
import com.example.core.inference.GgufInspector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class CrashReportKind(val label: String) {
    JVM_EXCEPTION("JVM Exception"),
    NATIVE_CRASH("Native / Signal Crash"),
    LOW_MEMORY_KILL("Out-of-Memory Kill"),
    ANR("ANR / Freeze"),
    UNCLEAN_NATIVE_OP("Interrupted Native Call"),
}

data class CrashReportEntry(
    val id: String,
    val fileName: String,
    val timestampMs: Long,
    val kind: CrashReportKind,
    val summary: String,
    val fullText: String,
)

data class DiagnosticModelInfo(
    val id: String,
    val name: String,
    val fileName: String,
    val status: String,
    val filePath: String?,
)

/**
 * Offline-first, zero-permission crash reporter and flight-recorder.
 *
 * Captures:
 * 1. Uncaught JVM/Kotlin exceptions via [Thread.UncaughtExceptionHandler].
 * 2. Native crashes (SIGSEGV/SIGABRT/SIGILL), OOM kills, and ANRs on Android 11+ (API 30+)
 *    via [ActivityManager.getHistoricalProcessExitReasons], including native tombstone traces
 *    when supplied by the OS.
 * 3. Synchronous flight-recorder breadcrumbs and an unclosed native-call marker (`fd.sync()`),
 *    so even instantaneous native kills preserve the exact last step executed before death.
 *
 * Never records API keys, bearer tokens, GitHub tokens, or chat prompt content.
 */
object CrashReporter {
    private const val TAG = "ForgePalCrash"
    private const val REPORTS_DIR = "crash_reports"
    private const val BREADCRUMBS_FILE = "breadcrumbs.log"
    private const val PENDING_MARKER_FILE = "pending_native_marker.txt"
    private const val LAST_EXIT_TS_FILE = "last_exit_seen_ts.txt"
    private const val REPORT_PREFIX = "crash_"
    private const val REPORT_EXT = ".txt"
    private const val MAX_REPORTS = 15
    private const val MAX_BREADCRUMB_BYTES = 64 * 1024L
    private const val KEEP_BREADCRUMB_LINES = 100
    private const val MAX_TRACE_BYTES = 64 * 1024

    private val lock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var reportsDir: File? = null

    @Volatile
    private var installed = false

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    private val _reports = MutableStateFlow<List<CrashReportEntry>>(emptyList())
    val reports: StateFlow<List<CrashReportEntry>> = _reports.asStateFlow()

    private val _unseenCrashBanner = MutableStateFlow<CrashReportEntry?>(null)
    val unseenCrashBanner: StateFlow<CrashReportEntry?> = _unseenCrashBanner.asStateFlow()

    fun install(context: Context) {
        synchronized(lock) {
            val ctx = context.applicationContext
            appContext = ctx
            val dir = File(ctx.filesDir, REPORTS_DIR).apply { mkdirs() }
            reportsDir = dir

            if (!installed) {
                previousHandler = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    runCatching { recordUncaughtException(thread, throwable) }
                    previousHandler?.uncaughtException(thread, throwable)
                }
                installed = true
            }

            val newlyDetected = mutableListOf<CrashReportEntry>()
            runCatching { captureHistoricalExitReasons(ctx, dir) }.getOrNull()?.let {
                newlyDetected += it
            }
            runCatching { capturePendingNativeMarker(dir) }.getOrNull()?.let {
                newlyDetected += it
            }

            val loaded = loadReportsLocked(dir)
            _reports.value = loaded
            if (newlyDetected.isNotEmpty()) {
                _unseenCrashBanner.value = newlyDetected.maxByOrNull { it.timestampMs }
            }
            appendBreadcrumbLocked(dir, "app.start v=${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) pid=${Process.myPid()} abi=${primaryAbi()}", sync = true)
        }
    }

    /**
     * Records a short technical breadcrumb for post-crash reconstruction.
     * Set [syncToDisk] = true before entering native JNI calls so the line survives SIGSEGV/SIGKILL.
     */
    fun breadcrumb(event: String, syncToDisk: Boolean = false) {
        val dir = reportsDir ?: return
        synchronized(lock) {
            runCatching { appendBreadcrumbLocked(dir, event, sync = syncToDisk) }
        }
    }

    /**
     * Marks entry into a native JNI call that could abort/segfault without throwing to Kotlin.
     * Must be paired with [markNativeEnd] in a `finally` block.
     */
    fun markNativeStart(label: String) {
        val dir = reportsDir ?: return
        synchronized(lock) {
            val line = "${formatUtc(System.currentTimeMillis())} | $label"
            runCatching { writeTextSynced(File(dir, PENDING_MARKER_FILE), line) }
            runCatching { appendBreadcrumbLocked(dir, "native.enter $label", sync = true) }
        }
    }

    fun markNativeEnd(label: String = "") {
        val dir = reportsDir ?: return
        synchronized(lock) {
            runCatching { File(dir, PENDING_MARKER_FILE).delete() }
            if (label.isNotBlank()) {
                runCatching { appendBreadcrumbLocked(dir, "native.exit $label", sync = false) }
            }
        }
    }

    /**
     * Records a caught/non-fatal failure into the breadcrumb journal (and optionally saves a report).
     */
    fun recordNonFatal(
        tag: String,
        message: String,
        throwable: Throwable? = null,
        saveAsReport: Boolean = false,
        nativeLogs: String? = null,
    ) {
        val dir = reportsDir ?: return
        val clean = sanitize(message).take(400)
        synchronized(lock) {
            val errPart = throwable?.let { " [${it.javaClass.simpleName}: ${sanitize(it.message.orEmpty()).take(160)}]" }.orEmpty()
            runCatching { appendBreadcrumbLocked(dir, "warn.$tag $clean$errPart", sync = true) }
            if (saveAsReport) {
                val now = System.currentTimeMillis()
                val text = buildString {
                    appendLine("=== ForgePal Diagnostic Event ===")
                    appendLine("Kind: NON_FATAL ($tag)")
                    appendLine("Time (UTC): ${formatUtc(now)}")
                    appendLine("Message: $clean")
                    appendLine()
                    appendLine(buildDeviceHeader())
                    if (throwable != null) {
                        appendLine()
                        appendLine("--- Stack Trace ---")
                        appendLine(throwableToString(throwable))
                    }
                    if (!nativeLogs.isNullOrBlank()) {
                        appendLine()
                        appendLine("--- Native Logcat (llama / RNLlama / ggml) ---")
                        appendLine(nativeLogs)
                    }
                    appendLine()
                    appendLine("--- Recent Breadcrumbs ---")
                    appendLine(readRecentBreadcrumbsLocked(dir, 80))
                }
                val file = File(dir, "${REPORT_PREFIX}${now}_warn${REPORT_EXT}")
                runCatching { writeTextSynced(file, text) }
                pruneOldReportsLocked(dir)
                _reports.value = loadReportsLocked(dir)
            }
        }
    }

    fun dismissCrashBanner() {
        _unseenCrashBanner.value = null
    }

    fun refreshReports() {
        val ctx = appContext
        val dir = reportsDir ?: return
        synchronized(lock) {
            if (ctx != null) {
                runCatching { captureHistoricalExitReasons(ctx, dir) }
            }
            _reports.value = loadReportsLocked(dir)
        }
    }

    fun deleteReport(id: String) {
        val dir = reportsDir ?: return
        synchronized(lock) {
            val target = File(dir, id)
            if (target.exists() && target.parentFile == dir) {
                target.delete()
            }
            if (_unseenCrashBanner.value?.id == id) {
                _unseenCrashBanner.value = null
            }
            _reports.value = loadReportsLocked(dir)
        }
    }

    fun clearAllReports() {
        val dir = reportsDir ?: return
        synchronized(lock) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.startsWith(REPORT_PREFIX) && file.name.endsWith(REPORT_EXT)) {
                    file.delete()
                }
            }
            _unseenCrashBanner.value = null
            _reports.value = emptyList()
        }
    }

    /**
     * Builds a comprehensive copy/share-ready diagnostic snapshot even if no crash was saved yet.
     */
    fun buildDiagnosticReport(
        hardwareProfile: DeviceHardwareProfile?,
        activePersonaSummary: String,
        models: List<DiagnosticModelInfo>,
    ): String {
        val ctx = appContext
        val dir = reportsDir
        val now = System.currentTimeMillis()
        return buildString {
            appendLine("=== ForgePal Live Diagnostic Report ===")
            appendLine("Generated (UTC): ${formatUtc(now)}")
            appendLine(buildDeviceHeader())
            if (hardwareProfile != null) {
                appendLine("RAM: total=${"%.2f".format(Locale.US, hardwareProfile.totalMemGb)} GB, avail=${"%.2f".format(Locale.US, hardwareProfile.availMemGb)} GB, lowMem=${hardwareProfile.isLowMemory}")
                appendLine("Storage: free=${"%.2f".format(Locale.US, hardwareProfile.storage.freeDiskGb)} GB, modelsUsed=${"%.2f".format(Locale.US, hardwareProfile.storage.modelsUsedGb)} GB")
                appendLine("SoC: ${hardwareProfile.socManufacturer} ${hardwareProfile.socModel} | cores=${hardwareProfile.cpuCores} | i8mm=${hardwareProfile.hasI8mm} | dotprod=${hardwareProfile.hasDotProd} | vulkan=${hardwareProfile.vulkan.label}")
            }
            appendLine("Predicted llamacpp-kotlin .so: ${predictLlamaLibraryVariant()}")
            appendLine("Active Persona: $activePersonaSummary")
            appendLine()
            appendLine("--- Installed / Catalog Models ---")
            if (models.isEmpty()) {
                appendLine("(none)")
            } else {
                models.forEach { m ->
                    val file = m.filePath?.let { File(it) }
                    val fileInfo = if (file != null && file.exists()) {
                        val inspect = GgufInspector.inspect(file)
                        val ggufNote = when (inspect) {
                            is GgufInspectionResult.Valid -> "GGUF v${inspect.version} tensors=${inspect.tensorCount} arch=${inspect.architecture ?: "unknown"}"
                            is GgufInspectionResult.Invalid -> "INVALID: ${inspect.reason}"
                        }
                        "bytes=${file.length()} | $ggufNote"
                    } else {
                        "file=missing"
                    }
                    appendLine("- ${m.name} (${m.id}) [${m.status}] ${m.fileName} | $fileInfo")
                }
            }
            appendLine()
            if (ctx != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                appendLine("--- Process Exit History (API 30+) ---")
                appendLine(readHistoricalExitSummary(ctx))
                appendLine()
            }
            appendLine("--- Recent Flight-Recorder Breadcrumbs ---")
            if (dir != null) {
                appendLine(synchronized(lock) { readRecentBreadcrumbsLocked(dir, 100) }.ifBlank { "(none)" })
            } else {
                appendLine("(crash reporter not initialized)")
            }
            val nativeLogs = captureOwnProcessNativeLogs(maxLines = 80)
            if (nativeLogs.isNotBlank()) {
                appendLine()
                appendLine("--- Native Logcat (llama / RNLlama / ggml) ---")
                appendLine(nativeLogs)
            }
            val latest = _reports.value.firstOrNull()
            if (latest != null) {
                appendLine()
                appendLine("--- Latest Saved Crash Report (${latest.fileName}) ---")
                appendLine(latest.fullText.take(12_000))
            }
        }.trim()
    }

    /**
     * Mirrors `org.nehuatl.llamacpp.LlamaContext.<clinit>` library selection logic
     * so diagnostic reports show which SIMD .so binary the device loads.
     */
    internal fun predictLlamaLibraryVariant(
        supportedAbis: Array<String> = runCatching { Build.SUPPORTED_ABIS }.getOrDefault(emptyArray()),
        cpuFeaturesLine: String = readCpuInfoFeaturesLine(),
    ): String {
        val primary = supportedAbis.firstOrNull().orEmpty()
        return when (primary) {
            "arm64-v8a" -> {
                val hasDotProd = cpuFeaturesLine.contains("dotprod") || cpuFeaturesLine.contains("asimddp")
                val hasFp16 = cpuFeaturesLine.contains("asimd") &&
                    cpuFeaturesLine.contains("crc32") &&
                    cpuFeaturesLine.contains("aes")
                val hasI8mm = cpuFeaturesLine.contains("i8mm")
                when {
                    hasFp16 && hasDotProd && hasI8mm -> "librnllama_v8_2_dotprod_i8mm.so"
                    hasFp16 && hasDotProd -> "librnllama_v8_2_dotprod.so"
                    hasFp16 && hasI8mm -> "librnllama_v8_2_i8mm.so"
                    hasFp16 -> "librnllama_v8_2.so"
                    else -> "librnllama_v8.so"
                }
            }
            "x86_64" -> "librnllama_x86_64.so"
            else -> "librnllama.so (primaryAbi=$primary)"
        }
    }

    internal fun signalName(status: Int): String = when (status) {
        4 -> "SIGILL (4)"
        6 -> "SIGABRT (6)"
        7 -> "SIGBUS (7)"
        8 -> "SIGFPE (8)"
        9 -> "SIGKILL (9)"
        11 -> "SIGSEGV (11)"
        15 -> "SIGTERM (15)"
        else -> "signal/status=$status"
    }

    internal fun readCpuInfoFeaturesLine(): String = runCatching {
        File("/proc/cpuinfo").useLines { lines ->
            lines.firstOrNull { it.startsWith("Features") }.orEmpty()
        }
    }.getOrDefault("")

    private fun recordUncaughtException(thread: Thread, throwable: Throwable) {
        val dir = reportsDir ?: return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val summary = "${throwable.javaClass.simpleName}: ${sanitize(throwable.message.orEmpty()).ifBlank { "(no message)" }}".take(160)
            appendBreadcrumbLocked(dir, "FATAL.uncaught thread=${thread.name} $summary", sync = true)
            val text = buildString {
                appendLine("=== ForgePal Crash Report ===")
                appendLine("Kind: ${CrashReportKind.JVM_EXCEPTION.label}")
                appendLine("Time (UTC): ${formatUtc(now)}")
                appendLine("Thread: ${thread.name} (id=${threadIdCompat(thread)})")
                appendLine("Summary: $summary")
                appendLine()
                appendLine(buildDeviceHeader())
                appendLine("Predicted llamacpp-kotlin .so: ${predictLlamaLibraryVariant()}")
                appendLine()
                appendLine("--- Stack Trace ---")
                appendLine(throwableToString(throwable))
                appendLine()
                appendLine("--- Recent Breadcrumbs ---")
                appendLine(readRecentBreadcrumbsLocked(dir, 100))
            }
            val file = File(dir, "${REPORT_PREFIX}${now}_jvm${REPORT_EXT}")
            writeTextSynced(file, text)
            File(dir, PENDING_MARKER_FILE).delete()
            pruneOldReportsLocked(dir)
            _reports.value = loadReportsLocked(dir)
            Log.e(TAG, "Saved crash report: ${file.name}")
        }
    }

    private fun capturePendingNativeMarker(dir: File): CrashReportEntry? {
        val markerFile = File(dir, PENDING_MARKER_FILE)
        if (!markerFile.exists()) return null
        val marker = runCatching { markerFile.readText(Charsets.UTF_8).trim() }.getOrDefault("")
        markerFile.delete()
        if (marker.isBlank()) return null

        val now = System.currentTimeMillis()
        val summary = "Process died during native call: $marker".take(160)
        val text = buildString {
            appendLine("=== ForgePal Crash Report ===")
            appendLine("Kind: ${CrashReportKind.UNCLEAN_NATIVE_OP.label}")
            appendLine("Time (UTC): ${formatUtc(now)}")
            appendLine("Summary: $summary")
            appendLine()
            appendLine(buildDeviceHeader())
            appendLine("Predicted llamacpp-kotlin .so: ${predictLlamaLibraryVariant()}")
            appendLine()
            appendLine("--- Unclosed Native Marker ---")
            appendLine(marker)
            appendLine()
            appendLine("--- Recent Breadcrumbs (prior to death) ---")
            appendLine(readRecentBreadcrumbsLocked(dir, 100))
        }
        val file = File(dir, "${REPORT_PREFIX}${now}_native_marker${REPORT_EXT}")
        writeTextSynced(file, text)
        pruneOldReportsLocked(dir)
        return parseReportFile(file)
    }

    private fun captureHistoricalExitReasons(ctx: Context, dir: File): List<CrashReportEntry> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return emptyList()
        val lastSeenFile = File(dir, LAST_EXIT_TS_FILE)
        val lastSeenTs = runCatching { lastSeenFile.readText(Charsets.UTF_8).trim().toLong() }.getOrDefault(0L)
        var maxTs = lastSeenTs
        val created = mutableListOf<CrashReportEntry>()

        val exits = runCatching {
            am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
        }.getOrDefault(emptyList())

        for (info in exits.sortedBy { it.timestamp }) {
            if (info.timestamp <= lastSeenTs) continue
            if (info.timestamp > maxTs) maxTs = info.timestamp

            val kind = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> CrashReportKind.NATIVE_CRASH
                ApplicationExitInfo.REASON_CRASH -> CrashReportKind.JVM_EXCEPTION
                ApplicationExitInfo.REASON_LOW_MEMORY -> CrashReportKind.LOW_MEMORY_KILL
                ApplicationExitInfo.REASON_ANR -> CrashReportKind.ANR
                ApplicationExitInfo.REASON_SIGNALED -> CrashReportKind.NATIVE_CRASH
                else -> continue
            }

            // Skip duplicating a JVM report that our UncaughtExceptionHandler already wrote within 5s.
            if (kind == CrashReportKind.JVM_EXCEPTION) {
                val existingJvm = dir.listFiles()?.any { f ->
                    f.name.endsWith("_jvm$REPORT_EXT") &&
                        kotlin.math.abs(extractTimestamp(f.name) - info.timestamp) < 5_000L
                } == true
                if (existingJvm) continue
            }

            val traceSnippet = runCatching {
                info.traceInputStream?.use { inp ->
                    val buf = ByteArray(MAX_TRACE_BYTES)
                    var offset = 0
                    while (offset < buf.size) {
                        val read = inp.read(buf, offset, buf.size - offset)
                        if (read <= 0) break
                        offset += read
                    }
                    if (offset > 0) formatTraceSnippet(buf, offset) else ""
                }.orEmpty()
            }.getOrDefault("")

            val reasonDesc = info.description?.takeIf { it.isNotBlank() } ?: signalName(info.status)
            val summary = "${kind.label}: $reasonDesc (status=${signalName(info.status)})".take(160)
            val text = buildString {
                appendLine("=== ForgePal Crash Report ===")
                appendLine("Kind: ${kind.label}")
                appendLine("Time (UTC): ${formatUtc(info.timestamp)}")
                appendLine("Summary: $summary")
                appendLine("Exit Reason Code: ${info.reason} | Status: ${signalName(info.status)}")
                appendLine("Process: ${info.processName} (pid=${info.pid})")
                appendLine("Memory at exit: PSS=${info.pss / 1024} MB | RSS=${info.rss / 1024} MB")
                if (!info.description.isNullOrBlank()) {
                    appendLine("OS Description: ${info.description}")
                }
                appendLine()
                appendLine(buildDeviceHeader())
                appendLine("Predicted llamacpp-kotlin .so: ${predictLlamaLibraryVariant()}")
                if (traceSnippet.isNotBlank()) {
                    appendLine()
                    appendLine("--- OS Native / ANR Trace (first ${traceSnippet.length} chars) ---")
                    appendLine(traceSnippet)
                }
                appendLine()
                appendLine("--- Recent Breadcrumbs ---")
                appendLine(readRecentBreadcrumbsLocked(dir, 100))
            }

            val suffix = when (kind) {
                CrashReportKind.NATIVE_CRASH -> "native"
                CrashReportKind.LOW_MEMORY_KILL -> "oom"
                CrashReportKind.ANR -> "anr"
                else -> "exit"
            }
            val file = File(dir, "${REPORT_PREFIX}${info.timestamp}_${suffix}${REPORT_EXT}")
            writeTextSynced(file, text)
            parseReportFile(file)?.let { created += it }
        }

        if (maxTs > lastSeenTs) {
            runCatching { writeTextSynced(lastSeenFile, maxTs.toString()) }
        }
        pruneOldReportsLocked(dir)
        return created
    }

    private fun readHistoricalExitSummary(ctx: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "(requires Android 11+)"
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return "(unavailable)"
        val exits = runCatching { am.getHistoricalProcessExitReasons(ctx.packageName, 0, 8) }
            .getOrDefault(emptyList())
        if (exits.isEmpty()) return "(no recorded process exits)"
        return exits.joinToString("\n") { info ->
            val reasonLabel = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                ApplicationExitInfo.REASON_CRASH -> "CRASH_JVM"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                ApplicationExitInfo.REASON_ANR -> "ANR"
                ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
                ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
                ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
                else -> "REASON_${info.reason}"
            }
            "- ${formatUtc(info.timestamp)} | $reasonLabel | ${signalName(info.status)} | PSS=${info.pss / 1024}MB RSS=${info.rss / 1024}MB | ${info.description.orEmpty()}"
        }
    }

    private fun buildDeviceHeader(): String = buildString {
        appendLine("App: ${BuildConfig.APPLICATION_ID} v${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})")
        appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString(", ")}")
        appendLine("CPU Cores: ${Runtime.getRuntime().availableProcessors()}")
        val features = readCpuInfoFeaturesLine()
        if (features.isNotBlank()) {
            appendLine("CPU $features")
        }
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        append("JVM Heap: ${usedMb} MB / ${maxMb} MB")
    }

    private fun appendBreadcrumbLocked(dir: File, event: String, sync: Boolean) {
        val logFile = File(dir, BREADCRUMBS_FILE)
        if (logFile.exists() && logFile.length() > MAX_BREADCRUMB_BYTES) {
            val tail = runCatching {
                logFile.readLines(Charsets.UTF_8).takeLast(KEEP_BREADCRUMB_LINES)
            }.getOrDefault(emptyList())
            writeTextSynced(logFile, if (tail.isEmpty()) "" else tail.joinToString("\n", postfix = "\n"))
        }
        val line = "${formatUtc(System.currentTimeMillis())} [${Thread.currentThread().name}] ${sanitize(event)}\n"
        FileOutputStream(logFile, true).use { fos ->
            fos.write(line.toByteArray(Charsets.UTF_8))
            fos.flush()
            if (sync) runCatching { fos.fd.sync() }
        }
    }

    private fun readRecentBreadcrumbsLocked(dir: File, maxLines: Int): String {
        val logFile = File(dir, BREADCRUMBS_FILE)
        if (!logFile.exists()) return ""
        return runCatching {
            logFile.readLines(Charsets.UTF_8).takeLast(maxLines).joinToString("\n")
        }.getOrDefault("")
    }

    private fun loadReportsLocked(dir: File): List<CrashReportEntry> {
        return dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(REPORT_PREFIX) && it.name.endsWith(REPORT_EXT) }
            ?.sortedByDescending { extractTimestamp(it.name) }
            ?.mapNotNull(::parseReportFile)
            .orEmpty()
    }

    private fun parseReportFile(file: File): CrashReportEntry? {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val kind = when {
            file.name.contains("_native_marker") -> CrashReportKind.UNCLEAN_NATIVE_OP
            file.name.contains("_native") -> CrashReportKind.NATIVE_CRASH
            file.name.contains("_oom") -> CrashReportKind.LOW_MEMORY_KILL
            file.name.contains("_anr") -> CrashReportKind.ANR
            else -> CrashReportKind.JVM_EXCEPTION
        }
        val summary = text.lineSequence()
            .firstOrNull { it.startsWith("Summary:") }
            ?.removePrefix("Summary:")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: kind.label
        return CrashReportEntry(
            id = file.name,
            fileName = file.name,
            timestampMs = extractTimestamp(file.name).takeIf { it > 0L } ?: file.lastModified(),
            kind = kind,
            summary = summary,
            fullText = text,
        )
    }

    private fun pruneOldReportsLocked(dir: File) {
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(REPORT_PREFIX) && it.name.endsWith(REPORT_EXT) }
            ?.sortedByDescending { extractTimestamp(it.name) }
            ?: return
        files.drop(MAX_REPORTS).forEach { runCatching { it.delete() } }
    }

    private fun extractTimestamp(fileName: String): Long {
        val trimmed = fileName.removePrefix(REPORT_PREFIX)
        val digits = trimmed.takeWhile { it.isDigit() }
        return digits.toLongOrNull() ?: 0L
    }

    private fun writeTextSynced(file: File, content: String) {
        FileOutputStream(file, false).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
    }

    private fun throwableToString(t: Throwable): String {
        val sw = StringWriter()
        t.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }

    private fun threadIdCompat(thread: Thread): Long =
        if (Build.VERSION.SDK_INT >= 36) {
            thread.threadId()
        } else {
            @Suppress("DEPRECATION")
            thread.id
        }

    private fun primaryAbi(): String =
        runCatching { Build.SUPPORTED_ABIS.firstOrNull().orEmpty() }.getOrDefault("unknown")

    private fun sanitize(input: String): String =
        input.replace(Regex("(?i)(bearer\\s+)[A-Za-z0-9._\\-]{8,}"), "$1***")
            .replace(Regex("(sk-|ghp_|github_pat_)[A-Za-z0-9_\\-]{8,}"), "$1***")
            .replace('\n', ' ')
            .replace('\r', ' ')

    internal fun formatTraceSnippet(bytes: ByteArray, length: Int): String {
        val safeLen = length.coerceIn(0, bytes.size)
        if (safeLen == 0) return ""

        var nonPrintable = 0
        for (i in 0 until safeLen) {
            val b = bytes[i].toInt() and 0xFF
            val isTextByte = b in 0x20..0x7E || b == 0x09 || b == 0x0A || b == 0x0D
            if (!isTextByte) nonPrintable++
        }

        val maxChars = 16_000
        if (nonPrintable * 50 <= safeLen) {
            return String(bytes, 0, safeLen, Charsets.UTF_8).trim().take(maxChars)
        }

        val out = StringBuilder(minOf(safeLen, maxChars))
        val run = StringBuilder(128)
        fun flushRun() {
            if (run.length >= 4) {
                val segment = run.toString().trim()
                if (segment.length >= 4 && segment.any { it.isLetterOrDigit() }) {
                    if (out.isNotEmpty()) out.append('\n')
                    val remaining = maxChars - out.length
                    if (remaining > 0) {
                        out.append(if (segment.length <= remaining) segment else segment.substring(0, remaining))
                    }
                }
            }
            run.setLength(0)
        }

        for (i in 0 until safeLen) {
            if (out.length >= maxChars) break
            val b = bytes[i].toInt() and 0xFF
            if (b in 0x20..0x7E) {
                run.append(b.toChar())
            } else {
                flushRun()
            }
        }
        if (out.length < maxChars) flushRun()
        return out.toString()
    }

    /**
     * Reads this app process's own logcat ring buffer (zero permissions required since Android 4.1)
     * to capture native `llama.cpp`, `RNLlama`, and `ggml` diagnostic lines printed via
     * `__android_log_print`. Guarded with a bounded timeout so it can never hang or crash.
     */
    fun captureOwnProcessNativeLogs(maxLines: Int = 80): String {
        val pid = runCatching { Process.myPid() }.getOrDefault(-1)
        if (pid <= 0) return ""
        return runCatching {
            val proc = ProcessBuilder("logcat", "-d", "-v", "time", "--pid=$pid")
                .redirectErrorStream(true)
                .start()
            val lines = ArrayList<String>(256)
            val reader = Thread({
                runCatching {
                    proc.inputStream.bufferedReader(Charsets.UTF_8).useLines { seq ->
                        for (line in seq) {
                            if (lines.size >= 2_000) lines.removeAt(0)
                            lines.add(line)
                        }
                    }
                }
            }, "forgepal-logcat-reader").apply {
                isDaemon = true
                start()
            }
            reader.join(2_000L)
            if (reader.isAlive) {
                runCatching { proc.destroyForcibly() }
                reader.join(250L)
            } else {
                runCatching { proc.destroy() }
            }
            filterNativeLogLines(lines, maxLines)
        }.getOrDefault("")
    }

    internal fun filterNativeLogLines(rawLines: List<String>, maxLines: Int = 80): String {
        if (rawLines.isEmpty() || maxLines <= 0) return ""
        val tagOrKeyword = Regex(
            "(?i)(\\bllama\\b|\\brnllama\\b|\\bggml\\b|forgepalllama|llama_model_load|llama_init|gguf|fdopen|\\bmmap\\b|missing tensor|unknown model|error loading|failed to (load|open|read|allocate|init)|nextn|qwen35|gemma4|smollm|phi3|lfm)",
        )
        return rawLines
            .asSequence()
            .filter { tagOrKeyword.containsMatchIn(it) }
            .map { sanitize(it).take(500) }
            .toList()
            .takeLast(maxLines)
            .joinToString("\n")
    }

    internal fun extractTopNativeError(nativeLogs: String): String? {
        if (nativeLogs.isBlank()) return null
        val lines = nativeLogs.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.isEmpty()) return null
        val errorPattern = Regex(
            "(?i)(error|fail|missing|unknown|invalid|mismatch|cannot|unable|oom|out of memory|assert|exception|corrupt|unsupported|truncat|exceeds)",
        )
        val informative = lines
            .filter { errorPattern.containsMatchIn(it) && !it.contains("see preceding llama.cpp native log lines") }
            .takeLast(2)
        val chosen = if (informative.isNotEmpty()) informative else lines.takeLast(2)
        return chosen.joinToString(" | ").take(320).takeIf { it.isNotBlank() }
    }

    private fun formatUtc(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(ms))
    }
}
