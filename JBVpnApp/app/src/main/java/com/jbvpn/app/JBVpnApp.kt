package com.jbvpn.app

import android.app.Application
import android.util.Log
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.core.Startup
import com.jbvpn.app.guard.AppGuard
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class JBVpnApp : Application() {
    override fun onCreate() {
        super.onCreate()
        installCrashLogger()
        Startup.note(this, "старт ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})")

        // Инициализация не должна убивать процесс: если она падает, приложение
        // обязано всё равно открыться и показать, что именно сломалось.
        try {
            ServiceLocator.init(this)
            Startup.note(this, "ServiceLocator.init — готово")
        } catch (t: Throwable) {
            Startup.fail(this, "ServiceLocator.init", t)
        }

        // Целостность проверяем в фоне: чтение dex — это мегабайты, и на
        // холодном старте оно не должно задерживать первый кадр.
        Thread({
            runCatching { AppGuard.evaluate(this) }
                .onFailure { Startup.fail(this, "AppGuard", it) }
        }, "jb-guard").start()
    }

    /**
     * Кладёт стек последнего необработанного исключения в
     * crash_last.txt (внешний каталог приложения, а если он недоступен — во
     * внутренний) и в logcat (тег "JBVpn").
     *
     * Зачем: debug-сборку тестируют на телефоне без adb, и до сих пор причину
     * падения приходилось угадывать. Сам обработчик исключение не глотает:
     * оно передаётся дальше, поэтому штатное поведение Android сохраняется.
     */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter()
                error.printStackTrace(PrintWriter(trace))
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val text = buildString {
                    append("JB VPN ")
                    append(BuildConfig.VERSION_NAME)
                    append(" (versionCode ")
                    append(BuildConfig.VERSION_CODE)
                    append(")\nвремя: ")
                    append(stamp)
                    append("\nпоток: ")
                    append(thread.name)
                    append("\n\n")
                    append(trace)
                }
                // Пишем в оба каталога: внешний удобно открыть файловым
                // менеджером, внутренний доступен всегда.
                runCatching { File(getExternalFilesDir(null) ?: filesDir, "crash_last.txt").writeText(text) }
                runCatching { File(filesDir, "crash_last.txt").writeText(text) }
                Log.e("JBVpn", text)
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
