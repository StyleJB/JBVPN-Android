package com.jbvpn.app.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.jbvpn.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Что нашли на сервере: версия, ссылка и (если есть) список изменений. */
data class UpdateInfo(
    val versionName: String,
    val url: String,
    val notes: String? = null
)

/**
 * Проверка «вышла ли новая версия».
 *
 * Порядок источников:
 *  1. статичный JSON `…/app/version.json` — быстро, без разбора HTML:
 *     `{"versionName":"1.6.30","url":"https://jbvpn.ru/download.html","notes":"…"}`;
 *  2. если JSON нет (404 — его ещё не выложили), разбираем страницу загрузки:
 *     на ней всегда есть «версия X.Y.Z» и ссылка на arm64-APK, и она обновляется
 *     при каждой публикации.
 *
 * Любая ошибка сети/разбора = «обновлений нет»: проверка не должна мешать
 * работе приложения и не имеет права показывать ложное «доступна версия».
 */
object UpdateCheck {

    /** Куда ведём за новой версией, если сервер не прислал свою ссылку. */
    const val DOWNLOAD_PAGE = "https://jbvpn.online/download.html"

    /**
     * Манифест версии. Первым — billing на отдельном IP: на мобильной сети
     * фронт s1 может быть недоступен, а проверка обновлений не должна из-за
     * этого молчать.
     */
    private val JSON_URLS = listOf(
        "https://billing.jbvpn.ru/app/version.json",
        "https://billing.jbvpn.ru:2053/app/version.json",
        BuildConfig.API_BASE_URL.trimEnd('/') + "/app/version.json",
        "https://jbvpn.online/app/version.json",
        "https://art.jbvpn.ru/app/version.json"
    ).distinct()

    private val PAGE_URLS = listOf(
        "https://jbvpn.ru/download.html",
        "https://jbvpn.art/download.html",
        "https://jbvpn.online/download.html",
        "https://art.jbvpn.ru/download.html"
    )

    private const val PREFS = "jb_update"
    private const val KEY_LAST = "last_check_ms"
    private const val KEY_VER = "last_check_ver"

    /** Не чаще раза в 12 часов: одна проверка на запуск — это уже 3–5 раз в сутки. */
    private const val CHECK_EVERY_MS = 12L * 60 * 60 * 1000

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun shouldCheck(ctx: Context, force: Boolean): Boolean {
        if (force) return true
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Отметка от прошлой версии приложения не должна блокировать проверку:
        // после установки новой сборки проверяем сразу, а не ждём 12 часов.
        if (sp.getString(KEY_VER, "") != BuildConfig.VERSION_NAME) return true
        return System.currentTimeMillis() - sp.getLong(KEY_LAST, 0L) >= CHECK_EVERY_MS
    }

    /** Итог проверки: версия (если новее) плюс признак «сервер вообще ответил». */
    data class Result(val update: UpdateInfo?, val ok: Boolean)

    suspend fun check(ctx: Context, current: String = BuildConfig.VERSION_NAME): UpdateInfo? =
        checkWithStatus(ctx, current).update

    suspend fun checkWithStatus(ctx: Context, current: String = BuildConfig.VERSION_NAME): Result =
        withContext(Dispatchers.IO) {
            val remote = fromJson() ?: fromPages()
            // Отметку «проверяли» ставим ТОЛЬКО когда сервер ответил. Иначе один
            // таймаут гасит проверку на 12 часов: ровно это в отчёте 29.11 — три
            // таймаута подряд в 19:50 (туннель лежал), и приложение сутки молчало,
            // хотя 1.6.33 уже была опубликована.
            if (remote != null) {
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putLong(KEY_LAST, System.currentTimeMillis())
                    .putString(KEY_VER, BuildConfig.VERSION_NAME)
                    .apply()
            }
            Result(remote?.takeIf { isNewer(it.versionName, current) }, remote != null)
        }

    /** 1.6.30 новее 1.6.29 — сравнение по числам, а не по строкам. */
    fun isNewer(remote: String, current: String): Boolean = cmp(remote, current) > 0

    private fun cmp(a: String, b: String): Int {
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return 0
    }

    private fun parts(v: String): List<Int> = v.trim()
        .removePrefix("v")
        .split('.', '-', '+', ' ')
        .mapNotNull { it.toIntOrNull() }

    private fun get(url: String): String? = try {
        client.newCall(
            Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        ).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    } catch (t: Throwable) {
        Diag.info("ui", "проверка обновлений: $url — ${t.javaClass.simpleName}")
        null
    }

    private fun fromJson(): UpdateInfo? {
        for (url in JSON_URLS) {
            val body = get(url) ?: continue
            try {
                val o = JSONObject(body)
                val name = o.optString("versionName").ifBlank { o.optString("version") }.trim()
                if (name.isBlank()) continue
                return UpdateInfo(
                    versionName = name,
                    url = o.optString("url").ifBlank { DOWNLOAD_PAGE },
                    notes = o.optString("notes").ifBlank { null }
                )
            } catch (t: Throwable) {
                /* битый ответ — пробуем следующий источник */
            }
        }
        return null
    }

    /**
     * Резервный источник. Версию берём из имени файла в ссылке
     * (`/download/JBVpn-1.6.30-arm64.apk`) — это ровно та сборка, которую
     * предлагают скачать, а не «версия» из текста (на странице их несколько:
     * Android, Windows, старые сборки).
     */
    private fun fromPages(): UpdateInfo? {
        val apkRe = Regex("""/download/JBVpn-(\d+\.\d+\.\d+)-arm64\.apk""")
        val verRe = Regex("""версия\s+(\d+\.\d+\.\d+)""")
        for (page in PAGE_URLS) {
            val html = get(page) ?: continue
            val fromLink = apkRe.find(html)
            val version = fromLink?.groupValues?.get(1)
                ?: verRe.find(html)?.groupValues?.get(1)
                ?: continue
            val origin = Regex("^https?://[^/]+").find(page)?.value ?: "https://jbvpn.art"
            val url = fromLink?.value?.let { origin + it } ?: page
            return UpdateInfo(version, url, null)
        }
        return null
    }

    /** Открыть страницу загрузки (или прямую ссылку на APK) в браузере. */
    fun open(ctx: Context, url: String = DOWNLOAD_PAGE): Boolean = runCatching {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)
}
