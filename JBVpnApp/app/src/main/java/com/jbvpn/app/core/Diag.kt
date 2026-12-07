package com.jbvpn.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.jbvpn.app.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Журнал диагностики: кольцевой буфер в памяти + снимок состояния устройства.
 *
 * Зачем: у пользователя приложение может писать «Подключено», а трафика нет.
 * Без журнала понять причину (ядро не поднялось, TUN без трафика, обрыв) нельзя.
 * Журнал переживает смену экранов (лежит в object), но не перезапуск процесса —
 * для этого есть exportFile/шаринг.
 */
object Diag {

    private const val MAX_LINES = 500
    private const val FILE_NAME = "diag.log"
    private const val CRASH_NAME = "crash_last.txt"

    private val lines = CopyOnWriteArrayList<String>()
    private val clockFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val stampFmt = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.US)

    fun info(tag: String, message: String) = add("·", tag, message)

    fun warn(tag: String, message: String) = add("!", tag, message)

    fun error(tag: String, message: String, t: Throwable? = null) {
        val tail = t?.let { " :: ${it.javaClass.simpleName}: ${it.message ?: "без описания"}" }.orEmpty()
        add("×", tag, message + tail)
    }

    private fun add(level: String, tag: String, message: String) {
        val line = "${clockFmt.format(Date())} $level [$tag] $message"
        lines.add(line)
        if (lines.size > MAX_LINES) {
            repeat(lines.size - MAX_LINES) {
                runCatching { lines.removeAt(0) }
            }
        }
    }

    fun snapshot(): List<String> = ArrayList(lines)

    fun size(): Int = lines.size

    fun clear() {
        lines.clear()
        add("·", "diag", "журнал очищен")
    }

    /** Подпись устройства — пригодится и на экране, и в письме поддержки. */
    fun device(): String = buildString {
        append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
        append(" · Android ").append(Build.VERSION.RELEASE)
        append(" (").append(Build.VERSION.SDK_INT).append(')')
    }

    fun abis(): String = Build.SUPPORTED_ABIS.joinToString(", ")

    /**
     * Полный отчёт: параметры устройства, окружения и журнал.
     * [extra] — произвольный блок, который вызывающий хочет дописать (например, снимок VPN-состояния).
     */
    fun report(context: Context? = null, extra: String? = null): String = buildString {
        append("JB VPN ").append(BuildConfig.VERSION_NAME)
        append(" (код ").append(BuildConfig.VERSION_CODE).append(")\n")
        append("время: ").append(stampFmt.format(Date())).append('\n')
        append("устройство: ").append(device()).append('\n')
        append("ABI: ").append(abis()).append('\n')
        append("CPU: ").append(Runtime.getRuntime().availableProcessors()).append(" ядер\n")
        if (extra != null) append(extra).append('\n')
        append("\n--- журнал (").append(lines.size).append(" из ").append(MAX_LINES).append(") ---\n")
        append(if (lines.isEmpty()) "(пусто)" else lines.joinToString("\n"))
        context?.let { ctx ->
            readCrash(ctx)?.let { crash ->
                append("\n\n--- последнее падение ---\n").append(crash)
            }
        }
    }

    fun exportFile(context: Context, extra: String? = null): File {
        val dir = File(context.cacheDir, "diag").apply { mkdirs() }
        val file = File(dir, FILE_NAME)
        file.writeText(report(context, extra))
        return file
    }

    /** Отдать журнал через системное «Поделиться». */
    fun share(context: Context, extra: String? = null) {
        val file = exportFile(context, extra)
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "JB VPN ${BuildConfig.VERSION_NAME} — диагностика")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "Отправить диагностику").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
            .onFailure { error("diag", "не удалось открыть «Поделиться»", it) }
    }

    private fun readCrash(context: Context): String? {
        val candidates = listOf(
            File(context.filesDir, CRASH_NAME),
            File(context.getExternalFilesDir(null), CRASH_NAME),
            File(context.cacheDir, CRASH_NAME)
        )
        val file = candidates.firstOrNull { it.exists() && it.length() > 0 } ?: return null
        return runCatching { file.readText().take(4000) }.getOrNull()
    }
}
