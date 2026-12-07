package com.jbvpn.app.vpn

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ConnStatus { DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING, FAILED }

data class VpnUiState(
    val status: ConnStatus = ConnStatus.DISCONNECTED,
    val serverTitle: String? = null,
    val serverIp: String? = null,
    val serverCountry: String? = null,
    val protocol: String = "softether",
    val downBytesPerSec: Long = 0,
    val upBytesPerSec: Long = 0,
    val totalDown: Long = 0,
    val totalUp: Long = 0,
    val durationSec: Long = 0,
    val detail: String? = null,
    val error: String? = null,
    /** Версия ядра (Xray …) — видно в диагностике и на главном. */
    val coreVersion: String? = null,
    /** Настоящий внешний IP, полученный контрольным запросом через узел. */
    val exitIp: String? = null,
    /** Трафик проверен контрольным запросом — «Подключено» означает реально работающий туннель. */
    val verified: Boolean = false,
    /**
     * Фактический выход не совпал с публичным IP выбранного узла: трафик ушёл
     * другим маршрутом. Подсказка для UI и повод уйти на другой узел.
     */
    val exitMismatch: Boolean = false,
    /** IP, которого ждали от выбранного узла (для диагностики). */
    val exitExpected: String? = null,
    /** Сколько попыток установить туннель уже сделано (для счётчика в UI). */
    val attempts: Int = 0,
    /** Узел, на который переключились после сбоя (для подсказки на главном). */
    val failoverTo: String? = null,
    /** Kill Switch: туннель сломан, но трафик намеренно заблокирован. */
    val killSwitchBlocked: Boolean = false,
    /** Последние замеры скорости для графика, КБ/с (старые — первыми). */
    val downHistory: List<Long> = emptyList(),
    val upHistory: List<Long> = emptyList(),
    /** Пинг через туннель, мс (последняя удачная проба/watchdog). 0 — ещё не мерили. */
    val lastPingMs: Int = 0,
    /** Когда последний раз проверяли живость канала (мс эпохи). */
    val lastProbeAt: Long = 0L,
    /** Провалов пробы подряд — видно в диагностике, объясняет переподключения. */
    val probeFails: Int = 0,
    /** Сколько раз служба сама переподнимала туннель в этой сессии. */
    val reconnects: Int = 0,
    /**
     * Счётчики трафика ядра (metrics /debug/vars) читаются прямо сейчас.
     * Пока false и [statsError] не пуст, UI обязан писать «н/д» и причину,
     * а не бесконечные «…»: иначе «не показывает трафик» невозможно отличить
     * от «трафик не идёт» ни пользователю, ни диагностике.
     */
    val statsOk: Boolean = false,
    /** Последняя ошибка чтения счётчиков (коротко, для UI и отчёта). */
    val statsError: String? = null,
    /**
     * Номер попытки подключения. Меняется на каждую новую попытку и на каждое
     * «туннель поднят». Нужен UI, чтобы понять, к какой попытке относится
     * последний авто-выбор узла: пока настройка не догнала включённый сервис,
     * «текущим» считается узел, который мы только что отправили в службу.
     */
    val gen: Long = 0L
) {
    val isBusy: Boolean get() = status == ConnStatus.CONNECTING || status == ConnStatus.DISCONNECTING
    val isOn: Boolean get() = status == ConnStatus.CONNECTED
}

/**
 * Единая точка правды о состоянии туннеля.
 * Сервис пишет, UI подписывается.
 */
object VpnState {
    private val _state = MutableStateFlow(VpnUiState())
    val state: StateFlow<VpnUiState> = _state.asStateFlow()

    fun update(block: (VpnUiState) -> VpnUiState) {
        _state.value = block(_state.value)
    }

    /** Текущий номер попытки подключения (см. [VpnUiState.gen]). */
    fun generation(): Long = _state.value.gen

    fun reset() {
        _state.value = VpnUiState()
    }
}
