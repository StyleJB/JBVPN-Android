package com.jbvpn.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.data.model.ApiException
import com.jbvpn.app.data.model.SessionItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Два шага смены пароля из приложения. */
enum class SecurityStage { FORM, CODE }

/**
 * Экран «Пароль и устройства»: смена пароля (текущий → код из письма → новый)
 * и активные сеансы аккаунта. Логика повторяет веб-кабинет: тот же /app/v1,
 * тот же лимит в 5 писем в час и кулдаун 60 секунд между отправками.
 */
class SecurityViewModel(app: Application) : AndroidViewModel(app) {

    private val api = ServiceLocator.api

    private val _stage = MutableStateFlow(SecurityStage.FORM)
    val stage: StateFlow<SecurityStage> = _stage.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _info = MutableStateFlow<String?>(null)
    val info: StateFlow<String?> = _info.asStateFlow()

    /** Маскированный e-mail, на который ушёл код ("su***@jbvpn.ru"). */
    private val _email = MutableStateFlow("")
    val email: StateFlow<String> = _email.asStateFlow()

    /** Сколько секунд ещё нельзя просить новый код. */
    private val _cool = MutableStateFlow(0)
    val cool: StateFlow<Int> = _cool.asStateFlow()

    private val _triesLeft = MutableStateFlow(0)
    val triesLeft: StateFlow<Int> = _triesLeft.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionItem>>(emptyList())
    val sessions: StateFlow<List<SessionItem>> = _sessions.asStateFlow()

    private val _sessionsLoading = MutableStateFlow(false)
    val sessionsLoading: StateFlow<Boolean> = _sessionsLoading.asStateFlow()

    /** Пароль изменён — экран показывает итог и предлагает вернуться. */
    private val _changed = MutableStateFlow(false)
    val changed: StateFlow<Boolean> = _changed.asStateFlow()

    /** Сеансы погашены полностью (включая текущий) — приложение должно выйти. */
    private val _loggedOut = MutableStateFlow(false)
    val loggedOut: StateFlow<Boolean> = _loggedOut.asStateFlow()

    private var ticker: kotlinx.coroutines.Job? = null

    fun clearMessages() {
        _error.value = null
        _info.value = null
    }

    /** Открытие экрана: восстанавливаем незавершённую смену и грузим сеансы. */
    fun refresh() {
        viewModelScope.launch {
            sessionsRefresh()
            runCatching { api.pwdChangeState() }
                .onSuccess { st ->
                    if (st.pending) {
                        _stage.value = SecurityStage.CODE
                        _email.value = st.email ?: ""
                        _triesLeft.value = st.triesLeft
                        startCooldown(st.wait)
                        _info.value = "Код уже отправлен на ${st.email ?: "почту"}"
                    }
                }
        }
    }

    fun sessionsRefresh() {
        viewModelScope.launch {
            _sessionsLoading.value = true
            runCatching { api.sessions() }
                .onSuccess { _sessions.value = it.sessions }
                .onFailure { e ->
                    if ((e as? ApiException)?.code == "unauthorized") _loggedOut.value = true
                }
            _sessionsLoading.value = false
        }
    }

    fun start(currentPassword: String, password: String, password2: String) {
        clearMessages()
        if (currentPassword.isEmpty()) {
            _error.value = "Введите текущий пароль"
            return
        }
        if (password.length < 8) {
            _error.value = "Новый пароль — минимум 8 символов"
            return
        }
        if (password != password2) {
            _error.value = "Пароли не совпадают"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            runCatching { api.pwdChangeStart(currentPassword, password) }
                .onSuccess { r ->
                    _stage.value = SecurityStage.CODE
                    _email.value = r.email ?: ""
                    _triesLeft.value = 5
                    startCooldown(r.wait)
                    _info.value = "Код отправлен на ${r.email ?: "почту"} — действует 15 минут"
                }
                .onFailure { e -> _error.value = humanize(e) }
            _loading.value = false
        }
    }

    fun resend() {
        if (_cool.value > 0 || _loading.value) return
        clearMessages()
        viewModelScope.launch {
            _loading.value = true
            runCatching { api.pwdChangeResend() }
                .onSuccess { r ->
                    startCooldown(r.wait)
                    _info.value = "Код отправлен ещё раз"
                }
                .onFailure { e -> _error.value = humanize(e) }
            _loading.value = false
        }
    }

    fun confirm(code: String) {
        clearMessages()
        if (code.length < 4) {
            _error.value = "Введите код из письма"
            return
        }
        viewModelScope.launch {
            _loading.value = true
            runCatching { api.pwdChangeConfirm(code) }
                .onSuccess { closed ->
                    _changed.value = true
                    sessionsRefresh()
                    _info.value = if (closed > 0) {
                        "Пароль изменён. Другие устройства разлогинены: $closed"
                    } else {
                        "Пароль изменён"
                    }
                }
                .onFailure { e ->
                    val code2 = (e as? ApiException)?.code
                    // Кода больше нет — возвращаем форму и оставляем видимой причину.
                    if (code2 == "no_code" || code2 == "code_expired") backToForm()
                    _error.value = humanize(e)
                }
            _loading.value = false
        }
    }

    /** Отменить ожидающую смену и вернуться к форме. */
    fun cancel() {
        val wasPending = _stage.value == SecurityStage.CODE && !_changed.value
        backToForm()
        if (wasPending) {
            viewModelScope.launch { runCatching { api.pwdChangeCancel() } }
        }
    }

    fun backToForm() {
        stopTicker()
        _stage.value = SecurityStage.FORM
        _email.value = ""
        _cool.value = 0
        _triesLeft.value = 0
        _info.value = null
        _error.value = null
    }

    fun revokeOthers() {
        clearMessages()
        viewModelScope.launch {
            _sessionsLoading.value = true
            runCatching { api.revokeOtherSessions() }
                .onSuccess { n ->
                    _info.value = if (n > 0) "Закрыто сеансов: $n" else "Других сеансов не было"
                    sessionsRefresh()
                }
                .onFailure { e -> _error.value = humanize(e) }
            _sessionsLoading.value = false
        }
    }

    fun revokeAll() {
        clearMessages()
        viewModelScope.launch {
            _sessionsLoading.value = true
            runCatching { api.revokeAllSessions() }
                .onSuccess { _loggedOut.value = true }
                .onFailure { e -> _error.value = humanize(e) }
            _sessionsLoading.value = false
        }
    }

    private fun startCooldown(seconds: Int) {
        stopTicker()
        _cool.value = seconds.coerceAtLeast(0)
        if (_cool.value <= 0) return
        ticker = viewModelScope.launch {
            while (_cool.value > 0) {
                delay(1000)
                _cool.value = (_cool.value - 1).coerceAtLeast(0)
            }
        }
    }

    private fun stopTicker() {
        ticker?.cancel()
        ticker = null
    }

    private fun humanize(e: Throwable): String = when ((e as? ApiException)?.code) {
        "bad_current" -> "Текущий пароль неверен"
        "same_password" -> "Новый пароль совпадает с текущим"
        "weak_password" -> "Слишком простой пароль (минимум 8 символов)"
        "cooldown" -> "Письмо уже отправлено — подождите минуту"
        "too_many_requests" -> "Слишком много писем за час — попробуйте позже"
        "mail_not_configured", "mail_failed" -> "Письмо не ушло. Попробуйте позже или напишите в поддержку"
        "no_code" -> "Код не найден — запросите новый"
        "code_expired" -> "Код устарел — запросите новый"
        "bad_code" -> "Неверный код"
        "too_many_attempts" -> "Слишком много попыток — запросите новый код"
        "unauthorized" -> "Сеанс истёк — войдите заново"
        "no_email" -> "К аккаунту не привязана почта"
        else -> e.message ?: "Не удалось выполнить. Проверьте соединение"
    }
}
