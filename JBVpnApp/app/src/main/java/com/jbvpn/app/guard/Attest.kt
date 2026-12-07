package com.jbvpn.app.guard

import android.content.Context
import com.jbvpn.app.BuildConfig
import com.jbvpn.app.core.Diag
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.data.net.AppApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * Отправка аттестации на сервер.
 *
 * Зачем отдельный канал: локальные проверки можно обойти, но подпись под ними
 * считается ключом из .so — без валидной подписи сервер видит «клиент изменён».
 * Реакция мягкая и серверная (пометка устройства, счётчики в админке), поэтому
 * честный пользователь с root-прошивкой не теряет доступ.
 *
 * Частота: чистый клиент — раз в 12 часов, «грязный» — раз в час (чтобы было
 * видно повторные попытки), плюс принудительно после входа.
 */
object Attest {

    private const val PREFS = "app_guard"
    private const val KEY_LAST_TS = "last_attest_ts"
    private const val CLEAN_INTERVAL = 12 * 60 * 60 * 1000L
    private const val DIRTY_INTERVAL = 60 * 60 * 1000L

    /** v1 — версия формата подписи; менять только вместе с сервером. */
    private const val FORMAT = "v1"

    private val rnd = SecureRandom()

    /**
     * Считает вердикт (если ещё не считали) и, если пора, отправляет его.
     * Вызывать с IO: читает APK и ходит в сеть.
     *
     * @return true, если сервер принял подпись
     */
    suspend fun maybeSend(context: Context, api: AppApi, force: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val token = ServiceLocator.secure.accessToken
            if (token.isNullOrBlank()) return@withContext false

            val v = AppGuard.evaluate(context)
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val last = prefs.getLong(KEY_LAST_TS, 0L)
            val interval = if (v.clean) CLEAN_INTERVAL else DIRTY_INTERVAL
            if (!force && now - last < interval) return@withContext false

            val nonce = ByteArray(16).also { rnd.nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
            val ts = now / 1000
            val payload = "$FORMAT|$ts|$nonce|${v.flags}|${v.artifacts}"
            val sig = AppGuard.sign(payload)

            if (sig.isEmpty()) {
                // Подпись не собралась: среда/артефакты не прошли проверку.
                // Отправляем без неё — сервер так и увидит «без подписи».
                Diag.warn("guard", "attest без подписи: ${v.describe()}")
            }

            val ok = api.attest(
                flags = v.flags,
                artifacts = v.artifacts,
                verdict = v.describe(),
                signature = sig,
                nonce = nonce,
                ts = ts
            )
            if (ok) prefs.edit().putLong(KEY_LAST_TS, now).apply()
            Diag.info(
                "guard",
                "attest: ${if (ok) "принят" else "не принят"} (${v.describe()}, " +
                    "v${BuildConfig.VERSION_NAME})"
            )
            ok
        }
}
