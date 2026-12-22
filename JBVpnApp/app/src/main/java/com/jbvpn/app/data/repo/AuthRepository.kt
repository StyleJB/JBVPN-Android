package com.jbvpn.app.data.repo

import com.jbvpn.app.data.model.Session
import com.jbvpn.app.data.net.AppApi
import com.jbvpn.app.data.net.RegisterOutcome
import com.jbvpn.app.data.net.ResendInfo
import com.jbvpn.app.data.net.ResetInfo
import com.jbvpn.app.data.net.ResetState
import com.jbvpn.app.data.net.VerifyState
import com.jbvpn.app.data.store.PrefsStore
import com.jbvpn.app.data.store.SecureStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Авторизация в боевом App API (/app/v1). Токен складываем в SecureStore.
 * Регистрация может требовать подтверждения e-mail кодом (need_verify).
 */
class AuthRepository(
    private val api: AppApi,
    private val secure: SecureStore,
    private val prefs: PrefsStore
) {
    suspend fun login(email: String, password: String): Result<Session> =
        withContext(Dispatchers.IO) {
            runCatching {
                val s = api.login(email.trim().lowercase(), password)
                secure.email = s.account?.email ?: email.trim().lowercase()
                s
            }
        }

    suspend fun register(email: String, password: String): Result<RegisterOutcome> =
        withContext(Dispatchers.IO) {
            runCatching {
                val out = api.register(
                    email.trim().lowercase(),
                    password
                )
                secure.email = out.account?.email ?: email.trim().lowercase()
                out
            }
        }

    /** Ввод кода из письма — при успехе сервер сразу выдаёт сессию. */
    suspend fun verify(email: String, code: String): Result<Session> =
        withContext(Dispatchers.IO) {
            runCatching {
                val s = api.verify(email.trim().lowercase(), code.trim())
                secure.email = s.account?.email ?: email.trim().lowercase()
                s
            }
        }

    suspend fun resend(email: String): Result<ResendInfo> =
        withContext(Dispatchers.IO) { runCatching { api.verifyResend(email.trim().lowercase()) } }

    suspend fun verifyState(email: String): Result<VerifyState> =
        withContext(Dispatchers.IO) { runCatching { api.verifyState(email.trim().lowercase()) } }

    suspend fun verifyTg(email: String): Result<String?> =
        withContext(Dispatchers.IO) { runCatching { api.verifyTg(email.trim().lowercase()) } }

    suspend fun verifyMax(email: String): Result<String?> =
        withContext(Dispatchers.IO) { runCatching { api.verifyMax(email.trim().lowercase()) } }

    /* ---------------- сброс пароля ---------------- */

    /** Запросить код смены пароля. Второй запрос подряд → mailError="cooldown" (не ошибка). */
    suspend fun passwordReset(email: String): Result<ResetInfo> =
        withContext(Dispatchers.IO) { runCatching { api.passwordReset(email.trim().lowercase()) } }

    suspend fun passwordResetState(email: String): Result<ResetState> =
        withContext(Dispatchers.IO) { runCatching { api.passwordResetState(email.trim().lowercase()) } }

    /** Смена пароля по коду. На сервере прежние сессии удаляются. */
    suspend fun passwordResetConfirm(email: String, code: String, password: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching { api.passwordResetConfirm(email.trim().lowercase(), code.trim(), password) }
        }

    suspend fun logout() = withContext(Dispatchers.IO) {
        // Сначала забываем сессию и кэш аккаунта локально, чтобы «Выйти» не
        // зависело от доступности кабинета. Серверный /logout — best-effort с
        // коротким таймаутом (вызов всё равно очистит токен в store).
        runCatching { api.logout() }
        secure.clearSession()
        runCatching { prefs.clearAccountCache() }
    }

    /**
     * Забыть сеанс локально, не обращаясь к серверу.
     *
     * Нужен, когда сервер уже не признаёт токен (401): /logout всё равно ответит
     * 401, а пользователю надо показать вход, сохранив e-mail для подстановки.
     */
    fun forget() {
        secure.clearSession()
    }

    val isLoggedIn: Boolean get() = secure.isLoggedIn
    val email: String? get() = secure.email
}
