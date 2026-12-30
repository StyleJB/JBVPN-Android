package com.jbvpn.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jbvpn.app.BuildConfig
import com.jbvpn.app.core.Diag
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.core.UpdateCheck
import com.jbvpn.app.core.UpdateInfo
import com.jbvpn.app.data.net.AppApi
import com.jbvpn.app.data.net.ResilientDns
import com.jbvpn.app.guard.Attest
import com.jbvpn.app.data.model.ApiException
import com.jbvpn.app.data.model.DevicesInfo
import com.jbvpn.app.data.model.Json
import com.jbvpn.app.data.model.KeysDto
import com.jbvpn.app.data.model.L2tpConn
import com.jbvpn.app.data.model.Maps
import com.jbvpn.app.data.model.Pricing
import com.jbvpn.app.data.model.ProfileDto
import com.jbvpn.app.data.model.ServerDto
import com.jbvpn.app.data.store.AppSettings
import com.jbvpn.app.vpn.ConnStatus
import com.jbvpn.app.vpn.JbVpnService
import com.jbvpn.app.vpn.SystemVpn
import com.jbvpn.app.vpn.VpnController
import com.jbvpn.app.vpn.VpnState
import com.jbvpn.app.vpn.VpnUiState
import com.jbvpn.app.vpn.engine.SpeedTest
import com.jbvpn.app.vpn.engine.TunnelProbe
import com.jbvpn.app.util.IpMask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = ServiceLocator.prefs
    private val repo = ServiceLocator.vpn

    val vpnState: StateFlow<VpnUiState> = VpnState.state

    val settings: StateFlow<AppSettings> =
        prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private val _servers = MutableStateFlow<List<ServerDto>>(emptyList())
    val servers: StateFlow<List<ServerDto>> = _servers.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /* ------------------------- Тест соединения ------------------------- */

    /**
     * Состояние экрана «Тест соединения». Живёт во ViewModel, а не в Composable:
     * замер идёт десятки секунд, и поворот экрана/переход назад не должны
     * обрывать его или терять результат.
     */
    data class SpeedUi(
        val running: Boolean = false,
        val phase: String = "",
        /** 0..1 — прогресс текущей фазы; -1 — прогресс неприменим (пинг). */
        val progress: Float = -1f,
        val ping: SpeedTest.PingStats? = null,
        val downBps: Long = 0L,
        val upBps: Long = 0L,
        val error: String? = null,
        val finishedAt: Long = 0L,
        /** Идёт контрольная проверка «трафик реально выходит через узел». */
        val checking: Boolean = false,
        val checkOk: Boolean? = null,
        val checkExitIp: String? = null,
        val checkMs: Long = 0L,
        val checkDetail: String = "",
        /** Живой профиль скачивания (Мбит/с по моментам замера) для графика потока. */
        val downSeries: List<Float> = emptyList()
    )

    private val _speed = MutableStateFlow(SpeedUi())
    val speed: StateFlow<SpeedUi> = _speed.asStateFlow()

    /** Только пинг/потери — быстро, без трафика. */
    fun runPingTest() = startSpeedTest(withSpeed = false)

    /** Полный тест: пинг → скачивание → отдача. */
    fun runFullSpeedTest() = startSpeedTest(withSpeed = true)

    fun clearSpeedResult() {
        if (_speed.value.running) return
        _speed.value = SpeedUi()
    }

    /**
     * Глубокая проверка туннеля: один контрольный HTTPS-запрос ВНУТРИ туннеля.
     * Отвечает на вопрос «трафик действительно выходит через узел», а не «порт
     * узла открыт». Успех подтверждает статус «защищено» и обновляет VpnState,
     * неудача — сразу снимает галочку, не дожидаясь сторожевого таймера.
     */
    fun runTunnelCheck() {
        if (_speed.value.checking) return
        viewModelScope.launch { doTunnelCheck() }
    }

    /** Контрольная проверка туннеля как suspend-шаг (для «Проверить всё»). */
    private suspend fun doTunnelCheck() {
            _speed.value = _speed.value.copy(checking = true, checkOk = null, checkDetail = "")
            val r = try {
                // Проверка с главного экрана должна отвечать за секунды, а не за
                // 10+. Одиночный «сброс» контрольных адресов на сотовой сети —
                // обычное дело (отчёт 30.11 20:46), при этом трафик идёт. Поэтому
                // сначала одна короткая попытка через «быстрый» клиент (таймауты
                // 2 с, один повтор с ?t=), и только если и она не прошла —
                // полная проба по всем контрольным адресам.
                val fast = TunnelProbe.throughTunnel(quick = true, withExitIp = false)
                if (fast.ok) {
                    // Живой выход (внешний IP) — украшение отчёта, но за ним не
                    // стоим: результат показываем сразу, IP подставляем фоном.
                    viewModelScope.launch {
                        val full = runCatching { TunnelProbe.throughTunnel() }.getOrNull()
                        if (full?.exitIp != null) {
                            _speed.value = _speed.value.copy(checkExitIp = full.exitIp)
                            VpnState.update { it.copy(exitIp = full.exitIp) }
                        }
                    }
                    fast
                } else {
                    TunnelProbe.throughTunnel()
                }
            } catch (t: Throwable) {
                TunnelProbe.Result(false, null, 0L, t.message ?: t.javaClass.simpleName)
            }
            val now = System.currentTimeMillis()
            if (r.ok) {
                VpnState.update { it.copy(verified = true, lastProbeAt = now) }
            } else {
                VpnState.update { it.copy(verified = false) }
            }
            Diag.info(
                "test",
                "проверка туннеля: ${if (r.ok) "ок" else "нет связи"} · " +
                    "ip=${r.exitIp ?: "—"} · ${r.latencyMs} мс · ${r.detail}"
            )
            _speed.value = _speed.value.copy(
                checking = false,
                checkOk = r.ok,
                // Неудачу предпочитаем честно: если просили IP и не узнали — ставим
                // прочерк, а не IP прежнего туннеля (иначе главный экран показывал
                // адрес после смены узла — «информация не обновляется», отчёт 1.6.36).
                checkExitIp = if (r.ok) r.exitIp else null,
                checkMs = r.latencyMs,
                checkDetail = r.detail
            )
    }

    /** «Проверить всё»: контрольная проверка туннеля (если VPN включён) → пинг → скорость. */
    fun runAllChecks() {
        if (_speed.value.running || _speed.value.checking) return
        viewModelScope.launch {
            if (VpnState.state.value.isOn) doTunnelCheck()
            doSpeedTest(withSpeed = true)
        }
    }

    private fun startSpeedTest(withSpeed: Boolean) {
        if (_speed.value.running) return
        viewModelScope.launch { doSpeedTest(withSpeed) }
    }

    private suspend fun doSpeedTest(withSpeed: Boolean) {
            // Сохраняем результат проверки туннеля (checkOk/checkExitIp/checkMs):
            // в объединённом блоке «Тест соединения» он не должен пропадать при
            // запуске замера скорости. Старые цифры соответствующего замера чистим.
            _speed.value = _speed.value.copy(
                running = true,
                phase = "Пинг…",
                progress = 0f,
                error = null,
                finishedAt = 0L,
                ping = null,
                downBps = if (withSpeed) 0L else _speed.value.downBps,
                upBps = if (withSpeed) 0L else _speed.value.upBps,
                downSeries = if (withSpeed) emptyList() else _speed.value.downSeries
            )
            try {
                val probes = 6
                val ping = SpeedTest.ping(count = probes) { i ->
                    _speed.value = _speed.value.copy(
                        phase = "Пинг… ${i.coerceAtMost(probes)}/$probes",
                        progress = (i.toFloat() / probes) * (if (withSpeed) 0.25f else 1f)
                    )
                }
                // Пинг дублируем в общее состояние: его показываем на главном экране
                // и в диагностике, он же служит «пульсом» туннеля.
                VpnState.update {
                    it.copy(lastPingMs = ping.avg, lastProbeAt = System.currentTimeMillis())
                }
                Diag.info(
                    "test",
                    "пинг: min=${ping.min} avg=${ping.avg} max=${ping.max} " +
                        "джиттер=${ping.jitter} потери=${ping.lossPct}% (${ping.received}/${ping.sent})"
                )
                _speed.value = _speed.value.copy(ping = ping)
                if (!withSpeed) {
                    _speed.value = _speed.value.copy(
                        running = false, phase = "", progress = -1f,
                        finishedAt = System.currentTimeMillis()
                    )
                    return@doSpeedTest
                }
                if (ping.received == 0) {
                    _speed.value = _speed.value.copy(
                        running = false,
                        phase = "",
                        progress = -1f,
                        error = "канал не отвечает — скорость не измеряем",
                        finishedAt = System.currentTimeMillis()
                    )
                    return@doSpeedTest
                }

                _speed.value = _speed.value.copy(phase = "Скачивание…", progress = 0.3f, downSeries = emptyList())
                val downBefore = VpnState.state.value.totalDown
                val liveSeries = ArrayList<Float>()
                val liveStarted = System.currentTimeMillis()
                var lastLiveAt = 0L
                val down = SpeedTest.download { got ->
                    val now = System.currentTimeMillis()
                    val frac = (got.toDouble() / (8.0 * 1024 * 1024)).coerceIn(0.0, 1.0)
                    if (liveSeries.isEmpty() || now - lastLiveAt >= 140L) {
                        lastLiveAt = now
                        val secs = ((now - liveStarted).coerceAtLeast(1L)) / 1000.0
                        val liveMbps = (got * 8.0 / 1_000_000.0 / secs).toFloat().coerceAtLeast(0f)
                        liveSeries.add(liveMbps)
                        while (liveSeries.size > 48) liveSeries.removeAt(0)
                        _speed.value = _speed.value.copy(
                            progress = 0.3f + (frac * 0.4).toFloat(),
                            downSeries = liveSeries.toList()
                        )
                    } else {
                        _speed.value = _speed.value.copy(progress = 0.3f + (frac * 0.4).toFloat())
                    }
                }
                Diag.info("test", "скачивание: ${SpeedTest.mbit(down)} Мбит/с")
                // Сверка: если скачивание реально прошло, а счётчик ядра не вырос —
                // проблема не в туннеле, а в чтении статистики. Это ровно та
                // неоднозначность, из-за которой приходила жалоба «не показывает трафик».
                if (down > 0) {
                    val grew = VpnState.state.value.totalDown - downBefore
                    if (grew < 100_000L) {
                        Diag.warn(
                            "test",
                            "скачано ${SpeedTest.mbit(down)} Мбит/с, но счётчик ядра вырос " +
                                "на $grew Б — metrics /debug/vars не отдаёт трафик"
                        )
                    } else {
                        Diag.info("test", "счётчик ядра вырос на $grew Б — статистика живая")
                    }
                }
                _speed.value = _speed.value.copy(downBps = down, progress = 0.72f, phase = "Отдача…")

                val up = try {
                    SpeedTest.upload { got ->
                        val frac = (got.toDouble() / SpeedTest.UP_BYTES).coerceIn(0.0, 1.0)
                        _speed.value = _speed.value.copy(progress = 0.72f + (frac * 0.28f).toFloat())
                    }
                } catch (t: Throwable) {
                    // Отдача может не пройти (оператор/сервер), но скачивание уже есть —
                    // показываем его, а про отдачу честно пишем в ошибке.
                    Diag.warn("test", "отдача не измерилась: ${t.javaClass.simpleName}: ${t.message}")
                    0L
                }
                if (up > 0) Diag.info("test", "отдача: ${SpeedTest.mbit(up)} Мбит/с")
                _speed.value = _speed.value.copy(
                    running = false,
                    phase = "",
                    progress = -1f,
                    upBps = up,
                    finishedAt = System.currentTimeMillis()
                )
            } catch (t: Throwable) {
                Diag.warn("test", "тест не удался: ${t.javaClass.simpleName}: ${t.message}")
                _speed.value = _speed.value.copy(
                    running = false,
                    phase = "",
                    progress = -1f,
                    error = t.message ?: t.javaClass.simpleName,
                    finishedAt = System.currentTimeMillis()
                )
            }
    }

    private val _keys = MutableStateFlow<KeysDto?>(null)
    val keys: StateFlow<KeysDto?> = _keys.asStateFlow()

    private val _profile = MutableStateFlow<ProfileDto?>(null)
    val profile: StateFlow<ProfileDto?> = _profile.asStateFlow()

    private val _devices = MutableStateFlow<DevicesInfo?>(null)
    val devices: StateFlow<DevicesInfo?> = _devices.asStateFlow()

    /** Тарифы (для экрана подписки). */
    private val _pricing = MutableStateFlow<Pricing?>(null)
    val pricing: StateFlow<Pricing?> = _pricing.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /**
     * Доступное обновление. Проверяется при запуске (не чаще раза в 12 часов)
     * и по кнопке в настройках. Пока null — никакого диалога не показываем.
     */
    private val _update = MutableStateFlow<UpdateInfo?>(null)
    val update: StateFlow<UpdateInfo?> = _update.asStateFlow()

    /** Текст результата проверки обновлений — показывается прямо в «Настройках». */
    private val _updateStatus = MutableStateFlow<String?>(null)
    val updateStatus: StateFlow<String?> = _updateStatus.asStateFlow()

    /**
     * Выбранный узел живой, но в разы медленнее другого (пара «сейчас» → «лучше»).
     * Молча не переключаем: узел выбран руками.
     */
    private val _slowNode = MutableStateFlow<Pair<ServerDto, ServerDto>?>(null)
    val slowNode: StateFlow<Pair<ServerDto, ServerDto>?> = _slowNode.asStateFlow()

    /**
     * Отказ во входе: все слоты тарифа заняты. Туннель не поднимаем — человек сам
     * решает в кабинете, какое устройство отключить (никакого тихого выбивания).
     */
    data class DeviceGate(val limit: Int, val reason: String, val cabinetUrl: String)

    private val _deviceGate = MutableStateFlow<DeviceGate?>(null)
    val deviceGate: StateFlow<DeviceGate?> = _deviceGate.asStateFlow()

    fun dismissDeviceGate() { _deviceGate.value = null }

    /** Персональные L2TP/IPsec-параметры из /config (сервер/логин/пароль/PSK). */
    private val _conn = MutableStateFlow<L2tpConn?>(null)
    val conn: StateFlow<L2tpConn?> = _conn.asStateFlow()

    /** Узел, для которого пользователь запросил параметры L2TP (показ диалога). */
    private val _l2tpPrompt = MutableStateFlow<ServerDto?>(null)
    val l2tpPrompt: StateFlow<ServerDto?> = _l2tpPrompt.asStateFlow()

    /** Проверка фактического выхода встроенного L2TP-узла (сверка с `exit_ip`). */
    private val _l2tpExit = MutableStateFlow(L2tpExitState())
    val l2tpExit: StateFlow<L2tpExitState> = _l2tpExit.asStateFlow()

    /**
     * Есть ли сохранённый .ovpn. От этого зависит, доступен ли резервный транспорт
     * OpenVPN 3: без профиля кнопка «OpenVPN» в настройках ни к чему не приведёт.
     */
    private val _ovpnReady = MutableStateFlow(false)
    val ovpnReady: StateFlow<Boolean> = _ovpnReady.asStateFlow()

    val selectedServer: StateFlow<ServerDto?> =
        combine(_servers, settings) { list, s ->
            list.firstOrNull { it.id == s.selectedServerId }
                ?: list.firstOrNull { !it.isBuiltin }
                ?: list.firstOrNull()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /* ---------------- Надзор за туннелем и failover ---------------- */

    /*
     * ВАЖНО: эти счётчики объявлены ДО `init` намеренно. `viewModelScope` работает
     * на Dispatchers.Main.immediate, поэтому `observeTunnel()` из init успевает
     * получить ТЕКУЩЕЕ значение VpnState.state ещё в конструкторе. Если объявить
     * поля ниже init, первый же кадр состояния роняет вьюмодель:
     * `NullPointerException: Set.clear() on a null object reference`
     * (падение 1.2.2 — AppViewModel.observeTunnel$1$1.emit, строка с
     * `failoverUsed.clear()`). Здесь порядок объявления — часть логики, не стиль.
     */

    /** Когда все узлы перебраны — даём последний шанс лучшему. */
    private val failoverUsed = mutableSetOf<Long>()
    private var lastFailoverAt = 0L

    /** Сколько раз за сессию уже переключались из-за подмены выходного IP. */
    private var mismatchSwitches = 0

    /** Переключений по обрыву при активном Kill Switch (ограничитель). */
    private var killFailovers = 0

    /**
     * Поколение сервиса, к которому относится последний авто-выбор узла.
     *
     * Без него выбор «следующего» узла опирался на `selectedServer`, а тот идёт за
     * НАСТРОЙКОЙ, куда мы сами пишем `setSelectedServer(next.id)` перед каждым
     * переключением. Пока prefs не сохранились, повторный FAILED (а сервис
     * поднимает Kill Switch с повторной сборкой) выбирал тот же самый «лучший»
     * узел — из журнала 30.11 видно, как после отказа TLS приложение трижды
     * переключало транспорт на одном и том же узле, вместо того чтобы уйти на
     * другой. Здесь запоминаем, на какой узел мы реально отправили сервис, и
     * следующий выбор всегда идёт от него.
     */
    private var failoverTarget: ServerDto? = null
    private var failoverGen = -1L

    /**
     * Узел, с которого реально пришёл сбой.
     *
     * Опора — не настройка (её мы сами меняем), а узел, на который сервис был
     * отправлен последним авто-выбором. Если служба уже начала новую попытку
     * (номер поколения ушёл вперёд), точка отсчёта устарела — опираемся на
     * настройку.
     */
    private fun failingNode(): ServerDto? {
        val t = failoverTarget
        if (t != null && failoverGen == VpnState.generation()) {
            _servers.value.firstOrNull { it.id == t.id }?.let { return it }
        }
        val cur = selectedServer.value ?: return null
        return _servers.value.firstOrNull { it.id == cur.id } ?: cur
    }

    /**
     * Сколько раз пробовали резервный транспорт VLESS+WS+TLS. Повтор разрешён
     * один раз: первая WS-попытка может сорваться из-за мигания сети/транспорта
     * телефона (в логе с MTS видно «Unable to resolve host»), и тогда одна
     * повторная попытка спасает, но петля «WS → WS → …» невозможна.
     */
    private var wsFailovers = 0

    /**
     * Сколько WS-попыток сделано за сессию целиком. Счётчик выше сбрасывается
     * при смене узла (иначе после двух неудач на одном узле приложение больше
     * никогда не пробовало резервный транспорт и продолжало перебирать узлы с
     * заблокированным Reality — ровно это видно в отчёте 1.6.10), а этот не
     * сбрасывается никогда: он и не даёт получить петлю «узел → WS → узел → WS».
     */
    private var wsTotalTries = 0

    /**
     * Сколько раз проверяли Reality на ДРУГОМ узле, прежде чем признать транспорт
     * заблокированным. Ограничение 2: двух чужих узлов хватает, чтобы отличить
     * «сломан один узел» от «оператор режет подпись», и при этом нет петли
     * «узел → узел → узел» на мёртвой сети. Сбрасывается при успехе.
     */
    private var realityNodeRetries = 0

    /**
     * Транспорты, которые уже перепробовали в этой сессии (VLESS ↔ OpenVPN).
     * Нужен, чтобы «Reality заблокирован → OpenVPN → Reality → …» не крутилось вечно:
     * каждый транспорт пробуем ровно один раз. Сбрасывается при успехе и вручную.
     */
    private val transportTried = mutableSetOf<String>()

    /** Момент последней отправки диагностики — гасим дубли от частых нажатий. */
    private var lastDiagAt = 0L

    /** Когда последний раз начинали обновление данных аккаунта (для resume/сети). */
    private var lastRefreshAt = 0L

    /** Текущая сетевая загрузка и отложенный повтор (не теряем refresh при смене сети). */
    private var refreshJob: kotlinx.coroutines.Job? = null
    private var refreshQueued = false

    /** Кэш уже показан в UI в этой сессии аккаунта. */
    private var cacheShown = false

    /** Отложенный refresh после смены физической сети. */
    private var netRefreshJob: kotlinx.coroutines.Job? = null

    /** Последняя наблюдавшаяся предпочтительная сеть (транспорт + handle + validated). */
    private var lastNetKey: String? = null

    /**
     * Слежение за сетью на уровне UI.
     *
     * Служба уже следит за сменой сети для туннеля, но кабинет/подписка грузит
     * ViewModel. Без этого после Wi-Fi → LTE приложение оставалось со старым
     * каталогом узлов (и старым WS-хостом), а /config не перечитывало — снаружи
     * это выглядело как «не видит подписку на мобильном интернете».
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onNetworkChanged()

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) onNetworkChanged()
        }
    }

    private fun networkManager(): ConnectivityManager? =
        getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager

    private fun registerNetworkWatch() {
        val cm = networkManager() ?: return
        // Только физические сети: собственный TUN (TRANSPORT_VPN) сюда не входит,
        // иначе переподключение VPN выглядело бы как «смена сети» и зациклило refresh.
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        runCatching { cm.registerNetworkCallback(request, networkCallback) }
            .onFailure { Diag.warn("api", "слежение за сетью (UI) недоступно: ${it.message}") }
    }

    /**
     * Сеть сменилась. Отменяем текущий зависший refresh (его сокеты привязаны к
     * прежней сети), сбрасываем пул соединений и DNS, затем перечитываем /config.
     *
     * Раньше здесь был баг: `lastNetKind` обновлялся ДО проверки 5-секундного
     * антидребезга, а второй колбэк с тем же типом уже отбрасывался навсегда.
     * Плюс refresh() при `_loading == true` молча игнорировался. В результате
     * после быстрого Wi-Fi → LTE → Wi-Fi кабинет не перечитывался вовсе.
     * Теперь отложенная задача всегда перезапускается на последнюю сеть, а
     * принудительный refresh отменяет старый запрос и стартует новый.
     */
    private fun onNetworkChanged() {
        val key = preferredNetworkKey()
        if (key.isEmpty()) return
        if (key == lastNetKey) return
        lastNetKey = key
        netRefreshJob?.cancel()
        netRefreshJob = viewModelScope.launch {
            // Даём сети встать (адрес/DNS) — иначе первый запрос уйдёт в пустоту.
            kotlinx.coroutines.delay(1_200)
            Diag.info("api", "сеть изменилась ($key) — сбрасываю соединения и обновляю кабинет")
            ServiceLocator.api.resetNetworkState()
            ResilientDns.clear()
            refresh(force = true)
        }
    }

    /**
     * Ключ предпочтительной физической сети: тип + networkHandle + validated.
     * Собственный TUN (TRANSPORT_VPN) исключён. Валидация входит в ключ, чтобы
     * повторять refresh, когда LTE из «есть, но не работает» становится живой.
     */
    private fun preferredNetworkKey(): String {
        val cm = networkManager() ?: return ""
        val nets = runCatching { cm.allNetworks }.getOrNull() ?: return ""
        var best: Network? = null
        var bestScore = -1
        var bestValidated = false
        for (net in nets) {
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val transportScore = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 3
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 2
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 1
                else -> 0
            }
            if (transportScore == 0) continue
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val score = (if (validated) 10 else 0) + transportScore
            if (score > bestScore) {
                bestScore = score
                best = net
                bestValidated = validated
            }
        }
        val chosen = best ?: return ""
        return SystemVpn.describe(chosen, getApplication<Application>()) + if (bestValidated) ":v" else ":u"
    }

    override fun onCleared() {
        runCatching { netRefreshJob?.cancel() }
        runCatching { networkManager()?.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }

    init {
        // Однократное чтение защищённого хранилища: есть ли уже профиль .ovpn.
        _ovpnReady.value = !ServiceLocator.secure.ovpnProfile.isNullOrBlank()
        // Фиксируем исходную сеть ДО регистрации callback, чтобы первый колбэк
        // не считался «сменой сети» и не отменял стартовый refresh.
        lastNetKey = preferredNetworkKey()
        refresh()
        registerNetworkWatch()
        observeTunnel()
        // Проверка обновлений — после старта, чтобы не тормозить первый экран
        // и не толкаться с загрузкой профиля/списка узлов.
        viewModelScope.launch {
            kotlinx.coroutines.delay(2_500)
            checkUpdate(force = false)
        }
        // Раз в 5 минут тихо обновляем /config: online/degraded/loss_pct узлов
        // должны быть свежими, иначе авто-выбор и failover не увидят деградацию
        // канала до перезапуска приложения.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(5 * 60_000L)
                if (ServiceLocator.secure.isLoggedIn) refresh(silent = true)
            }
        }
    }

    /**
     * Проверить, не вышла ли новая версия. force = true — по кнопке из «Настроек»
     * (игнорирует суточный интервал и всегда говорит результат).
     */
    fun checkUpdate(force: Boolean = false) {
        val ctx = getApplication<Application>()
        if (!UpdateCheck.shouldCheck(ctx, force)) return
        if (force) _updateStatus.value = "Проверяю…"
        viewModelScope.launch {
            val res = runCatching { UpdateCheck.checkWithStatus(ctx) }.getOrNull()
            val info = res?.update
            if (info != null) {
                _update.value = info
                _updateStatus.value = "Доступна версия ${info.versionName} — нажмите, чтобы скачать"
                Diag.info("ui", "доступна новая версия ${info.versionName}")
            } else if (res?.ok == true) {
                _updateStatus.value = "Установлена последняя версия"
            } else {
                _updateStatus.value = "Не удалось проверить: сервер обновлений не ответил"
                Diag.warn("ui", "проверка обновлений не дала ответа")
            }
        }
    }

    fun dismissUpdate() {
        _update.value = null
    }

    /** Открыть страницу загрузки новой версии в браузере. */
    fun openUpdate(ctx: Context) {
        val url = _update.value?.url ?: UpdateCheck.DOWNLOAD_PAGE
        if (!UpdateCheck.open(ctx, url)) _notice.value = "Не удалось открыть браузер"
    }

    fun clearNotice() { _notice.value = null }

    /**
     * Сбрасывает всё, что относится к аккаунту.
     *
     * Вызывается при выходе и при принудительном разлогине по 401: ViewModel
     * живёт дольше сеанса, и без сброса после повторного входа (или входа под
     * другим аккаунтом) на экранах до первого refresh оставались серверы,
     * ключи и тариф прошлого пользователя.
     */
    fun clearAccount() {
        refreshQueued = false
        cacheShown = false
        runCatching { refreshJob?.cancel() }
        refreshJob = null
        ServiceLocator.api.cancelInFlight()
        _servers.value = emptyList()
        _keys.value = null
        _devices.value = null
        _profile.value = null
        _pricing.value = null
        _conn.value = null
        _error.value = null
        _notice.value = null
        _loading.value = false
    }

    /**
     * Если туннель упал — молча уводим пользователя на следующий живой узел.
     * Пользователь не должен вручную тыкать серверы после каждого обрыва.
     */
    private fun observeTunnel() {
        viewModelScope.launch {
            VpnState.state.collect { st ->
                when (st.status) {
                    ConnStatus.CONNECTED -> {
                        failoverUsed.clear()
                        transportTried.clear()
                        lastFailoverAt = 0L
                        killFailovers = 0
                        wsFailovers = 0
                        wsTotalTries = 0
                        realityNodeRetries = 0
                        if (!st.exitMismatch) mismatchSwitches = 0
                        if (st.exitMismatch) handleExitMismatch(st)
                        // Подключились тем, что выбрали мы сами (или пользователь) —
                        // запоминаем точку, от которой пойдёт следующий перебор.
                        failoverTarget = null
                        failoverGen = -1L
                        // Главный экран/тест соединения показывает состояние на момент
                        // ПОСЛЕДНЕГО подключения: без этого строки «Проверка туннеля» и
                        // «Пинг» оставались от прежнего туннеля (после переключения
                        // узла или сети их не обновляли вовсе).
                        val lastOk = VpnState.state.value.verified
                        val lastMs = st.lastPingMs
                        if (st.lastProbeAt > 0L) {
                            _speed.value = _speed.value.copy(
                                checkOk = if (lastOk) true else _speed.value.checkOk,
                                checkMs = if (lastMs > 0) lastMs.toLong() else _speed.value.checkMs,
                                checkExitIp = st.exitIp ?: _speed.value.checkExitIp
                            )
                        }
                    }
                    ConnStatus.FAILED -> maybeFailover(st)
                    else -> Unit
                }
            }
        }
    }

    private fun maybeFailover(st: VpnUiState) {
        // Kill Switch кольцует повторы САМ, но по одному и тому же узлу (lastHost).
        // Если узел не отдаёт трафик из-за блокировки транспорта у оператора
        // (лог: «обычный HTTPS проходит, а транспорт — нет»), повторять его
        // бессмысленно — уводим на другой узел. Kill Switch при этом не ослабляется:
        // пока туннель не поднялся, трафик так же заблокирован. Ограничитель нужен,
        // чтобы не крутить бесконечный цикл «узел → узел → узел» в мёртвой сети.
        if (st.killSwitchBlocked && killFailovers >= MAX_KILL_FAILOVERS) {
            Diag.warn("ui", "узлы перебраны, Kill Switch оставлен гасить трафик")
            return
        }
        if (!settings.value.autoReconnect) return
        val now = System.currentTimeMillis()
        if (now - lastFailoverAt < FAILOVER_COOLDOWN_MS) return

        // Оператор режет адрес/порт узла — это НЕ «однотипный» случай: у каждого
        // узла свой IP и свой порт (19504 / 52929 / 13042 / 48390), поэтому другой
        // узел лечит такой вердикт, а WS-резерв уводит трафик через релей на 443.
        // В отчёте 1.6.12 ровно это и произошло: порт Финикса порезали, приложение
        // ушло на WS через Хельсинки и получило RTT 470 мс / 16 Мбит/с вместо
        // 40 мс и сотен Мбит/с на соседнем узле. Поэтому при nodeCut сначала
        // меняем узел и только если живых узлов нет — идём на WS.
        if (st.error?.contains(NODE_BLOCKED_MARK) == true && switchNode(st)) return

        // «Режут TLS/SNI до узла» — вердикт про АДРЕС, а не про протокол: SNI у
        // узлов разные (www.alza.cz / www.microsoft.com / www.amazon.com). До
        // 1.6.36 приложение в этом случае меняло транспорт на том же узле и
        // оставалось на том же SNI — в журнале 30.11 три попытки WS подряд на
        // одном Helsinki. Владелец ждёт выбора ДРУГОГО СЕРВЕРА, и в первую
        // очередь того, у которого уже есть горловина WS+TLS на 443 (снаружи это
        // обычный HTTPS и режется заметно реже). Только если таких нет —
        // переключаем узел обычным путём.
        if (st.error?.contains(TLS_CUT_MARK) == true && switchToWsNode(st)) return

        // Иначе сначала пробуем сменить ТРАНСПОРТ, а не узел: если оператор режет
        // именно подпись Reality, перебор узлов ничего не даст — подпись одна.
        if (tryTransportFailover(st)) return
        switchNode(st)
    }

    /**
     * Уйти на другой узел по уже готовой WS+TLS-ссылке (443, другой SNI).
     *
     * Отличие от [switchNode]: не тратим круг на Reality к тому же узлу, а
     * сразу отправляем ссылку через горловину релея — это самый короткий путь
     * из состояния «TLS до узла не проходит».
     */
    private fun switchToWsNode(st: VpnUiState): Boolean {
        val current = failingNode() ?: return false
        failoverUsed += current.id
        val withWs = _servers.value
            .filter { !it.isBuiltin && it.online && !it.vlessWs.isNullOrBlank() && it.id !in failoverUsed }
        if (withWs.isEmpty()) return false
        val next = withWs.minWithOrNull(
            compareBy<ServerDto>({ it.degraded }, { it.effectivePing })
        ) ?: return false
        if (wsTotalTries >= MAX_WS_TOTAL) return false
        val gen = VpnState.generation()
        wsFailovers++
        wsTotalTries++
        transportTried += JbVpnService.PROTOCOL_VLESS_WS
        lastFailoverAt = System.currentTimeMillis()
        failoverTarget = next
        failoverGen = gen
        if (st.killSwitchBlocked) killFailovers++
        Diag.warn(
            "ui",
            "TLS/SNI до «${current.title}» режется → сам выбираю другой узел с WS+TLS: " +
                "«${next.title}» (" + IpMask.host(next.ipAddress) + ")" +
                if (st.killSwitchBlocked) " [Kill Switch, $killFailovers/$MAX_KILL_FAILOVERS]" else ""
        )
        _notice.value = "TLS до ${current.title} не проходит — переключаюсь на ${next.title}"
        viewModelScope.launch {
            prefs.setSelectedServer(next.id)
            prefs.setResume(next.ipAddress, next.port ?: 443, next.vlessWs)
        }
        VpnState.update { it.copy(failoverTo = next.title) }
        VpnController.connect(getApplication(), next, JbVpnService.PROTOCOL_VLESS_WS, next.vlessWs)
        return true
    }

    /**
     * Переключение на другой узел каталога (минуя смену транспорта).
     *
     * @return true, если подключение к другому узлу действительно запущено.
     */
    private fun switchNode(st: VpnUiState): Boolean {
        // Живые VLESS-узлы; в первую очередь стабильные (без деградации), у
        // которых есть персональная ссылка (без неё подключение уйдёт общим
        // ключом на сервер по умолчанию). Деградировавшие — только запасной путь.
        val live = _servers.value.filter { !it.isBuiltin && it.online }
        val stable = live.filter { !it.degraded }
        val candidates = stable.filter { !it.vless.isNullOrBlank() }
            .ifEmpty { live.filter { !it.vless.isNullOrBlank() } }
            .ifEmpty { stable }
            .ifEmpty { live }
        if (candidates.isEmpty()) return false

        val now = System.currentTimeMillis()
        val current = failingNode()
        if (current != null) failoverUsed += current.id

        val next = candidates
            .filter { it.id !in failoverUsed }
            .minWithOrNull(compareBy<ServerDto>({ it.degraded }, { it.effectivePing }))
            ?: run {
                // Перебрали всё — начинаем круг заново с лучшего по задержке.
                val best = candidates.minWithOrNull(
                    compareBy<ServerDto>({ it.degraded }, { it.effectivePing })
                ) ?: return false
                failoverUsed.clear()
                failoverUsed += best.id
                best
            }

        if (current != null && next.id == current.id) return false
        // Другой узел — другой повод попробовать WS+TLS: две неудачи были на
        // прежнем узле, и после двух безуспешных попыток приложение больше не
        // предлагало резерв вовсе. Общий лимит (wsTotalTries) остаётся.
        if (current != null && next.id != current.id) wsFailovers = 0
        lastFailoverAt = now
        // Точка отсчёта для следующего перебора: пока настройка не догнала
        // включённый сервис, «текущим» считаем именно этот узел.
        failoverTarget = next
        failoverGen = VpnState.generation()
        if (st.killSwitchBlocked) killFailovers++
        Diag.warn(
            "ui",
            "обрыв туннеля → переключаюсь на «${next.title}» (" +
                IpMask.endpoint(next.ipAddress, next.port) + ")" +
                if (st.killSwitchBlocked) " [Kill Switch, $killFailovers/$MAX_KILL_FAILOVERS]" else ""
        )
        _notice.value = "Обрыв — переключаюсь на ${next.title}"
        viewModelScope.launch {
            prefs.setSelectedServer(next.id)
            val proto = next.protocol ?: settings.value.protocol
            prefs.setResume(next.ipAddress, next.port ?: 443, linkFor(next, proto) ?: next.vless)
        }
        VpnState.update { it.copy(failoverTo = next.title) }
        val proto = next.protocol ?: settings.value.protocol
        VpnController.connect(getApplication(), next, transportFor(proto), linkFor(next, proto))
        return true
    }

    /**
     * Сеть оператора режет подпись текущего транспорта (в логе с телефона:
     * обычный HTTPS и сам узел видны, а трафик через VLESS-Reality не идёт).
     * Другой узел тут не поможет — помогает ДРУГОЙ транспорт. Если пользователь
     * импортировал .ovpn, поднимаем резервное нативное ядро OpenVPN 3 на том же узле.
     *
     * Меняем транспорт ТОЛЬКО по вердикту «приговорён транспорт»: при «интернета нет
     * вовсе» и «режут адрес/порт узла» лечение другое (см. JbVpnService.diagnoseBlocking).
     *
     * @return true, если переключение запущено (вызывающему больше ничего не нужно).
     */
    private fun tryTransportFailover(st: VpnUiState): Boolean {
        val err = st.error ?: return false
        // Смену транспорта лечат ТРИ вердикта оператора (см. JbVpnService.diagnoseBlocking):
        //  - режут подпись транспорта (DPI на Reality) → WS+TLS с другой подписью;
        //  - режут адрес/порт узла (весь узел недоступен) → WS+TLS идёт на 443 другого IP;
        //  - режут TLS/SNI до узла → WS+TLS с другим SNI.
        // Подпись Reality у узлов одна, поэтому при «приговорён транспорт/SNI»
        // перебор узлов ничего не меняет — лечит именно другая подпись (WS+TLS).
        // Адрес/порт узла — наоборот, у каждого свой; этот случай обрабатывается
        // ДО нас (maybeFailover сначала пробует другой узел, см. switchNode).
        val transportCut = err.contains(TRANSPORT_BLOCKED_MARK)
        val nodeCut = err.contains(NODE_BLOCKED_MARK)
        val tlsCut = err.contains(TLS_CUT_MARK)
        if (!transportCut && !nodeCut && !tlsCut) return false

        // Что уже пробовали: st.protocol — транспорт последней попытки.
        if (st.protocol.isNotBlank()) transportTried += st.protocol

        val current = selectedServer.value ?: return false
        if (current.isBuiltin) return false

        // Шаг 0. Вердикт «режут транспорт» поставлен по ОДНОМУ узлу, а это не
        // доказательство для сети. 23.11.2026 в 11:39 приложение объявило Reality
        // заблокированной после отказа узла DE и увело пользователя на WS+TLS,
        // хотя через минуту та же самая ссылка на NL поднималась и трафик шёл
        // (проверено внешним клиентом). Поэтому сначала повторяем Reality на
        // ДРУГОМ узле — и только если и там не поехало, меняем транспорт.
        if (transportCut && realityNodeRetries < MAX_REALITY_NODE_RETRIES) {
            realityNodeRetries++
            Diag.warn(
                "ui",
                "«транспорт режется» сказано по одному узлу — проверяю Reality на другом " +
                    "[$realityNodeRetries/$MAX_REALITY_NODE_RETRIES]"
            )
            if (switchNode(st)) {
                _notice.value = "Проверяю Reality на другом узле"
                return true
            }
        }

        // Шаг 1. Другой ТРАНСПОРТ: VLESS+WS+TLS. Узлы однотипны, поэтому перебор
        // узлов подпись не меняет, а WS+TLS — другая подпись: снаружи обычный
        // HTTPS, его оператор режет заметно реже, чем Reality.
        if (wsFailovers < MAX_WS_FAILOVERS && wsTotalTries < MAX_WS_TOTAL) {
            // Сначала тот же узел; если у него WS нет — ближайший узел, где есть.
            val wsNode = current.takeIf { !it.vlessWs.isNullOrBlank() }
                ?: _servers.value
                    .filter { it.isStable && !it.vlessWs.isNullOrBlank() }
                    .ifEmpty {
                        _servers.value.filter {
                            !it.isBuiltin && it.online && !it.vlessWs.isNullOrBlank()
                        }
                    }
                    .minWithOrNull(compareBy<ServerDto>({ it.degraded }, { it.effectivePing }))
            if (wsNode != null) {
                wsFailovers++
                wsTotalTries++
                transportTried += JbVpnService.PROTOCOL_VLESS_WS
                lastFailoverAt = System.currentTimeMillis()
                if (wsNode.id != current.id) failoverUsed += current.id
                val why = when {
                    transportCut -> "Reality режется"
                    nodeCut -> "узел " + IpMask.endpoint(current.ipAddress, current.port) + " режется"
                    else -> "TLS/SNI до узла режется"
                }
                Diag.warn(
                    "ui",
                    "$why → WS+TLS на «${wsNode.title}» (" + IpMask.host(wsNode.ipAddress) + ")" +
                        if (wsFailovers > 1) " [повтор $wsFailovers/$MAX_WS_FAILOVERS]" else ""
                )
                _notice.value = when {
                    transportCut -> "Reality режется — пробую WS+TLS"
                    nodeCut -> "Узел недоступен — пробую WS+TLS на 443"
                    else -> "Режут TLS до узла — пробую WS+TLS"
                }
                viewModelScope.launch {
                    prefs.setSelectedServer(wsNode.id)
                    // В resume кладём именно WS-ссылку: после перезагрузки сервис
                    // поднимется тем же рабочим транспортом, а не снова Reality.
                    prefs.setResume(wsNode.ipAddress, wsNode.port ?: 443, wsNode.vlessWs)
                }
                VpnState.update { it.copy(failoverTo = wsNode.title) }
                VpnController.connect(
                    getApplication(), wsNode,
                    JbVpnService.PROTOCOL_VLESS_WS, wsNode.vlessWs
                )
                return true
            }

            // WS-резерва нет ни у одного узла каталога. Раньше на этом молча шли
            // дальше — пользователь видел «не работает» без внятной причины.
            // Ссылку vless_ws отдаёт сервер (vpncore.app_api.servers_public), и она
            // могла появиться уже после запуска приложения, поэтому перечитываем
            // каталог и говорим об этом вслух. Повтор случится сам: счётчик
            // wsFailovers не увеличиваем, так что резерв не «съеден».
            Diag.warn("ui", "WS-резерва нет ни у одного узла каталога — обновляю список узлов")
            _notice.value = "Обновляю список узлов — ищу WS+TLS"
            refresh()
            return false
        }

        // Шаг 2. Резервное ядро OpenVPN 3 на том же узле (если профиль импортирован).
        // Для вердикта «режут адрес/порт узла» этот шаг пропускаем: профиль .ovpn
        // указывает на тот же узел, и тратить на него попытку бессмысленно —
        // быстрее уйти на другой узел (это делает вызывающий).
        if (nodeCut && !transportCut && !tlsCut) return false
        if (AppSettings.PROTO_OPENVPN in transportTried) return false
        val profile = ServiceLocator.secure.ovpnProfile
        if (profile.isNullOrBlank()) {
            Diag.warn("ui", "транспорт ${st.protocol} заблокирован, но .ovpn не импортирован")
            _notice.value = "Оператор режет транспорт — импортируйте .ovpn в «Настройках»"
            return false
        }

        transportTried += AppSettings.PROTO_OPENVPN
        lastFailoverAt = System.currentTimeMillis()
        Diag.warn(
            "ui",
            "транспорт ${st.protocol} заблокирован оператором → поднимаю OpenVPN " +
                "на «${current.title}» (" + IpMask.endpoint(current.ipAddress, current.port) + ")"
        )
        _notice.value = "Reality режется оператором — пробую OpenVPN"
        VpnState.update { it.copy(failoverTo = current.title) }
        VpnController.connect(getApplication(), current, AppSettings.PROTO_OPENVPN)
        return true
    }

    /**
     * Туннель поднялся, но фактический выход не совпал с публичным IP выбранного
     * узла — значит трафик ушёл другим маршрутом (как раз то, что раньше делало
     * выбор сервера декоративным). Уходим на другой узел; не более 3 раз за сессию,
     * чтобы не гонять пользователя по кругу, если узлы действительно однотипны.
     */
    private fun handleExitMismatch(st: VpnUiState) {
        if (!settings.value.autoReconnect) {
            _notice.value = "Выход идёт через другой узел — выберите сервер заново"
            return
        }
        if (mismatchSwitches >= MAX_MISMATCH_SWITCHES) return
        val candidates = _servers.value
            .filter { it.isStable && !it.vless.isNullOrBlank() && it.id !in failoverUsed }
            .ifEmpty {
                _servers.value.filter {
                    !it.isBuiltin && it.online && !it.vless.isNullOrBlank() && it.id !in failoverUsed
                }
            }
        val next = candidates.minWithOrNull(
            compareBy<ServerDto>({ it.degraded }, { it.effectivePing })
        ) ?: return
        mismatchSwitches++
        lastFailoverAt = System.currentTimeMillis()
        Diag.warn(
            "ui",
            "выход не тот: ждали ${IpMask.display(st.exitExpected)}, получили ${IpMask.display(st.exitIp)} → «${next.title}»"
        )
        _notice.value = "Узел отдал чужой выход — переключаюсь на ${next.title}"
        selectedServer.value?.let { failoverUsed += it.id }
        viewModelScope.launch {
            prefs.setSelectedServer(next.id)
            val proto = next.protocol ?: settings.value.protocol
            prefs.setResume(next.ipAddress, next.port ?: 443, linkFor(next, proto) ?: next.vless)
        }
        val proto = next.protocol ?: settings.value.protocol
        VpnController.connect(getApplication(), next, transportFor(proto), linkFor(next, proto))
    }

    /**
     * Ключ протокола из настроек/каталога → ключ транспорта для сервиса.
     *
     * В настройках четыре протокола: VLESS/Reality ([AppSettings.PROTO_VLESS]),
     * Hysteria 2 ([AppSettings.PROTO_HYSTERIA]), SSL-VPN (SoftEther) и OpenVPN.
     * Сервис в этом процессе умеет два транспорта: Xray (Reality/WS/Hysteria2)
     * и OpenVPN 3. SoftEther — внешний/system-путь, поэтому Reality, Hysteria и
     * SoftEther нормализуются в [JbVpnService.PROTOCOL_VLESS], а в
     * VpnState.protocol всегда лежит honest-транспорт: по нему принимает решения
     * авто-перебор (см. [tryTransportFailover]).
     */
    private fun transportFor(protocol: String?): String = when (protocol) {
        AppSettings.PROTO_OPENVPN -> JbVpnService.PROTOCOL_OPENVPN
        AppSettings.PROTO_HYSTERIA -> JbVpnService.PROTOCOL_HYSTERIA
        else -> JbVpnService.PROTOCOL_VLESS
    }

    /**
     * Ссылка выбранного протокола для узла: Hysteria 2, если пользователь её
     * выбрал и сервер выдал `hysteria2://`. null = обычная VLESS-ссылка узла.
     */
    private fun linkFor(server: ServerDto, protocol: String? = settings.value.protocol): String? =
        if (protocol == AppSettings.PROTO_HYSTERIA && !server.hysteria.isNullOrBlank()) {
            server.hysteria
        } else {
            null
        }

    /**
     * Псевдо-узел для подключения по импортированному .ovpn, когда API не отдал
     * список серверов (например, у получателя файла нет своей подписки).
     * Адрес и порт берём из строки `remote` самого профиля; туннель всё равно
     * поднимает OpenVPN 3 по тексту профиля, здесь нужны только подпись и адрес.
     */
    private fun ovpnPseudoServer(): ServerDto? {
        val text = ServiceLocator.secure.ovpnProfile?.takeIf { it.isNotBlank() } ?: return null
        val m = Regex("(?m)^\\s*remote\\s+(\\S+)\\s+(\\d+)").find(text) ?: return null
        val host = m.groupValues[1]
        val port = m.groupValues[2].toIntOrNull() ?: return null
        return ServerDto(
            id = 0L,
            country = "OpenVPN",
            city = "файл .ovpn",
            ipAddress = host,
            port = port,
            protocol = JbVpnService.PROTOCOL_OPENVPN,
            kind = "openvpn",
            online = true
        )
    }

    /* ---------------- Диагностика ---------------- */
    /** Текстовый снимок состояния туннеля — идёт в отчёт вместе с журналом. */
    fun diagSnapshot(): String {
        val s = VpnState.state.value
        val st = settings.value
        return buildString {
            append("статус: ").append(s.status)
            append(" · узел ").append(s.serverTitle ?: "—").append(" (").append(IpMask.host(s.serverIp)).append(')')
            append("\nядро: ").append(s.coreVersion ?: "—")
            append(" · трафик проверен: ").append(if (s.verified) "да" else "нет")
            append(" · попыток: ").append(s.attempts)
            append("\nвнешний IP: ").append(IpMask.display(s.exitIp))
            append(" · ошибка: ").append(s.error ?: "—")
            append("\nнастройки: killSwitch=").append(st.killSwitch)
            append(", split=").append(st.splitTunnelEnabled)
            append(", ruApps=").append(st.openRuApps)
            append(", reconnect=").append(st.autoReconnect)
            append(", autoServer=").append(st.autoServer)
        }
    }

    /** Отправить диагностику на сервер (по кнопке на экране «Диагностика»). */
    fun sendDiagnostics(context: Context) {
        // Кнопку легко нажать несколько раз подряд (в логе 1.1.0 было 5 отправок
        // за 5 секунд) — сервер получал дубли. Гасим повторы в пределах минуты.
        val now = System.currentTimeMillis()
        if (now - lastDiagAt < DIAG_COOLDOWN_MS) {
            _notice.value = "Диагностика уже отправлена — повтор возможен через минуту"
            return
        }
        lastDiagAt = now
        viewModelScope.launch {
            _notice.value = "Отправляю диагностику…"
            val report = Diag.report(context, diagSnapshot())
            val ok = runCatching {
                ServiceLocator.api.report(BuildConfig.VERSION_NAME, report)
                true
            }.getOrDefault(false)
            Diag.info("diag", "отчёт отправлен: $ok")
            _notice.value = if (ok) "Диагностика отправлена в поддержку" else "Не удалось отправить диагностику"
        }
    }

    fun clearDiagnostics() {
        Diag.clear()
        _notice.value = "Журнал очищен"
    }

    /* ---------------- Данные аккаунта ---------------- */

    /**
     * Применить /config к UI. [measure] = false для кэша: показываем подписку и
     * список узлов сразу, не запуская сетевые пинги до ответа кабинета.
     */
    private suspend fun applyConfig(cfg: com.jbvpn.app.data.model.AppConfig, measure: Boolean) {
        // Встроенные L2TP/IPsec-узлы не нужны в интерфейсе: приложение
        // работает через VLESS, а «системный VPN» только путал список.
        _servers.value = Maps.servers(cfg.servers).filter { !it.isBuiltin }
        _profile.value = Maps.profile(cfg, ServiceLocator.secure.email)
        // ВАЖНО: пустой блок devices не должен стирать уже показанные ключи.
        // Иначе любой refresh() (старт, «потянуть вниз», фейловер при обрыве
        // VPN) обнулял экран «Ключи» при живом ключе.
        cfg.devices?.let { d ->
            _devices.value = d
            _keys.value = Maps.keys(d)
        } ?: run {
            if (_devices.value == null) {
                repo.cachedDevices()?.let { d ->
                    _devices.value = d
                    _keys.value = Maps.keys(d)
                }
            }
        }
        _pricing.value = cfg.pricing
        _conn.value = cfg.conn
        if (measure && _servers.value.isNotEmpty()) pingAll()
    }

    /**
     * Обновить данные кабинета.
     *
     * Порядок: 1) мгновенно показываем последний успешный /config из кэша —
     * подписка и узлы видны сразу, даже без сети; 2) запускаем сетевой запрос
     * (параллельный опрос всех входов, максимум 15 с); 3) при успехе обновляем
     * кэш и UI. Повторный вызов во время загрузки не теряется: обычный ставится
     * в очередь, force (смена сети) отменяет старый запрос и стартует новый.
     */
    fun refresh(force: Boolean = false, silent: Boolean = false) {
        // Сессия протухла / разлогинили — обновление «вслепую» вернуло бы пустые
        // списки вместо ошибки. Кабинет просит войти заново.
        if (!ServiceLocator.secure.isLoggedIn) return
        if (refreshJob?.isActive == true) {
            if (!force) {
                refreshQueued = true
                return
            }
            // Смена сети: старый запрос привязан к прежним сокетам — рвём его.
            runCatching { refreshJob?.cancel() }
            ServiceLocator.api.cancelInFlight()
        }
        refreshQueued = false
        lastRefreshAt = System.currentTimeMillis()
        // Аттестация клиента живёт отдельно от загрузки данных: медленная сеть
        // или отсутствие /attest не должны задерживать список серверов.
        viewModelScope.launch(Dispatchers.IO) {
            try {
                Attest.maybeSend(getApplication(), ServiceLocator.api)
            } catch (_: Throwable) {
                /* никогда не мешаем основному сценарию */
            }
        }
        val job = viewModelScope.launch {
            val me = coroutineContext[kotlinx.coroutines.Job]
            try {
                if (!silent) _loading.value = true
                _error.value = null
                // 1) Кэш — до сети, чтобы интерфейс не показывал «нет подписки»
                //    в ожидании таймаута /config.
                if (!cacheShown) {
                    repo.cachedConfig()?.let { cached ->
                        applyConfig(cached, measure = false)
                        cacheShown = true
                        Diag.info("api", "показаны последние данные кабинета из кэша (без ожидания сети)")
                    }
                }
                // 2) Сеть. repo.config() сам вернёт кэш, если сеть совсем недоступна.
                repo.config()
                    .onSuccess { cfg ->
                        applyConfig(cfg, measure = true)
                        cacheShown = true
                        _error.value = null
                    }
                    .onFailure { e ->
                        // Фолбэк: если /config недоступен (например, сессия истекла) — только ноды.
                        repo.servers()
                            .onSuccess {
                                _servers.value = it.filter { s -> !s.isBuiltin }
                                    .sortedBy { s -> if (s.ping <= 0) Int.MAX_VALUE else s.ping }
                                pingAll()
                            }
                            .onFailure { e2 ->
                                // Совсем нет сети: показываем последний известный
                                // список ключей из кэша, а не пустой экран.
                                if (_devices.value == null) {
                                    repo.cachedDevices()?.let { d ->
                                        _devices.value = d
                                        _keys.value = Maps.keys(d)
                                    }
                                }
                                _error.value = humanize(e2)
                            }
                    }
            } finally {
                if (refreshJob === me) {
                    refreshJob = null
                    if (!silent) _loading.value = false
                    if (refreshQueued) {
                        refreshQueued = false
                        refresh()
                    }
                }
            }
        }
        refreshJob = job
    }

    /**
     * Обновить данные, если с прошлой загрузки прошло [maxAgeMs]. Вызывается при
     * возврате в приложение (ON_START): после сна телефон мог сменить сеть, а
     * подписка/каталог — устареть. 0 = обновить принудительно.
     */
    fun refreshIfStale(maxAgeMs: Long = RESUME_REFRESH_MS) {
        if (maxAgeMs > 0 && System.currentTimeMillis() - lastRefreshAt < maxAgeMs) return
        refresh()
    }

    /** Реальный замер задержки TCP-подключением мимо VPN (мс), -1 — недоступен. */
    private fun pingAll() {
        viewModelScope.launch {
            val list = _servers.value
            if (list.isEmpty()) return@launch
            val measured = list.map { server ->
                async(Dispatchers.IO) {
                    server.copy(ping = ping(server.ipAddress, server.port ?: 443))
                }
            }.awaitAll()
            _servers.value = measured.sortedWith(
                compareBy<ServerDto>(
                    { if (it.online) 0 else 1 },
                    { if (it.degraded) 1 else 0 },
                    { it.effectivePing }
                )
            )

            // Свежая ссылка из API авторитетнее сохранённой. После переезда узла
            // (смена IP и ключа Reality) в resume остаётся старая ссылка: ядро
            // поднимается, статус CONNECTED, но трафик не идёт — проверка туннеля
            // и пинг валятся по таймауту, пока человек не закрепит узел руками.
            // Поэтому подтягиваем ссылку выбранного узла при каждом замере.
            val pinnedNow = settings.value.selectedServerId
            if (pinnedNow != null) {
                val proto = settings.value.protocol
                val fresh = measured.firstOrNull { it.id == pinnedNow && !it.vless.isNullOrBlank() }
                // WS-ссылка живёт отдельно от основной: после переезда WS-входа
                // (например, wss.jbvpn.art → billing.jbvpn.ru) служба продолжала
                // брать старую из lastVlessWs, и на соте резерв не поднимался.
                val freshWs = fresh?.vlessWs?.takeIf { it.isNotBlank() }
                if (fresh != null && freshWs != null && freshWs != settings.value.resumeVlessWs) {
                    prefs.setResumeWs(freshWs)
                    Diag.info("ui", "WS-ссылка узла «${fresh.title}» обновлена с сервера")
                }
                val freshWsAlt = fresh?.vlessWsAlt?.takeIf { it.isNotBlank() }
                if (fresh != null && freshWsAlt != null && freshWsAlt != settings.value.resumeVlessWsAlt) {
                    prefs.setResumeWsAlt(freshWsAlt)
                    Diag.info("ui", "WS-резерв узла «${fresh.title}» обновлён с сервера")
                }
                val freshHy = fresh?.hysteria?.takeIf { it.isNotBlank() }
                if (fresh != null && freshHy != null && freshHy != settings.value.resumeHysteria) {
                    prefs.setResumeHysteria(freshHy)
                }
                val freshLink = fresh?.let { linkFor(it, proto) ?: it.vless }?.takeIf { it.isNotBlank() }
                if (fresh != null && freshLink != null && freshLink != settings.value.resumeVless) {
                    prefs.setResume(fresh.ipAddress, fresh.port ?: 443, freshLink)
                    Diag.info("ui", "ссылка узла «${fresh.title}» обновлена с сервера")
                    // Сам сервис этой ссылки не перечитывает — он держит ту, что
                    // пришла в заявке. Без повторной заявки «обновление ссылки»
                    // оставалось только в prefs и ни на что не влияло (журнал
                    // 23:23: «ссылка обновлена», а туннель — на старой). Пока
                    // туннель жив, его не трогаем: новая ссылка пригодится при
                    // следующем переподключении.
                    if (VpnState.state.value.status != com.jbvpn.app.vpn.ConnStatus.CONNECTED &&
                        VpnState.state.value.status != com.jbvpn.app.vpn.ConnStatus.CONNECTING
                    ) {
                        VpnController.connect(
                            getApplication(), fresh, transportFor(proto), freshLink
                        )
                    }
                }
            }

            // Выбранный узел перестал отвечать (оператор режет адрес/порт) или
            // (в авто-режиме) деградировал по health-замеру сервера — уходим на
            // живой стабильный узел сами, но ТОЛЬКО пока туннель не поднят/не
            // поднимается: на соте один TCP-пинг до узла может не пройти при
            // работающем VPN, и раньше приложение молча меняло выбранный узел
            // (в отчёте 23.12 01:05:55 Frankfurt→Helsinki без фактического обрыва).
            // Это ломало следующий reconnect и выглядело как «само переключилось».
            val chosenId = settings.value.selectedServerId
            val vpnBusy = VpnState.state.value.status == ConnStatus.CONNECTED ||
                VpnState.state.value.status == ConnStatus.CONNECTING
            val autoMode = settings.value.autoServer
            var autoSwitched = false
            if (chosenId != null && !vpnBusy) {
                val chosen = measured.firstOrNull { it.id == chosenId }
                val dead = chosen != null && !chosen.isBuiltin && chosen.ping <= 0
                val degraded = chosen != null && !chosen.isBuiltin && autoMode &&
                    (!chosen.online || chosen.degraded)
                if (dead || degraded) {
                    val stable = measured.filter {
                        it.id != chosenId && it.isStable && !it.vless.isNullOrBlank()
                    }
                    val fallback = measured.filter {
                        it.id != chosenId && !it.isBuiltin && it.online &&
                            it.ping > 0 && !it.vless.isNullOrBlank()
                    }
                    val pool = if (degraded) stable else stable + fallback
                    val better = pool.minByOrNull { it.effectivePing }
                    if (better != null) {
                        prefs.setSelectedServer(better.id)
                        prefs.setResume(better.ipAddress, better.port ?: 443,
                            linkFor(better) ?: better.vless)
                        prefs.setResumeWs(better.vlessWs)
                        prefs.setResumeWsAlt(better.vlessWsAlt)
                        prefs.setResumeHysteria(better.hysteria)
                        autoSwitched = true
                        Diag.warn(
                            "ui",
                            if (degraded)
                                "узел «${chosen?.title}» деградировал — автовыбор переключает на «${better.title}»"
                            else
                                "узел «${chosen?.title}» не отвечает — переключаюсь на «${better.title}»"
                        )
                    }
                }
            }

            // Узел живой, но втрое медленнее другого — предлагаем переключиться.
            // Пользователь выбрал сервер руками, поэтому сами не переключаем, но
            // и молчать нечестно: Phoenix из РФ — это пол ~300 мс, Амстердам —
            // ~50 мс, и по логам с телефона видно min=301 / avg=1730.
            val pinnedId = settings.value.selectedServerId
            if (pinnedId != null && !autoSwitched) {
                val cur = measured.firstOrNull { it.id == pinnedId }
                val best = measured
                    .filter { it.isStable && it.ping > 0 && !it.vless.isNullOrBlank() }
                    .minByOrNull { it.effectivePing }
                if (cur != null && best != null && !cur.isBuiltin &&
                    cur.id != best.id && cur.ping > 0 &&
                    best.ping * 3 < cur.ping && cur.ping - best.ping >= 80
                ) {
                    _slowNode.value = cur to best
                }
            }

            if (autoMode && settings.value.selectedServerId == null && !autoSwitched) {
                // Автовыбор — только живые стабильные VLESS-ноды: builtin (L2TP)
                // не поднимается ядром приложения, а деградировавший/мёртвый узел
                // брать нельзя. Если стабильных нет — берём лучший из оставшихся,
                // чтобы не остаться без транспорта.
                val stable = measured.filter { it.isStable }
                val live = measured.filter { !it.isBuiltin && it.online }
                val pick = stable.filter { !it.vless.isNullOrBlank() }
                    .minByOrNull { it.effectivePing }
                    ?: live.filter { !it.vless.isNullOrBlank() }
                        .minByOrNull { it.effectivePing }
                    ?: stable.minByOrNull { it.effectivePing }
                    ?: live.minByOrNull { it.effectivePing }
                    ?: measured.firstOrNull { !it.isBuiltin }
                if (pick != null) {
                    prefs.setSelectedServer(pick.id)
                    Diag.info(
                        "ui",
                        "автовыбор: «${pick.title}» (${pick.effectivePing} мс" +
                            (if (pick.degraded) ", деградация" else "") + ")"
                    )
                }
            }
        }
    }

    /** Согласие уйти с медленного узла на быстрый (предложение из pingAll). */
    fun acceptSlowNode() {
        val best = _slowNode.value?.second ?: return
        _slowNode.value = null
        selectServer(best)
    }

    fun dismissSlowNode() {
        _slowNode.value = null
    }

    private fun ping(host: String, port: Int): Int = try {
        val sock = Socket()
        try {
            // При поднятом VPN привязываем сокет к физической сети, иначе
            // TCP-connect к узлу уйдёт в собственный TUN и покажет завышенный пинг.
            val net = SystemVpn.physical(getApplication())
            if (net != null) runCatching { net.bindSocket(sock) }
            val t0 = System.nanoTime()
            sock.connect(InetSocketAddress(host, port), 1500)
            ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        } finally {
            runCatching { sock.close() }
        }
    } catch (_: Exception) {
        -1
    }

    fun selectServer(server: ServerDto) {
        viewModelScope.launch {
            prefs.setSelectedServer(server.id)
            // Автовыбор НЕ выключаем: узел может оказаться недоступен у оператора
            // (DE/US из РФ режутся), и приложение должно само уйти на живой узел
            // (см. pingAll), а не висеть на мёртвом до таймаута.
            prefs.setResume(server.ipAddress, server.port ?: 443, linkFor(server) ?: server.vless)
            // Держим prefs всех транспортов выбранного узла синхронно с выбором:
            // после смены сети/выгрузки процесса сервис читает их, а не только
            // extras исходного intent (иначе мог остаться WS-путь прежней локации).
            prefs.setResumeWs(server.vlessWs)
            prefs.setResumeWsAlt(server.vlessWsAlt)
            prefs.setResumeHysteria(server.hysteria)
            // Просим сервер закрепить узел за аккаунтом: он помечает узел основным
            // и присылает свежую персональную ссылку. Клиент на узле уже создан
            // (сервер выдаёт его на всех узлах сразу), поэтому переключение мгновенное.
            val sid = server.sid
            if (sid != null && !server.isBuiltin) {
                repo.selectNode(sid)
                    .onSuccess { chosen ->
                        if (chosen != null) {
                            // Заменяем узел в списке, сохраняя наш замер задержки.
                            _servers.value = _servers.value.map {
                                if (it.id == chosen.id) {
                                    chosen.copy(ping = it.ping, load = it.load)
                                } else it
                            }
                            Diag.info(
                                "ui",
                                "узел «${chosen.title}» закреплён, личная ссылка получена: " +
                                    "${chosen.vless?.take(32) ?: "—"}…"
                            )
                            // Сервер вернул персональную ссылку — в resume кладём ИМЕННО ЕЁ.
                            // Раньше там оставалась ссылка из списка, полученная до закрепления
                            // (в ней прежний адрес узла и прежний ключ Reality). Итог в отчёте:
                            // «узел закреплён», а внешний IP не меняется — ядро держит старую
                            // ссылку до ручного переподключения.
                            val freshLink = linkFor(chosen) ?: chosen.vless?.takeIf { it.isNotBlank() }
                            if (freshLink != null) {
                                prefs.setResume(chosen.ipAddress, chosen.port ?: 443, freshLink)
                                prefs.setResumeWs(chosen.vlessWs)
                                prefs.setResumeWsAlt(chosen.vlessWsAlt)
                                prefs.setResumeHysteria(chosen.hysteria)
                            }
                            val running = VpnState.state.value.status
                            if (running == ConnStatus.CONNECTED || running == ConnStatus.CONNECTING) {
                                Diag.info("ui", "переподключаюсь на «${chosen.title}» по свежей ссылке")
                                VpnController.connect(
                                    getApplication(),
                                    chosen,
                                    transportFor(chosen.protocol ?: settings.value.protocol),
                                    freshLink
                                )
                            }
                        }
                    }
                    .onFailure { Diag.warn("ui", "не удалось закрепить узел: ${it.message}") }
            }
        }
    }

    fun autoSelectNearest() {
        viewModelScope.launch {
            prefs.setAutoServer(true)
            // Builtin-узел (L2TP/IPsec) не поднимается приложением — в автовыбор не берём.
            // Сначала стабильные (online && !degraded) с персональной ссылкой, затем
            // стабильные без ссылки, затем любые живые; внутри группы — меньше effectivePing.
            val list = _servers.value
            val stable = list.filter { it.isStable }
            val live = list.filter { !it.isBuiltin && it.online }
            val best = stable.filter { !it.vless.isNullOrBlank() }
                .minByOrNull { it.effectivePing }
                ?: live.filter { !it.vless.isNullOrBlank() }
                    .minByOrNull { it.effectivePing }
                ?: stable.minByOrNull { it.effectivePing }
                ?: live.minByOrNull { it.effectivePing }
                ?: list.firstOrNull { !it.isBuiltin }
            if (best != null) {
                prefs.setSelectedServer(best.id)
                Diag.info(
                    "ui",
                    "автовыбор вручную: «${best.title}» (${best.effectivePing} мс" +
                        (if (best.degraded) ", деградация" else "") + ")"
                )
            }
        }
    }

    /** Закрыть диалог параметров L2TP. */
    fun dismissL2tp() {
        _l2tpPrompt.value = null
        _l2tpExit.value = L2tpExitState()
    }

    /**
     * Проверить фактический выход для встроенного L2TP-узла.
     *
     * Спрашиваем сервер, каким внешним IP он видит клиента (`GET /ip`): если
     * системный профиль L2TP поднят, ответ придёт с `exit_ip` узла — значит
     * трафик действительно идёт через Франкфурт. Если ОС сообщает, что VPN не
     * активен, честно говорим об этом, а не пугаем «подменой выхода».
     */
    fun checkL2tpExit(node: ServerDto) {
        if (_l2tpExit.value.status == L2tpExitStatus.CHECKING) return
        val expected = node.exitIp?.takeIf { it.isNotBlank() }
        _l2tpExit.value = L2tpExitState(status = L2tpExitStatus.CHECKING, expected = expected)
        viewModelScope.launch {
            val actual = runCatching { ServiceLocator.api.ip() }.getOrNull()?.takeIf { it.isNotBlank() }
            val systemVpn = SystemVpn.isActive(getApplication())
            val status = when {
                expected == null || actual == null -> L2tpExitStatus.UNKNOWN
                !systemVpn -> L2tpExitStatus.NO_VPN
                actual == expected -> L2tpExitStatus.OK
                else -> L2tpExitStatus.MISMATCH
            }
            _l2tpExit.value = L2tpExitState(status = status, actual = actual, expected = expected)
            Diag.info(
                "ui",
                "проверка выхода L2TP: факт=${actual ?: "—"}, ожидали=${expected ?: "—"}, " +
                    "системный VPN=$systemVpn → $status"
            )
        }
    }

    /* ---------------- Устройства и .ovpn ---------------- */

    /** Кабинет: раздел «Устройства», где завершают чужую сессию. */
    private val cabinetDevicesUrl = BuildConfig.API_BASE_URL.trimEnd('/') + "/cabinet.html#devices"

    /** Отпечаток телефона: по нему сервер узнаёт это устройство между запусками. */
    private fun deviceFingerprint(): String = runCatching {
        android.provider.Settings.Secure.getString(
            getApplication<Application>().contentResolver,
            android.provider.Settings.Secure.ANDROID_ID
        )
    }.getOrNull().orEmpty()

    /**
     * Занять слот тарифа за этим телефоном.
     *
     * false — подключаться нельзя: слоты заняты другими устройствами. Прочие
     * сбои (нет сети, сервер не ответил) VPN не запрещают — иначе недоступность
     * учёта выключала бы связь у всех.
     */
    private suspend fun takeDeviceSlot(refreshKey: Boolean = false): Boolean {
        val fp = deviceFingerprint()
        if (fp.isBlank()) return true
        return repo.autoDevice(fp).fold(
            onSuccess = {
                // /device/auto мог выдать НОВЫЙ слот. Старый /config в этот
                // момент ещё содержит ключ первого устройства — если сразу
                // подключиться, Android снова возьмёт UUID Windows. Поэтому
                // перед первым подключением перечитываем /config уже с
                // заголовком X-JB-Device-FP.
                if (refreshKey) {
                    repo.config().onSuccess { cfg ->
                        _servers.value = Maps.servers(cfg.servers)
                            .filter { !it.isBuiltin }
                        _profile.value = Maps.profile(cfg, ServiceLocator.secure.email)
                    }.onFailure { e ->
                        Diag.warn("ui", "не удалось обновить ключ слота: ${e.message}")
                    }
                }
                true
            },
            onFailure = { e ->
                val code = (e as? ApiException)?.code
                if (code == "devices_limit_reached") {
                    val limit = _devices.value?.limit?.takeIf { it > 0 } ?: 0
                    _deviceGate.value = DeviceGate(limit, code, cabinetDevicesUrl)
                    Diag.warn("ui", "слот устройства не выдан: занято $limit из $limit")
                    false
                } else {
                    Diag.warn("ui", "учёт устройства не ответил ($code): ${e.message}")
                    true
                }
            }
        )
    }

    fun devicesRefresh() {
        viewModelScope.launch {
            // Устройство занимает слот само — кабинет сразу видит этот телефон.
            takeDeviceSlot()
            repo.devices().onSuccess {
                _devices.value = it
                _keys.value = Maps.keys(it)
            }
        }
    }

    fun addDevice(label: String = "") {
        viewModelScope.launch {
            _loading.value = true
            repo.addDevice(label)
                .onSuccess { _devices.value = it; _keys.value = Maps.keys(it); _notice.value = "Устройство добавлено" }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
            _loading.value = false
        }
    }

    /**
     * Отметить, в каком приложении сейчас работает файл устройства.
     * Узел держит одно подключение на файл: если открыть копию в другом клиенте,
     * первая сессия оборвётся. Метка нужна, чтобы это было видно до подключения.
     * app = "" — снять метку.
     */
    fun markDeviceUsed(id: Long, app: String) {
        viewModelScope.launch {
            repo.useDevice(id, app)
                .onSuccess { info ->
                    _devices.value = info
                    _keys.value = Maps.keys(info)
                    _notice.value = when (app) {
                        AppSettings.PROTO_OPENVPN -> "Файл помечен: OpenVPN"
                        "" -> "Метка снята"
                        else -> "Файл помечен: JB VPN"
                    }
                }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
        }
    }

    /** Тихо отметить файл за клиентом (без всплывающей плашки). */
    private fun syncUsed(id: Long, app: String) {
        viewModelScope.launch {
            repo.useDevice(id, app).onSuccess { info ->
                _devices.value = info
                _keys.value = Maps.keys(info)
            }
        }
    }

    fun removeDevice(id: Long) {
        viewModelScope.launch {
            _loading.value = true
            repo.removeDevice(id)
                .onSuccess { _devices.value = it; _keys.value = Maps.keys(it); _notice.value = "Устройство отвязано" }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
            _loading.value = false
        }
    }

    /**
     * Перенести отметку «основное» на этот слот. Ключи, слоты и подписка не
     * меняются: прежнее основное устройство остаётся дополнительным.
     */
    fun makePrimary(id: Long) {
        viewModelScope.launch {
            _loading.value = true
            repo.setPrimary(id)
                .onSuccess { info ->
                    _devices.value = info
                    _keys.value = Maps.keys(info)
                    _notice.value = "Это устройство назначено основным"
                }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
            _loading.value = false
        }
    }

    fun rotateDevice(id: Long) {
        viewModelScope.launch {
            _loading.value = true
            repo.rotateDevice(id)
                .onSuccess { devicesRefresh(); _notice.value = "Пароль обновлён — перевыпустите .ovpn" }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
            _loading.value = false
        }
    }

    /**
     * Скачать .ovpn устройства: профиль сохраняем в защищённое хранилище, чтобы его
     * мог использовать СВОЙ резервный транспорт OpenVPN 3 (см. OpenVpn3Core), и
     * попутно отдаём файл внешнему клиенту (OpenVPN Connect) — на выбор пользователя.
     * Раньше профиль только уходил наружу: на телефоне .ovpn «не сохранялся» и в
     * подключении не участвовал.
     */
    fun issueOvpn(context: Context, deviceId: Long) {
        viewModelScope.launch {
            _loading.value = true
            repo.ovpn(deviceId)
                .onSuccess { f ->
                    syncUsed(deviceId, AppSettings.PROTO_OPENVPN)
                    val text = runCatching { String(f.data, Charsets.UTF_8) }.getOrNull()
                    val saved = !text.isNullOrBlank() && text.contains("client")
                    if (saved) {
                        withContext(Dispatchers.IO) { ServiceLocator.secure.ovpnProfile = text }
                        _ovpnReady.value = true
                        Diag.info("ovpn", "профиль ${f.filename} сохранён для транспорта OpenVPN 3")
                    }
                    val ok = withContext(Dispatchers.IO) {
                        runCatching {
                            val dir = File(context.cacheDir, "ovpn").apply { mkdirs() }
                            val file = File(dir, f.filename)
                            file.writeBytes(f.data)
                            val uri = FileProvider.getUriForFile(
                                context,
                                context.packageName + ".fileprovider",
                                file
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "application/x-openvpn-profile"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "JB VPN — ${f.filename}")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            val chooser = Intent.createChooser(send, "Открыть .ovpn в OpenVPN")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(chooser)
                            true
                        }.getOrDefault(false)
                    }
                    _notice.value = when {
                        saved && ok -> "Профиль ${f.filename} сохранён для OpenVPN — внешний клиент на выбор"
                        saved -> "Профиль ${f.filename} сохранён — транспорт OpenVPN доступен в приложении"
                        ok -> "Профиль ${f.filename} готов — выберите OpenVPN Connect"
                        else -> "Профиль сохранён: ${f.filename}"
                    }
                }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
            _loading.value = false
        }
    }

    /** Перевыпустить VLESS-ключ аккаунта. */
    fun rotateKey() {
        viewModelScope.launch {
            _loading.value = true
            repo.rotateKey()
                .onSuccess { _notice.value = "Ключ перевыпущен"; refresh() }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
            _loading.value = false
        }
    }

    /* ---------------- Управление туннелем ---------------- */

    fun toggle(context: Context) {
        val st = VpnState.state.value
        // Второе нажатие во время подключения = ОТМЕНА. Раньше кнопка в это время
        // была заблокирована (`busy`), и человек с заблокированным транспортом
        // просто смотрел на «ПОДКЛЮЧЕНИЕ…», пока сервис перебирал ступени TUN
        // (в логе — почти две минуты). Теперь нажатие останавливает перебор.
        if (st.isOn || st.status == com.jbvpn.app.vpn.ConnStatus.CONNECTING) {
            com.jbvpn.app.core.Diag.info(
                "ui",
                if (st.isOn) "отключение по нажатию на щит"
                else "отмена подключения по нажатию на щит (попыток: ${st.attempts})"
            )
            _notice.value = null
            VpnController.disconnect(context)
            return
        }
        // OpenVPN-профиль самодостаточен: адрес сервера уже в строке remote.
        // Без этого у аккаунта без своей подписки список узлов пуст («Нет доступных
        // серверов») и импортированный .ovpn не запускался вовсе.
        val initial = selectedServer.value
            ?: _servers.value.firstOrNull()
            ?: ovpnPseudoServer()
        if (initial == null) {
            _error.value = "Нет доступных серверов"
            return
        }
        var server: ServerDto = initial
        // Встроенный L2TP/IPsec: Android не даёт поднять его через VpnService —
        // показываем параметры и открываем системный экран добавления VPN.
        if (server.isBuiltin) {
            _l2tpPrompt.value = server
            return
        }
        viewModelScope.launch {
            val proto = settings.value.protocol
            // Слот тарифа: если все заняты — в туннель не пускаем и показываем
            // диалог «освободите устройство в кабинете». При успехе ключ слота
            // уже подтянут в _servers; перечитываем выбранный сервер.
            if (!takeDeviceSlot(refreshKey = true)) {
                _notice.value = "Лимит устройств исчерпан — освободите слот в кабинете"
                return@launch
            }
            server = selectedServer.value ?: _servers.value.firstOrNull() ?: server
            val link = linkFor(server, proto)
            // Со ссылкой узла — чтобы автозапуск после перезагрузки поднял именно его.
            prefs.setResume(server.ipAddress, server.port ?: 443, link ?: server.vless)
            // Ручной запуск: пользователь мог поменять протокол — начинаем перебор
            // транспортов заново, иначе автоперебор откажется пробовать OpenVPN.
            transportTried.clear()
            VpnController.connect(context, server, transportFor(proto), link)
        }
    }

    /* ---------------- Настройки ---------------- */

    fun setSplitTunnel(v: Boolean) = viewModelScope.launch { prefs.setSplitTunnel(v) }
    fun setOpenRuApps(v: Boolean) = viewModelScope.launch { prefs.setOpenRuApps(v) }
    fun setKillSwitch(v: Boolean) = viewModelScope.launch { prefs.setKillSwitch(v) }
    fun setAutoStart(v: Boolean) = viewModelScope.launch { prefs.setAutoStart(v) }
    fun setAutoReconnect(v: Boolean) = viewModelScope.launch { prefs.setAutoReconnect(v) }
    fun setKeepAlive(v: Boolean) = viewModelScope.launch { prefs.setKeepAlive(v) }
    fun setNotifications(v: Boolean) = viewModelScope.launch { prefs.setNotifications(v) }
    fun setProtocol(v: String) = viewModelScope.launch { prefs.setProtocol(v) }
    /** «Только IPv4»: TUN без IPv6 + резолв узла лишь в IPv4 (сети «виснут» на IPv6). */
    fun setIpv4Only(v: Boolean) = viewModelScope.launch { prefs.setIpv4Only(v) }

    /**
     * «Подключиться в JB VPN» из карточки устройства: берём .ovpn этого устройства,
     * кладём в защищённое хранилище и сразу поднимаем туннель резервным транспортом
     * OpenVPN 3 — без внешнего клиента. Раньше .ovpn можно было только отдать наружу.
     */
    fun connectViaOvpn(context: Context, deviceId: Long) {
        viewModelScope.launch {
            _loading.value = true
            repo.ovpn(deviceId)
                .onSuccess { f ->
                    val text = runCatching { String(f.data, Charsets.UTF_8) }.getOrNull()
                    if (text.isNullOrBlank() || !text.contains("client")) {
                        _notice.value = "Профиль устройства не похож на .ovpn"
                        return@onSuccess
                    }
                    withContext(Dispatchers.IO) { ServiceLocator.secure.ovpnProfile = text }
                    _ovpnReady.value = true
                    syncUsed(deviceId, "jbvpn")
                    val server = selectedServer.value
                    if (server == null) {
                        _notice.value = "Нет доступных узлов"
                        return@onSuccess
                    }
                    // Явный выбор пользователя: начинаем с этого транспорта.
                    transportTried.clear()
                    transportTried += AppSettings.PROTO_OPENVPN
                    prefs.setProtocol(AppSettings.PROTO_OPENVPN)
                    prefs.setResume(server.ipAddress, server.port ?: 1194, server.vless)
                    _notice.value = "Подключаюсь через OpenVPN (${server.title})"
                    VpnController.connect(context, server, JbVpnService.PROTOCOL_OPENVPN)
                    // Файл теперь «живёт» в этом приложении — помечаем, чтобы не открывать
                    // его копию в другом клиенте (вторая сессия выбьет первую).
                    repo.useDevice(deviceId, "jbvpn").onSuccess {
                        _devices.value = it
                        _keys.value = Maps.keys(it)
                    }
                }
                .onFailure { e -> _notice.value = humanizeDevice(e) }
            _loading.value = false
        }
    }

    /** Импорт .ovpn вручную: сохраняем текст профиля в защищённое хранилище. */
    fun importOvpn(text: String) {
        viewModelScope.launch(Dispatchers.IO) {
            ServiceLocator.secure.ovpnProfile = text
            prefs.setProtocol(AppSettings.PROTO_OPENVPN)
            _ovpnReady.value = true
            // Если по логину понятно, чей это файл — помечаем устройство занятым этим приложением.
            val owner = _devices.value?.devices?.firstOrNull { d ->
                d.login.isNotBlank() && text.contains(d.login)
            }
            if (owner != null) {
                repo.useDevice(owner.id, "jbvpn").onSuccess { _devices.value = it }
            }
            // Код профиля из шапки .ovpn: говорим серверу, на каком устройстве файл
            // открыли. Для файла, переданного другом через кабинет, это отметка
            // «используется у получателя»; для чужого/неразделённого — просто no-op.
            val code = Regex("#\\s*Код профиля:\\s*(JB-[A-Z0-9]+)")
                .find(text)?.groupValues?.getOrNull(1)
            if (code != null) {
                runCatching { ServiceLocator.api.claimDevice(code) }
            }
        }
    }

    /* ---------------- Ошибки ---------------- */

    private fun humanize(e: Throwable): String = when ((e as? ApiException)?.code) {
        "unauthorized" -> "Сессия истекла — войдите заново"
        "no_subscription" -> "Нет активной подписки"
        null -> e.message ?: "Не удалось связаться с сервером"
        else -> e.message ?: "Ошибка сервера"
    }

    private fun humanizeDevice(e: Throwable): String = when ((e as? ApiException)?.code) {
        "no_subscription" -> "Оформите подписку, чтобы добавить устройство"
        "devices_limit_reached" -> "Достигнут лимит устройств по тарифу"
        "device_not_found" -> "Устройство не найдено"
        "not_configured" -> "Выдача .ovpn ещё не настроена на сервере"
        "no_credentials" -> "Для устройства нет данных — обратитесь в поддержку"
        "ovpn_error", "ovpn_unavailable" -> "Не удалось получить .ovpn"
        "unauthorized" -> "Сессия истекла — войдите заново"
        else -> e.message ?: "Ошибка"
    }

    private companion object {
        /** Пауза между переключениями, чтобы обрыв не устроил гонку подключений. */
        const val FAILOVER_COOLDOWN_MS = 15_000L

        /** Лимит переключений из-за подмены выхода за одну сессию. */
        const val MAX_MISMATCH_SWITCHES = 3

        /**
         * Сколько раз при активном Kill Switch уходить на другой узел, прежде чем
         * признать транспорт нерабочим на всех узлах и оставить трафик погашенным.
         * Узлов три — двух кругов с запасом хватает, чтобы отличить «сломан один
         * узел» от «оператор режет транспорт вообще».
         */
        const val MAX_KILL_FAILOVERS = 6

        /**
         * Фрагмент вердикта JbVpnService.diagnoseBlocking, который означает «режут
         * ИМЕННО этот транспорт» (обычный HTTPS и узел видны, а трафик не идёт).
         * Только по нему имеет смысл менять транспорт; при «интернета нет вовсе»
         * и «режут адрес/порт узла» лечение другое.
         */
        const val TRANSPORT_BLOCKED_MARK = "похоже на блокировку именно этого транспорта"

        /** Вердикт JbVpnService.diagnoseBlocking: оператор режет адрес/порт узла. */
        const val NODE_BLOCKED_MARK = "режет адрес/порт узла"

        /** Вердикт JbVpnService.diagnoseBlocking: оператор рвёт TLS/SNI до узла. */
        const val TLS_CUT_MARK = "режут TLS/SNI до узла"

        /** Сколько раз подряд разрешено уходить на резервный транспорт WS+TLS (на узел). */
        const val MAX_WS_FAILOVERS = 2

        /** Потолок WS+TLS-попыток за сессию: не даёт петле «узел → WS → узел → WS». */
        const val MAX_WS_TOTAL = 6

        /**
         * Сколько раз проверять Reality на другом узле, прежде чем согласиться с
         * вердиктом «оператор режет транспорт». Вердикт ставится по одной точке,
         * а узел мог просто перезапускать ядро (инцидент 1.6.27: 23.11 в 11:39
         * Reality «не везла» на DE, при этом NL работал с той же ссылкой).
         */
        const val MAX_REALITY_NODE_RETRIES = 2

        /** Антидубль кнопки «отправить диагностику». */
        const val DIAG_COOLDOWN_MS = 60_000L

        /** При возврате в приложение данные старше этого возраста перечитываем. */
        const val RESUME_REFRESH_MS = 45_000L

        /** Антидребезг сетевых колбэков: Wi-Fi/LTE могут «мигать» несколько раз. */
        const val NET_REFRESH_DEBOUNCE_MS = 5_000L
    }
}
