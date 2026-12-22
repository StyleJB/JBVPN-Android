package com.jbvpn.app.vpn

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.jbvpn.app.MainActivity
import com.jbvpn.app.R
import com.jbvpn.app.core.Diag
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.data.model.ApiException
import com.jbvpn.app.data.net.AppApi
import com.jbvpn.app.data.net.ResilientDns
import com.jbvpn.app.data.store.AppSettings
import com.jbvpn.app.vpn.engine.TunnelProbe
import com.jbvpn.app.vpn.engine.openvpn.OpenVpn3Core
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Ядро приложения: туннель на базе android.net.VpnService.
 *
 * Отвечает за:
 *  - создание TUN-интерфейса и маршрутов (IPv4 + IPv6);
 *  - Split Tunneling (только выбранные приложения / российские сервисы мимо VPN);
 *  - Kill Switch (блокировка трафика при обрыве);
 *  - честный статус: «Подключено» ставится только после контрольного запроса
 *    через узел, а не сразу после запуска ядра;
 *  - watchdog: периодическая проверка живого трафика и автопереподключение;
 *  - сбор статистики (скорость, объём) и foreground-уведомление.
 */
class JbVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tun: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var watchdogJob: Job? = null
    /** Держит lease «1 ключ = 1 приложение» и шлёт heartbeat, пока туннель жив. */
    private var sessionJob: Job? = null

    /**
     * Единственная активная задача подключения. Любой новый запрос сначала
     * отменяет и ДОЖИДАЕТСЯ прежней, и только потом поднимает ядро. Без этого на
     * одном синглтон-ядре (фиксированные порты 10808/49227) одновременно
     * работали несколько потоков: один гасил ядро, которое только что поднял
     * другой, — отсюда «ядро не запущено» и ложный «выход не тот».
     */
    @Volatile
    private var connectJob: Job? = null

    /**
     * Планировщик повторов при Kill Switch. Вынесен ОТДЕЛЬНО от задач туннеля:
     * [haltActiveTunnel] гасит stats/watchdog, но не должен убивать цикл повторов,
     * иначе Kill Switch перестанет восстанавливать соединение после первой же попытки.
     */
    private var retryJob: Job? = null

    /**
     * Монотонное «поколение» запросов на подключение. Любое разрушающее действие
     * (гашение ядра, закрытие TUN, смена статуса, `stopSelf`) выполняется только
     * если его поколение всё ещё актуально — иначе запоздавший поток гасит живой
     * туннель, поднятый более новым запросом.
     *
     * Живёт в [companion object] (на процесс, а не на экземпляр службы): после
     * отмены `stopSelf` уничтожает экземпляр, но блокирующие вызовы ядра
     * (`XrayTunnel.start`, проба) доигрывают в фоне. С общим счётчиком такой
     * «хвост» видит, что его поколение устарело, и не воюет с новым экземпляром.
     */
    private val generation: AtomicLong get() = generationCounter

    /** Сериализует цикл «погасить → поднять → проверить» между запросами. */
    private val connectMutex = Mutex()

    /** Запрос вытеснен более новым: прежний поток не трогает ядро нового. */
    private class SupersededException : RuntimeException("запрос вытеснен более новым")

    /** Последняя заявка на подключение — нужна watchdog'у для переподключения. */
    private var lastIntent: Intent? = null
    private var lastHost: String? = null
    private var lastPort: Int = 0
    private var lastTitle: String? = null
    private var lastCountry: String? = null

    /**
     * Ожидаемый выход узла (`exit_ip` из каталога) последней заявки.
     *
     * Самовосстановление и watchdog собирают intent заново, и раньше это поле
     * терялось — вместе с ним терялась и сверка выхода: `expectedExit == null`
     * означал «сверять не с чем», а код считал такой туннель ПОДТВЕРЖДЁННЫМ при
     * любом внешнем IP. В отчёте 1.6.18 «выход подтверждён узлом: 146.66.201.56»
     * — это как раз адрес оператора, а узел был 78.17.187.4.
     */
    @Volatile
    private var lastExitIp: String? = null

    /**
     * Трафик приложений уходит МИМО узла: выход через TUN не совпал с выходом
     * ядра. Такой туннель нельзя показывать как проверенный, даже если запросы
     * «проходят» — они идут через оператора.
     */
    @Volatile
    private var leakDetected = false

    /** Выход, которым реально ушли приложения (для сообщения об утечке). */
    @Volatile
    private var tunLeakIp: String? = null

    /** Одновременный heal() (будильник + onStartCommand) не должен дублироваться. */
    private val healInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * true — отключение инициировал пользователь (кнопка, плитка, отзыв прав).
     * Только в этом случае снимаем «wantConnected» и будильник. Если службу
     * выгрузила система/OEM-прошивка, намерение остаётся, и туннель поднимается
     * обратно сам — иначе VPN «сам отключается» после закрытия приложения.
     */
    @Volatile
    private var userStopRequested = false

    /** Должен ли туннель быть поднят прямо сейчас (синхронное зеркало prefs.wantConnected). */
    @Volatile
    private var wantConnectedFlag = false

    /**
     * Транспорт последней заявки. Переподключение (watchdog, Kill Switch, смена
     * сети) шлёт ТОТ ЖЕ intent, поэтому протокол сохраняется сам — но только
     * если помнить его здесь: у watchdog'а нет доступа к исходному запросу UI.
     */
    @Volatile
    private var lastProtocol: String = PROTOCOL_VLESS

    /** Текст .ovpn из заявки (если UI прислал его вместе с подключением). */
    @Volatile
    private var lastOvpn: String? = null

    /**
     * Резервная ссылка ТОГО ЖЕ узла (VLESS+WS+TLS). Нужна сторожу: если Reality
     * не поднимается несколько попыток подряд (оператор режет подпись), он сам
     * перейдёт на неё — без открытого приложения и без участия UI.
     */
    @Volatile
    private var lastVlessWs: String? = null
/** Второй IP того же WS-фронта: пробуем, если основной адрес не открылся. */
private var lastVlessWsAlt: String? = null

    /**
     * Ссылка VLESS-Reality того же узла — для ОБРАТНОГО переключения.
     *
     * Раньше сторож умел только Reality → WS: как только приложение уходило на
     * WS+TLS, обратной дороги не было. В отчёте с телефона (1.6.15, realme)
     * видно, как WS-релей рвался «TLS … Read timed out» каждые несколько минут,
     * а приложение до конца лога оставалось на WS и повторяло его — хотя
     * Reality-порт узла в это же время открывался (проба узла проходила).
     * Теперь транспорт выбирается по факту: не везёт WS — пробуем Reality.
     */
    @Volatile
    private var lastVlessReality: String? = null

    /**
     * Hysteria 2-ссылка того же узла: автоматический fallback, если Reality и
     * WS+TLS не поднялись (UDP 8443, быстрый первый ответ на мобильных сетях).
     */
    @Volatile
    private var lastHysteriaUrl: String? = null

    /**
     * Сколько раз проба «мимо VPN» не смогла реально уйти мимо туннеля
     * (bind=false и protect=false). Пока счётчик больше нуля, вердикт по такой
     * пробе ставить нельзя: она ходила внутрь нашего же TUN, где Kill Switch
     * режет всё, и любой её результат — про туннель, а не про сеть оператора.
     */
    @Volatile
    private var directBindFails = 0

    /** Сторож уже поставлен в этом экземпляре службы — не дублируем будильник. */
    @Volatile
    private var healScheduled = false

    /**
     * Когда счётчики ядра последний раз росли (мс). Это самая честная проверка
     * живости: она не зависит ни от контрольных адресов, ни от раздельного
     * туннеля. Если трафик шёл минуту назад — туннель жив, что бы ни отвечали
     * внешние адреса.
     */
    @Volatile
    private var lastGrowthAt = 0L

    /** Наблюдатель за сменой сети (Wi-Fi ↔ сотовая) — чтобы не ждать watchdog. */
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    /** Последний известный набор транспортов сети оператора. null — ещё не знаем. */
    @Volatile
    private var lastTransports: Set<Int>? = null

    /** Текущая предпочтительная сеть подтверждена ОС (NET_CAPABILITY_VALIDATED). */
    @Volatile
    private var lastPreferredValidated = false

    /** Единственная активная задача переподключения после смены сети. */
    private var netChangeJob: Job? = null

    /**
     * Удержание процессора от сна, пока служба живёт (то есть пока идёт
     * подключение или стоит туннель). Без этого Doze усыпляет процесс: ядро
     * перестаёт качать пакеты, счётчики показывают 0 Б/с, а статус остаётся
     * «подключено». Держим PARTIAL_WAKE_LOCK (экран может гаснуть) и без
     * подсчёта ссылок — освобождаем явно, ровно один раз.
     */
    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireWakeLock() {
        syncWifiLock()
        if (wakeLock != null) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        runCatching {
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jbvpn:tunnel")
            wl.setReferenceCounted(false)
            wl.acquire()
            wakeLock = wl
            Diag.info("vpn", "не даю процессу уснуть на время туннеля")
        }.onFailure {
            Diag.warn("vpn", "не удалось удержать процесс от сна: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun releaseWakeLock() {
        releaseWifiLock()
        val wl = wakeLock ?: return
        wakeLock = null
        runCatching { if (wl.isHeld) wl.release() }
        Diag.info("vpn", "снял удержание процесса от сна")
    }

    /**
     * Wi-Fi lock: не даём драйверу уходить в power save, пока стоит туннель.
     * Классическая причина «подключился, поработал 5–15 минут и всё встало» на
     * Wi-Fi — радио засыпает, ядро теряет пакеты, watchdog видит мёртвый канал.
     * WIFI_MODE_FULL_HIGH_PERF держит радио активным (экран при этом может гаснуть).
     */
    private var wifiLock: WifiManager.WifiLock? = null

    private fun acquireWifiLock() {
        if (wifiLock != null) return
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        runCatching {
            @Suppress("DEPRECATION")
            val wl = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "jbvpn:wifi")
            wl.setReferenceCounted(false)
            wl.acquire()
            wifiLock = wl
            Diag.info("vpn", "держу Wi-Fi активным на время туннеля")
        }.onFailure {
            Diag.warn("vpn", "не удалось удержать Wi-Fi: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /**
     * Держать Wi-Fi-радио активным ТОЛЬКО когда туннель идёт через Wi-Fi.
     *
     * Радио в power save роняет пакеты — отсюда «поработал 5–15 минут и встало»
     * на Wi-Fi. Но тот же lock, снятый позже LTE, тянет частые wakeup'ы
     * Wi-Fi-модуля и мешает и без того медленной смене сети («до сих пор на
     * мобильном интернете не подключается», отчёт 1.6.36): в момент Wi-Fi → LTE
     * радио ещё держится «полной мощностью» и тормозит уход на сотовую сеть.
     * Поэтому держим lock только пока служба реально видит Wi-Fi, и снимаем его
     * сразу на потерянной сети ([onLost]) — не дожидаясь следующего колбэка.
     */
    private fun syncWifiLock() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiPresent = runCatching {
            cm?.allNetworks?.any { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@any false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } ?: true
        }.getOrDefault(true)
        if (wifiPresent) acquireWifiLock() else releaseWifiLock()
    }

    private fun releaseWifiLock() {
        val wl = wifiLock ?: return
        wifiLock = null
        runCatching { if (wl.isHeld) wl.release() }
    }

    /* ------------------- сеть, к которой «пристёгнут» туннель ------------------- */

    @Volatile
    private var tunnelUplinkNetId: Int = 0

    @Volatile
    private var failedUplinkNetId: Int = 0

    /** Сеть, на которой после смены сети только что прошла проба (см. currentUplinkNetwork). */
    @Volatile
    private var netSwitchProvenNet: Network? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = Unit
        override fun onLost(network: Network) = Unit
    }

    private fun networkById(id: Int): Network? {
        if (id == 0) return null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        return runCatching {
            cm.allNetworks.firstOrNull { it.networkHandle.toInt() == id }
        }.getOrNull()
    }

    private fun cmCaps(net: Network): NetworkCapabilities? =
        (getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)
            ?.let { runCatching { it.getNetworkCapabilities(net) }.getOrNull() }

    private fun isLivePhysical(net: Network): Boolean {
        val caps = cmCaps(net) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /**
     * Сеть для следующего туннеля (null — «пусть ОС решает сама»).
     *
     * Правила:
     *  - туннель уже возил трафик на сети [tunnelUplinkNetId] — остаёмся на ней
     *    (не дёргаем сеть зря);
     *  - последняя попытка шла на [failedUplinkNetId] — берём ДРУГУЮ живую сеть
     *    (Wi-Fi ⇄ LTE): на прежней узел не открылся или TUN не пропускал;
     *  - другой сети нет — не пристёгиваем, ОС выберет сама.
     */
    private fun chooseUplink(): Network? {
        val prev = networkById(tunnelUplinkNetId)
        val providerNet = lastIntent?.let {
            networkById(it.getIntExtra(EXTRA_UPLINK_NET, 0))
        }
        // На той же сети сеанс уже падал — в этот раз берём другую.
        if (failedUplinkNetId != 0 && failedUplinkNetId == (prev?.networkHandle ?: providerNet?.networkHandle)?.toInt()) {
            val alt = otherPhysical(prev ?: providerNet)
            if (alt != null) {
                Diag.warn(
                    "vpn",
                    "на этой сети туннель не ехал — пристёгиваю новую попытку к другой сети " +
                        "(${SystemVpn.describe(alt, this)})"
                )
                return alt
            }
        }
        if (prev != null && isLivePhysical(prev) && failedUplinkNetId.toLong() != prev.networkHandle) return prev
        if (providerNet != null && isLivePhysical(providerNet) && failedUplinkNetId.toLong() != providerNet.networkHandle) {
            return providerNet
        }
        return null
    }

    /**
     * Живая сеть оператора, по которой туннель реально идёт СЕЙЧАС.
     *
     * Порядок: сеть, с которой этой же службой только что прошёл трафик
     * ([netSwitchProvenNet], ставит успешная проба после смены сети) →
     * предпочтение системы ([currentPreferredTransports]) → любая живая
     * физическая сеть. Нужна там, где раньше бралась «пришпиленная» сеть по
     * id из intent: после Wi-Fi → LTE этот id указывал на уже мёртвый Wi-Fi.
     */
    private fun currentUplinkNetwork(): Network? {
        netSwitchProvenNet?.let { net ->
            if (isLivePhysical(net)) return net
        }
        val want = currentPreferredTransports()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val nets = runCatching { cm.allNetworks.toList() }.getOrNull() ?: return null
        return nets.firstOrNull { net ->
            isLivePhysical(net) && want.isNotEmpty() && (cmCaps(net)?.let { caps ->
                want.any { t -> caps.hasTransport(t) }
            } ?: false)
        } ?: nets.firstOrNull { isLivePhysical(it) }
    }

    /**
     * Любая другая живая физическая сеть, отличная от [exclude].
     * Предпочтение — противоположный тип (Wi-Fi → сотовая и наоборот).
     */
    private fun otherPhysical(exclude: Network?): Network? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val mine = (exclude?.networkHandle ?: 0L)
        val excludingWifi = exclude?.let { cmCaps(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) } == true
        val candidates = runCatching {
            cm.allNetworks.filter { net ->
                net.networkHandle != mine && isLivePhysical(net)
            }
        }.getOrNull() ?: return null
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { net ->
            val caps = cmCaps(net) ?: return@firstOrNull false
            if (excludingWifi) caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            else caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        } ?: candidates.first()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {        // ЛЮБОЕ необработанное исключение здесь (в т.ч. отказ системы поднять
        // Foreground-службу в фоне) роняет ПРОЦЕСС целиком: окно приложения
        // исчезает, и пользователь видит «приложение само закрылось». Поэтому
        // гасим всё: ошибку логируем и показываем уведомлением, но не падаем.
        // Android требует startForeground() в течение ~5 с после startForegroundService().
        // Выводим службу на передний план СРАЗУ, до любой работы: на медленном
        // устройстве подготовка (prefs, прогрев, ожидание блокировки) занимала
        // больше 5 с, и система убивала процесс с ForegroundServiceDidNotStartInTime.
        startForegroundCompat(getString(R.string.notif_connecting))
        // Канал управления (аккаунт, слот устройства, каталог узлов) должен ходить
        // НАПРЯМУЮ, мимо нашего же туннеля: иначе при пересборке ступеней его
        // запросы рвутся («учёт устройства не ответил (null)» в отчёте 1.6.10).
        //
        // 1.6.52: именно bindDirect, а не protect(). В отчёте 1.6.51 API-сокеты
        // уходили в собственный TUN (локальный адрес 10.8.0.2) и падали по
        // таймауту, хотя billing с телефона открывался. Network.bindSocket
        // привязывает сокет к физической сети на уровне ОС и не зависит от того,
        // сработал ли protect() на конкретной прошивке.
        AppApi.protectSocket = { socket -> bindDirect(socket) }
        // UDP (DNS-резолвер API) тоже должен уходить в сеть оператора: иначе при
        // мёртвом/пересобираемом ядре «Unable to resolve host lk.jbvpn.art» на
        // живой сети — ровно это в отчёте 1.6.34 на LTE.
        AppApi.protectDatagram = { socket -> bindDirectDatagram(socket) }
        try {
            // START_STICKY: система поднимает службу заново ПОСЛЕ выгрузки процесса,
            // и тогда intent == null. Раньше такой старт не делал ничего: служба
            // висела пустой, туннель оставался разобранным — снаружи это выглядело
            // как «VPN сам отключился, когда приложение закрыли». Теперь сразу
            // восстанавливаем соединение по сохранённым настройкам.
            if (intent == null) {
                Diag.info("vpn", "служба перезапущена системой — восстанавливаю туннель")
                heal()
                return START_STICKY
            }
            when (intent.action) {
                ACTION_CONNECT -> connect(intent)
                ACTION_DISCONNECT -> {
                    userStopRequested = true
                    teardown(notifyRemoved = true)
                }
                ACTION_QUERY -> publishStatus()
                ACTION_HEAL -> heal()
            }
        } catch (t: Throwable) {
            Diag.error("vpn", "сбой обработки команды ${intent?.action}: ${t.javaClass.simpleName}: ${t.message}")
            runCatching { startForegroundCompat(getString(R.string.notif_error)) }
            VpnState.update {
                it.copy(
                    status = ConnStatus.FAILED,
                    error = "сбой службы: ${t.javaClass.simpleName}: ${t.message}"
                )
            }
        }
        return START_STICKY
    }

    /* ------------------------------------------------------------------ */
    /*  Подключение                                                        */
    /* ------------------------------------------------------------------ */

    private fun connect(intent: Intent) {
        // Гонка «пользователь отменил, а CONNECT доехал позже» (бывает, когда система
        // придерживает старт службы): запрос, отправленный ДО последней отмены, не
        // выполняем. Внутренние запросы (watchdog, heal, смена сети) метку не несут
        // и этой проверкой не отсекаются.
        val reqAt = intent.getLongExtra(EXTRA_REQ_AT, 0L)
        if (reqAt > 0L && reqAt < userStopAt) {
            Diag.info("vpn", "запрос на подключение старше отмены — не подключаюсь")
            teardown(notifyRemoved = false)
            return
        }
        acquireWakeLock()
        userStopRequested = false
        wantConnectedFlag = true
        scope.launch { runCatching { ServiceLocator.prefs.setWantConnected(true) } }
        HealScheduler.schedule(this)
        val host = intent.getStringExtra(EXTRA_HOST)
        if (host.isNullOrBlank()) {
            Diag.warn("vpn", "запрос на подключение без адреса узла")
            fail(generation.get(), "Не выбран сервер", null)
            return
        }
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        val title = intent.getStringExtra(EXTRA_TITLE)
        val country = intent.getStringExtra(EXTRA_COUNTRY)
        // Узлы отдают и VLESS-Reality, и OpenVPN. Раньше здесь жёстко стоял Xray:
        // любой запрос уходил в Xray-core, и импортированный .ovpn было не запустить.
        val rawProtocol = intent.getStringExtra(EXTRA_PROTOCOL)?.takeIf { it.isNotBlank() }
        // Старые сборки UI при ручном выборе Hysteria 2 передавали PROTOCOL_VLESS
        // с hysteria2:// в EXTRA_VLESS. Нормализуем ключ транспорта: иначе сервис
        // не отличит Hysteria от Reality и не построит правильную fallback-цепочку.
        val protocol = if (rawProtocol != PROTOCOL_HYSTERIA &&
            intent.getStringExtra(EXTRA_VLESS)?.startsWith("hysteria2://", ignoreCase = true) == true
        ) {
            PROTOCOL_HYSTERIA
        } else {
            rawProtocol
        }
        if (protocol != rawProtocol) intent.putExtra(EXTRA_PROTOCOL, protocol)
        if (protocol == PROTOCOL_OPENVPN && ServiceLocator.secure.ovpnProfile.isNullOrBlank() &&
            intent.getStringExtra(EXTRA_OVPN).isNullOrBlank()
        ) {
            Diag.warn("vpn", "запрошен OpenVPN, но профиля .ovpn нет — просим импорт в настройках")
        }
        // Подписи узла и транспорт переживают смерть процесса: после системной
        // выгрузки сторож поднимает туннель именно этот, а не «какой-нибудь».
        // Резервная ссылка узла: сохраняем отдельно от основной, иначе сторожу
        // нечем заменить заблокированный Reality — он будет повторять его вечно.
        // Резервная ссылка узла. Если UI прислал пустое поле (у выбранного узла
        // нет WS-ссылки), НЕ оставляем старую от прежней локации — иначе после
        // смены сервера можно уйти в WS-путь чужого узла.
        if (intent.hasExtra(EXTRA_VLESS_WS)) {
            val ws = intent.getStringExtra(EXTRA_VLESS_WS)?.takeIf { it.isNotBlank() }
            lastVlessWs = ws
            scope.launch { runCatching { ServiceLocator.prefs.setResumeWs(ws) } }
        }
        // Резервный IP того же WS-фронта. Если UI прислал пустое поле, старый
        // резерв от другого узла не оставляем: иначе после смены локации сервис
        // может уйти на чужой фронт.
        if (intent.hasExtra(EXTRA_VLESS_WS_ALT)) {
            val alt = intent.getStringExtra(EXTRA_VLESS_WS_ALT)
                ?.takeIf { it.isNotBlank() && it != lastVlessWs }
            lastVlessWsAlt = alt
            scope.launch { runCatching { ServiceLocator.prefs.setResumeWsAlt(alt) } }
        }
        // Hysteria 2 того же узла: не теряем между переподключениями/перезагрузкой.
        // Пустое поле от UI очищает старую ссылку от прежнего узла.
        if (intent.hasExtra(EXTRA_HYSTERIA)) {
            val hysteria = intent.getStringExtra(EXTRA_HYSTERIA)?.takeIf { it.isNotBlank() }
            lastHysteriaUrl = hysteria
            scope.launch { runCatching { ServiceLocator.prefs.setResumeHysteria(hysteria) } }
        }
        // Ожидаемый выход узла. Без него сверка выхода вырождается в «любой IP —
        // значит узел»: именно так 1.6.18 «подтвердил» адрес оператора.
        intent.getStringExtra(EXTRA_EXIT_IP)?.takeIf { it.isNotBlank() }?.let { ip ->
            lastExitIp = ip
            scope.launch { runCatching { ServiceLocator.prefs.setResumeExit(ip) } }
        }
        // Reality-ссылка узла — отдельным extra: при подключении через WS в
        // EXTRA_VLESS лежит WS-ссылка, и без этого поля сторож не смог бы вернуться
        // на Reality, когда WS-релей перестал везти.
        intent.getStringExtra(EXTRA_VLESS_REALITY)?.takeIf { it.isNotBlank() }?.let { reality ->
            lastVlessReality = reality
        }
        // Обратная совместимость: старые сборки UI кладут Reality-ссылку в
        // EXTRA_VLESS, когда транспорт — Reality. Для WS/Hysteria там лежит уже
        // не Reality, поэтому не затираем сохранённую Reality-ссылку.
        if (protocol != PROTOCOL_VLESS_WS && protocol != PROTOCOL_HYSTERIA) {
            intent.getStringExtra(EXTRA_VLESS)?.takeIf { it.isNotBlank() }?.let { reality ->
                lastVlessReality = reality
            }
        }
        scope.launch {
            runCatching { ServiceLocator.prefs.setResumeMeta(title, country, protocol) }
        }
        requestConnect(intent, host, port, title, country, userInitiated = true)
    }

    /**
     * Единая точка входа для ЛЮБОГО запроса на подключение — нажатие пользователя,
     * переподключение watchdog'ом, повтор при Kill Switch.
     *
     * Каждый запрос получает собственное «поколение», отменяет и дожидается
     * завершения предыдущей задачи подключения и только затем под новым мьютексом
     * запускает рабочий цикл. Так на одном синглтон-ядре и фиксированных портах
     * 10808/49227 в каждый момент времени работает ровно один поток.
     */
    private fun requestConnect(
        intent: Intent,
        host: String,
        port: Int,
        title: String?,
        country: String?,
        userInitiated: Boolean
    ) {
        // Явное действие пользователя отменяет фоновые повторы Kill Switch.
        if (userInitiated) {
            retryJob?.cancel()
            retryJob = null
        }
        startNetworkWatch()
        lastIntent = Intent(intent)
        lastHost = host
        lastPort = port
        lastTitle = title
        lastCountry = country
        // Пинг принадлежит конкретному подключению: старое значение от прошлого
        // узла/сети не должно висеть на экране, пока новый узел ещё не измерен.
        lastNodeRttMs = 0
        // Транспорт и профиль фиксируем ДО запуска цикла: повтор из watchdog'а
        // переиспользует эти же значения, даже если исходный intent был лишь
        // частично заполнен (например, .ovpn подгрузился из SecureStore).
        intent.getStringExtra(EXTRA_PROTOCOL)?.takeIf { it.isNotBlank() }?.let { lastProtocol = it }
        intent.getStringExtra(EXTRA_OVPN)?.takeIf { it.isNotBlank() }?.let { lastOvpn = it }
        intent.getStringExtra(EXTRA_VLESS_WS)?.takeIf { it.isNotBlank() }?.let { lastVlessWs = it }
        if (intent.hasExtra(EXTRA_VLESS_WS_ALT)) {
            lastVlessWsAlt = intent.getStringExtra(EXTRA_VLESS_WS_ALT)
                ?.takeIf { it.isNotBlank() && it != lastVlessWs }
        }
        if (intent.hasExtra(EXTRA_HYSTERIA)) {
            lastHysteriaUrl = intent.getStringExtra(EXTRA_HYSTERIA)?.takeIf { it.isNotBlank() }
        }

        val myGen = generation.incrementAndGet()
        val previous = connectJob

        startForegroundCompat(getString(R.string.notif_connecting))
        VpnState.update {
            it.copy(
                status = ConnStatus.CONNECTING,
                serverTitle = title,
                serverCountry = country,
                serverIp = host,
                protocol = lastProtocol,
                error = null,
                detail = null,
                exitIp = null,
                verified = false,
                lastPingMs = 0,
                attempts = 0,
                killSwitchBlocked = false,
                exitMismatch = false,
                exitExpected = null,
                failoverTo = null,
                // Новая попытка = новое поколение: UI по нему понимает, к какой
                // попытке отнести свой последний авто-выбор узла.
                gen = myGen
            )
        }

        val job = scope.launch {
            // Пока прошлый поток не завершится, он может держать ядро и порты.
            // cancelAndJoin + правило «при отмене ядро не гасим» (после старта
            // сверяем поколение) убирают окно, в котором один поток гасит ядро
            // только что подключившегося другого.
            if (previous != null && previous.isActive) {
                runCatching { previous.cancelAndJoin() }
            }
            connectMutex.withLock {
                if (generation.get() != myGen) {
                    Diag.info("vpn", "запрос поколения $myGen устарел — выходим без изменений")
                    return@withLock
                }
                runConnect(myGen, intent, host, port, title)
            }
        }
        connectJob = job
    }

    /** Рабочий цикл одного подключения. Выполняется под [connectMutex]. */
    private suspend fun runConnect(
        gen: Long,
        intent: Intent,
        host: String,
        port: Int,
        title: String?
    ) {
        val settings = ServiceLocator.prefs.snapshot()
        // К какой физической сети пристёгивать туннель. Если прошлая попытка на
        // «предпочитаемом» Wi-Fi провалилась — берём другую сеть (LTE), чтобы
        // не перебирать узлы впустую на сети, где узел не открывается.
        val uplink = chooseUplink()
        pinUplink(intent, uplink)
        uplink?.let {
            runCatching { setUnderlyingNetworks(arrayOf(it)) }
            Diag.info("vpn", "туннель пристёгнут к сети ${SystemVpn.describe(it, this)}")
        }
        leakDetected = false
        tunLeakIp = null
        Diag.info("vpn", "подключение к $host:$port «${title ?: "—"}», транспорт $lastProtocol")
        try {
            // Смена узла / переподключение: сначала гасим прошлое ядро и
            // дожидаемся освобождения портов, иначе новое ядро не поднимется,
            // а ошибка уведёт пользователя на другой узел (ложный failover).
            haltActiveTunnel("новое подключение к ${title ?: host}")
            ensureCurrent(gen)

            // Транспорт выбирает пользователь (или каталог): VLESS-Reality
            // обслуживает Xray-core, OpenVPN — нативное ядро OpenVPN 3 в этом же
            // процессе. Раньше здесь жёстко стоял Xray, и .ovpn было не запустить.
            val brought = if (lastProtocol == PROTOCOL_OPENVPN) {
                bringUpOpenVpn(gen, host, port, settings)
            } else {
                bringUpVless(gen, intent, host, port, title, settings)
            }
            ensureCurrent(gen)
            // Туннель поднялся и трафик идёт. Теперь главная сверка: выход должен
            // быть через ТОТ узел, который выбрал пользователь, а не через любой.
            //
            // Важно: контрольный запрос идёт НЕ системным стеком, а через
            // SOCKS-инбаунд ядра (127.0.0.1:SOCKS_PORT). Раздельный туннель на
            // него не влияет — loopback в TUN не попадает, а исходящий сокет
            // ядра защищён protect(). Значит и в раздельном режиме выход обязан
            // совпадать с адресом узла. Раньше здесь стояло «splitActive → не
            // проверяем»: в логе с телефона это давало «туннель ок» с адресом
            // оператора вместо адреса узла.
            val splitApps = if (settings.splitTunnelEnabled) settings.selectedApps.size else 0
            val splitActive = splitApps > 0
            val expectedExit = intent.getStringExtra(EXTRA_EXIT_IP)?.takeIf { it.isNotBlank() }
                ?: lastExitIp
                // Каталог может НЕ прислать exit_ip (в отчёте 23:19 сервер не отдал
                // адрес узла, и туннель считался непроверенным, хотя проба через TUN
                // уже видела IP узла). Тогда ожидание берём из самой ссылки узла.
                ?: runCatching { XrayTunnel.parse(intent.getStringExtra(EXTRA_VLESS) ?: "")?.host }
                    .getOrNull()
                    ?.takeIf { Regex("""^\d{1,3}(\.\d{1,3}){3}$""").matches(it) }
            val exitKnown = probeExitIp != null
            val mismatch = expectedExit != null && probeExitIp != null && probeExitIp != expectedExit
            val leak = leakDetected
            // Подтверждён только туннель, у которого: (1) узнали внешний IP,
            // (2) он совпал с адресом узла из каталога, (3) трафик из TUN идёт
            // тем же путём, что и запрос через ядро. Если каталог не прислал
            // exit_ip — сверять не с чем, и честный ответ «не проверен», а не
            // «подтверждён»: 1.6.18 объявляла подтверждением любой внешний IP.
            val confirmed = exitKnown && !mismatch && !leak && expectedExit != null
            if (leak) {
                // Приложения выходят мимо узла — это не «странный IP», а утечка
                // незашифрованного трафика. Показывать «Подключено» нельзя.
                val msg = "трафик приложений идёт мимо узла: через VPN-интерфейс " +
                    "${tunLeakIp ?: "—"}, через узел ${probeExitIp ?: "—"}; " +
                    "включите «Только IPv4» или выключите раздельный туннель"
                Diag.error("vpn", msg, null)
                fail(gen, msg, settings)
                return
            }
            if (mismatch) {
                Diag.warn(
                    "vpn",
                    "выход не совпал с узлом: ждали $expectedExit, получили $probeExitIp" +
                        if (splitActive) " (раздельный туннель: $splitApps прил.)" else ""
                )
            } else if (confirmed) {
                Diag.info(
                    "vpn",
                    "выход подтверждён узлом: $probeExitIp" +
                        if (splitActive) " (раздельный туннель: $splitApps прил.)" else ""
                )
            } else if (expectedExit == null) {
                Diag.warn(
                    "vpn",
                    "внешний IP $probeExitIp узнали, но узел не сообщил ожидаемый выход — " +
                        "сверять не с чем, туннель считаю непроверенным"
                )
            } else {
                Diag.warn(
                    "vpn",
                    "выход НЕ подтверждён: внешний IP узнать не удалось — " +
                        "работоспособность туннеля считаю непроверенной"
                )
            }
            ensureCurrent(gen)
            VpnState.update {
                it.copy(
                    status = ConnStatus.CONNECTED,
                    detail = when {
                        mismatch ->
                            "${brought.core} · ${brought.endpoint} · выход не через выбранный узел"
                        splitActive && confirmed ->
                            "${brought.core} · ${brought.endpoint} · раздельный туннель: $splitApps прил."
                        splitActive ->
                            "${brought.core} · ${brought.endpoint} · раздельный туннель: $splitApps прил. · выход не подтверждён"
                        confirmed -> "${brought.core} · ${brought.endpoint}"
                        expectedExit == null ->
                            "${brought.core} · ${brought.endpoint} · выход не проверен (узел не сообщил адрес)"
                        else -> "${brought.core} · ${brought.endpoint} · выход не подтверждён"
                    },
                    error = null,
                    coreVersion = brought.core,
                    verified = confirmed,
                    exitIp = probeExitIp,
                    exitMismatch = mismatch,
                    exitExpected = expectedExit,
                    killSwitchBlocked = false
                )
            }
            Diag.info(
                "vpn",
                "туннель поднят (${brought.core}), " + when {
                    mismatch ->
                        "выход НЕ через выбранный узел: получили $probeExitIp, ждали $expectedExit" +
                            if (splitActive) " (раздельный туннель: $splitApps прил.)" else ""
                    confirmed ->
                        "выход подтверждён: $probeExitIp" +
                            if (splitActive) " (раздельный туннель: $splitApps прил.)" else ""
                    else -> "выход НЕ подтверждён (внешний IP не узнали)"
                }
            )
            // Туннель поднят — серия неудач закончилась: следующая пауза снова
            // начнётся с 30 секунд, а не с десяти минут.
            runCatching { HealState.reset(this) }
            healScheduled = false
            lastGrowthAt = System.currentTimeMillis()
            // Сеть, на которой туннель реально поехал, запоминаем: следующие
            // переподключения и пристёжка ядра пойдут по ней.
            markUplinkWorks(uplink)
            startStatsLoop(gen)
            startWatchdog(gen)
            startSession(gen, host, lastProtocol, settings)
        } catch (s: SupersededException) {
            // Нас вытеснил более новый запрос: ядро теперь принадлежит ему,
            // сами его не гасим — иначе погасим чужое живое соединение.
            Diag.info("vpn", "поколение $gen вытеснено новым запросом — ядро не трогаю")
        } catch (c: CancellationException) {
            Diag.info("vpn", "подключение поколения $gen отменено")
            throw c
        } catch (t: Throwable) {
            if (generation.get() != gen) {
                Diag.info("vpn", "ошибка устаревшего поколения $gen проигнорирована: ${t.message}")
                return
            }
            Diag.error("vpn", "подключение не удалось", t)
            fail(gen, t.message ?: "Не удалось установить туннель", settings)
        }
    }

    /** Бросает [SupersededException], если запрос успел устареть. */
    private fun ensureCurrent(gen: Long) {
        if (generation.get() != gen) throw SupersededException()
    }

    /**
     * Запоминает ФАКТИЧЕСКИ рабочий транспорт.
     *
     * Нужно, чтобы следующий перезапуск ядра (сторож, смена сети, повтор Kill
     * Switch) поднимал именно его, а не снова Reality, который на этой сети не
     * проходит: иначе каждое восстановление начиналось бы с заведомо мёртвой
     * попытки и тратило 20–35 секунд чужого времени.
     */
    private fun markActiveTransport(protocol: String, url: String) {
        if (url.isBlank()) return
        lastProtocol = protocol
        lastIntent = lastIntent?.putExtra(EXTRA_VLESS, url)?.putExtra(EXTRA_PROTOCOL, protocol)
        if (protocol == PROTOCOL_VLESS_WS) {
            // Если сработал резервный IP, меняем активный и резервный местами:
            // следующий перезапуск начнёт с того адреса, который реально открылся.
            val previous = lastVlessWs
            if (url != previous && url == lastVlessWsAlt) {
                lastVlessWsAlt = previous
            }
            lastVlessWs = url
            lastIntent = lastIntent
                ?.putExtra(EXTRA_VLESS_WS, url)
                ?.putExtra(EXTRA_VLESS_WS_ALT, lastVlessWsAlt ?: "")
        } else if (protocol == PROTOCOL_HYSTERIA) {
            lastHysteriaUrl = url
            lastIntent = lastIntent?.putExtra(EXTRA_HYSTERIA, url)
        } else if (protocol == PROTOCOL_VLESS) {
            lastVlessReality = url
            lastIntent = lastIntent?.putExtra(EXTRA_VLESS_REALITY, url)
        }
        VpnState.update { it.copy(protocol = protocol) }
        val host = lastHost
        val port = lastPort
        val title = lastTitle
        val country = lastCountry
        val wsAlt = lastVlessWsAlt
        scope.launch {
            runCatching {
                if (host != null && port > 0) ServiceLocator.prefs.setResume(host, port, url)
                if (protocol == PROTOCOL_VLESS_WS) {
                    ServiceLocator.prefs.setResumeWs(url)
                    ServiceLocator.prefs.setResumeWsAlt(wsAlt)
                }
                if (protocol == PROTOCOL_HYSTERIA) {
                    ServiceLocator.prefs.setResumeHysteria(url)
                }
                ServiceLocator.prefs.setResumeMeta(title, country, protocol)
            }
        }
    }

    /** Итог подъёма транспорта: имя ядра и точка входа для строки состояния. */
    private data class BroughtUp(val core: String, val endpoint: String)

    /**
     * VLESS-Reality через Xray-core — основной транспорт (тот же код, что и раньше:
     * перебор вариантов TUN, повтор с жёстким IPv4, проба через SOCKS-порт ядра).
     */
    /**
     * Транспорт-кандидат одного узла в порядке перебора. Все ссылки указывают
     * на тот же узел/аккаунт, меняется только транспорт (Reality / Hysteria 2 / WS+TLS).
     */
    private data class TransportCandidate(
        val url: String,
        val link: XrayTunnel.VlessLink,
        val protocol: String,
        val label: String
    )

    private suspend fun bringUpVless(
        gen: Long,
        intent: Intent,
        host: String,
        port: Int,
        title: String?,
        settings: AppSettings
    ): BroughtUp {
        val nodeLink = intent.getStringExtra(EXTRA_VLESS)?.takeIf { it.isNotBlank() }
        val url = nodeLink
            ?: ServiceLocator.api.config().key?.vless
                ?.also {
                    // Ссылки узла нет — подключаемся общим ключом аккаунта
                    // (сервер по умолчанию). Пишем это в журнал, чтобы в
                    // диагностике было видно, что узел не совпадает с выбранным.
                    Diag.warn(
                        "vpn",
                        "у узла «${title ?: host}» нет личной ссылки — беру общий ключ аккаунта"
                    )
                }
            ?: throw IllegalStateException(
                "Нет VLESS-ключа для аккаунта: войдите в профиль и выпустите ключ"
            )
        val link = XrayTunnel.parse(url)
            ?: throw IllegalStateException("Ядру не подошла VLESS-ссылка узла")
        // Режим IPv4 определяем ДО лестницы: от него зависят порядок вариантов
        // TUN (ladder(): IPv4-ступени первыми) и форс IPv4 при резолве адреса
        // узла (establish → XrayTunnel.start(forceIpv4=...)).
        val cellular = SystemVpn.isCellular(this)
        ipv4FirstMode = settings.ipv4Only || cellular
        Diag.info(
            "vpn",
            "сеть ${SystemVpn.describeActive(this)}, cellular=$cellular, " +
                "только IPv4=${settings.ipv4Only}; транспорт узла: ${link.describe()}"
        )
        link.warnings().forEach { Diag.warn("vpn", "транспорт: $it") }

        // Собираем цепочку транспортов ОДНОГО узла.
        // Замеры 21.12.2026 (5 узлов x Reality/WS/Hysteria2): быстрее всего
        // отвечает Hysteria 2 (UDP 8443), затем Reality, WS+TLS — самый тяжёлый
        // по рукопожатию. Поэтому:
        //   Wi-Fi:  Reality -> Hysteria 2 -> WS+TLS (ручной Hysteria — первой);
        //   сотовая: ВСЕГДА WS+TLS -> Reality -> Hysteria 2, даже если на Wi-Fi
        //            работала Hysteria 2 или она выбрана вручную. UDP 8443 на
        //            мобильных сетях РФ часто режется, и раньше приложение
        //            тратило на неё весь бюджет, прежде чем дойти до WS.
        // Ссылки берём из intent, затем из свежих prefs (AppViewModel обновляет
        // их при refresh), затем из последних полей сервиса.
        val wsCandidates = listOfNotNull(
            intent.getStringExtra(EXTRA_VLESS_WS)?.takeIf { it.isNotBlank() },
            intent.getStringExtra(EXTRA_VLESS_WS_ALT)?.takeIf { it.isNotBlank() },
            settings.resumeVlessWs?.takeIf { it.isNotBlank() },
            settings.resumeVlessWsAlt?.takeIf { it.isNotBlank() },
            lastVlessWs,
            lastVlessWsAlt
        ).filter { it.isNotBlank() }.distinct()
        val wsUrl = wsCandidates.getOrNull(0)
        val wsAltUrl = wsCandidates.getOrNull(1)

        val hysteriaUrl = listOfNotNull(
            intent.getStringExtra(EXTRA_HYSTERIA)?.takeIf { it.isNotBlank() },
            settings.resumeHysteria?.takeIf { it.isNotBlank() },
            lastHysteriaUrl
        ).firstOrNull { it.isNotBlank() && it != url }
        val hysteriaLink = hysteriaUrl?.let { runCatching { XrayTunnel.parse(it) }.getOrNull() }
            ?.takeIf { it.network == "hysteria" }
        val hysteriaUsableUrl = if (hysteriaLink != null) hysteriaUrl else null

        val isPrimaryHysteria = link.network == "hysteria"
        val isPrimaryWs = link.network == "ws"
        val isPrimaryReality = !isPrimaryHysteria && !isPrimaryWs

        val realityUrl = when {
            isPrimaryReality -> url
            else -> listOfNotNull(
                intent.getStringExtra(EXTRA_VLESS_REALITY)?.takeIf { it.isNotBlank() },
                settings.resumeVless?.takeIf { it.contains("security=reality") },
                lastVlessReality
            ).firstOrNull { it.isNotBlank() && it != url }
        }
        val realityLink = realityUrl?.let { runCatching { XrayTunnel.parse(it) }.getOrNull() }
            ?.takeIf { it.network != "ws" && it.network != "hysteria" }
        val realityUsableUrl = if (realityLink != null) realityUrl else null

        // WS-цепочка: основной адрес и резервный IP того же фронта.
        val primaryWsUrl = when {
            isPrimaryWs -> url
            else -> wsCandidates.firstOrNull { it != url }
        }
        val primaryWsLink = primaryWsUrl?.let { runCatching { XrayTunnel.parse(it) }.getOrNull() }
        val primaryWsAltUrl = wsCandidates.firstOrNull { it != primaryWsUrl && it != url }
            ?: wsCandidates.firstOrNull { it != primaryWsUrl }
        val primaryWsAltLink = primaryWsAltUrl?.let { runCatching { XrayTunnel.parse(it) }.getOrNull() }
        // Старые WS-ссылки в prefs могли остаться с прежним путём — берём только parse-ok.
        val primaryWsUsable = if (primaryWsLink != null) primaryWsUrl else null

        val skipDirectProbe = cellular && !wsUrl.isNullOrBlank()

        // Предполётная проверка узла — ДО лестницы TUN и мимо VPN.
        // На соте с WS-ссылкой не тратим 20–40 с на заведомо прямую пробу.
        if (skipDirectProbe) {
            Diag.info(
                "vpn",
                "сота + WS: прямую пробу узла пропускаю — сразу WS через новый фронт"
            )
        } else {
            val pre = withContext(Dispatchers.IO) {
                XrayTunnel.nodeProbe(link, ::bindDirect, ::resolveDirect)
            }
            Diag.info(
                "vpn",
                "узел напрямую, мимо VPN: ${pre.detail}; TCP RTT ${pre.tcpMs} мс" +
                    (if (pre.tlsOk) ", TLS ${(pre.latencyMs - pre.tcpMs).coerceAtLeast(0)} мс" else "") +
                    " (всего ${pre.latencyMs} мс)"
            )
            if (pre.tcpOk) {
                lastNodeOkAt = System.currentTimeMillis()
                // Hysteria 2 — UDP: TCP-проба не применима, tcpMs=0. Не показываем
                // выдуманный «1 мс», оставляем прежнюю задержку до первого замера.
                pre.tcpMs.toInt().takeIf { it in 1..MAX_HONEST_PING_MS }?.let { rtt ->
                    lastNodeRttMs = rtt
                    VpnState.update { it.copy(lastPingMs = rtt) }
                }
                lastProbeFailedDetail = null
            } else {
                // Проба — ВСПОМОГАТЕЛЬНАЯ, а не приговор (см. 1.6.15): пробуем
                // туннель в любом случае, а результат оставляем уликой в отчёте.
                val alive = runCatching { internetAliveDirect() }.getOrDefault(false)
                lastProbeFailedDetail = pre.detail
                Diag.warn(
                    "vpn",
                    "проба узла напрямую не прошла (${pre.detail}); обычный интернет мимо VPN: " +
                        (if (alive) "есть (похоже на блок адреса/порта)" else "нет или не проверен") +
                        " — пробу приговором не считаю, пробую туннель"
                )
            }
        }

        val candidates = ArrayList<TransportCandidate>()
        fun addCandidate(
            u: String?,
            l: XrayTunnel.VlessLink?,
            protocol: String,
            label: String
        ) {
            if (u.isNullOrBlank() || l == null) return
            if (candidates.any { it.protocol == protocol || it.url == u }) return
            candidates.add(TransportCandidate(u, l, protocol, label))
        }
        if (cellular && primaryWsUsable != null) {
            // Сотовая сеть: WS+TLS первым при любом исходном транспорте,
            // затем Reality и только потом UDP Hysteria 2.
            addCandidate(primaryWsUsable, primaryWsLink, PROTOCOL_VLESS_WS, "WS+TLS")
            if (isPrimaryReality) {
                addCandidate(url, link, PROTOCOL_VLESS, "VLESS/Reality")
            } else {
                addCandidate(realityUsableUrl, realityLink, PROTOCOL_VLESS, "VLESS/Reality")
            }
            if (isPrimaryHysteria) {
                addCandidate(url, link, PROTOCOL_HYSTERIA, "Hysteria 2")
            } else {
                addCandidate(hysteriaUsableUrl, hysteriaLink, PROTOCOL_HYSTERIA, "Hysteria 2")
            }
        } else when {
            isPrimaryReality -> {
                addCandidate(url, link, PROTOCOL_VLESS, "VLESS/Reality")
                addCandidate(hysteriaUsableUrl, hysteriaLink, PROTOCOL_HYSTERIA, "Hysteria 2")
                addCandidate(primaryWsUsable, primaryWsLink, PROTOCOL_VLESS_WS, "WS+TLS")
            }
            isPrimaryHysteria -> {
                addCandidate(url, link, PROTOCOL_HYSTERIA, "Hysteria 2")
                addCandidate(realityUsableUrl, realityLink, PROTOCOL_VLESS, "VLESS/Reality")
                addCandidate(primaryWsUsable, primaryWsLink, PROTOCOL_VLESS_WS, "WS+TLS")
            }
            else -> {
                addCandidate(url, link, PROTOCOL_VLESS_WS, "WS+TLS")
                addCandidate(realityUsableUrl, realityLink, PROTOCOL_VLESS, "VLESS/Reality")
                addCandidate(hysteriaUsableUrl, hysteriaLink, PROTOCOL_HYSTERIA, "Hysteria 2")
            }
        }
        if (candidates.isEmpty()) {
            val proto = when {
                isPrimaryHysteria -> PROTOCOL_HYSTERIA
                isPrimaryWs -> PROTOCOL_VLESS_WS
                else -> PROTOCOL_VLESS
            }
            candidates.add(TransportCandidate(url, link, proto, link.describe()))
        }

        val budget = if (cellular) CELLULAR_LADDER_BUDGET_MS else TOTAL_BUDGET_MS
        // На соте делим общий бюджет между кандидатами: раньше каждый получал
        // полные 60 с, и при заблокированном UDP цепочка Hysteria→Reality→WS
        // могла длиться минуты. Теперь 3 кандидата × 20 с (WS первым).
        val candidateBudget = if (cellular && candidates.size > 1) {
            (budget / candidates.size).coerceAtLeast(MIN_LADDER_BUDGET_MS)
        } else {
            budget
        }

        var activeLink = link
        val core = try {
            var result: String? = null
            var lastError: Throwable? = null
            for ((idx, cand) in candidates.withIndex()) {
                ensureCurrent(gen)
                val isLast = idx == candidates.lastIndex
                try {
                    result = tryTransportCandidate(
                        gen, cand, settings, candidateBudget, isLast,
                        primaryWsUrl, primaryWsLink, primaryWsAltUrl, primaryWsAltLink, wsAltUrl
                    )
                    activeLink = cand.link
                    break
                } catch (t: Throwable) {
                    if (t is SupersededException || t is CancellationException) throw t
                    lastError = t
                    if (!isLast) {
                        Diag.warn(
                            "vpn",
                            "${cand.label} не поднялся (${t.message}) — пробую " +
                                "${candidates[idx + 1].label}"
                        )
                    }
                }
            }
            result ?: throw (lastError ?: IllegalStateException("Не удалось поднять транспорт"))
        } catch (t: Throwable) {
            if (t is SupersededException || t is CancellationException) throw t
            // Уже шли IPv4-первыми (сотовая сеть или галка «Только IPv4»):
            // повтор того же ничего не изменит.
            if (ipv4FirstMode) throw t
            // Если все отказы были «ядро поднялось, но трафик не идёт» — семья
            // адресов ни при чём; второй круг с forceIpv4 ничего не изменит.
            if (lastLadderIpv4Tried && lastLadderAllStalled) {
                Diag.warn(
                    "vpn",
                    "повтор с жёстким IPv4 пропущен: все отказы — «трафик через узел не идёт» " +
                        "(экономия ~${SECOND_PASS_SAVED_MS / 1000} с)"
                )
                throw t
            }
            // Повтор осмыслен, только если интернет В ОБХОД VPN есть.
            val net = runCatching { XrayTunnel.directProbe(::bindDirect, directDns()) }
                .getOrNull()
            ensureCurrent(gen)
            if (net == null || !net.ok) throw t
            Diag.warn(
                "vpn",
                "первый перебор не удался (${t.message}); сеть есть " +
                    "(${net.detail}) — повторяю с жёстким IPv4"
            )
            ipv4FirstMode = true
            ensureCurrent(gen)
            val retry = runLadder(gen, link, settings, budget)
            val primaryProto = when {
                isPrimaryHysteria -> PROTOCOL_HYSTERIA
                isPrimaryWs -> PROTOCOL_VLESS_WS
                else -> PROTOCOL_VLESS
            }
            markActiveTransport(primaryProto, url)
            activeLink = link
            retry
        }
        return BroughtUp(core, "${activeLink.host}:${activeLink.port}")
    }

    /** Один шаг цепочки транспортов одного узла (Reality / Hysteria 2 / WS+TLS). */
    private suspend fun tryTransportCandidate(
        gen: Long,
        cand: TransportCandidate,
        settings: AppSettings,
        budgetMs: Long,
        isLast: Boolean,
        primaryWsUrl: String?,
        primaryWsLink: XrayTunnel.VlessLink?,
        primaryWsAltUrl: String?,
        primaryWsAltLink: XrayTunnel.VlessLink?,
        wsAltUrl: String?
    ): String {
        return if (cand.protocol == PROTOCOL_VLESS_WS) {
            // Для WS-кандидата runWsWithFallback сам перебирает основной и
            // резервный IP того же фронта и помечает фактический транспорт.
            val altUrl = when {
                cand.url == primaryWsUrl -> primaryWsAltUrl
                cand.url == primaryWsAltUrl -> primaryWsUrl
                else -> wsAltUrl?.takeIf { it != cand.url }
            }
            val altLink = when {
                cand.url == primaryWsUrl -> primaryWsAltLink
                cand.url == primaryWsAltUrl -> primaryWsLink
                else -> altUrl?.let { runCatching { XrayTunnel.parse(it) }.getOrNull() }
            }
            runWsWithFallback(gen, cand.url, cand.link, altUrl, altLink, settings, budgetMs)
        } else {
            val core = runLadder(gen, cand.link, settings, budgetMs, diagnose = isLast)
            markActiveTransport(cand.protocol, cand.url)
            core
        }
    }

    /**
     * OpenVPN через нативное ядро libovpn3 (in-process JNI) — резервный транспорт
     * для сетей, где оператор режет подпись Reality (в логе с телефона: туннель
     * поднимался, а трафик не шёл).
     *
     * Профиль берём из заявки (UI мог прислать его вместе с подключением) либо из
     * SecureStore — туда он попадает при импорте .ovpn в настройках.
     *
     * В отличие от Xray, интерфейс TUN диктует само ядро: адрес, MTU и DNS приходят
     * в [OpenVpn3Core.TunSpec] — они уже согласованы с сервером, поэтому перебор
     * вариантов TUN тут не нужен. Исходящие сокеты ядра уводим из туннеля через
     * `protect()`, иначе получается петля.
     */
    private suspend fun bringUpOpenVpn(
        gen: Long,
        host: String,
        port: Int,
        settings: AppSettings
    ): BroughtUp = withContext(Dispatchers.IO) {
        val profile = lastOvpn?.takeIf { it.isNotBlank() }
            ?: ServiceLocator.secure.ovpnProfile?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException(
                "Нет профиля OpenVPN: откройте «Профиль» и импортируйте файл .ovpn"
            )
        if (!OpenVpn3Core.available()) {
            throw IllegalStateException(
                "Ядро OpenVPN недоступно в этой сборке: " +
                    (OpenVpn3Core.unavailableReason() ?: "библиотека libovpn3.so не найдена")
            )
        }
        val remote = OpenVpn3Core.profileRemote(profile)
        val cellular = SystemVpn.isCellular(this@JbVpnService)
        ipv4FirstMode = settings.ipv4Only || cellular
        Diag.info(
            "vpn",
            "сеть ${SystemVpn.describeActive(this@JbVpnService)}, cellular=$cellular; " +
                "транспорт узла: OpenVPN 3, сервер ${remote ?: "$host:$port"}"
        )

        val ok = OpenVpn3Core.start(
            profile = profile,
            tunFactory = { spec -> buildTunForOpenVpn(spec, settings) ?: -1 },
            protectFd = { fd -> bindDirectFd(fd) },
            onLog = { line -> Diag.info("openvpn", line) }
        )
        if (!ok) {
            throw IllegalStateException(
                "Ядро OpenVPN не приняло профиль: " +
                    (OpenVpn3Core.lastError ?: "причина не сообщена")
            )
        }
        Diag.info("core", "ядро OpenVPN 3 запущено, ждём трафик через туннель")

        // TUN создаётся в потоке ядра (tun_builder_establish → TunFactory), поэтому
        // здесь его не ждём, а опрашиваем трафик: успешный ответ означает, что и
        // интерфейс поднят, и сессия с сервером жива.
        var probe: TunnelProbe.Result? = null
        val started = System.currentTimeMillis()
        var attempt = 0
        while (System.currentTimeMillis() - started < OPENVPN_BUDGET_MS) {
            ensureCurrent(gen)
            attempt++
            probe = TunnelProbe.throughTunnel()
            if (probe.ok) break
            // Ядро уже завершилось само — ждать нечего, показываем его причину.
            if (!OpenVpn3Core.isRunning) {
                throw IllegalStateException(
                    "Туннель OpenVPN оборвался: " +
                        (OpenVpn3Core.lastError ?: OpenVpn3Core.lastEvent ?: probe.detail)
                )
            }
            Diag.info("openvpn", "проба $attempt не прошла: ${probe.detail}")
            delay(1500)
        }
        val good = probe
        if (good == null || !good.ok) {
            runCatching { OpenVpn3Core.stop() }
            throw IllegalStateException(
                "Туннель OpenVPN не пропустил трафик: ${good?.detail ?: "нет данных"}" +
                    (OpenVpn3Core.lastError?.let { "; ядро: $it" } ?: "")
            )
        }
        probeExitIp = good.exitIp
        Diag.info(
            "vpn",
            "проба: ${good.latencyMs} мс, " +
                (good.exitIp?.let { "внешний IP $it" } ?: "внешний IP не узнали")
        )
        BroughtUp("OpenVPN 3", remote ?: "$host:$port")
    }

    /**
     * TUN для OpenVPN-транспорта. Адрес, MTU и DNS диктует ядро, а маршруты,
     * split tunnel и Kill Switch задаём сами — теми же функциями, что и на Xray,
     * чтобы поведение приложения не зависело от транспорта.
     *
     * @return номер fd интерфейса либо null, если система отказала.
     */
    private fun buildTunForOpenVpn(spec: OpenVpn3Core.TunSpec, settings: AppSettings): Int? {
        val builder = Builder()
            .setSession("JB VPN")
            .setMtu(if (spec.mtu in 576..9000) spec.mtu else TUN_MTU)
            // Блокирующий fd: с ним ядро читает пакеты надёжно. Неблокирующий режим
            // на части прошивок даёт «мёртвый» интерфейс (статус есть, трафика нет).
            .setBlocking(true)

        val v4 = spec.addresses.filter { !it.ipv6 && it.ip.isNotBlank() }
        if (v4.isEmpty()) {
            // Ядро не назвало адрес — берём проверенную статическую пару.
            Diag.warn("tun", "ядро OpenVPN не назвало адрес — беру $TUN_ADDRESS / $TUN_GATEWAY")
            builder.addAddress(TUN_ADDRESS, 32)
            builder.addAddress(TUN_GATEWAY, 32)
        } else {
            v4.forEach { runCatching { builder.addAddress(it.ip, it.prefix.coerceIn(1, 32)) } }
        }

        // IPv6 забираем в туннель целиком, иначе приложения с приоритетом IPv6 уходят
        // мимо. На сотовой сети (или при галке «Только IPv4») не включаем: адрес узла
        // там обычно IPv4-литерал, а IPv6-маршрут только добавляет мёртвую петлю.
        val v6 = spec.addresses.filter { it.ipv6 && it.ip.isNotBlank() }
        if (!ipv4FirstMode) {
            if (v6.isEmpty()) runCatching { builder.addAddress(TUN_ADDRESS_V6, 128) }
            else v6.forEach { runCatching { builder.addAddress(it.ip, it.prefix.coerceIn(1, 128)) } }
            runCatching { builder.addRoute("::", 0) }
        }

        // DNS: предпочитаем тот, что предложило ядро (обычно серверный).
        spec.dnsServers.filter { it.isNotBlank() }
            .ifEmpty { listOf(DNS_SERVER) }
            .forEach { runCatching { builder.addDnsServer(it) } }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        applyAppFilter(builder, settings)
        applyRoutes(builder, settings)

        val descriptor = establishTunWithRetry("OpenVPN", builder) ?: return null

        // Дескриптором владеет сервис: закрываем его в teardown/fail, а ядру отдаём
        // только номер fd (оно переиспользует его при переподключении сессии).
        val previous = tun
        tun = descriptor
        if (previous != null && previous !== descriptor) runCatching { previous.close() }
        Diag.info(
            "tun",
            "TUN для OpenVPN поднят: ${spec.addresses} mtu=${spec.mtu} fd=${descriptor.fd}"
        )
        return descriptor.fd
    }

    /** Один вариант TUN: блокирующий fd + IPv6 и т.д. */
    private data class Rung(val blocking: Boolean, val ipv6: Boolean, val note: String)

    /**
     * Режим «сначала IPv4»: либо пользователь включил «Только IPv4» в настройках,
     * либо мы на сотовой сети оператора. Определяется один раз на запрос
     * подключения ([runConnect]) и используется лестницей вариантов TUN
     * (IPv4-ступени первыми) и резолвом адреса узла (establish → forceIpv4).
     *
     * Нужно не из любопытства: у мобильных операторов IPv6-маршрут до узла часто
     * объявлен, но трафик по нему дропается, и ядро «висит» на неверной семье
     * адресов вместо подключения.
     */
    @Volatile
    private var ipv4FirstMode = false

    /**
     * Итоги последнего перебора ступеней — нужны, чтобы решить, имеет ли смысл
     * второй круг с жёстким IPv4 (1.6.7).
     *
     * [lastLadderIpv4Tried] — в переборе реально дошло до ступени «только IPv4».
     * [lastLadderAllStalled] — все отказы были «ядро поднялось, но трафик через
     * узел не идёт». В этом случае семья адресов ни при чём, и повтор с forceIpv4
     * только добавит ~35 секунд ожидания.
     */
    @Volatile
    private var lastLadderIpv4Tried = false

    @Volatile
    private var lastLadderAllStalled = false

    /** Отказ именно «ядро живо, а трафик не идёт» (а не «интерфейс не создался»). */
    private fun isTrafficStall(t: Throwable): Boolean =
        t.message?.startsWith("ядро поднялось, но трафик через узел не идёт") == true

    /**
     * Порядок перебора вариантов TUN.
     *
     * В режиме «сначала IPv4» варианты «только IPv4» идут первыми, а IPv6
     * остаётся последним шансом. Иначе — штатный порядок (IPv6 полезен, его много).
     */
    private fun ladder(): List<Rung> =
        if (!ipv4FirstMode) RUNGS
        else RUNGS.filter { !it.ipv6 } + RUNGS.filter { it.ipv6 }

    /**
     * Гасит уже работающий туннель перед новым подключением: снимает фоновые
     * задачи, останавливает ядро и ДОЖИДАЕТСЯ, пока освободятся порты metrics
     * и SOCKS. Без ожидания новое ядро стартует на занятых портах, падает, и
     * подключение ошибочно считается неудачным — из-за этого пользователя
     * перебрасывало на другой узел, хотя узел был в порядке.
     *
     * TUN намеренно НЕ закрываем: пока он поднят, трафик, попавший в интерфейс,
     * никуда не уходит (это и есть защита Kill Switch). Прежний дескриптор
     * закрывается в [establish] сразу после создания нового.
     */
    private suspend fun haltActiveTunnel(reason: String) {
        // Копия fd, выданная ядру в быстром пути, больше не нужна.
        softCoreTunRef?.let { runCatching { it.close() } }
        softCoreTunRef = null
        // Отменять задачу, из которой сами пришли, нельзя: повтор при Kill Switch
        // выполняется прямо в watchdogJob, и его отмена убила бы вызывающую
        // корутину на первом же suspend-вызове.
        val self = kotlin.coroutines.coroutineContext[Job]
        val stats = statsJob
        val watch = watchdogJob
        if (stats != null && stats !== self) {
            runCatching { stats.cancel() }
            statsJob = null
        }
        if (watch != null && watch !== self) {
            runCatching { watch.cancel() }
            watchdogJob = null
        }
        // Гасим ОБА ядра: заявка могла сменить транспорт (VLESS ↔ OpenVPN), и
        // оставшийся в живых движок продолжил бы держать UDP-сокет и маршруты.
        val ovpnWasRunning = OpenVpn3Core.isRunning
        if (ovpnWasRunning) withContext(Dispatchers.IO) { OpenVpn3Core.stop() }
        val wasRunning = XrayTunnel.isRunning
        val freed = withContext(Dispatchers.IO) { XrayTunnel.stopHard() }
        if (wasRunning || ovpnWasRunning || !freed) {
            Diag.info(
                "vpn",
                "старое ядро погашено ($reason); порты освобождены=$freed" +
                    if (ovpnWasRunning) ", сессия OpenVPN закрыта" else ""
            )
        }
        probeExitIp = null
    }

    @Volatile
    private var probeExitIp: String? = null

    /**
     * Последняя задержка TCP до узла, замеренная НАПРЯМУЮ (мимо VPN).
     *
     * Именно это число показываем как «пинг». Раньше в это поле писалось время
     * контрольного HTTPS-запроса через туннель — вместе с TLS-рукопожатием оно
     * давало 1.6–4.5 с в отчёте 1.6.10 при нормальной сети (пользователь видел
     * «Пинг 2680 мс» на рабочем подключении). Время запроса остаётся в журнале
     * отдельной строкой «проба через TUN», но пингом больше не называется.
     */
    @Volatile
    private var lastNodeRttMs = 0

    /**
     * Когда узел последний раз ответил по TCP НАПРЯМУЮ (мс, System.currentTimeMillis).
     *
     * Нужно, чтобы вердикт не противоречил сам себе: в отчёте 1.6.15 (код 72)
     * предподключенческая проба видела узел за 145 мс, а через 40 с вердиктная
     * объявила его недоступным и отправила пользователя «на другой узел». Если
     * узел отвечал только что, честный вывод — «сеть нестабильна», а не «узел мёртв».
     */
    @Volatile
    private var lastNodeOkAt = 0L

    /**
     * Пробует варианты TUN по очереди и возвращает версию ядра у первого,
     * который реально пропустил трафик. Бросает исключение, если не вышло нигде.
     */
    /**
     * WS-подключение с резервным IP. Ссылки отличаются только адресом:
     * Host/SNI/путь/UUID те же, поэтому это тот же ключ и тот же узел.
     */
    private suspend fun runWsWithFallback(
        gen: Long,
        primaryUrl: String,
        primaryLink: XrayTunnel.VlessLink,
        altUrl: String?,
        altLink: XrayTunnel.VlessLink?,
        settings: AppSettings,
        budgetMs: Long
    ): String {
        val started = System.currentTimeMillis()
        val hasAlt = altLink != null && !altUrl.isNullOrBlank() && altUrl != primaryUrl
        try {
            // Если есть резервный вход, не тратим время на полную диагностику
            // первого отказа: её вердикт всё равно не финальный, а на соте
            // проба узла может стоить ещё 20 с до попытки резерва.
            val core = runLadder(gen, primaryLink, settings, budgetMs, diagnose = !hasAlt)
            markActiveTransport(PROTOCOL_VLESS_WS, primaryUrl)
            return core
        } catch (t: Throwable) {
            if (t is SupersededException || t is CancellationException) throw t
            if (!hasAlt || altLink == null || altUrl.isNullOrBlank()) throw t
            Diag.warn(
                "vpn",
                "WS-фронт ${primaryLink.host}:${primaryLink.port} не поехал (${t.message}) — " +
                    "пробую резервный адрес ${altLink.host}:${altLink.port}"
            )
            ensureCurrent(gen)
            val left = (budgetMs - (System.currentTimeMillis() - started))
                .coerceAtLeast(MIN_LADDER_BUDGET_MS)
            try {
                val core = runLadder(gen, altLink, settings, left)
                markActiveTransport(PROTOCOL_VLESS_WS, altUrl)
                return core
            } catch (t2: Throwable) {
                if (t2 is SupersededException || t2 is CancellationException) throw t2
                throw IllegalStateException(
                    "${t.message}; резервный WS: ${t2.message}",
                    t2
                )
            }
        }
    }

    private suspend fun runLadder(
        gen: Long,
        link: XrayTunnel.VlessLink,
        settings: AppSettings,
        budgetMs: Long = TOTAL_BUDGET_MS,
        diagnose: Boolean = true
    ): String {
        val started = System.currentTimeMillis()
        var lastError: Throwable? = null
        var step = 0
        // Учёт для решения о втором круге (1.6.7): дошли ли до IPv4-ступени и все
        // ли отказы были «ядро живо, трафик не идёт».
        var tried = 0
        var ipv4Tried = false
        var allStalled = true
        lastLadderIpv4Tried = false
        lastLadderAllStalled = false
        for (rung in ladder()) {
            ensureCurrent(gen)
            if (System.currentTimeMillis() - started > budgetMs) break
            step++
            tried++
            if (!rung.ipv6) ipv4Tried = true
            VpnState.update { it.copy(attempts = step) }
            Diag.info("vpn", "попытка $step: ${rung.note}")
            try {
                return establish(gen, link, settings, rung)
            } catch (s: SupersededException) {
                // Вытеснены новым запросом: ядро/TUN принадлежат ему, не разбираем.
                throw s
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                // Мы всё ещё хозяин? Если нет — не смеем трогать общее ядро.
                ensureCurrent(gen)
                lastError = t
                if (!isTrafficStall(t)) allStalled = false
                Diag.warn("vpn", "попытка $step (${rung.note}) не прошла: ${t.message}")
                runCatching { XrayTunnel.stopHard() }
                softCoreTunRef?.let { runCatching { it.close() } }
                softCoreTunRef = null
                ensureCurrent(gen)
                runCatching { tun?.close() }
                tun = null
                // «Ядро живо, а трафик через узел не идёт» — это отказ ТРАНСПОРТА,
                // а не варианта TUN: остальные ступени отличаются только способом
                // чтения пакетов и дадут ровно тот же результат. В отчёте 1.6.10
                // на мёртвом узле так уходило по ~35 с на каждую из четырёх
                // ступеней — именно из этого складывались «20 минут подключения».
                // Прерываем перебор и сразу идём к вердикту (диагностика скажет,
                // что режут: адрес узла, TLS или подпись транспорта).
                if (isTrafficStall(t)) {
                    Diag.warn("vpn", "транспорт не везёт — остальные варианты TUN пропускаю")
                    break
                }
                delay(500)
            }
        }
        lastLadderIpv4Tried = ipv4Tried
        lastLadderAllStalled = tried > 0 && allStalled
        // Ни одна ступень не пропустила трафик. Прежде чем просто сказать «не
        // удалось», выясняем честную причину: есть ли интернет В ОБХОД VPN.
        // Разный ответ = разные действия (сменить транспорт против «сети нет»).
        val verdict = if (diagnose) diagnoseBlocking(link) else null
        throw IllegalStateException(
            (lastError?.message ?: "Не удалось поднять туннель") +
                (verdict?.let { ". $it" } ?: "")
        )
    }

    /**
     * Вердикт при полном провале: сравниваем то, что видит САМА сеть оператора —
     * обычный HTTPS и конкретно наш узел, — с тем, что выходит через туннель.
     *
     * Три разных ответа = три разных лечения (раньше все три сваливались в одно
     * «похоже на блокировку транспорта» и уводили не туда):
     *  - прямой HTTPS не проходит → интернета нет вовсе (нет покрытия, кончился
     *    трафик, captive-portal) → менять узлы и транспорты бессмысленно;
     *  - HTTPS проходит, а TCP до узла не открывается → оператор режет адрес/порт
     *    узла → поможет ДРУГОЙ узел, транспорт менять не нужно;
     *  - до узла всё открывается, а транспорт не везёт → режут подпись транспорта
     *    (Reality/DPI) → нужен узел с xhttp/ws+TLS.
     *
     * Сокеты обеих проверок уходят МИМО VPN через [bindDirect], поэтому честно
     * показывают сеть оператора, а не наш же туннель.
     */
    /**
     * Привязка сокета к СЕТИ ОПЕРАТОРА — для всех проб «напрямую, мимо VPN».
     *
     * Почему не один `protect()`. В отчёте 1.6.14 (realme, Android 16, 18:22)
     * проба «узел напрямую, мимо VPN» соединялась ИЗ АДРЕСА 10.8.0.2 — это адрес
     * нашего собственного TUN. То есть `protect()` на этой прошивке не сработал
     * (результат вызова никто не проверял), проба ушла в мёртвый туннель, где
     * Kill Switch режет всё, получила таймаут и приложение сделало вывод
     * «оператор режет адрес/порт узла». Вердикт был ложным: узел жив.
     *
     * `Network.bindSocket` привязывает сокет к конкретной физической сети на
     * уровне ОС — это и есть штатный способ VPN-приложению говорить с миром в
     * обход своего же туннеля. `protect()` оставляем второй линией, если
     * физической сети ОС ещё не объявила.
     */
    /**
     * UDP-версия [bindDirect]. Нужна DNS-резолверу API ([ResilientDns]): при
     * поднятом VPN его запросы иначе уходят в наш же туннель, имена не
     * разрешаются, и приложение теряет аккаунт и подписку на живой сети.
     */
    private fun bindDirectDatagram(socket: java.net.DatagramSocket): Boolean {
        val net = SystemVpn.physical(this)
        if (net != null && runCatching { net.bindSocket(socket) }.isSuccess) return true
        return runCatching { protect(socket) }.getOrDefault(false)
    }

    private fun bindDirect(socket: Socket): Boolean {
        val net = SystemVpn.physical(this)
        if (net != null && runCatching { net.bindSocket(socket) }.isSuccess) return true
        val protected = runCatching { protect(socket) }.getOrDefault(false)
        if (!protected) {
            // Сокет остался в нашей же маршрутизации: дальше он уйдёт в TUN, где
            // Kill Switch режет всё. Такую пробу нельзя считать «сеть оператора» —
            // счётчик ниже запрещает ставить по ней вердикт.
            directBindFails++
            Diag.warn(
                "vpn",
                "проба не смогла уйти мимо VPN (bind=false, protect=false) — её результат врёт"
            )
        }
        return protected
    }

    /**
     * fd-версия [bindDirect] для ядра Xray/OpenVPN.
     *
     * Go-ядро создаёт сокет само и отдаёт нам только номер fd. На realme/Android 16
     * `VpnService.protect(fd)` не всегда срабатывает: в отчёте 1.6.51 API-сокеты
     * уходили в собственный TUN (10.8.0.2) и падали, хотя billing открывался.
     * `Network.bindSocket(FileDescriptor)` привязывает fd к физической сети на
     * уровне ОС. PFD нужен только как обёртка: detachFd оставляет fd живым.
     */
    private fun bindDirectFd(fd: Int): Boolean {
        val net = SystemVpn.physical(this)
        if (net != null) {
            val pfd = runCatching { ParcelFileDescriptor.adoptFd(fd) }.getOrNull()
            if (pfd != null) {
                try {
                    if (runCatching { net.bindSocket(pfd.fileDescriptor) }.isSuccess) return true
                } finally {
                    runCatching { pfd.detachFd() }
                }
            }
        }
        return runCatching { protect(fd) }.getOrDefault(false)
    }

    /**
     * Резолв имени через сеть оператора.
     *
     * Обычный `InetAddress.getAllByName` при поднятом туннеле резолвит через DNS
     * туннеля: в отчёте 1.6.14 это стоило 12–36 с на одно имя и давало
     * «узел недоступен» на живом узле.
     */
    private fun resolveDirect(host: String): Array<InetAddress> {
        val net = SystemVpn.physical(this)
        if (net != null) {
            runCatching { net.getAllByName(host) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { return it }
        }
        return InetAddress.getAllByName(host)
    }

    /**
     * Деталь последней неудачной пробы узла — попадает в текст ошибки, если туннель
     * тоже не поднялся. Нужна, чтобы «не подключается» в отчёте было видно, врала
     * проба или узел действительно недоступен.
     */
    @Volatile
    private var lastProbeFailedDetail: String? = null

    /** Резолвер для OkHttp-проб «мимо VPN»: только IPv4, через сеть оператора. */
    private fun directDns(): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            resolveDirect(hostname).filterIsInstance<Inet4Address>()
                .ifEmpty { throw UnknownHostException("нет IPv4-адреса узла: $hostname") }
    }

    /**
     * Есть ли интернет ВООБЩЕ — мимо VPN, обычным TCP-коннектом до публичных адресов.
     *
     * Нужен предполётной проверке узла: «TCP до узла не открылся» само по себе не
     * говорит, режет ли оператор адрес узла или сети нет вовсе. Разница
     * принципиальна: в первом случае спасает другой узел, во втором перебор
     * узлов бессмыслен. Сокет уходит мимо VPN через [bindDirect].
     */
    private fun internetAliveDirect(): Boolean {
        for ((h, p) in listOf("1.1.1.1" to 443, "8.8.8.8" to 443, "77.88.8.8" to 443)) {
            val sock = Socket()
            try {
                bindDirect(sock)
                sock.connect(InetSocketAddress(h, p), 2_000)
                if (sock.isConnected) return true
            } catch (_: Throwable) {
                // пробуем следующий адрес
            } finally {
                runCatching { sock.close() }
            }
        }
        return false
    }

    private fun diagnoseBlocking(link: XrayTunnel.VlessLink): String? = try {
        // Счётчик «слепых» проб обнуляем: вердикт должен опираться ТОЛЬКО на
        // сокеты, реально ушедшие в сеть оператора.
        directBindFails = 0
        val direct = XrayTunnel.directProbe(::bindDirect, directDns())
        val node = XrayTunnel.nodeProbe(link, ::bindDirect, ::resolveDirect)
        Diag.info("diag", "узел напрямую, без VPN: ${node.detail}")
        if (node.tcpOk) lastNodeOkAt = System.currentTimeMillis()
        // Самое грубое доказательство живости сети: TCP до публичных адресов по IP.
        // Нужно, потому что HTTPS-проба может не пройти ЦЕЛИКОМ на живой сети
        // (отчёт 1.6.15: три таймаута по 4 с и TLS-алерт от captive.apple.com —
        // а алерт приходит уже после установленного TCP, то есть сеть была).
        val tcpAlive = if (direct.ok) true else XrayTunnel.tcpReachableDirect(::bindDirect)
        // Узел отвечал по TCP совсем недавно (предподключенческая проба)?
        val recent = lastNodeOkAt > 0 && System.currentTimeMillis() - lastNodeOkAt < 120_000
        val recentHint = if (!node.tcpOk && recent) {
            " (но ${(System.currentTimeMillis() - lastNodeOkAt) / 1000} с назад этот же узел отвечал " +
                "по TCP за ${lastNodeRttMs} мс — сеть нестабильна, узел не мёртв)"
        } else ""
        // Ни один прямой сокет не ушёл мимо туннеля (bind и protect отказали)?
        // Тогда любой вердикт был бы про наш собственный мёртвый TUN: в отчёте
        // 1.6.15 так появлялось «интернета нет вовсе» и «оператор режет адрес/порт
        // узла» на живой сети. Честнее не ставить вердикт вовсе.
        val blind = directBindFails > 0
        val verdict: String? = if (blind) {
            Diag.warn(
                "diag",
                "пробы «мимо VPN» не ушли мимо туннеля ($directBindFails) — вердикт не ставлю"
            )
            null
        } else when {
            // «Интернета нет вовсе» — только если не проходит даже голый TCP.
            !direct.ok && !node.tcpOk && !tcpAlive ->
                "прямой HTTPS не проходит НИ по одному контрольному адресу (${direct.detail}), TCP до " +
                    "публичных адресов напрямую тоже не открывается, и сам узел ${link.host}:${link.port} " +
                    "недоступен (${node.detail}) — интернета нет вовсе (нет покрытия, кончился трафик, " +
                    "captive-portal); менять узлы и транспорты бессмысленно"
            // Сеть жива на уровне TCP, но HTTPS не идёт: режут TLS/SNI или канал
            // просел так, что рукопожатие не укладывается в бюджет.
            !direct.ok && !node.tcpOk && tcpAlive ->
                "TCP до публичных адресов напрямую открывается — сеть ЕСТЬ, но обычный HTTPS не прошёл " +
                    "ни по одному контрольному адресу (${direct.detail}), и узел ${link.host}:${link.port} " +
                    "сейчас не открылся (${node.detail})$recentHint — это фильтрация HTTPS/SNI или сильная " +
                    "просадка канала, а не отсутствие интернета; повторите подключение или смените узел"
            !direct.ok ->
                "прямой HTTPS не прошёл ни по одному контрольному адресу (${direct.detail}), но сам узел " +
                    "${link.host}:${link.port} виден напрямую (${node.detail}) — сеть рабочая, режут обычный " +
                    "HTTPS к конкретным адресам; пробуем дальше, транспорт ещё не приговорён"
            !node.tcpOk ->
                "обычный HTTPS без VPN проходит (${direct.latencyMs} мс, выход ${direct.exitIp ?: "IP не узнали"}), " +
                    "но сам узел ${link.host}:${link.port} напрямую недоступен (${node.detail})$recentHint — " +
                    (if (recent) "сеть нестабильна, повторите попытку"
                    else "оператор режет адрес/порт узла; поможет ДРУГОЙ узел, транспорт менять не нужно")
            !node.tlsOk ->
                "обычный HTTPS и TCP до узла ${link.host}:${link.port} проходят, а TLS-рукопожатие рвётся " +
                    "(${node.detail}) — режут TLS/SNI до узла; нужен узел с другим SNI/портом либо " +
                    "транспорт xhttp/ws+TLS"
            else ->
                "обычный HTTPS и сам узел (${node.detail}) видны, а трафик через транспорт " +
                    "${link.network}/${link.security} не идёт — похоже на блокировку именно этого " +
                    "транспорта оператором; нужен узел с другим транспортом (xhttp/ws+TLS)"
        }
        if (verdict != null) Diag.warn("diag", "вердикт: $verdict")
        // Вердикт «сеть нестабильна / не поехало на этой сети» — повод в
        // следующей попытке пристегнуть туннель к ДРУГОЙ сети: то же самое видно,
        // когда на Wi-Fi узел не открывается, а LTE работает (отчёт 30.11 21:47).
        if (verdict != null && !direct.ok && !node.tcpOk) {
            markUplinkFailed(networkById(tunnelUplinkNetId))
        }
        verdict
    } catch (t: Throwable) {
        Diag.warn("diag", "диагностика не удалась: ${t.message}")
        null
    }

    /** Создаёт TUN, поднимает ядро и проверяет трафик. Успех = версия ядра. */
    private suspend fun establish(
        gen: Long,
        link: XrayTunnel.VlessLink,
        settings: AppSettings,
        rung: Rung
    ): String = withContext(Dispatchers.IO) {
        ensureCurrent(gen)
        val previous = tun
        val descriptor = buildTun(settings, rung)
            ?: throw IllegalStateException(
                "система отказала в создании VPN-интерфейса (3 попытки; проверьте разрешение VPN " +
                    "и отключите другое VPN-приложение)"
            )
        // Если за время establish() нас вытеснили — не отдаём чужому потоку
        // наполовину созданный интерфейс, а закрываем свой дескриптор.
        if (generation.get() != gen) {
            runCatching { descriptor.close() }
            throw SupersededException()
        }
        tun = descriptor
        // Старый дескриптор закрываем только сейчас, когда новый интерфейс уже
        // поднят: так при смене узла нет окна, когда VPN-интерфейса нет вовсе.
        if (previous != null && previous !== descriptor) runCatching { previous.close() }

        // forceIpv4 в режиме «сначала IPv4» (сотовая сеть или галка «Только IPv4»):
        // адрес узла резолвится только в IPv4
        // (XrayTunnel.buildConfig → sockopt.domainStrategy=UseIPv4).
        val core = XrayTunnel.start(link, descriptor.fd, DNS_SERVER, forceIpv4 = ipv4FirstMode) { fd ->
            bindDirectFd(fd)
        }
        // XrayTunnel.start — блокирующий вызов, отмена корутины его не прерывает.
        // Поэтому после старта ещё раз проверяем владение: если запрос устарел
        // (или сервис гасят), поднятое ядро обязано уйти, иначе туннель останется
        // жить после отключения.
        if (generation.get() != gen || !currentCoroutineContext().isActive) {
            Diag.info("core", "ядро поднято, но запрос устарел — гашу его")
            runCatching { XrayTunnel.stopHard() }
            throw SupersededException()
        }
        Diag.info("core", "$core запущен на TunFd=${descriptor.fd}")
        // Пин версии ядра клиента (план §7 п.6): узлы на Xray 26.9.30. «v1.260327.1» —
        // это версия ОБЁРТКИ libXray, а не ядра: устройство в этой строке пишет
        // «Xray 26.10.10» (ядро из libgojni.so, отдаётся через xrayVersion).
        // Если версия в логе ниже MIN_CORE_VERSION, значит в APK попал откатанный
        // libxray.jar и узлы могут отвечать «REALITY: processed invalid connection» —
        // это сразу видно в отчёте с телефона, не нужно гадать на узлах.
        val coreNum = Regex("""(\d+\.\d+(?:\.\d+)?)""").find(core)?.groupValues?.get(1)
        if (coreNum != null && compareVersions(coreNum, XrayTunnel.MIN_CORE_VERSION) < 0) {
            Diag.warn(
                "core",
                "ядро клиента $coreNum НИЖЕ проверенного минимума " +
                    "${XrayTunnel.MIN_CORE_VERSION} — возможны сбои Reality на узлах 26.9.30"
            )
        }

        // Главное: «поднялось» ≠ «работает». Гоняем контрольный запрос через узел.
        // Пулы сбрасываем: после смены узла keep-alive мог смотреть в старый
        // туннель и вернуть чужой IP (ложная «утечка» и лишний перезапуск).
        XrayTunnel.resetProbeClients()
        TunnelProbe.resetClients()
        var probe = XrayTunnel.probe()
        var tries = 1
        while (!probe.ok && tries < PROBE_TRIES) {
            delay(1200)
            ensureCurrent(gen)
            tries++
            probe = XrayTunnel.probe()
        }
        if (!probe.ok) {
            throw IllegalStateException("ядро поднялось, но трафик через узел не идёт: ${probe.detail}")
        }
        val socksExit = probe.exitIp
        probeExitIp = socksExit
        Diag.info("vpn", "контрольный запрос через ядро: ${probe.latencyMs} мс (вместе с TLS), ${probe.exitIp?.let { "внешний IP $it" } ?: "внешний IP не узнали (все источники IP недоступны)"}")

        // ВАЖНО: проба выше ходит по петле в SOCKS-порт ядра и о самом TUN не
        // знает ничего. Именно из-за этого на части прошивок приложение
        // показывало «ОНЛАЙН», хотя ни одно приложение не получало трафик
        // (блокирующий TUN там даёт мёртвый интерфейс, IPv6 уходит мимо, а
        // маршруты/раздельный туннель могли не примениться). Поэтому ступень
        // считается рабочей только если трафик прошёл ПО СИСТЕМНЫМ МАРШРУТАМ:
        // обычный HTTPS-запрос без SOCKS/protect, DNS тоже через туннель.
        //
        // Пробуем ДВАЖДЫ: в отчёте 1.6.15 одиночный таймаут контрольного адреса
        // отбрасывал рабочую ступень, и приложение уходило по всей лестнице вниз
        // (а потом в «транспорт не везёт»). Вторая попытка стоит ~1.5 с и снимает
        // этот класс ложных отказов: медленный ответ gstatic — не мёртвый TUN.
        TunnelProbe.resetClients()
        var tunProbe = TunnelProbe.throughTunnel(quick = true)
        if (!tunProbe.ok) {
            Diag.warn("vpn", "проба через TUN не прошла (${tunProbe.detail}) — повторяю")
            delay(700)
            ensureCurrent(gen)
            tunProbe = TunnelProbe.throughTunnel(quick = true)
        }
        if (!tunProbe.ok) {
            throw IllegalStateException(
                "ядро отвечает, но трафик через VPN-интерфейс не идёт: ${tunProbe.detail}" +
                    splitHint(settings)
            )
        }
        // Выход через TUN — самый достоверный: он идёт тем же путём, что трафик
        // приложений, поэтому его IP важнее ответа SOCKS-пробы. Но именно поэтому
        // расхождение TUN-выхода с выходом ядра — УТЕЧКА: приложения идут мимо
        // узла, а ядро работает. В отчёте 1.6.18 такого не ловили: код просто
        // перезаписывал выход адресом TUN и объявлял туннель проверенным
        // (узел 78.17.187.4, реальный выход 146.66.201.56 — оператор).
        var coreExit = socksExit
        var tunExit = tunProbe.exitIp
        if (coreExit != null && tunExit != null && tunExit != coreExit) {
            // Один повтор: сразу после переключения узла TUN/маршруты и пулы
            // проб могли ещё секунду смотреть в старый туннель. Это не утечка,
            // и раньше из-за такого ложного вердикта рабочий узел сбрасывался.
            Diag.warn("vpn", "выход TUN ($tunExit) не совпал с ядром ($coreExit) — перепроверяю")
            delay(900)
            ensureCurrent(gen)
            XrayTunnel.resetProbeClients()
            TunnelProbe.resetClients()
            val p2 = XrayTunnel.probe()
            val t2 = TunnelProbe.throughTunnel(quick = true)
            if (p2.ok && t2.ok && p2.exitIp != null && t2.exitIp != null && p2.exitIp == t2.exitIp) {
                coreExit = p2.exitIp
                tunProbe = t2
                tunExit = t2.exitIp
                Diag.info("vpn", "после перепроверки выход совпал: $tunExit")
            }
        }
        if (coreExit != null && tunExit != null && tunExit != coreExit) {
            leakDetected = true
            tunLeakIp = tunExit
            Diag.warn(
                "vpn",
                "УТЕЧКА: приложения выходят через $tunExit, а ядро — через $coreExit " +
                    "(узел $coreExit) — трафик идёт мимо туннеля"
            )
        } else if (tunExit != null) {
            probeExitIp = tunExit
        }
        Diag.info(
            "vpn",
            "контрольный запрос через TUN: ${tunProbe.latencyMs} мс (вместе с TLS), " +
                (tunProbe.exitIp?.let { "внешний IP $it" } ?: "внешний IP не узнали")
        )
        core
    }

    /**
     * Подсказка к ошибке, если включён раздельный туннель: в режиме «только
     * выбранные» трафик чужих приложений в туннель не попадает по определению,
     * и без явного текста это выглядит как поломка.
     */
    private fun splitHint(settings: AppSettings): String =
        if (settings.splitTunnelEnabled && settings.selectedApps.isNotEmpty()) {
            // Считаем так же, как в applyAppFilter: пользовательские приложения
            // + само JB VPN (оно добавляется принудительно, иначе контрольная
            // проба уходила бы мимо VPN). Раньше здесь было «выбрано 9», а в
            // журнале рядом — «приложений 10 (включая само JB VPN)».
            val total = settings.selectedApps.size + 1
            " (включён раздельный туннель: внутри VPN только $total прил. — " +
                "${settings.selectedApps.size} выбранных + сам JB VPN; " +
                "проверьте, что нужное приложение отмечено)"
        } else ""

    /** TUN-интерфейс для ядра Xray: fd уходит в конфиг, маршруты — здесь. */
    private fun buildTun(settings: AppSettings, rung: Rung): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("JB VPN")
            .setMtu(TUN_MTU)
            .addAddress(TUN_ADDRESS, 32)
            .addAddress(TUN_GATEWAY, 32)
            // Три резолвера: если оператор или узел режет один, остаются другие.
            // Единственный DNS — это единая точка отказа: при его блокировке
            // перестаёт резолвиться ВСЁ, хотя туннель технически жив (ровно так
            // выглядит «поработало пять минут и перестало»: истекает кэш DNS).
            .addDnsServer("1.1.1.1")
            .addDnsServer("8.8.8.8")
            .addDnsServer("77.88.8.8")
            .setBlocking(rung.blocking)

        // Перехватываем IPv6 целиком: иначе на мобильных сетях с приоритетом IPv6
        // часть приложений уходит мимо туннеля и «интернета нет» при статусе «Подключено».
        if (rung.ipv6) {
            runCatching { builder.addAddress(TUN_ADDRESS_V6, 128) }
            runCatching { builder.addRoute("::", 0) }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)

        applyAppFilter(builder, settings)
        applyRoutes(builder, settings)
        return establishTunWithRetry("Xray", builder)
    }

    /**
     * `Builder.establish()` иногда возвращает null на долю секунды (система ещё
     * закрывает прежний VPN/интерфейс или подтверждает разрешение). В отчёте
     * 23.12 23:27:23 пять быстрых попыток подряд получили null, приложение
     * успело объявить отказ и уйти на другой транспорт, а через 2 с тот же
     * TUN поднялся с первого раза. Повторяем до 3 раз с паузой 350/700 мс и
     * отдельно проверяем, не отозвано ли разрешение VpnService.prepare().
     */
    private fun establishTunWithRetry(label: String, builder: Builder): ParcelFileDescriptor? {
        for (attempt in 1..3) {
            try {
                builder.establish()?.let { fd ->
                    if (attempt > 1) Diag.info("tun", "$label: TUN поднят с попытки $attempt/3")
                    return fd
                }
            } catch (t: Throwable) {
                Diag.error("tun", "$label: establish() упал (попытка $attempt/3)", t)
            }
            val consent = runCatching { VpnService.prepare(this) }.getOrNull()
            Diag.warn(
                "tun",
                "$label: establish() вернул null (попытка $attempt/3)" +
                    if (consent != null) {
                        " — системе не выдано разрешение VPN (откройте JB VPN и нажмите «Подключиться»)"
                    } else {
                        " — повторяю"
                    }
            )
            if (attempt < 3) android.os.SystemClock.sleep(350L * attempt)
        }
        return null
    }

    /** Split tunneling / RU-приложения. */
    private fun applyAppFilter(builder: Builder, settings: AppSettings) {
        if (settings.splitTunnelEnabled) {
            if (settings.selectedApps.isEmpty()) return
            val allowed = settings.selectedApps.toMutableSet()
            // Себя добавляем ОБЯЗАТЕЛЬНО: контрольная проба живости идёт из этого
            // же процесса по системным маршрутам. Без этого проверка «трафик
            // идёт» уходила бы мимо VPN (в сеть оператора) и подтверждала
            // мёртвый туннель — ровно тот ложный «ОНЛАЙН», из-за которого
            // люди видели «подключено, а интернета нет».
            allowed += packageName
            for (pkg in allowed) {
                runCatching { builder.addAllowedApplication(pkg) }
            }
            Diag.info("tun", "раздельный туннель: приложений ${allowed.size} (включая само JB VPN)")
            // одновременно с «только выбранные» российские приложения исключаем
            if (settings.openRuApps) {
                for (pkg in RuApps.packages) runCatching { builder.addDisallowedApplication(pkg) }
            }
        } else if (settings.openRuApps) {
            for (pkg in RuApps.packages) runCatching { builder.addDisallowedApplication(pkg) }
        }
    }

    /** Маршруты: всё через VPN либо всё, кроме российских подсетей. */
    private fun applyRoutes(builder: Builder, settings: AppSettings) {
        if (settings.openRuApps) {
            NetUtils.excludeFromDefault(RuSubnets.cidrs).forEach { c ->
                runCatching { builder.addRoute(cidrIp(c), c.prefix) }
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }
    }

    private fun cidrIp(c: NetUtils.Cidr): String =
        "${(c.network shr 24) and 0xFF}.${(c.network shr 16) and 0xFF}." +
                "${(c.network shr 8) and 0xFF}.${c.network and 0xFF}"

    /* ------------------------------------------------------------------ */
    /*  Статистика ядра (metrics /debug/vars)                              */
    /* ------------------------------------------------------------------ */

    /**
     * TUN читает ядро, а не приложение: счётчики берём с локального
     * metrics-эндпоинта Xray (`/debug/vars`), формат stats.outbound.proxy.
     *
     * Важно: эндпоинт поднимается вместе с ядром и может быть недоступен первые
     * секунды — поэтому опрашиваем в цикле, с короткими таймаутами, и пишем в
     * диагностику ОДИН раз на событие (а не каждую секунду), чтобы отчёт с телефона
     * сразу показывал, работает ли metrics вообще.
     */
    /** ANDROID_ID — тот же отпечаток, что уходит в /device/auto. */
    private fun deviceFingerprint(): String = runCatching {
        android.provider.Settings.Secure.getString(
            contentResolver, android.provider.Settings.Secure.ANDROID_ID
        )
    }.getOrNull().orEmpty()

    private fun sessionBusyMessage() =
        "Достигнут лимит устройств или сессия этого устройства не подтверждена. " +
            "Освободите слот в кабинете или отключите VPN на другом устройстве."

    /**
     * Занять ключ под это приложение и держать lease, пока туннель жив.
     * В режиме логирования сервер отвечает busy=true и не блокирует; при
     * включённой блокировке (session_busy) туннель останавливается с понятной ошибкой.
     */
    private fun startSession(gen: Long, host: String, protocol: String, settings: AppSettings?) {
        sessionJob?.cancel()
        val fp = deviceFingerprint()
        if (fp.isBlank()) return
        sessionJob = scope.launch {
            try {
                val r = ServiceLocator.api.sessionClaim(fp, fp, "jbvpn", host, protocol)
                if (r.optBoolean("busy") && r.optBoolean("enforce")) {
                    val msg = sessionBusyMessage()
                    Diag.warn("session", msg)
                    fail(gen, msg, settings, retry = false)
                    return@launch
                }
                if (r.optBoolean("busy")) {
                    Diag.warn("session", "ключ уже активен (режим логирования): $host")
                } else {
                    Diag.info("session", "сессия закреплена: $host · $protocol")
                }
            } catch (e: ApiException) {
                if (e.code == "session_busy") {
                    val msg = sessionBusyMessage()
                    Diag.warn("session", msg)
                    fail(gen, msg, settings, retry = false)
                    return@launch
                }
                Diag.warn("session", "claim: ${e.code}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.warn("session", "claim: ${e.javaClass.simpleName}: ${e.message}")
            }
            while (isActive) {
                delay(15_000)
                if (generation.get() != gen) return@launch
                if (VpnState.state.value.status != ConnStatus.CONNECTED) return@launch
                try {
                    val h = ServiceLocator.api.sessionHeartbeat(fp, fp, "jbvpn", host, protocol)
                    if (h.optBoolean("busy") && h.optBoolean("enforce")) {
                        val msg = sessionBusyMessage()
                        Diag.warn("session", msg)
                        fail(gen, msg, settings, retry = false)
                        return@launch
                    }
                } catch (e: ApiException) {
                    if (e.code == "session_busy") {
                        val msg = sessionBusyMessage()
                        Diag.warn("session", msg)
                        fail(gen, msg, settings, retry = false)
                        return@launch
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Сеть управления недоступна — туннель не трогаем.
                }
            }
        }
    }

    private fun stopSession() {
        sessionJob?.cancel()
        sessionJob = null
        val fp = deviceFingerprint()
        if (fp.isBlank()) return
        scope.launch {
            runCatching { ServiceLocator.api.sessionRelease(fp, fp, "jbvpn") }
        }
    }

    private fun startStatsLoop(gen: Long) {
        statsJob?.cancel()
        statsJob = scope.launch {
            // Короткие таймауты: залипший сокет не должен тормозить весь цикл замеров.
            val http = OkHttpClient.Builder()
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .callTimeout(3, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
            val url = "http://127.0.0.1:${XrayTunnel.METRICS_PORT}/debug/vars"
            // У OpenVPN своего HTTP-endpoint нет: счётчики берём прямо у ядра.
            val openVpn = lastProtocol == PROTOCOL_OPENVPN
            val startedAt = System.currentTimeMillis()
            var lastUp = 0L
            var lastDown = 0L
            var lastAt = startedAt
            var fails = 0
            var warned = false
            var sawTraffic = false
            while (isActive) {
                delay(1000)
                // Туннель сменился/погашен — цикл статистики устаревшего поколения
                // обязан завершиться, иначе он перезапишет статус нового соединения.
                if (generation.get() != gen) return@launch
                // Обе ветви дают ОДИН тип — счётчики трафика: у Xray их разбирает
                // parseCounters из ответа metrics, у OpenVPN отдаёт само ядро.
                val attempt: Result<XrayTunnel.Counters> = if (openVpn) {
                    runCatching {
                        OpenVpn3Core.transportStats()
                            ?.let { XrayTunnel.Counters(up = it.first, down = it.second) }
                            ?: throw IllegalStateException("ядро OpenVPN не отдаёт статистику")
                    }
                } else {
                    runCatching {
                        val raw = http.newCall(Request.Builder().url(url).build())
                            .execute().use { r ->
                                if (r.code != 200) throw IllegalStateException("HTTP ${r.code}")
                                r.body?.string()?.takeIf { it.contains("\"memstats\"") }
                                    ?: throw IllegalStateException("пустой ответ metrics")
                            }
                        XrayTunnel.parseCounters(raw)
                    }
                }

                val now = System.currentTimeMillis()
                val counters = attempt.getOrNull()
                if (counters != null) {
                    if (warned) {
                        Diag.info("core", "счётчики трафика снова читаются")
                        warned = false
                    }
                    fails = 0
                    val c = counters
                    if (!sawTraffic && c.up + c.down > 0) {
                        sawTraffic = true
                        Diag.info("core", "счётчики трафика пошли: $c")
                    }
                    // Рост больше 4 КБ считаем реальным трафиком. Мелкий шум
                    // (сама проба, служебные пакеты) не должен выглядеть как
                    // «канал жив», иначе мёртвый туннель продержится зелёным.
                    if ((c.up - lastUp) + (c.down - lastDown) > 4_096) {
                        lastGrowthAt = now
                    }
                    val dt = (now - lastAt).coerceAtLeast(1)
                    val upRate = ((c.up - lastUp) * 1000 / dt).coerceAtLeast(0)
                    val downRate = ((c.down - lastDown) * 1000 / dt).coerceAtLeast(0)
                    lastUp = c.up
                    lastDown = c.down
                    lastAt = now
                    VpnState.update {
                        it.copy(
                            upBytesPerSec = upRate,
                            downBytesPerSec = downRate,
                            totalUp = c.up,
                            totalDown = c.down,
                            statsOk = true,
                            statsError = null,
                            durationSec = (now - startedAt) / 1000,
                            downHistory = (it.downHistory + downRate).takeLast(HISTORY_SIZE),
                            upHistory = (it.upHistory + upRate).takeLast(HISTORY_SIZE)
                        )
                    }
                    updateNotification()
                } else {
                    fails++
                    val why = attempt.exceptionOrNull()?.message ?: "нет данных"
                    // Первые 3 секунды молчим: ядро ещё поднимает metrics-сервер.
                    if (!warned && fails >= 5) {
                        warned = true
                        Diag.warn(
                            "core",
                            (if (openVpn) "счётчики OpenVPN недоступны: "
                            else "metrics /debug/vars недоступен: ") + why
                        )
                    }
                    VpnState.update {
                        it.copy(
                            durationSec = (now - startedAt) / 1000,
                            // Причину показываем сразу после 5-й неудачи и держим,
                            // пока счётчики снова не пойдут: на главном вместо
                            // вечных «…» появится «н/д» и короткое объяснение.
                            statsOk = if (fails >= 5) false else it.statsOk,
                            statsError = if (fails >= 5) why else it.statsError
                        )
                    }
                }
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Watchdog: живой трафик и автопереподключение                       */
    /* ------------------------------------------------------------------ */

    /**
     * Раз в минуту проверяем, что через узел по-прежнему ходит трафик.
     * Два провала подряд → полный перезапуск туннеля. Это закрывает
     * «залипшие» сессии, когда сеть сменилась, а соединение уже мертво.
     */
    /**
     * Проверка живости туннеля. Раньше здесь было «два провала пробы подряд →
     * перезапуск», и это давало два дефекта:
     *  1) ложный «ОНЛАЙН» — статус оставался зелёным, даже когда проба уже не
     *     проходила (флаг verified никто не снимал);
     *  2) лишние перезапуски на спящем экране, когда телефон просто не отдавал
     *     ответ на контрольный запрос, — сессия рвалась каждые пару минут.
     *
     * Теперь: провал пробы сразу снимает «проверено» (UI честно показывает
     * «НЕ ПРОВЕРЕН»), а перезапуск происходит только если канал действительно
     * мёртв — ядро упало, либо проба не проходит И счётчики трафика не растут.
     */
    private fun startWatchdog(gen: Long) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            var fails = 0
            var softRetries = 0
            var tunFails = 0
            var prevDown = -1L
            var prevUp = -1L
            var lastTunCheckAt = 0L
            delay(WATCHDOG_FIRST_MS)
            while (isActive) {
                if (generation.get() != gen) return@launch
                val st = VpnState.state.value
                if (st.status != ConnStatus.CONNECTED) return@launch
                // Идёт новое подключение — не мешаем ему и НЕ трогаем общее ядро:
                // иначе watchdog гасит сессию, которую поднимает текущий запрос.
                if (connectJob?.isActive == true) {
                    delay(WATCHDOG_MS)
                    continue
                }

                // Ядро могло умереть само (OOM, сбой libgojni) — проба этого не
                // переживёт, а статус останется «подключено». Это самый частый
                // сценарий «через несколько минут VPN пропал, а приложение врёт».
                val coreExpected = lastProtocol != PROTOCOL_OPENVPN
                if (coreExpected && !XrayTunnel.isRunning) {
                    Diag.warn("vpn", "watchdog: ядро Xray не запущено — поднимаю заново")
                    reconnect()
                    return@launch
                }

                val now = System.currentTimeMillis()
                // Рост счётчиков с прошлого круга: если через туннель только что
                // шёл трафик, проба не нужна вовсе — это и разгружает батарею,
                // и убирает ложные «обрыв» от медленных контрольных адресов.
                //
                // Порог поднят с 4 КБ до 64 КБ: счётчики ядра включают и трафик
                // самой пробы (TLS-рукопожатия к трём контрольным адресам — это
                // 10–20 КБ). Из-за этого провал TUN «сбрасывался» ростом от
                // собственной проверки, счётчик снова шёл с 1/3, и сторож крутил
                // 1/3 → 2/3 → 1/3 вместо вердикта.
                val grew = prevDown >= 0 &&
                    (st.totalDown - prevDown > 65_536 || st.totalUp - prevUp > 16_384)
                prevDown = st.totalDown
                prevUp = st.totalUp
                val idleMs = if (lastGrowthAt > 0) now - lastGrowthAt else 0L
                // После смены сети счётчики могут расти от ретрансмиссий в мёртвый
                // канал: приложение считает «трафик идёт» и пропускает проверку.
                // В отчёте 1.6.50 именно так канал умер в 05:13:18, а watchdog
                // заметил только в 05:14:46. 3 минуты после смены сети проверяем
                // реальный трафик, даже если счётчики формально выросли.
                val sinceSwitch = System.currentTimeMillis() - lastNetChangeAt
                val recentlySwitched = lastNetChangeAt > 0L && sinceSwitch < NET_SWITCH_GRACE_MS

                if (grew && !recentlySwitched) {
                    if (fails > 0) Diag.info("core", "трафик идёт — туннель живой")
                    fails = 0
                    softRetries = 0
                    tunFails = 0
                    VpnState.update {
                        it.copy(verified = true, probeFails = 0, lastProbeAt = now)
                    }
                    delay(WATCHDOG_MS)
                    continue
                }

                // Трафик тихий — проверяем короткой пробой ЧЕРЕЗ ядро (SOCKS),
                // поэтому раздельный туннель результата не искажает.
                val pOk: Boolean
                val pDetail: String
                if (coreExpected) {
                    val q = XrayTunnel.quickProbe()
                    pOk = q.ok; pDetail = q.detail
                } else {
                    val q = TunnelProbe.throughTunnel()
                    pOk = q.ok; pDetail = q.detail
                }
                if (pOk) {
                    // Ядро живо — но это ещё не значит, что живо ВСЁ. Если
                    // счётчики давно не растут, проверяем тем же путём, что и
                    // приложения: обычный запрос по системным маршрутам.
                    // Мёртвый TUN (blocking на части прошивок, сбитый split,
                    // утёкший IPv6) иначе остаётся зелёным навсегда: SOCKS-проба
                    // ходит по петле внутри ядра и о TUN не знает.
                    // Пока TUN под подозрением, проверяем его каждые WATCHDOG_MS
                    // (20 с), а не раз в минуту: иначе TUN_FAILS_MAX (3) — это
                    // три минуты мёртвого канала. В журнале с телефона пересборка
                    // заняла 4.5 минуты (21:25:31 → 21:30:09), и всё это время
                    // у пользователя «не работал интернет».
                    val tunEvery = if (tunFails > 0) WATCHDOG_MS else TUN_CHECK_EVERY_MS
                    val tunDue = coreExpected &&
                        idleMs >= TUN_IDLE_CHECK_MS &&
                        now - lastTunCheckAt >= tunEvery
                    if (tunDue) {
                        lastTunCheckAt = now
                        // Внешний IP сторожу не нужен (withExitIp=false): это был
                        // лишний HTTPS-запрос к ifconfig.me ВНУТРИ каждой проверки,
                        // и его время попадало в «трафик через TUN есть (3976 мс)».
                        var tun = TunnelProbe.throughTunnel(quick = true, withExitIp = false)
                        if (!tun.ok) {
                            // Второй заход после короткой паузы: на соте первый
                            // TLS-запрос часто упирается в RST/таймаут, а следом
                            // проходит. Раньше такой провал сразу шёл в счётчик.
                            delay(900)
                            tun = TunnelProbe.throughTunnel(quick = true, withExitIp = false)
                        }
                        if (!tun.ok) {
                            // ОДНА неудачная проба через TUN — ещё не повод рвать
                            // сессию. В отчёте с телефона (1.6.15) сторож пересобирал
                            // живой туннель по одиночному таймауту контрольного
                            // адреса: 01:42, 01:49, 02:09 — каждый раз заново, а
                            // трафик приложений в это время шёл. Требуем две неудачи
                            // подряд и тишину в счётчиках: тогда это точно мёртвый TUN,
                            // а не медленный ответ gstatic.
                            tunFails++
                            Diag.warn(
                                "vpn",
                                "watchdog: проба через TUN не прошла ($tunFails/$TUN_FAILS_MAX), " +
                                    "тишина ${idleMs / 1000} с (${tun.detail})"
                            )
                            if (tunFails >= TUN_FAILS_MAX) {
                                Diag.warn(
                                    "vpn",
                                    "watchdog: TUN не пропускает трафик — пересобираю туннель другим вариантом"
                                )
                                VpnState.update { it.copy(verified = false) }
                                reconnect()
                                return@launch
                            }
                            // Не сбрасываем «проверено» до подтверждения: SOCKS-проба
                            // проходит, трафик, возможно, просто тихий.
                            delay(WATCHDOG_MS)
                            continue
                        }
                        tunFails = 0
                        Diag.info("vpn", "watchdog: трафик через TUN есть (${tun.latencyMs} мс)")
                    }
                    if (fails > 0) Diag.info("core", "проба снова проходит — туннель живой")
                    fails = 0
                    softRetries = 0
                    VpnState.update {
                        it.copy(
                            verified = true,
                            probeFails = 0,
                            lastProbeAt = now,
                            // Время контрольного HTTPS-запроса вместе с TLS — не
                            // пинг. Если TCP-RTT не измерен, сохраняем последнее
                            // честное значение (0 — «ещё не мерили»).
                            lastPingMs = lastNodeRttMs.takeIf { it > 0 } ?: it.lastPingMs
                        )
                    }
                    delay(WATCHDOG_MS)
                    continue
                }

                fails++
                Diag.warn(
                    "core",
                    "watchdog: проба не прошла ($fails), тишина ${idleMs / 1000} с $pDetail"
                )
                // Сразу снимаем «проверено»: лучше «НЕ ПРОВЕРЕН», чем зелёный
                // ОНЛАЙН на мёртвом туннеле.
                VpnState.update { it.copy(verified = false, probeFails = fails, lastProbeAt = now) }

                // Проба может врать (оператор режет конкретный контрольный адрес),
                // поэтому вердикт «канал мёртв» ставим только когда молчат И проба,
                // И счётчики. После свежей смены сети порог ниже: в отчёте 1.6.50
                // канал умер через 3 с после удачной проверки, а обычные 3×20 с +
                // 2 минуты тишины оставляли человека без связи почти на 3 минуты.
                val failsNeeded = if (recentlySwitched) 2 else WATCHDOG_FAILS
                val idleNeeded = if (recentlySwitched) NET_SWITCH_IDLE_MS else DEAD_IDLE_MS
                if (fails >= failsNeeded && idleMs >= idleNeeded) {
                    if (softRetries < SOFT_RETRIES_MAX) {
                        // Мягкое восстановление: переподнимаем ТОЛЬКО ядро, TUN
                        // остаётся поднятым (Kill Switch не даёт утечки), пауза —
                        // секунды, а не 30–600 с, как при полном stopSelf + heal.
                        softRetries++
                        Diag.warn(
                            "vpn",
                            "watchdog: канал мёртв — мягкое переподключение " +
                                "$softRetries/$SOFT_RETRIES_MAX (смена транспорта — следом)"
                        )
                        // Со второй попытки меняем транспорт. И В ОБЕ СТОРОНЫ:
                        // Reality → WS+TLS, когда режут подпись Reality, и
                        // WS+TLS → Reality, когда режут/тормозят TLS-фасад.
                        // Раньше дорога была только в одну сторону (WS → Reality
                        // не возвращалась), и в отчёте 1.6.15 приложение до конца
                        // лога долбило WS-релей с «Read timed out», хотя TCP до
                        // узла в это же время открывался.
                        if (softRetries >= 2) {
                            val snap = ServiceLocator.prefs.snapshot()
                            val next = nextFallbackTransport(lastProtocol, snap)
                            if (next != null) {
                                val (proto, link) = next
                                Diag.warn(
                                    "vpn",
                                    "watchdog: транспорт ${lastProtocol} не ожил — " +
                                        "переключаюсь на $proto"
                                )
                                lastProtocol = proto
                                when (proto) {
                                    PROTOCOL_VLESS_WS -> lastVlessWs = link
                                    PROTOCOL_HYSTERIA -> lastHysteriaUrl = link
                                    PROTOCOL_VLESS -> lastVlessReality = link
                                }
                                lastIntent = (lastIntent ?: Intent(this@JbVpnService, JbVpnService::class.java))
                                    .putExtra(EXTRA_VLESS, link)
                                    .putExtra(EXTRA_PROTOCOL, proto)
                                when (proto) {
                                    PROTOCOL_VLESS_WS ->
                                        lastIntent = lastIntent?.putExtra(EXTRA_VLESS_WS, link)
                                    PROTOCOL_HYSTERIA ->
                                        lastIntent = lastIntent?.putExtra(EXTRA_HYSTERIA, link)
                                    PROTOCOL_VLESS ->
                                        lastIntent = lastIntent?.putExtra(EXTRA_VLESS_REALITY, link)
                                }
                                // Новая попытка с чистым счётчиком: иначе следующий
                                // же провал сразу пойдёт по ветке «исчерпаны».
                                softRetries = 0
                            }
                        }
                        reconnect()
                        return@launch
                    }
                    // Три мягких попытки не помогли — отдаём наружу: служба
                    // остановится, сторож поднимет её с паузой по счётчику.
                    Diag.warn("vpn", "watchdog: мягкие попытки исчерпаны ($softRetries)")
                    val snap = runCatching { ServiceLocator.prefs.snapshot() }.getOrNull()
                    fail(
                        gen,
                        "watchdog: туннель не отвечает и трафика нет ${idleMs / 1000} с " +
                            "($pDetail)",
                        snap
                    )
                    return@launch
                }
                delay(WATCHDOG_MS)
            }
        }
    }

    /**
     * Следующий транспорт того же узла для фонового восстановления.
     * На Wi-Fi цикл: Reality → Hysteria 2 → WS+TLS → Reality. На сотовой сети
     * приоритет всегда WS+TLS (обычный HTTPS/443), затем Reality, затем
     * Hysteria 2: UDP 8443 у операторов часто заблокирован. Используются только
     * реально сохранённые ссылки (intent/prefs).
     */
    private fun nextFallbackTransport(current: String?, snap: AppSettings): Pair<String, String?>? {
        fun linkFor(proto: String): String? = when (proto) {
            PROTOCOL_VLESS -> lastVlessReality
                ?: snap.resumeVless?.takeIf { it.contains("security=reality") }
            PROTOCOL_HYSTERIA -> snap.resumeHysteria ?: lastHysteriaUrl
            PROTOCOL_VLESS_WS -> snap.resumeVlessWs ?: snap.resumeVlessWsAlt
                ?: lastVlessWs ?: lastVlessWsAlt
            else -> null
        }?.takeIf { it.isNotBlank() }

        if (SystemVpn.isCellular(this)) {
            for (proto in listOf(PROTOCOL_VLESS_WS, PROTOCOL_VLESS, PROTOCOL_HYSTERIA)) {
                if (proto == current) continue
                linkFor(proto)?.let { return proto to it }
            }
            return null
        }
        val order = listOf(PROTOCOL_VLESS, PROTOCOL_HYSTERIA, PROTOCOL_VLESS_WS)
        val start = if (current == null) -1 else order.indexOf(current)
        for (step in 1..order.size) {
            val proto = order[(start + step + order.size) % order.size]
            if (proto == current) continue
            linkFor(proto)?.let { return proto to it }
        }
        return null
    }

    /** Переподключение по последней заявке (используется watchdog'ом). */
    private fun reconnect() {
        val host = lastHost ?: return
        val intent = lastIntent ?: Intent(this, JbVpnService::class.java).setAction(ACTION_CONNECT)
        // Выход узла обязан пережить пересборку intent: watchdog не должен
        // «забывать», с чем сверять внешний IP.
        lastExitIp?.let { if (intent.getStringExtra(EXTRA_EXIT_IP).isNullOrBlank()) intent.putExtra(EXTRA_EXIT_IP, it) }
        VpnState.update { it.copy(reconnects = it.reconnects + 1) }
        HealScheduler.schedule(this)
        requestConnect(intent, host, lastPort, lastTitle, lastCountry, userInitiated = false)
    }

    /* ------------------------------------------------------------------ */
    /*  Самовосстановление после выгрузки процесса                         */
    /* ------------------------------------------------------------------ */

    /**
     * Вызывается сторожевым будильником ([HealScheduler]) и после «свайпа» из
     * недавних. Если туннель должен быть поднят, а его нет (система выгрузила
     * процесс, ядро упало, службу остановили) — поднимаем заново по сохранённой
     * заявке из настроек: адрес узла и vless-ссылка уже лежат в DataStore.
     */
    private fun heal() {
        scope.launch {
            // Будильник и «свайп» из недавних приходят почти одновременно (отчёт
            // 1.6.18: 09:38:45.407 и 09:38:47.721): два heal() поднимали туннель
            // дважды, и второй запрос вытеснял первый посреди establish().
            if (!healInFlight.compareAndSet(false, true)) {
                Diag.info("vpn", "самовосстановление уже идёт — повтор пропущен")
                return@launch
            }
            try {
            val s = try {
                ServiceLocator.prefs.snapshot()
            } catch (t: Throwable) {
                Diag.warn("vpn", "самовосстановление: настройки недоступны: ${t.message}")
                return@launch
            }
            if (!s.keepAlive || !s.wantConnected) {
                Diag.info("vpn", "самовосстановление выключено — будильник снят")
                HealScheduler.cancel(this@JbVpnService)
                return@launch
            }
            val st = VpnState.state.value
            // Подключение уже идёт своим ходом — вмешиваться нельзя. Раньше heal()
            // не смотрел на CONNECTING и мог вытеснить живой запрос: в отчёте
            // 1.6.18 второй «поднимаю туннель заново» пришёл через 2 с после
            // первого, а затем прилетело «поколение 1 отменено».
            if (st.status == ConnStatus.CONNECTING) {
                Diag.info("vpn", "самовосстановление: подключение уже идёт — не вмешиваюсь")
                HealScheduler.schedule(this@JbVpnService)
                return@launch
            }
            val coreDead = lastProtocol != PROTOCOL_OPENVPN && !XrayTunnel.isRunning
            if (st.status == ConnStatus.CONNECTED && st.verified && !coreDead) {
                Diag.info("vpn", "самовосстановление: туннель жив, будильник продлён")
                HealScheduler.schedule(this@JbVpnService)
                return@launch
            }
            val host = lastHost ?: s.resumeHost
            if (host.isNullOrBlank()) {
                Diag.warn("vpn", "самовосстановление: нет сохранённого узла")
                HealScheduler.schedule(this@JbVpnService)
                return@launch
            }
            val title = lastTitle ?: s.resumeTitle
            val country = lastCountry ?: s.resumeCountry
            var protocol = lastProtocol.takeIf { it.isNotBlank() } ?: s.resumeProtocol
            val port = lastPort.takeIf { it > 0 } ?: s.resumePort
            var link = lastIntent?.getStringExtra(EXTRA_VLESS) ?: s.resumeVless

            // Переключение транспорта без участия UI. Счётчик неудач уже вырос
            // (в fail() или при выгрузке процесса): после 2 попыток подряд
            // меняем транспорт по цепочке Reality → Hysteria 2 → WS+TLS.
            val streak = HealState.streak(this@JbVpnService)
            val wsLink = s.resumeVlessWs ?: lastVlessWs
            val hyLink = s.resumeHysteria ?: lastHysteriaUrl
            val realityLink = lastVlessReality
                ?: s.resumeVless?.takeIf { it.contains("security=reality") }
            if (streak >= 2) {
                val next = nextFallbackTransport(protocol, s)
                    ?.takeIf { it.first != protocol && it.second != link }
                if (next != null) {
                    Diag.warn(
                        "vpn",
                        "самовосстановление: транспорт $protocol не поднимается ($streak попыток) — " +
                            "перехожу на ${next.first}"
                    )
                    protocol = next.first
                    link = next.second
                    when (protocol) {
                        PROTOCOL_HYSTERIA -> lastHysteriaUrl = link
                        PROTOCOL_VLESS -> lastVlessReality = link
                        PROTOCOL_VLESS_WS -> lastVlessWs = link
                    }
                }
            }

            Diag.warn("vpn", "самовосстановление: поднимаю туннель заново ($host:$port, $protocol)")
            val intent = Intent(this@JbVpnService, JbVpnService::class.java)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_COUNTRY, country)
                .putExtra(EXTRA_PROTOCOL, protocol)
            (lastExitIp ?: s.resumeExit)?.let { intent.putExtra(EXTRA_EXIT_IP, it) }
            link?.let { intent.putExtra(EXTRA_VLESS, it) }
            wsLink?.let { intent.putExtra(EXTRA_VLESS_WS, it) }
            (s.resumeVlessWsAlt ?: lastVlessWsAlt)?.takeIf { it.isNotBlank() }
                ?.let { intent.putExtra(EXTRA_VLESS_WS_ALT, it) }
            hyLink?.takeIf { it.isNotBlank() }
                ?.let { intent.putExtra(EXTRA_HYSTERIA, it) }
            realityLink?.takeIf { it.isNotBlank() }
                ?.let { intent.putExtra(EXTRA_VLESS_REALITY, it) }
            startForegroundCompat(getString(R.string.notif_connecting))
            requestConnect(intent, host, port, title, country, userInitiated = false)
            } finally {
                healInFlight.set(false)
            }
        }
    }

    /**
     * Пользователь «смахнул» приложение из недавних. Служба с START_STICKY обычно
     * живёт дальше, но на части прошивок её добивают — ставим будильник, который
     * вернёт туннель через 10 минут, если он всё-таки пропал.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Diag.info("vpn", "приложение убрано из недавних — туннель оставляю, ставлю сторож")
        // Сначала быстрая проверка (30 с): часть прошивок добивает службу сразу
        // после свайпа. Затем обычный heartbeat раз в 10 минут.
        runCatching { HealScheduler.scheduleIn(this, 30_000L) }
        super.onTaskRemoved(rootIntent)
    }

    /* ------------------------------------------------------------------ */
    /*  Остановка                                                          */
    /* ------------------------------------------------------------------ */

    private fun teardown(notifyRemoved: Boolean, keepIntent: Boolean = false) {
        // Новое «поколение» + отмена задач: ни один запоздавший поток подключения
        // не сможет поднять туннель уже после явного отключения.
        stopSession()
        val wasConnecting = connectJob?.isActive == true
        val attempts = VpnState.state.value.attempts
        generation.incrementAndGet()
        runCatching { connectJob?.cancel() }
        connectJob = null
        if (wasConnecting) {
            // Отмена посреди перебора: ядро и TUN гасятся ниже, а блокирующие
            // вызовы (старт ядра, проба) доигрывают в фоне и упираются в смену
            // поколения — поэтому «хвост» не поднимет туннель снова.
            Diag.info(
                "vpn",
                "отмена подключения: ступеней пройдено $attempts — попытки прекращены"
            )
        }
        runCatching { retryJob?.cancel() }
        retryJob = null
        runCatching { statsJob?.cancel() }
        runCatching { watchdogJob?.cancel() }
        statsJob = null
        watchdogJob = null
        // Без туннеля за сменой сети следить незачем, а висящий колбэк не даёт
        // продолжить: следующий запуск начинается с чистым состоянием сети.
        stopNetworkWatch()
        releaseWifiLock()
        if (!keepIntent) {
            lastIntent = null
            wantConnectedFlag = false
            // Отметка для защиты от «доехавшего» CONNECT (см. connect()).
            userStopAt = System.currentTimeMillis()
        }
        // Сначала гасим ядро (оно владеет копией fd) и ждём освобождения портов,
        // затем закрываем TUN. Так следующий запуск сервиса стартует на чистых портах.
        runCatching { OpenVpn3Core.stop() }
        runCatching { XrayTunnel.stopHard() }
        softCoreTunRef?.let { runCatching { it.close() } }
        softCoreTunRef = null
        runCatching { tun?.close() }
        tun = null
        lastOvpn = null
        probeExitIp = null
        VpnState.update {
            VpnUiState(status = ConnStatus.DISCONNECTED)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        releaseWakeLock()
        if (keepIntent) {
            // Процесс выгрузила система, а не пользователь: «хочу быть подключён»
            // сохраняем и сразу ставим сторож, чтобы туннель вернулся сам.
            Diag.warn("vpn", "служба выгружена системой — сохраняю намерение и ставлю сторож")
            scheduleHeal()
        } else {
            HealScheduler.cancel(this)
            scope.launch { runCatching { ServiceLocator.prefs.setWantConnected(false) } }
        }
        if (notifyRemoved) Unit
    }

    /**
     * Неудача. При включённом Kill Switch туннель НЕ разбираем: TUN остаётся
     * поднятым без читателя, поэтому трафик физически не уходит в открытую сеть.
     */
    private fun fail(gen: Long, message: String, settings: AppSettings?,
                     retry: Boolean = true) {
        if (generation.get() != gen) return
        stopSession()
        runCatching { watchdogJob?.cancel() }
        if (!retry) {
            // Ошибка лимита/сессии — не сетевой сбой. Не запускаем бесконечный
            // перебор узлов и Kill-Switch-retry: пользователь должен увидеть
            // одно понятное действие, а не цикл переподключений.
            runCatching { retryJob?.cancel() }
            HealScheduler.cancel(this)
        }
        val kill = settings?.killSwitch == true
        // Блокировка существует только при живом TUN. Если подключение не дошло
        // до создания интерфейса, честно показываем FAILED без «трафик заблокирован».
        val blocking = kill && tun != null
        val probeHint = lastProbeFailedDetail
            ?.let { "\nПроба узла напрямую: $it" }
            .orEmpty()
        VpnState.update {
            it.copy(
                status = ConnStatus.FAILED,
                error = message + probeHint,
                verified = false,
                killSwitchBlocked = blocking
            )
        }
        if (kill) {
            if (blocking) {
                Diag.warn("vpn", "Kill Switch активен: трафик заблокирован до восстановления")
            } else {
                Diag.warn("vpn", "Kill Switch включён, но TUN не поднят — блокировки нет, повторяю подключение")
            }
            updateNotification()
            // Цикл повторов уже работает — не плодим дубли (иначе повторы наложатся).
            if (retry && retryJob?.isActive != true) scheduleKillSwitchRetry()
            return
        }
        retryJob?.cancel()
        runCatching { statsJob?.cancel() }
        runCatching { OpenVpn3Core.stop() }
        runCatching { XrayTunnel.stopHard() }
        softCoreTunRef?.let { runCatching { it.close() } }
        softCoreTunRef = null
        runCatching { tun?.close() }
        tun = null
        // Раньше здесь только stopSelf(): туннель возвращался лишь следующим
        // десятиминутным heartbeat (или через UI, если приложение открыто).
        // Теперь сторож ставится сразу — с паузой по счётчику неудач.
        if (retry) scheduleHeal() else HealScheduler.cancel(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Сторож на случай обрыва: ставит будильник с паузой, растущей по числу
     * неудачных попыток (30 с → 1 → 3 → 5 → 10 мин). Счётчик живёт в
     * [HealState], поэтому переживает и stopSelf, и выгрузку процесса.
     */
    private fun scheduleHeal() {
        if (healScheduled) return
        healScheduled = true
        val streak = HealState.bump(this)
        val delay = backoffMs(streak)
        Diag.warn(
            "vpn",
            "сторож: попытка $streak, верну туннель через ${delay / 1000} с"
        )
        HealScheduler.scheduleIn(this, delay)
    }

    private fun backoffMs(streak: Int): Long = when {
        streak <= 1 -> 30_000L
        streak == 2 -> 60_000L
        streak == 3 -> 180_000L
        streak == 4 -> 300_000L
        else -> 600_000L
    }

    /**
     * При Kill Switch сервис жив и сам пытается вернуть туннель. Каждый повтор идёт
     * через общий [requestConnect] (единственный владелец ядра) и дожидается его
     * завершения — так повтор не конкурирует с ручным подключением пользователя.
     */
    private fun scheduleKillSwitchRetry() {
        retryJob?.cancel()
        retryJob = scope.launch {
            var round = 0
            // Повторяем, пока служба жива. Первые пять кругов частые (20 с), дальше
            // редкие (2 мин): Kill Switch держит ВЕСЬ трафик, и «попытки кончились»
            // оставляло человека без интернета до ручного вмешательства. Редкий
            // круг стоит копейки (одна короткая попытка), но возвращает туннель
            // сам, как только сеть снова начнёт пропускать транспорт.
            while (isActive) {
                delay(if (round < KILL_RETRIES) KILL_RETRY_MS else KILL_RETRY_SLOW_MS)
                round++
                if (VpnState.state.value.status == ConnStatus.CONNECTED) return@launch
                val intent = lastIntent ?: return@launch
                val host = lastHost ?: return@launch
                // Та же сеть, та же ссылка — ядро могло умереть само или встать
                // на мёртвый сокет: пробуем вылечить на прежнем TUN (секунды),
                // и только если не вышло — полное переподключение.
                val softGen = generation.incrementAndGet()
                val softOk = connectMutex.withLock {
                    if (generation.get() != softGen) true else softReconnectOnNetworkChange(softGen)
                }
                if (softOk) return@launch
                if (round <= KILL_RETRIES) {
                    Diag.warn("vpn", "Kill Switch: повтор подключения $round/$KILL_RETRIES")
                } else if (round == KILL_RETRIES + 1) {
                    Diag.warn(
                        "vpn",
                        "Kill Switch: $KILL_RETRIES быстрых попыток не хватило — " +
                            "перехожу на редкий повтор раз в ${KILL_RETRY_SLOW_MS / 1000} с " +
                            "(трафик остаётся заблокированным до восстановления)"
                    )
                    // Сообщаем ЧЕСТНО: трафика нет не «просто так», а из-за защиты,
                    // и она продолжает пытаться сама. Раньше на этом месте стояло
                    // «выберите другой узел» и попытки прекращались вовсе.
                    VpnState.update {
                        it.copy(
                            error = "Нет связи: защита Kill Switch держит трафик. " +
                                "Продолжаю попытки в фоне — можно выбрать другой узел " +
                                "или выключить Kill Switch."
                        )
                    }
                    updateNotification()
                } else {
                    Diag.info("vpn", "Kill Switch: редкий повтор $round")
                }
                requestConnect(
                    intent, host, lastPort, lastTitle, lastCountry, userInitiated = false
                )
                // Ждём, пока повтор отработает, прежде чем решать о следующем.
                connectJob?.join()
                if (VpnState.state.value.status == ConnStatus.CONNECTED) return@launch
            }
        }
    }

    /* ------------------------------------------------------------------ */
    /*  Смена сети (Wi-Fi ↔ сотовая)                                       */
    /* ------------------------------------------------------------------ */

    /**
     * Следим за сменой сети сами, а не ждём watchdog.
     *
     * С лога с телефона: туннель поднялся на Wi-Fi, Wi-Fi пропал, и только через
     * ~80 секунд (две пробы по WATCHDOG_MS) watchdog заметил, что трафик не идёт,
     * — всё это время соединение было уже мёртвым, а статус «подключено».
     * Здесь мы сразу видим смену транспорта и переподнимаем туннель по последней
     * заявке.
     *
     * Слушаем именно сети оператора (Wi-Fi и сотовые): наш собственный TUN имеет
     * TRANSPORT_VPN и в этот запрос не попадает, поэтому петли «переподключение →
     * новый TUN → снова смена сети» не будет.
     */
    private fun startNetworkWatch() {
        if (netCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        lastPreferredValidated = currentPreferredValidated()
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return
                if (WATCHED_TRANSPORTS.none { caps.hasTransport(it) }) return
                // Не сбрасываем DNS и выбранный API-хост на КАЖДОМ обновлении
                // capabilities: Android шлёт их регулярно (в журнале это давало
                // «кабинет: выбран вход ...» каждые 15 секунд). Сброс нужен только
                // при реальной смене набора транспортов.
                // Решаем не по сети-источнику колбэка, а по текущему предпочтению
                // системы: Wi-Fi, если он живой, иначе сотовая.
                //
                // С лога с телефона: Wi-Fi и сотовая были живы ОДНОВРЕМЕННО, и
                // колбэки приходили от обеих сетей. Пара «wifi → cellular → wifi»
                // подряд выглядела как две смены сети, и туннель переподнимался
                // зря. Сравнивать набор транспортов конкретного колбэка нельзя —
                // он ничего не говорит о том, какая сеть сейчас главная.
                val transports = currentPreferredTransports()
                if (transports.isEmpty()) return
                val previous = lastTransports
                lastTransports = transports
                val validatedNow = currentPreferredValidated()
                val wasValidated = lastPreferredValidated
                lastPreferredValidated = validatedNow
                val changed = previous != null && previous != transports
                // Привязку ядра к живой сети обновляем на каждом колбэке (Android
                // может сменить Wi-Fi на другой Wi-Fi с тем же транспортом), но
                // DNS и выбранный API-хост сбрасываем только при реальной смене.
                applyUnderlyingNetworks(resetCaches = previous == null || changed)
                if (previous == null) return
                if (!changed) {
                    // Транспорт тот же, но сеть только что подтвердила выход в
                    // интернет (LTE поднялся через несколько секунд после Wi-Fi).
                    // Если подключение в этот момент ещё идёт или уже упало —
                    // сразу повторяем, не ждём 20-секундный Kill-Switch-retry.
                    if (!wasValidated && validatedNow) {
                        val st = VpnState.state.value.status
                        if (st == ConnStatus.CONNECTING || st == ConnStatus.FAILED) {
                            Diag.info("vpn", "сеть подтвердила интернет — сразу повторяю подключение")
                            retryOnNetworkValidated()
                        }
                    }
                    return
                }
                Diag.warn(
                    "vpn",
                    "сеть сменилась: ${transportsLabel(previous)} → ${transportsLabel(transports)}"
                )
                reconnectOnNetworkChange()
            }

            override fun onLost(network: Network) {
                // Сеть потеряна — ждём следующую живую: она придёт в onCapabilitiesChanged.
                //
                // Сброс кэша DNS ДЕЛАЕМ ЗДЕСЬ ЖЕ, а не только в applyUnderlyingNetworks:
                // пока придёт очередной колбэк, приложение уже может успеть
                // получить адреса нашей площадки по мёртвому Wi-Fi. При LTE это
                // основной путь ошибки «Unable to resolve host lk.jbvpn.art» (отчёт
                // 1.6.34): вот она и закрыта — без ожидания таймаута.
                ResilientDns.clear()
                ServiceLocator.api.resetNetworkState()
                // Пул keep-alive контрольных клиентов тоже держит сокеты на прежний
                // маршрут — иначе проба берёт мёртвое соединение и пишет «нет связи».
                XrayTunnel.resetProbeClients()
                // Wi-Fi ушёл — снимаем «полную мощность» радио сразу, не ждём
                // следующего колбэка: lock на потерянной сети только тормозит
                // уход на сотовую (см. syncWifiLock).
                releaseWifiLock()
                // Пристёгнутая сеть могла уйти с концами. Иначе chooseUplink
                // считает, что держится за живую (isLivePhysical по id), и следующая
                // попытка снова уезжает на мёртвый маршрут — «LTE есть, подключиться
                // не могу» (отчёт 1.6.36). Сеть, по которой только что прошёл
                // трафик, НЕ сбрасываем: она живая, колбэк мог прийти от соседней.
                val proven = netSwitchProvenNet?.networkHandle ?: 0L
                if (network.networkHandle != proven) {
                    if (tunnelUplinkNetId.toLong() == network.networkHandle) tunnelUplinkNetId = 0
                    if (failedUplinkNetId.toLong() == network.networkHandle) failedUplinkNetId = 0
                }
                // Wi-Fi пропал, а сотовая уже активна: Android не обязана прислать
                // onCapabilitiesChanged для уже существующей сети, поэтому раньше
                // туннель оставался на мёртвом Wi-Fi до watchdog (десятки секунд).
                // Даём ОС 700 мс выбрать новую сеть и сразу переподнимаем туннель.
                val st = VpnState.state.value.status
                if (st == ConnStatus.CONNECTED || st == ConnStatus.CONNECTING) {
                    scope.launch {
                        delay(700)
                        val nowStatus = VpnState.state.value.status
                        if ((nowStatus == ConnStatus.CONNECTED || nowStatus == ConnStatus.CONNECTING) &&
                            currentPreferredTransports().isNotEmpty()
                        ) {
                            Diag.info("vpn", "сеть потеряна — переключаюсь на оставшуюся живую сеть")
                            reconnectOnNetworkChange()
                        }
                    }
                }
            }
        }
        runCatching { cm.registerNetworkCallback(request, callback) }
            .onSuccess { netCallback = callback }
            .onFailure { Diag.warn("vpn", "слежение за сменой сети недоступно: ${it.message}") }
    }

    /**
     * Текущее предпочтение системы среди сетей оператора: Wi-Fi, если он есть и
     * проверен, иначе проверенная сотовая, иначе просто живой Wi-Fi/сотовая.
     *
     * Сеть нашего собственного TUN (TRANSPORT_VPN) сюда не попадает — иначе
     * переподключение порождало бы новую «смену сети» и петлю.
     */
    private fun currentPreferredTransports(): Set<Int> {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return emptySet()
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return emptySet()
        var wifi = false
        var cell = false
        var wifiValidated = false
        var cellValidated = false
        for (network in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                wifi = true
                wifiValidated = wifiValidated || validated
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                cell = true
                cellValidated = cellValidated || validated
            }
        }
        return when {
            wifiValidated -> setOf(NetworkCapabilities.TRANSPORT_WIFI)
            cellValidated -> setOf(NetworkCapabilities.TRANSPORT_CELLULAR)
            wifi -> setOf(NetworkCapabilities.TRANSPORT_WIFI)
            cell -> setOf(NetworkCapabilities.TRANSPORT_CELLULAR)
            else -> emptySet()
        }
    }

    /**
     * Подтвердила ли ОС выход в интернет у текущей предпочтительной сети
     * (`NET_CAPABILITY_VALIDATED`). Сразу после Wi-Fi → LTE несколько секунд
     * сотовая сеть бывает «есть, но ещё не работает»: подключение по ней
     * гарантированно падает по таймаутам, а не по блокировке.
     */
    private fun currentPreferredValidated(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val target = currentPreferredTransports().firstOrNull() ?: return false
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return false
        for (network in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasTransport(target)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return true
        }
        return false
    }

    /** Ждём подтверждения сети (до [maxMs]); true — сеть готова. */
    private suspend fun awaitPreferredValidated(maxMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < deadline) {
            if (currentPreferredValidated()) return true
            delay(300)
        }
        return currentPreferredValidated()
    }

    /**
     * Сеть только что подтвердила интернет. Если подключение ещё в процессе
     * (могло начаться на «полусети») — перезапускаем его уже по живой сети;
     * если оно уже упало — повторяем немедленно, не ожидая Kill-Switch-паузу.
     */
    private fun retryOnNetworkValidated() {
        when (VpnState.state.value.status) {
            ConnStatus.CONNECTING, ConnStatus.CONNECTED -> reconnectOnNetworkChange()
            ConnStatus.FAILED -> {
                if (!wantConnectedFlag) return
                val intent = lastIntent ?: return
                val host = lastHost ?: return
                runCatching { retryJob?.cancel() }
                retryJob = null
                requestConnect(intent, host, lastPort, lastTitle, lastCountry, userInitiated = false)
            }
            else -> Unit
        }
    }

    /**
     * Переезд сокетов самой службы на новую сеть.
     *
     * VpnService запоминает «underlying network» — ту, на которой поднялся
     * туннель. После Wi-Fi → LTE сокеты ядра (и пробы) продолжали цепляться за
     * мёртвый Wi-Fi: переподключение молчало до системного таймаута, а статус
     * оставался «Подключено». `null` = «следуй за системой», то есть за той
     * сетью, которую Android только что выбрал.
     */
    private fun applyUnderlyingNetworks(resetCaches: Boolean = true) {
        if (resetCaches) {
            // Смена сети = другие DNS-серверы и, часто, другой ответ на наши домены.
            // Кэш резолвера живёт 10 минут, поэтому без сброса приложение ещё долго
            // стучалось бы по адресам, которые новая сеть не пускает.
            ResilientDns.clear()
            // «Лучший» хост кабинета тоже привязан к прежней сети: на соте адрес,
            // отвечавший по Wi-Fi, может быть заблокирован. Начинаем перебор заново,
            // чтобы первым шёл billing на отдельном IP.
            ServiceLocator.api.resetNetworkState()
            XrayTunnel.resetProbeClients()
            TunnelProbe.resetClients()
        }
        // Если туннель пристёгнут к конкретной сети (см. [chooseUplink]), держим
        // его на НЕЙ: setUnderlyingNetworks(null) отдал бы сокеты ядра назад в
        // «предпочтение ОС», а именно на этом Wi-Fi узел не открывался.
        val pinnedId = lastIntent?.getIntExtra(EXTRA_UPLINK_NET, 0) ?: 0
        val pinned = networkById(pinnedId)?.takeIf { isLivePhysical(it) }
        if (pinned != null) {
            runCatching { setUnderlyingNetworks(arrayOf(pinned)) }
            return
        }
        runCatching { setUnderlyingNetworks(null) }
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.bindProcessToNetwork(null)
        }
    }

    /**
     * Кто теперь «держит» туннель.
     *
     *  @return id сети, к которой туннель пристёгнут (0 — не пристёгивали).
     */
    private fun pinUplink(intent: Intent, chosen: Network?) {
        tunnelUplinkNetId = (chosen?.networkHandle ?: 0).toInt()
        intent.putExtra(EXTRA_UPLINK_NET, tunnelUplinkNetId)
    }

    /** Туннель реально провёз трафик на сети [chosen] — запоминаем как рабочую. */
    private fun markUplinkWorks(chosen: Network?) {
        val id = (chosen?.networkHandle ?: return).toInt()
        tunnelUplinkNetId = id
        failedUplinkNetId = 0
        lastIntent?.putExtra(EXTRA_UPLINK_NET, id)
        runCatching { setUnderlyingNetworks(arrayOf(chosen)) }
        Diag.info(
            "vpn",
            "туннель работает на сети ${SystemVpn.describe(chosen, this)} — запомнил как рабочую"
        )
    }

    /** Туннель на этой сети не поехал — следующий раз пробуем другую сеть. */
    private fun markUplinkFailed(chosen: Network?) {
        val id = (chosen?.networkHandle ?: tunnelUplinkNetId.toLong()).toInt()
        if (id == 0) return
        failedUplinkNetId = id
        Diag.warn(
            "vpn",
            "туннель не поехал на сети ${networkById(id)?.let { SystemVpn.describe(it, this) } ?: id} — " +
                "следующая попытка пойдёт по другой сети"
        )
    }

    private var notificationsEnabled = true

    override fun onCreate() {
        super.onCreate()
        // Слушаем смену сети на уровне службы: без регистрации `networkHandle`
        // у сети не обновляется, а нам нужен id сети, к которой туннель пристёгнут.
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching {
            cm?.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                    .build(),
                networkCallback
            )
        }.onFailure { Diag.warn("vpn", "слушатель сетей не зарегистрировался: ${it.message}") }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationsEnabled = runCatching {
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            }.getOrDefault(true)
        }
    }

    private fun stopNetworkWatch() {
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(networkCallback)
        }
        val callback = netCallback ?: return
        netCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(callback) }
    }

    /**
     * Переподнимаем туннель после смены сети. Только для ЖИВОГО туннеля: если мы
     * и так в CONNECTING/FAILED, переподключением уже заняты watchdog и цикл
     * Kill Switch, и третий участник только запутает поколения запросов.
     */
    private fun reconnectOnNetworkChange() {
        val status = VpnState.state.value.status
        // Живой туннель не пересоздаём, а «переводим» на новую сеть; незавершённое
        // подключение перезапускаем. DISCONNECTED/FAILED не трогаем: там уже
        // работает цикл Kill Switch.
        if (status != ConnStatus.CONNECTED && status != ConnStatus.CONNECTING) return
        lastNetChangeAt = System.currentTimeMillis()
        val intent = lastIntent ?: return
        val host = lastHost ?: return
        val port = lastPort
        val title = lastTitle
        val country = lastCountry
        netChangeJob?.cancel()
        netChangeJob = scope.launch {
            // Дребезг: при переходе сетей колбэк приходит несколько раз подряд.
            delay(NET_SWITCH_DEBOUNCE_MS)
            var now = VpnState.state.value.status
            if (now != ConnStatus.CONNECTED && now != ConnStatus.CONNECTING) return@launch
            // На соте даём сети подняться и подтвердиться (LTE attach после Wi-Fi
            // занимает секунды). Без ожидания первая же попытка уходит в мёртвую
            // «полусеть», падает по таймаутам и человек ждёт Kill-Switch-повтор.
            if (NetworkCapabilities.TRANSPORT_CELLULAR in currentPreferredTransports() &&
                !currentPreferredValidated()
            ) {
                val validated = awaitPreferredValidated(6_000L)
                Diag.info(
                    "vpn",
                    if (validated) "сота: сеть подтвердила интернет — продолжаю подключение"
                    else "сота: сеть ещё не подтверждена — всё равно пробую"
                )
                now = VpnState.state.value.status
                if (now != ConnStatus.CONNECTED && now != ConnStatus.CONNECTING) return@launch
            }

            if (now == ConnStatus.CONNECTED) {
                // На соте с доступным WS-резервом не проверяем и не оставляем
                // Reality: он может «провезти» одну пробу и через секунды умереть,
                // а пинг на NL/US-узел через мобильного оператора — сотни мс.
                // Сразу собираем новый TUN и идём через WS-фронт (billing:2053).
                val cellularNow =
                    NetworkCapabilities.TRANSPORT_CELLULAR in currentPreferredTransports()
                val snap = runCatching { ServiceLocator.prefs.snapshot() }.getOrNull()
                val freshWs = snap?.resumeVlessWs?.takeIf { it.isNotBlank() } ?: lastVlessWs
                val freshWsAlt = snap?.resumeVlessWsAlt?.takeIf { it.isNotBlank() } ?: lastVlessWsAlt
                if (cellularNow && !freshWs.isNullOrBlank() &&
                    (lastProtocol != PROTOCOL_VLESS_WS || lastVlessWs != freshWs ||
                        (!freshWsAlt.isNullOrBlank() && lastVlessWsAlt != freshWsAlt))
                ) {
                    Diag.warn(
                        "vpn",
                        "сеть стала сотовой — сразу полное переподключение на WS через новый фронт"
                    )
                    val wsIntent = Intent(intent)
                        .putExtra(EXTRA_VLESS, freshWs)
                        .putExtra(EXTRA_PROTOCOL, PROTOCOL_VLESS_WS)
                        .putExtra(EXTRA_VLESS_WS, freshWs)
                        .putExtra(EXTRA_VLESS_WS_ALT, freshWsAlt.orEmpty())
                    lastProtocol = PROTOCOL_VLESS_WS
                    lastVlessWs = freshWs
                    requestConnect(wsIntent, host, port, title, country, userInitiated = false)
                    return@launch
                }

                // Мёртв ли путь на самом деле? Решаем в два шага.
                //
                // В отчёте 1.6.34 (Wi-Fi → LTE) проба через ядро дважды ответила
                // «туннель отвечает» на уже мёртвом соединении, поэтому проверять
                // нужно трафик, а не SOCKS-порт. Но и полная проба сразу — дорого:
                // после смены сети 1.6.35 ждала до 3 с на каждый из двух адресов
                // на УЖЕ РАБОТАЮЩЕМ туннеле и зря уходила в переподключение.
                //
                // Шаг 1: жив ли порт ядра (десятки миллисекунд).
                // Шаг 2: если жив — проходит ли трафик через TUN (короткие таймауты).
                val quick = withContext(Dispatchers.IO) { TunnelProbe.quickThroughTunnel() }
                val alive = if (quick.ok) {
                    withContext(Dispatchers.IO) {
                        TunnelProbe.quickThroughTunnel(requireTraffic = true)
                    }
                } else {
                    quick
                }
                if (alive.ok) {
                    alive.exitIp?.let { ip -> probeExitIp = ip }
                    Diag.info(
                        "vpn",
                        "сеть сменилась — туннель провёз трафик (${alive.latencyMs} мс), " +
                            "переподключение не нужно"
                    )
                    // Сеть сменилась — туннель теперь ДЕЙСТВИТЕЛЬНО держится новая
                    // сеть, а не прежняя. Без этой строки ядро оставалось пристёгнутым
                    // к старому id (пришпиленная сеть в applyUnderlyingNetworks), и при
                    // следующем провале [chooseUplink] не видел, что «опорная» сеть
                    // живая, держал мёртвый Wi-Fi и снова отправлял попытки туда.
                    // Отсюда «на мобильном интернете приложение не может подключиться»,
                    // хотя проба видит только что живой LTE (отчёт 1.6.36).
                    val fresh = currentUplinkNetwork()
                    if (fresh != null) {
                        val old = tunnelUplinkNetId
                        netSwitchProvenNet = fresh
                        tunnelUplinkNetId = fresh.networkHandle.toInt()
                        lastIntent?.putExtra(EXTRA_UPLINK_NET, tunnelUplinkNetId)
                        failedUplinkNetId = 0
                        runCatching { setUnderlyingNetworks(arrayOf(fresh)) }
                        if (tunnelUplinkNetId != old) {
                            Diag.info(
                                "vpn",
                                "сеть сменилась — туннель теперь на " +
                                    "${SystemVpn.describe(fresh, this@JbVpnService)}"
                            )
                        }
                    }
                    VpnState.update {
                        it.copy(
                            verified = true,
                            probeFails = 0,
                            lastProbeAt = System.currentTimeMillis(),
                            lastPingMs = lastNodeRttMs.takeIf { it > 0 } ?: it.lastPingMs
                        )
                    }
                    // Одна удачная проба сразу после перехода на соту ещё не
                    // гарантирует, что канал живёт: в отчёте 1.6.49 через 25 с
                    // после Wi-Fi → LTE трафик встал, а приложение узнало об этом
                    // только через две минуты. Проверяем ещё раз и, если тишина,
                    // уходим на WS+TLS (billing) вместо мёртвого Reality.
                    if (NetworkCapabilities.TRANSPORT_CELLULAR in currentPreferredTransports()) {
                        scheduleCellularConfirm(generation.get())
                    }
                    return@launch
                }
                Diag.warn(
                    "vpn",
                    "сеть сменилась — трафик через TUN не идёт (${alive.detail}) — восстанавливаю"
                )
                VpnState.update { it.copy(verified = false) }
                recoverAfterNetworkChange(intent, host, port, title, country)
                // Даже после «успешного» мягкого перезапуска ядра проверяем канал
                // ещё раз: в отчёте 1.6.52 ядро поднялось, счётчики пошли, а через
                // несколько секунд трафик снова встал. Без этой проверки человек
                // оставался с зелёным «подключено» и мёртвым интернетом.
                if (NetworkCapabilities.TRANSPORT_CELLULAR in currentPreferredTransports()) {
                    scheduleCellularConfirm(generation.get())
                }
                return@launch
            }

            Diag.warn("vpn", "сеть сменилась — перезапускаю подключение ($host:$port)")
            requestConnect(intent, host, port, title, country, userInitiated = false)
        }
    }

    /**
     * Восстановление после смены сети, когда туннель действительно мёртв.
     *
     * Порядок — от самого дешёвого к самому радикальному: сначала перезапуск
     * только ядра на прежнем TUN (сотни миллисекунд, интерфейс не пересоздаётся),
     * и лишь если это не помогло — обычное полное переподключение с перебором
     * вариантов TUN и возможной сменой узла.
     */
    private suspend fun recoverAfterNetworkChange(
        intent: Intent,
        host: String,
        port: Int,
        title: String?,
        country: String?
    ) {
        val gen = generation.incrementAndGet()
        connectJob?.let { prev -> if (prev.isActive) runCatching { prev.cancelAndJoin() } }
        // Отмечаем признак ТОЛЬКО здесь: быстрое восстановление после смены сети,
        // а не повтор сторожа, получает право на короткую паузу для новой сети.
        isNetworkChangeRecovery = true
        val ok = connectMutex.withLock {
            if (generation.get() != gen) true else softReconnectOnNetworkChange(gen)
        }
        if (ok) return
        Diag.warn("vpn", "быстрый перезапуск ядра не помог — полное переподключение")
        requestConnect(intent, host, port, title, country, userInitiated = false)
    }

    /**
     * Переподнять ТОЛЬКО ядро после смены сети, оставив TUN тем же.
     *
     * Почему это главное: `Builder.establish()` создаёт новый интерфейс, и все
     * TCP-соединения приложений рвутся — они переподключаются сами уже 10–30 с,
     * и пользователь видит «зависло», хотя VPN давно поднят. Тот же дескриптор
     * TUN сохраняет маршруты, DNS и Kill Switch, а новое ядро открывает сокет к
     * узлу уже на свежей сети. Стоимость — сотни миллисекунд.
     *
     * Возвращает true, если туннель снова пропускает трафик. false = нужен
     * обычный полный путь (перебор вариантов TUN, смена узла).
     */
    @Volatile
    private var softCoreTunRef: ParcelFileDescriptor? = null

    /**
     * Метка (ip:порт|транспорт) последней Быстрой попытки после смены сети.
     *
     * Даёт сквозную защиту от ложного «мёртвого» вердикта: за время полной
     * пересборки ядра пробегает проверка сервиса (порт ядра + короткая проба),
     * и при живом ядре она отменяет полный путь. Раненый туннель получает
     * вторую попытку, а не 30 секунд полного переподключения (отчёт 30.11/1.6.35).
     */
    @Volatile
    private var netSwitchAttemptAt: Long = 0L

    @Volatile
    private var netSwitchAttemptTunnel: String = ""

    /** Следующий быстрый реконнект вызван сменой сети (а не повтором сторожа). */
    @Volatile
    private var isNetworkChangeRecovery: Boolean = false

    /** Когда последний раз реально менялась физическая сеть (для ускоренного watchdog). */
    @Volatile
    private var lastNetChangeAt: Long = 0L

    /** Отложенная повторная проверка после перехода на сотовую сеть. */
    private var cellularConfirmJob: Job? = null

    /**
     * После перехода на сотовую сеть проверяем реальный трафик дважды: через
     * 20 и 45 секунд. Первая проба может пройти по «хвосту» прежнего канала, а
     * оператор режет Reality уже через несколько секунд — ровно это в отчёте
     * 1.6.50 (05:13:15 «трафик идёт», 05:13:18 уже таймауты). Если проверка не
     * проходит — быстрое восстановление переводит туннель на WS+TLS:443.
     */
    private fun scheduleCellularConfirm(gen: Long) {
        cellularConfirmJob?.cancel()
        cellularConfirmJob = scope.launch {
            delay(CELLULAR_CONFIRM_DELAY_MS)
            when (cellularPathAlive(gen)) {
                true -> Diag.info("vpn", "сота: проверка через 20 с — трафик идёт")
                false -> {
                    recoverCellular(gen, "20")
                    return@launch
                }
                null -> return@launch
            }
            delay(CELLULAR_CONFIRM_SECOND_MS - CELLULAR_CONFIRM_DELAY_MS)
            when (cellularPathAlive(gen)) {
                true -> Diag.info("vpn", "сота: проверка через 45 с — трафик идёт")
                false -> recoverCellular(gen, "45")
                null -> Unit
            }
        }
    }

    /**
     * Жив ли реальный трафик через TUN на соте.
     * null — проверка уже неактуальна (сменилось поколение/сеть/статус).
     */
    private suspend fun cellularPathAlive(gen: Long): Boolean? {
        if (generation.get() != gen) return null
        if (VpnState.state.value.status != ConnStatus.CONNECTED) return null
        if (NetworkCapabilities.TRANSPORT_CELLULAR !in currentPreferredTransports()) return null
        var probe = withContext(Dispatchers.IO) {
            TunnelProbe.quickThroughTunnel(requireTraffic = true)
        }
        if (!probe.ok) {
            delay(1_200)
            if (generation.get() != gen) return null
            probe = withContext(Dispatchers.IO) {
                TunnelProbe.quickThroughTunnel(requireTraffic = true)
            }
        }
        return probe.ok
    }

    private suspend fun recoverCellular(gen: Long, whenLabel: String) {
        if (generation.get() != gen) return
        Diag.warn(
            "vpn",
            "сота: через $whenLabel с трафик через TUN пропал — полное переподключение"
        )
        VpnState.update { it.copy(verified = false) }
        val intent = lastIntent ?: return
        val host = lastHost ?: return
        // Здесь именно полное переподключение, а не мягкий перезапуск ядра:
        // после Wi-Fi → LTE TUN мог остаться от прежней сети (маршруты/DNS),
        // и ядро на нём поднимается, но трафик не ходит. Новый TUN собирается
        // заново на текущей сети; Kill Switch не даёт утечки на время сборки.
        requestConnect(intent, host, lastPort, lastTitle, lastCountry, userInitiated = false)
    }

    private fun netSwitchTunnelKey(): String =
        "${lastHost ?: "-"}:${lastPort}|${lastProtocol ?: "-"}"

    private suspend fun healthAfterNetSwitch(gen: Long): Boolean {
        val key = netSwitchTunnelKey()
        if (netSwitchAttemptTunnel != key) return false
        if (System.currentTimeMillis() - netSwitchAttemptAt > 70_000L) return false
        val quick = withContext(Dispatchers.IO) { TunnelProbe.quickThroughTunnel() }
        if (!quick.ok) return false
        val alive = withContext(Dispatchers.IO) {
            TunnelProbe.quickThroughTunnel(requireTraffic = true)
        }
        if (!alive.ok) return false
        Diag.info(
            "vpn",
            "после смены сети туннель сам ожил (${alive.latencyMs} мс) — переподключение отменено"
        )
        netSwitchAttemptTunnel = ""
        if (generation.get() == gen) {
            VpnState.update {
                it.copy(status = ConnStatus.CONNECTED, verified = true, probeFails = 0,
                    lastProbeAt = System.currentTimeMillis())
            }
        }
        return true
    }

    private suspend fun softReconnectOnNetworkChange(gen: Long): Boolean {
        // Перед стартом — сброс кэша адресов и наведение ядра на новую сеть,
        // иначе новое ядро снова откроет сокет на мёртвый Wi-Fi и «не повезёт».
        applyUnderlyingNetworks()
        // Закрытые пулы контроля: иначе следующая короткая проба возьмёт
        // соединение, открытое ещё на прежней сети.
        XrayTunnel.resetProbeClients()
        netSwitchAttemptAt = System.currentTimeMillis()
        netSwitchAttemptTunnel = netSwitchTunnelKey()
        // Флаг ставит только путь смены сети (recoverAfterNetworkChange): обычному
        // подключению и повтору Kill Switch лишняя пауза не нужна.
        val networkChangePending = isNetworkChangeRecovery
        isNetworkChangeRecovery = false
        val descriptor = tun ?: return false
        // У OpenVPN свой TUN из ядра — там быстрый путь другой, не рискуем.
        if (lastProtocol == PROTOCOL_OPENVPN) return false
        // Ядру отдаём ОТДЕЛЬНУЮ копию дескриптора: если оно закроет свой fd,
        // наш TUN и маршруты останутся прежними.
        val tunDup = runCatching { descriptor.dup() }.getOrNull() ?: return false
        var url = lastIntent?.getStringExtra(EXTRA_VLESS)?.takeIf { it.isNotBlank() }
            ?: runCatching { ServiceLocator.api.config().key?.vless }.getOrNull()
            ?: return false
        val settings = runCatching { ServiceLocator.prefs.snapshot() }.getOrNull() ?: return false
        val cellular = SystemVpn.isCellular(this)
        ipv4FirstMode = settings.ipv4Only || cellular
        // Wi-Fi → LTE: если туннель шёл Reality, на соте он, скорее всего, не
        // поднимется (TLS/SNI на нестандартном порту). Быстрый путь не должен
        // тратить свои секунды на заведомо мёртвую попытку — сразу берём WS+TLS:443.
        // Ссылку берём из prefs ПЕРВОЙ: ViewModel после refresh кладёт туда
        // актуальный WS-хост (billing.jbvpn.ru), а lastVlessWs мог остаться от
        // прежней заявки (wss.jbvpn.art) и на соте уже не работать.
        val wsUrl = (settings.resumeVlessWs ?: lastVlessWs)?.takeIf { it.isNotBlank() }
        // На соте даже ручную Hysteria 2 заменяем на WS+TLS: UDP 8443 у
        // мобильных операторов часто режется, а быстрый путь обязан быть быстрым.
        if (cellular && !wsUrl.isNullOrBlank() && url != wsUrl) {
            Diag.info(
                "vpn",
                "сеть стала сотовой — быстрое переподключение сразу на WS+TLS:443"
            )
            url = wsUrl
            markActiveTransport(PROTOCOL_VLESS_WS, wsUrl)
        }
        val link = XrayTunnel.parse(url) ?: return false
        // Быстрая попытка обязана быть БЫСТРОЙ. Раньше бывали 14 с (отчёт 23:20:
        // «ядро перезапущено за …»), и пользователь всё это время без связи.
        val started = System.currentTimeMillis()
        return try {
            Diag.info("vpn", "быстрое переподключение на прежнем TUN (fd=${descriptor.fd})")
            // Решение «путь мёртв» могло родиться на доли секунды раньше нужного:
            // например, колбэк «сеть пропала» приходит ДО того, как LTE получит
            // адрес, и короткая проба честно не проходит. Даём физической сети
            // встать 600 мс — только для смены сети (флаг ставит вызывающий).
            if (networkChangePending) {
                delay(600)
            }
            withContext(Dispatchers.IO) { XrayTunnel.stopHard() }
            softCoreTunRef?.let { runCatching { it.close() } }
            softCoreTunRef = tunDup
            ensureCurrent(gen)
            val core = XrayTunnel.start(
                link, tunDup.fd, DNS_SERVER, forceIpv4 = ipv4FirstMode
            ) { fd -> bindDirectFd(fd) }
            ensureCurrent(gen)
            // Один короткий сигнал (порт ядра + быстрая проба через TUN). Если не
            // прошёл — сразу возвращаем управление полному пути, а не ждём ещё
            // два круга: 4,5 с безнадёжной пробы дороже, чем 2 с быстрого пути.
            val probe = withContext(Dispatchers.IO) {
                TunnelProbe.quickThroughTunnel(requireTraffic = true, budgetMs = 5_000L)
            }
            if (!probe.ok) {
                Diag.warn(
                    "vpn",
                    "ядро на прежнем TUN поднято, но трафик не идёт за " +
                        "${System.currentTimeMillis() - started} мс: ${probe.detail}"
                )
                runCatching { XrayTunnel.stopHard() }
                softCoreTunRef?.let { runCatching { it.close() } }
                softCoreTunRef = null
                return false
            }
            runCatching { HealState.reset(this) }
            healScheduled = false
            lastGrowthAt = System.currentTimeMillis()
            VpnState.update {
                it.copy(
                    status = ConnStatus.CONNECTED,
                    verified = true,
                    error = null,
                    killSwitchBlocked = false,
                    coreVersion = core,
                    detail = "$core · ${link.host}:${link.port}",
                    lastPingMs = lastNodeRttMs.takeIf { it > 0 } ?: it.lastPingMs,
                    lastProbeAt = System.currentTimeMillis(),
                    probeFails = 0
                )
            }
            Diag.info(
                "vpn",
                "сеть сменилась — ядро перезапущено на прежнем TUN за " +
                    "${probe.latencyMs} мс, переподключение не ощущается"
            )
            // Полная проверка через сам TUN — фоном: она не должна задерживать
            // возврат статуса «Подключено».
            val myGen = gen
            scope.launch {
                delay(1_200)
                if (generation.get() != myGen) return@launch
                val t = withContext(Dispatchers.IO) { TunnelProbe.quickThroughTunnel(requireTraffic = true) }
                if (generation.get() != myGen) return@launch
                if (!t.ok && VpnState.state.value.status == ConnStatus.CONNECTED) {
                    Diag.warn(
                        "vpn",
                        "после смены сети трафик через TUN не идёт (${t.detail}) — " +
                            "полное переподключение"
                    )
                    VpnState.update { it.copy(verified = false) }
                    reconnect()
                } else {
                    t.exitIp?.let { ip -> probeExitIp = ip }
                }
            }
            startStatsLoop(gen)
            startWatchdog(gen)
            startSession(gen, link.host, lastProtocol, settings)
            true
        } catch (s: SupersededException) {
            true
        } catch (t: Throwable) {
            Diag.warn("vpn", "быстрое переподключение не удалось: ${t.message}")
            false
        }
    }

    private fun transportsLabel(transports: Set<Int>): String =
        transports.sorted().joinToString("+") { type ->
            when (type) {
                NetworkCapabilities.TRANSPORT_WIFI -> "wifi"
                NetworkCapabilities.TRANSPORT_CELLULAR -> "cellular"
                else -> "net$type"
            }
        }

    override fun onRevoke() {
        userStopRequested = true
        teardown(notifyRemoved = true)
        super.onRevoke()
    }

    override fun onDestroy() {
        // Службы больше нет — канал управления снова идёт обычными сокетами
        // (protect без поднятого VPN бессмыслен, а держать ссылку на службу нельзя).
        AppApi.protectSocket = null
        AppApi.protectDatagram = null
        stopNetworkWatch()
        // Система/OEM-прошивка имеет право убить службу в любой момент. Если это
        // не осознанное отключение пользователем и туннель должен работать —
        // НЕ снимаем wantConnected, иначе после закрытия приложения VPN остаётся
        // выключенным до ручного запуска. Вместо этого оставляем сторож.
        val keep = !userStopRequested && wantConnectedFlag
        teardown(notifyRemoved = false, keepIntent = keep)
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    /* ------------------------------------------------------------------ */
    /*  Уведомление                                                        */
    /* ------------------------------------------------------------------ */

    private fun startForegroundCompat(text: String) {
        // ServiceCompat.startForeground кидает ForegroundServiceStartNotAllowedException
        // (Android 12+), если старт из фона запрещён, и SecurityException, если
        // пользователь отозвал разрешение. Раньше это исключение уходило вверх и
        // убивало процесс — приложение «само закрывалось» посреди переподключения.
        try {
            ensureChannel()
            val notification = buildNotification(text)
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, NOTIF_ID, notification, type)
        } catch (t: Throwable) {
            Diag.warn("vpn", "не удалось вывести службу на передний план: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val s = VpnState.state.value
        // Если выход не подтверждён, не выдаём туннель за рабочий и в шторке.
        val title = if (s.verified) s.serverTitle ?: "" else "${s.serverTitle ?: ""} · выход не проверен"
        val text = when {
            s.killSwitchBlocked -> getString(R.string.notif_blocked)
            s.status == ConnStatus.CONNECTED ->
                getString(
                    R.string.notif_line_fmt,
                    title,
                    fmtSpeed(s.downBytesPerSec),
                    fmtSpeed(s.upBytesPerSec)
                )
            else -> getString(R.string.notif_connecting)
        }
        runCatching { nm.notify(NOTIF_ID, buildNotification(text)) }
    }

    private fun fmtSpeed(bytesPerSec: Long): String = when {
        bytesPerSec < 1024 -> "$bytesPerSec Б/с"
        bytesPerSec < 1024 * 1024 -> String.format("%.1f КБ/с", bytesPerSec / 1024.0)
        else -> String.format("%.1f МБ/с", bytesPerSec / (1024.0 * 1024.0))
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, JbVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.action_disconnect), stop)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.notif_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun publishStatus(): Unit = Unit

    companion object {
        const val ACTION_CONNECT = "com.jbvpn.app.action.CONNECT"
        const val ACTION_DISCONNECT = "com.jbvpn.app.action.DISCONNECT"
        const val ACTION_QUERY = "com.jbvpn.app.action.QUERY"

        /** Сторожевой будильник: проверить и, если нужно, поднять туннель заново. */
        const val ACTION_HEAL = "com.jbvpn.app.action.HEAL"

        /** Поколение запросов — общее на процесс (см. [generation]). */
        private val generationCounter = AtomicLong(0)

        /**
         * Когда пользователь последний раз сам отключил VPN (мс, System.currentTimeMillis).
         * Нужно против гонки: служба может получить ACTION_CONNECT с задержкой уже
         * после ACTION_DISCONNECT — без этой метки туннель поднимался бы «против воли».
         */
        @Volatile
        private var userStopAt = 0L

        const val EXTRA_HOST = "extra_host"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_COUNTRY = "extra_country"
        const val EXTRA_PROTOCOL = "extra_protocol"
        /** Готовая vless://-ссылка (если UI её уже загрузил). */
        const val EXTRA_VLESS = "extra_vless"
        /** Резервная ссылка того же узла (VLESS+WS+TLS) — для переключения транспорта. */
        const val EXTRA_VLESS_WS = "extra_vless_ws"
        /** Второй IP того же WS-фронта: та же ссылка/SNI, другой TCP-адрес. */
        const val EXTRA_VLESS_WS_ALT = "extra_vless_ws_alt"
        /** Hysteria 2-ссылка того же узла (UDP 8443) — fallback после Reality/WS. */
        const val EXTRA_HYSTERIA = "extra_hysteria"
        /**
         * Ссылка VLESS-Reality того же узла. Передаётся ВСЕГДА, независимо от
         * выбранного транспорта: без неё сторож, ушедший на WS+TLS, не может
         * вернуться на Reality, если WS-релей перестал отвечать.
         */
        const val EXTRA_VLESS_REALITY = "extra_vless_reality"
        /** Текст .ovpn (если UI уже выгрузил профиль с сервера). */
        const val EXTRA_OVPN = "extra_ovpn"
        /** Когда UI отправил запрос на подключение (мс) — защита от гонки с отменой. */
        const val EXTRA_REQ_AT = "extra_req_at"
        /** id (networkHandle) физической сети, к которой пристёгнут туннель; 0 — авто. */
        const val EXTRA_UPLINK_NET = "extra_uplink_net"
        const val EXTRA_EXIT_IP = "extra_exit_ip"

        /** Транспорт по умолчанию: узлы отдают VLESS-Reality, его обслуживает Xray. */
        const val PROTOCOL_VLESS = "vless-reality"

        /**
         * Резервный транспорт ТОГО ЖЕ узла: VLESS+WebSocket+TLS по 443.
         * Снаружи выглядит как обычный HTTPS, поэтому проходит там, где оператор
         * режет подпись Reality. Ядро то же (Xray), отличается только ссылка.
         */
        const val PROTOCOL_VLESS_WS = "vless-ws"

        /** Hysteria 2 (UDP 8443) через тот же Xray-core: честный ключ транспорта. */
        const val PROTOCOL_HYSTERIA = "hysteria"

        /** Резервный транспорт: нативное ядро OpenVPN 3 (профиль .ovpn пользователя). */
        const val PROTOCOL_OPENVPN = "openvpn"

        private const val CHANNEL_ID = "jbvpn_status"
        private const val NOTIF_ID = 1001
        private const val TUN_ADDRESS = "10.8.0.2"
        private const val TUN_GATEWAY = "10.8.0.1"
        private const val TUN_ADDRESS_V6 = "fd00::2"
        private const val TUN_MTU = 1400
        private const val DNS_SERVER = "1.1.1.1"

        /** Сколько замеров скорости храним для графика. */
        const val HISTORY_SIZE = 40

        /** Сколько раз пробуем контрольный запрос внутри одной попытки. */
        private const val PROBE_TRIES = 2

        /**
         * Общий бюджет на подбор варианта TUN.
         *
         * После починки гонки (см. requestConnect) первая ступень почти всегда
         * срабатывает, поэтому длинный бюджет только затягивал неудачу. 25 c —
         * хватает на первую ступень (старт ядра + две пробы по 8 c) и ещё на одну
         * попытку следующего варианта, а пользователь при реальном сбое видит
         * ошибку вдвое быстрее, чем при прежних 45 c.
         */
        private const val TOTAL_BUDGET_MS = 35_000L

        /** Сколько ждал бы второй круг с жёстким IPv4 — цифра только для журнала (1.6.7). */
        private const val SECOND_PASS_SAVED_MS = 35_000L

        /**
         * Пульс туннеля. 30 с — компромисс: обрыв замечается быстро, но спящий
         * экран не превращается в бесконечную череду проверок и перезапусков.
         * Порог 4 провала (~2 минуты без трафика) — чтобы одиночные потери
         * пакетов у оператора не рвали живое соединение.
         */
        private const val WATCHDOG_FIRST_MS = 5_000L
        /**
         * Период проверки. 20 с вместо 30: сторож замечает обрыв быстрее, а
         * проба (1–2 запроса по 3 c) работает только при тихом трафике, так что
         * на батарею это почти не влияет.
         */
        private const val WATCHDOG_MS = 20_000L
        /**
         * Верхняя граница честного TCP-пинга. Всё, что дольше, — не задержка
         * канала, а таймаут/перегрузка; в UI такое число не показываем вовсе,
         * иначе пользователь видел «9999 мс» на рабочем подключении.
         */
        private const val MAX_HONEST_PING_MS = 3_000

        /** Повторная проверка канала после Wi-Fi → сотовая (см. scheduleCellularConfirm). */
        private const val CELLULAR_CONFIRM_DELAY_MS = 20_000L

        /** Вторая проверка на соте: оператор может срезать канал уже после первой. */
        private const val CELLULAR_CONFIRM_SECOND_MS = 45_000L

        /**
         * Через сколько тишины в счётчиках сторож дополнительно проверяет трафик
         * ПО СИСТЕМНЫМ МАРШРУТАМ (через TUN), а не только SOCKS-петлю ядра.
         * 30 с — это «пользователь явно что-то делает, а байты не идут».
         */
        private const val TUN_IDLE_CHECK_MS = 30_000L

        /** Не чаще одного такого замера в минуту: проба сама расходует трафик и батарею. */
        private const val TUN_CHECK_EVERY_MS = 60_000L
        /**
         * Три неудачные пробы подряд (≈ минута) — и только вместе с двумя
         * минутами тишины в счётчиках. Проба сама по себе может врать (медленный
         * или заблокированный контрольный адрес), поэтому одной её недостаточно.
         */
        private const val WATCHDOG_FAILS = 3
        /**
         * Сколько раз ПОДРЯД проба через TUN должна провалиться, чтобы сторож счёл
         * интерфейс мёртвым и пересобрал туннель. Одна неудача — это таймаут
         * контрольного адреса, а не мёртвый TUN: в отчёте 1.6.15 одиночные
         * провалы пересобирали живое соединение.
         */
        private const val TUN_FAILS_MAX = 3
        /** Сколько секунд полной тишины в счётчиках считаем «канал мёртв». */
        private const val DEAD_IDLE_MS = 120_000L

        /** После смены сети 3 минуты держим ускоренный порог watchdog. */
        private const val NET_SWITCH_GRACE_MS = 180_000L

        /** Ускоренный порог тишины после смены сети (2 провала + 45 с без трафика). */
        private const val NET_SWITCH_IDLE_MS = 45_000L
        /** Мягких переподключений подряд без роста трафика — не больше трёх. */
        private const val SOFT_RETRIES_MAX = 3

        /**
         * Бюджет на подъём OpenVPN-туннеля: UDP-рукопожатие с сервером плюс первый
         * контрольный запрос. Перебор вариантов TUN тут не нужен (интерфейс
         * согласован с сервером), поэтому запас меньше, чем у лестницы Xray.
         */
        private const val OPENVPN_BUDGET_MS = 30_000L

        private const val KILL_RETRIES = 5
        private const val KILL_RETRY_MS = 20_000L

        /**
         * Редкий повтор ПОСЛЕ первых пяти. Kill Switch держит весь трафик, поэтому
         * «сдаться навсегда» — худший исход: человек видит «нет интернета» и не
         * понимает, что это защита. Раньше после 5 попыток повторов не было вовсе,
         * и туннель возвращался только вручную или через 10-минутный heartbeat.
         */
        private const val KILL_RETRY_SLOW_MS = 120_000L

        /**
         * Бюджет лестницы TUN на СОТОВОЙ сети.
         *
         * Одна неудачная ступень (старт ядра + две пробы) занимает ~16–20 с, поэтому
         * 35-секундный бюджет давал всего одну ступень и «тишину» до вердикта.
         * 18 с — это ровно одна честная попытка: если транспорт не поехал, дешевле
         * сразу уйти на резервный (WS+TLS), чем перебирать варианты TUN.
         */
        private const val CELLULAR_LADDER_BUDGET_MS = 60_000L

        /** Меньше одной ступени лестницы бюджет не опускаем: иначе попытка бессмысленна. */
        private const val MIN_LADDER_BUDGET_MS = 20_000L

        /** Транспорты оператора, смену которых мы отслеживаем (TUN не слушаем). */
        private val WATCHED_TRANSPORTS =
            listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_CELLULAR)

        /** Дребезг смены сети: колбэки приходят пачкой на одном переключении. */
        private const val NET_SWITCH_DEBOUNCE_MS = 300L

        /**
         * Лестница вариантов TUN. Первым идёт блокирующий fd: с ним ядро читает
         * пакеты через Go-поллер надёжно, а неблокирующий режим на части прошивок
         * приводит к «мёртвому» интерфейсу (статус есть, трафика нет).
         */
        private val RUNGS = listOf(
            Rung(blocking = true, ipv6 = true, note = "блокирующий TUN + IPv6"),
            Rung(blocking = false, ipv6 = true, note = "неблокирующий TUN + IPv6"),
            Rung(blocking = true, ipv6 = false, note = "блокирующий TUN, только IPv4"),
            Rung(blocking = false, ipv6 = false, note = "неблокирующий TUN, только IPv4")
        )

        /**
         * Сравнение версий вида «26.3.27» / «26.9.30» по числовым частям
         * (а не лексикографически — иначе «26.9» < «26.10»). Недостающие части
         * считаются нулями. Возврат: <0, 0 или >0.
         */
        private fun compareVersions(a: String, b: String): Int {
            val pa = a.split('.')
            val pb = b.split('.')
            for (i in 0 until maxOf(pa.size, pb.size)) {
                val na = pa.getOrNull(i)?.toIntOrNull() ?: 0
                val nb = pb.getOrNull(i)?.toIntOrNull() ?: 0
                if (na != nb) return na - nb
            }
            return 0
        }
    }
}
