package com.jbvpn.app.vpn.engine

import android.util.Log
import com.jbvpn.app.vpn.XrayTunnel
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Контрольный запрос «реально ли идёт трафик» — общий для всех транспортов.
 *
 * Раньше эта логика жила только внутри [com.jbvpn.app.vpn.XrayTunnel] и была жёстко
 * привязана к SOCKS-порту Xray-ядра. OpenVPN отдаёт трафик не через SOCKS, а через
 * TUN: пакеты уходят в интерфейс по системным маршрутам. Поэтому проверка вынесена
 * в отдельный модуль с двумя режимами:
 *
 *  - [throughTunnel] — обычный HTTP-клиент. Пакеты попадают в TUN (маршрут 0.0.0.0/0)
 *    и уходят через узел. Это OpenVPN-эквивалент `XrayTunnel.probe()`;
 *  - [direct] — сокеты защищены `VpnService.protect(Socket)`, поэтому идут МИМО VPN.
 *    Нужен для вердикта «оператор режет транспорт» против «сети нет вовсе».
 */
object TunnelProbe {

    /**
     * Контрольные адреса «есть ли интернет вообще». Не только Cloudflare: его
     * диапазоны в РФ с 2025 г. режутся у операторов, и единственный такой адрес
     * давал ложный вывод «интернета нет» при рабочей сети.
     */
    private val CONNECTIVITY_URLS = listOf(
        // Только HTTPS: http:// адреса обрывались политикой cleartext
        // (network_security_config, cleartextTrafficPermitted=false) и давали
        // ложный вердикт «трафик через TUN не идёт» → сторож переподключал
        // живой туннель.
        // Свой контрольный адрес первым: чужие сервисы на мобильных сетях
        // отвечают RST/таймаутом (в отчёте 1.6.18 — reset и timeout к gstatic
        // при живом туннеле), и сторож зря считал TUN мёртвым.
        //
        // ТРИ адреса, а не пять: запросы идут параллельно в пуле из трёх потоков,
        // и пятый адрес — это вторая волна, то есть лишние таймауты на мёртвом
        // канале. Три покрывают и свой сервер, и независимый Google, и Apple.
        "https://jbvpn.art/generate_204",
        "https://www.gstatic.com/generate_204",
        "https://captive.apple.com/hotspot-detect.html"
    )

    /** Источники внешнего IP: несколько, чтобы блокировка одного не гасила «Ваш IP». */
    private val IP_ECHO_URLS = listOf(
        "https://ifconfig.me/ip",
        "https://api.ipify.org",
        "https://1.1.1.1/cdn-cgi/trace"
    )

    private val IPV4_RE = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")

    /**
     * Резолвер «только IPv4» для контрольных запросов.
     *
     * Это не придирка, а исправление ложного «Подключено» (лог с телефона на МТС):
     * в режиме «сначала IPv4» TUN несёт только IPv4, а IPv6 у оператора живой и
     * уходит МИМО туннеля. Проба выбирала AAAA-адрес контрольного сервера,
     * получала 2xx в обход туннеля и объявляла туннель живым — при этом в самом
     * туннеле не шло ни байта (в логе рядом с ошибкой ядра виден внешний IP
     * `2a00:1fa0:…` оператора вместо адреса узла).
     *
     * С IPv4-only резолвером 2xx может прийти только из туннеля.
     */
    private val IPV4_ONLY_DNS: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            InetAddress.getAllByName(hostname).filterIsInstance<Inet4Address>()
                .ifEmpty { throw UnknownHostException("нет IPv4-адреса: $hostname") }
    }

    /** Результат контрольной проверки: идёт ли трафик и какой у него выходной IP. */
    data class Result(
        val ok: Boolean,
        val exitIp: String?,
        val latencyMs: Long,
        val detail: String
    )

    @Volatile
    private var tunnelClient: OkHttpClient? = null

    @Volatile
    private var tunnelClientQuick: OkHttpClient? = null

    /**
     * Сетевой клиент для проверки сразу после смены сети. Короче быстрого: на
     * уже поднятом туннеле ответ приходит за 50–300 мс, а 3-секундное ожидание
     * мёртвого пути — это ровно то время, которое пользователь сидит без связи.
     */
    @Volatile
    private var tunnelClientFast: OkHttpClient? = null

    fun tunnelHttp(quick: Boolean = false): OkHttpClient {
        if (quick) return tunnelClientQuick ?: buildTunnelClient(quick = true).also { tunnelClientQuick = it }
        tunnelClient?.let { return it }
        val created = buildTunnelClient(quick = false)
        tunnelClient = created
        return created
    }

    /**
     * Сбросить пулы контрольных клиентов.
     *
     * Нужно после перезапуска ядра/смены узла: keep-alive соединение из пула
     * может ещё смотреть в старый туннель и вернуть чужой выходной IP. Из-за
     * этого приложение принимало рабочий узел за «утечку» и переключалось.
     */
    fun resetClients() {
        runCatching { tunnelClient?.connectionPool?.evictAll() }
        runCatching { tunnelClientQuick?.connectionPool?.evictAll() }
        runCatching { tunnelClientFast?.connectionPool?.evictAll() }
    }

    private fun buildTunnelClient(quick: Boolean): OkHttpClient {
        val b = OkHttpClient.Builder()
            // Только IPv4: иначе проба пройдёт по утечке IPv6 мимо туннеля и
            // подтвердит несуществующее соединение (см. IPV4_ONLY_DNS).
            .dns(IPV4_ONLY_DNS)
            // Туннель живой отвечает за <1 c, но на мобильной сети первый SYN
            // до нашего IP может теряться и соединение устанавливается за 6–7 с
            // (отчёт 1.6.53: billing:2053 открылся за 6.9 с). Прежние 3–4 с
            // объявляли живой канал мёртвым и запускали переподключение.
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
        if (quick) {
            // Быстрый режим для сторожа: он гоняет проверку по кругу, и «мёртвая»
            // ступень не должна занимать по 15 с на каждый адрес.
            b.connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS)
                .callTimeout(10, TimeUnit.SECONDS)
        }
        return b.build()
    }

    /**
     * Клиент «после смены сети»: интерфейсы подняты системой, но старые сокеты
     * ядра могли умереть вместе с прежней сетью. Ответ на живой сети приходит
     * за 50–300 мс — ждать по 3 с за адрес незачем.
     */
    private fun fastHttp(): OkHttpClient {
        tunnelClientFast?.let { return it }
        val created = OkHttpClient.Builder()
            .dns(IPV4_ONLY_DNS)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        tunnelClientFast = created
        return created
    }

    /**
     * Короткая проверка «жив ли путь прямо сейчас» — для решения при смене сети.
     *
     * Отличие от [throughTunnel]: не трогаем контрольные страницы, а делаем один
     * TCP-коннект через туннель и сразу его закрываем. Контрольные адреса чужих
     * сервисов на мобильных сетях часто отвечают RST/таймаутом при живом
     * туннеле, и полная проба в этот момент ЗРЯ принимает живой туннель за
     * мёртвый и запускает дорогое переподключение (в журнале 30.11: 10 с на
     * быстрый перезапуск ядра и ещё 30 с на полное — после того как туннель
     * уже работал).
     *
     * @param requireTraffic true — путь считается живым, только если через TUN
     *   прошёл хотя бы один ответ. Первое соединение после смены сети может
     *   упасть просто потому, что сокет ядра привязан к прежней сети: вторая
     *   попытка уже идёт по новой и обычно проходит.
     */
    suspend fun quickThroughTunnel(
        requireTraffic: Boolean = false,
        budgetMs: Long = if (requireTraffic) 12_000L else 8_000L
    ): Result = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        var portOpen = false
        var detail = ""
        for (attempt in 0 until 2) {
            val left = budgetMs - (System.currentTimeMillis() - started)
            if (left <= 200) break
            if (portOpen && !requireTraffic) break
            // Даже в режиме requireTraffic проверяем сначала сам порт ядра:
            // если он мёртв, ждать контрольных страниц бессмысленно.
            val portAlive = runCatching {
                withTimeoutOrNull(minOf(left, 1_500L)) {
                    Socket().use { s -> s.connect(InetSocketAddress("127.0.0.1", XrayTunnel.SOCKS_PORT), 1_200) }
                }
            }.getOrNull()
            if (portAlive == null) continue
            portOpen = true
            if (!requireTraffic) {
                return@withContext Result(true, null, System.currentTimeMillis() - started,
                    "порт ядра отвечает")
            }
            // Порт живой, но вопрос — проходит ли трафик ЧЕРЕЗ туннель (TUN):
            // первое соединение может упасть на сокете ядра, привязанном к прежней
            // сети, поэтому две попытки с короткой паузой.
            val client = fastHttp()
            val r = runProbe(client, "JBVpn-net/1", throughTunnel = true,
                urls = CONNECTIVITY_URLS.take(3), withExitIp = false)
            if (r.ok) {
                return@withContext Result(true, r.exitIp, System.currentTimeMillis() - started, r.detail)
            }
            detail = r.detail
            if (attempt == 0) delay(250)
        }
        if (portOpen) {
            return@withContext Result(false, null, System.currentTimeMillis() - started,
                "ядро слушает, но трафик не подтверждён ($detail)")
        }
        Result(false, null, System.currentTimeMillis() - started, "ядро не отвечает")
    }

    /** Выходной IP из ответа /cdn-cgi/trace. */
    private fun exitIpOf(body: String): String? = body.lineSequence()
        .firstOrNull { it.startsWith("ip=") }
        ?.substringAfter('=')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    /** Похоже ли значение на IP (а не на HTML или текст ошибки). */
    private fun looksLikeIp(value: String): Boolean {
        val v = value.trim()
        if (IPV4_RE.matches(v)) return true
        return v.contains(':') && v.length in 3..45 &&
            v.all { it.isDigit() || it in "abcdefABCDEF" || it == ':' || it == '.' }
    }

    private fun get(client: OkHttpClient, url: String, userAgent: String): Pair<Int, String> =
        client.newCall(Request.Builder().url(url).header("User-Agent", userAgent).build())
            .execute().use { r -> r.code to r.body?.string().orEmpty() }

    /**
     * Внешний IP — украшение отчёта, а НЕ признак живости сети: null значит
     * «не узнали», но не «интернета нет».
     */
    private fun currentExitIp(client: OkHttpClient, userAgent: String): String? {
        for (url in IP_ECHO_URLS) {
            try {
                val (code, body) = get(client, url, userAgent)
                if (code !in 200..299) continue
                exitIpOf(body)?.takeIf { looksLikeIp(it) }?.let { return it }
                body.lineSequence().map { it.trim() }.firstOrNull { looksLikeIp(it) }?.let { return it }
            } catch (t: Throwable) {
                Log.w("JBVpn", "ip echo $url: ${t.javaClass.simpleName}: ${t.message ?: "нет данных"}")
            }
        }
        return null
    }

    /**
     * Контрольные адреса опрашиваем ПАРАЛЛЕЛЬНО и берём первый ответивший 2xx.
     *
     * Раньше адреса шли строго по очереди, и на медленном канале (отчёт с телефона:
     * Reality 200 мс + WS через релей, RTT ~470 мс) первая проба занимала 5.5 с,
     * а проба через TUN — 7.9 с: пользователь 13 секунд смотрел «Подключаюсь» на
     * живом туннеле. Гонка стоит одного лишнего TLS-хендшейка, но вердикт приходит
     * по самому быстрому адресу, а не по первому в списке.
     */
    private suspend fun runProbe(
        client: OkHttpClient,
        userAgent: String,
        throughTunnel: Boolean,
        urls: List<String> = CONNECTIVITY_URLS,
        withExitIp: Boolean = true,
        attempts: Int = 1
    ): Result {
        val started = System.currentTimeMillis()
        // «Сброс соединения» по ВСЕМ адресам сразу и повтор через ?t= — см. KDoc
        // у resilientUrls. Для полного пути (2 попытки) это скрывает одиночный
        // сброс от игнорируемых контрольных хостов и не заставляет пользователя
        // видеть «нет связи» там, где очередь/фильтр просто сбросил первые
        // соединения (в отчёте 30.11 20:46 ровно так и было).
        var attempt = 0
        var current = resilientUrls(urls, 0)
        while (true) {
            val r = runProbeOnce(client, userAgent, throughTunnel, current, withExitIp)
            if (r.ok || attempt >= attempts - 1) return r
            attempt++
            delay(200)
            current = resilientUrls(urls, attempt)
        }
    }

    /**
     * Адреса для n-й попытки. Кроме собственных, чьё кэширование не мешает:
     * живой корень и наша площадка по ответу. Некоторые «фильтры-очереди»
     * на мобильных сетях рвут ПЕРВЫЕ соединения к контрольным адресам и
     * пропускают следующие (отчёт 30.11 20:46 — сброс по всем пяти, через
     * 10 с «ок»). Уникальный параметр не даёт взять кэшированный ответ.
     */
    private fun resilientUrls(urls: List<String>, n: Int): List<String> {
        if (n == 0) return urls
        val extra = listOf("https://jbvpn.ru/", "https://jbvpn.art/")
            .mapIndexed { i, u -> if (u.endsWith("/")) u + "?t=" + System.nanoTime() + i
                else u + "?t=" + System.nanoTime() + i }
        return urls + extra
    }

    private fun runProbeOnce(
        client: OkHttpClient,
        userAgent: String,
        throughTunnel: Boolean,
        urls: List<String>,
        withExitIp: Boolean
    ): Result {
        val started = System.currentTimeMillis()
        if (urls.isEmpty()) return Result(false, null, 0, "нет контрольных адресов")
        val details = java.util.Collections.synchronizedList(mutableListOf<String>())
        val success = java.util.concurrent.atomic.AtomicBoolean(false)
        // Ответил хотя бы один адрес — пусть и не 2xx: пакет дошёл до сервера
        // и вернулся ЧЕРЕЗ туннель, значит трафик идёт. Это отдельный признак
        // от «контрольная страница ответила 204».
        val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        val answeredCode = java.util.concurrent.atomic.AtomicInteger(0)
        val okMs = java.util.concurrent.atomic.AtomicLong(0)
        val pending = java.util.concurrent.atomic.AtomicInteger(urls.size)
        val allDone = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(3, urls.size))
        try {
            urls.forEach { url ->
                pool.execute {
                    try {
                        if (success.get()) return@execute
                        val (code, _) = get(client, url, userAgent)
                        if (code in 200..299) {
                            if (success.compareAndSet(false, true)) {
                                okMs.set(System.currentTimeMillis() - started)
                                allDone.countDown()
                            }
                        } else {
                            // 403/404/429 и любой другой код — тоже доказательство,
                            // что трафик прошёл. Раньше свой адрес
                            // (`jbvpn.art/generate_204`) отдавал 404, проба считала
                            // это провалом, и сторож рвал ЖИВОЙ туннель: в журнале
                            // с телефона — 4.5 минуты «тишины» и пересборка узла,
                            // хотя трафик приложений в это время шёл.
                            answered.set(true)
                            answeredCode.compareAndSet(0, code)
                            details.add("HTTP $code ($url)")
                        }
                    } catch (t: Throwable) {
                        details.add("${t.javaClass.simpleName}: ${t.message ?: "нет данных"} ($url)")
                        Log.w("JBVpn", "probe $url: ${t.javaClass.simpleName}: ${t.message ?: "нет данных"}")
                    } finally {
                        if (pending.decrementAndGet() == 0) allDone.countDown()
                    }
                }
            }
            // Бюджет гонки: самый долгий клиент — 6 с callTimeout, плюс запас.
            allDone.await(7, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
        if (success.get()) {
            // Внешний IP — украшение отчёта, а не признак живости. Раньше он
            // запрашивался ВСЕГДА и его время входило в latencyMs: сторож писал
            // «трафик через TUN есть (3976 мс)» на канале с RTT ~300 мс, и по
            // этим цифрам нельзя было понять, где реальная задержка.
            val exitIp = if (withExitIp) currentExitIp(client, userAgent) else null
            return Result(true, exitIp, okMs.get(), "ok")
        }
        if (answered.get()) {
            val exitIp = if (withExitIp) currentExitIp(client, userAgent) else null
            val detail = "HTTP ${answeredCode.get()} — ответ получен, трафик идёт"
            Log.i("JBVpn", "проба (${if (throughTunnel) "через туннель" else "напрямую"}): $detail")
            return Result(true, exitIp, System.currentTimeMillis() - started, detail)
        }
        val lastDetail = details.joinToString("; ").ifEmpty { "контрольные адреса недоступны" }
        Log.w(
            "JBVpn",
            "проба (${if (throughTunnel) "через туннель" else "напрямую"}) не прошла ни по одному адресу: $lastDetail"
        )
        return Result(false, null, System.currentTimeMillis() - started, lastDetail)
    }

    /**
     * Контрольный запрос ЧЕРЕЗ туннель (OpenVPN): пакеты уходят в TUN по
     * системным маршрутам. Успешный ответ = трафик действительно вышел в узел.
     *
     * Это единственная честная проверка «трафик идёт»: SOCKS-проба Xray ходит по
     * петле внутрь ядра и о мёртвом TUN ничего не знает.
     *
     * @param quick короткий режим для сторожа (меньше адресов и таймауты).
     * @param withExitIp запрашивать внешний IP. Сторожу он не нужен: лишний
     *   HTTPS-запрос к ifconfig.me — это +1–3 с к каждой проверке на канале с
     *   большим RTT и лишний трафик каждые 20 с. Для подтверждения выхода
     *   (проверка утечки) оставляем включённым.
     */
    suspend fun throughTunnel(
        quick: Boolean = false,
        withExitIp: Boolean = true,
        attempts: Int = if (quick) 1 else 2
    ): Result =
        withContext(Dispatchers.IO) {
            val client = tunnelHttp(quick)
            val urls = if (quick) CONNECTIVITY_URLS.take(2) else CONNECTIVITY_URLS
            runProbe(client, "JBVpn-probe/1", throughTunnel = true, urls = urls,
                withExitIp = withExitIp, attempts = attempts)
        }

    /**
     * Тот же запрос В ОБХОД нашего туннеля — сокеты защищены `VpnService.protect`.
     * Нужен для честного вердикта при сбое (см. KDoc выше).
     */
    suspend fun direct(protectSocket: (Socket) -> Boolean): Result = withContext(Dispatchers.IO) {
        val protectedFactory = object : SocketFactory() {
            override fun createSocket(): Socket = Socket().also { runCatching { protectSocket(it) } }

            override fun createSocket(host: String, port: Int): Socket =
                createSocket().also { it.connect(InetSocketAddress(host, port)) }

            override fun createSocket(
                host: String,
                port: Int,
                localHost: java.net.InetAddress,
                localPort: Int
            ): Socket = createSocket().also {
                it.bind(InetSocketAddress(localHost, localPort))
                it.connect(InetSocketAddress(host, port))
            }

            override fun createSocket(host: java.net.InetAddress, port: Int): Socket =
                createSocket().also { it.connect(InetSocketAddress(host, port)) }

            override fun createSocket(
                address: java.net.InetAddress,
                port: Int,
                localAddress: java.net.InetAddress,
                localPort: Int
            ): Socket = createSocket().also {
                it.bind(InetSocketAddress(localAddress, localPort))
                it.connect(InetSocketAddress(address, port))
            }
        }
        val direct = OkHttpClient.Builder()
            .socketFactory(protectedFactory)
            // То же семейство, что и у пробы через туннель: сравнение «мимо VPN /
            // через VPN» должно идти по одинаковым адресам, иначе вердикт врёт.
            .dns(IPV4_ONLY_DNS)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        runProbe(direct, "JBVpn-direct/1", throughTunnel = false)
    }
}
