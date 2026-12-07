package com.jbvpn.app.core

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Журнал старта приложения.
 *
 * Зачем: debug-сборку тестируют на телефоне без adb, и «приложение просто
 * закрывается» иначе невозможно разобрать постфактум. Startup пишет короткие
 * отметки о каждой стадии инициализации и текст последней ошибки — в logcat
 * (тег "JBVpn") и в файл startup.log во внешнем каталоге приложения.
 *
 * Сбои самой записи журнала никогда не пробрасываются наружу: журнал не
 * должен сам ронять приложение.
 */
object Startup {

    private const val TAG = "JBVpn"
    private const val FILE_NAME = "startup.log"
    private const val MAX_LINES = 200

    @Volatile
    private var last: String = "старт не зафиксирован"

    /** Отметка «стадия пройдена». */
    fun note(context: Context, message: String) = write(context, "OK", message)

    /** Отметка «стадия упала» — с классом и текстом исключения. */
    fun fail(context: Context, stage: String, error: Throwable) =
        write(context, "ОШИБКА", "$stage: ${error.javaClass.name}: ${error.message}")

    /** Последняя отметка — показывается пользователю в всплывающем сообщении. */
    fun status(): String = last

    private fun write(context: Context, level: String, message: String) {
        last = if (level == "OK") message else "$level — $message"
        val line = "$level $message"
        runCatching { Log.println(if (level == "OK") Log.INFO else Log.ERROR, TAG, line) }
        runCatching {
            val app = context.applicationContext
            val dir: File = app.getExternalFilesDir(null) ?: app.filesDir
            val file = File(dir, FILE_NAME)
            val kept = if (file.exists()) file.readLines().takeLast(MAX_LINES - 1) else emptyList()
            file.writeText((kept + line).joinToString("\n"))
        }
    }
}
