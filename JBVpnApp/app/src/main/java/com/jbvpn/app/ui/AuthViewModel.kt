package com.jbvpn.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.data.model.ApiException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Шаг авторизации: форма входа, ввод кода подтверждения e-mail или сброс пароля. */
enum class AuthStage { CREDENTIALS, VERIFY, RESET }

class AuthViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = ServiceLocator.auth

    private val _loggedIn = MutableStateFlow(repo.isLoggedIn)
    val loggedIn: StateFlow<Boolean> = _loggedIn.asStateFlow()

    private val _email = MutableStateFlow(repo.email ?: "")
    val email: StateFlow<String> = _email.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _info = MutableStateFlow<String?>(null)
    val info: StateFlow<String?> = _info.asStateFlow()

    private val _stage = MutableStateFlow(AuthStage.CREDENTIALS)
    val stage: StateFlow<AuthStage> = _stage.asStateFlow()

    /** E-mail, для которого ждём код подтверждения. */
    private val _pendingEmail = MutableStateFlow("")
    val pendingEmail: StateFlow<String> = _pendingEmail.asStateFlow()

    private val _tgLink = MutableStateFlow<String?>(null)
    val tgLink: StateFlow<String?> = _tgLink.asStateFlow()

    /** E-mail, для которого запрошен сброс пароля. */
    private val _resetEmail = MutableStateFlow("")
    val resetEmail: StateFlow<String> = _resetEmail.asStateFlow()

    /** true — код сброса уже отправлен (показываем поле кода и новый пароль). */
    private val _resetCodeSent = MutableStateFlow(false)
    val resetCodeSent: StateFlow<Boolean> = _resetCodeSent.asStateFlow()

    fun clearMessages() {
        _error.value = null
        _info.value = null
    }

    fun login(email: String, password: String) {
        if (email.isBlank() || password.isEmpty()) {
            _error.value = "Введите e-mail и пароль"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            repo.login(email, password)
                .onSuccess {
                    _email.value = repo.email ?: ""
                    _loggedIn.value = true
                }
                .onFailure { e ->
                    val code = (e as? ApiException)?.code
                    if (code == "email_not_verified") {
                        goVerify(email.trim().lowercase(), sent = true)
                    } else {
                        _error.value = humanize(code, e.message)
                    }
                }
            _loading.value = false
        }
    }

    fun register(email: String, password: String, referral: String?) {
        if (email.isBlank() || password.length < 8) {
            _error.value = "E-mail обязателен, пароль — минимум 8 символов"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            repo.register(email, password, referral)
                .onSuccess { out ->
                    _email.value = repo.email ?: email.trim().lowercase()
                    if (out.needVerify) {
                        goVerify(
                            _email.value,
                            sent = out.codeSent,
                            mailError = out.mailError
                        )
                    } else {
                        _loggedIn.value = true
                    }
                }
                .onFailure { e -> _error.value = humanize((e as? ApiException)?.code, e.message) }
            _loading.value = false
        }
    }

    /** Подтверждение кодом из письма — при успехе сразу входим. */
    fun verify(code: String) {
        val mail = _pendingEmail.value
        if (code.isBlank()) {
            _error.value = "Введите код из письма"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            repo.verify(mail, code)
                .onSuccess {
                    _email.value = repo.email ?: mail
                    _loggedIn.value = true
                }
                .onFailure { e -> _error.value = humanize((e as? ApiException)?.code, e.message) }
            _loading.value = false
        }
    }

    fun resend() {
        val mail = _pendingEmail.value
        if (mail.isBlank()) return
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            repo.resend(mail)
                .onSuccess { r ->
                    _info.value = when {
                        r.codeSent -> "Код отправлен повторно"
                        r.wait > 0 -> "Подождите ${r.wait} сек. перед повторной отправкой"
                        r.mailError != null -> "Почта недоступна: ${r.mailError}. Подтвердите через Telegram."
                        else -> "Не удалось отправить код"
                    }
                    if (!r.codeSent) queryTg(mail)
                }
                .onFailure { e -> _error.value = humanize((e as? ApiException)?.code, e.message) }
            _loading.value = false
        }
    }

    /** Запросить deep-link в Telegram-бота (подтверждение почты без письма). */
    fun requestTelegramVerify() {
        val mail = _pendingEmail.value
        if (mail.isBlank()) return
        viewModelScope.launch {
            _loading.value = true
            repo.verifyTg(mail)
                .onSuccess { link ->
                    if (link != null) {
                        _tgLink.value = link
                        _info.value = "Открываем Telegram для подтверждения…"
                    } else {
                        _info.value = "Подтверждение через Telegram недоступно"
                    }
                }
                .onFailure {
                    _info.value = "Подтверждение через Telegram недоступно"
                }
            _loading.value = false
        }
    }

    /** Подтверждение почты через MAX: тот же deep-link, другой мессенджер. */
    fun requestMaxVerify() {
        val mail = _pendingEmail.value
        if (mail.isBlank()) return
        viewModelScope.launch {
            _loading.value = true
            repo.verifyMax(mail)
                .onSuccess { link ->
                    if (link != null) {
                        _tgLink.value = link
                        _info.value = "Открываем MAX для подтверждения…"
                    } else {
                        _info.value = "Подтверждение через MAX недоступно"
                    }
                }
                .onFailure {
                    _info.value = "Подтверждение через MAX недоступно"
                }
            _loading.value = false
        }
    }

    private fun queryTg(mail: String) {
        viewModelScope.launch { repo.verifyTg(mail).onSuccess { _tgLink.value = it } }
    }

    fun backToCredentials() {
        _stage.value = AuthStage.CREDENTIALS
        _pendingEmail.value = ""
        _tgLink.value = null
        clearMessages()
    }

    /* ---------------- сброс пароля ---------------- */

    /** Открыть экран сброса (e-mail подставляем из формы входа, если он уже введён). */
    fun openReset(email: String) {
        _resetEmail.value = email.trim().lowercase()
        _resetCodeSent.value = false
        _stage.value = AuthStage.RESET
        clearMessages()
    }

    /** Шаг 1: запросить код смены пароля на почту. */
    fun startReset(email: String) {
        val mail = email.trim().lowercase()
        if (mail.isBlank()) {
            _error.value = "Введите e-mail"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            _resetEmail.value = mail
            repo.passwordReset(mail)
                .onSuccess { r ->
                    _stage.value = AuthStage.RESET
                    _resetCodeSent.value = r.codeSent
                    _info.value = when {
                        r.codeSent -> "Код для смены пароля отправлен на $mail"
                        r.mailError == "cooldown" ->
                            "Код уже отправлен — проверьте почту (повторно через ${r.wait} сек.)"
                        r.mailError != null -> "Не удалось отправить письмо ($r.mailError)"
                        else -> "Код отправлен на $mail"
                    }
                }
                .onFailure { e -> _error.value = humanize((e as? ApiException)?.code, e.message) }
            _loading.value = false
        }
    }

    /** Шаг 2: код из письма + новый пароль (введён дважды). */
    fun confirmReset(email: String, code: String, password: String, password2: String) {
        val mail = (email.ifBlank { _resetEmail.value }).trim().lowercase()
        if (code.isBlank()) {
            _error.value = "Введите код из письма"
            return
        }
        if (password.length < 8) {
            _error.value = "Пароль — минимум 8 символов"
            return
        }
        if (password != password2) {
            _error.value = "Пароли не совпадают"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            repo.passwordResetConfirm(mail, code, password)
                .onSuccess {
                    _stage.value = AuthStage.CREDENTIALS
                    _resetCodeSent.value = false
                    _email.value = mail
                    _info.value = "Пароль изменён — войдите с новым паролем"
                }
                .onFailure { e -> _error.value = humanize((e as? ApiException)?.code, e.message) }
            _loading.value = false
        }
    }

    /** Повторная отправка кода сброса (та же логика антиспама, что и у подтверждения). */
    fun resendReset() {
        val mail = _resetEmail.value
        if (mail.isBlank()) return
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            repo.passwordReset(mail)
                .onSuccess { r ->
                    _resetCodeSent.value = r.codeSent
                    _info.value = when {
                        r.codeSent -> "Код отправлен повторно"
                        r.mailError == "cooldown" -> "Подождите ${r.wait} сек. перед повторной отправкой"
                        else -> "Не удалось отправить код"
                    }
                }
                .onFailure { e -> _error.value = humanize((e as? ApiException)?.code, e.message) }
            _loading.value = false
        }
    }

    /** Уйти из сброса пароля обратно ко входу. */
    fun cancelReset() {
        _resetCodeSent.value = false
        _resetEmail.value = ""
        backToCredentials()
    }

    private fun goVerify(email: String, sent: Boolean, mailError: String? = null) {
        _pendingEmail.value = email
        _stage.value = AuthStage.VERIFY
        _tgLink.value = null
        _info.value = when {
            sent -> "Код подтверждения отправлен на $email"
            mailError != null -> "Письмо не ушло ($mailError). Подтвердите через Telegram."
            else -> "Проверьте почту $email и введите код"
        }
        if (!sent) queryTg(email)
    }

    fun logout() {
        viewModelScope.launch {
            repo.logout()
            _loggedIn.value = false
            _email.value = ""
            backToCredentials()
        }
    }

    /**
     * Сеанс перестал действовать (любой авторизованный запрос вернул 401).
     *
     * Сервер токен уже не признаёт — держать пользователя на экранах с пустым
     * списком узлов нельзя: сбрасываем токен локально и показываем вход с
     * пояснением, сохраняя e-mail, чтобы не набирать его заново.
     */
    fun sessionExpired() {
        if (!_loggedIn.value) return
        repo.forget()
        _loggedIn.value = false
        _stage.value = AuthStage.CREDENTIALS
        _pendingEmail.value = ""
        _tgLink.value = null
        _error.value = null
        _info.value = "Сеанс истёк — войдите заново"
    }

    private fun humanize(code: String?, fallback: String?): String = when (code) {
        "bad_credentials" -> "Неверный e-mail или пароль"
        "email_not_verified" -> "Почта не подтверждена — введите код из письма"
        "bad_email" -> "Некорректный e-mail"
        "weak_password" -> "Слишком простой пароль (минимум 8 символов)"
        "email_taken" -> "Такой e-mail уже зарегистрирован"
        "bad_code" -> "Неверный код"
        "code_expired" -> "Код устарел — запросите новый"
        "too_many_attempts" -> "Слишком много попыток — запросите новый код"
        "no_code" -> "Код не найден — запросите новый"
        "rate_limited" -> "Слишком часто — подождите минуту"
        "not_found" -> "Аккаунт не найден"
        "mail_not_configured" -> "Отправка почты недоступна — подтвердите через Telegram"
        else -> fallback ?: "Ошибка. Проверьте соединение и попробуйте снова"
    }
}
