package com.jbvpn.app.data.net

import com.jbvpn.app.core.Diag
import okhttp3.Dns
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Резолвер, который не сдаётся, когда сломан системный DNS.
 *
 * Зачем: в отчёте 1.6.34 (realme RMX3951, Android 16) при переключении Wi-Fi →
 * LTE канал управления приложения умер целиком:
 *   «учёт устройства не ответил (null): Unable to resolve host "lk.jbvpn.art":
 *    No address associated with hostname»
 * и одновременно проверка обновлений получила таймауты на jbvpn.art/jbvpn.ru.
 * Сеть при этом была: голый TCP до публичных адресов открывался. То есть оператор
 * режет DNS-трафик (или отдаёт пустой ответ) для наших домов, а приложение из-за
 * одного молчащего резолвера теряет вход, подписку и список узлов.
 *
 * Порядок попыток:
 *  1. для доменов кабинета — заранее проверенные адреса из [FIXED]: это
 *     убирает зависимость от DNS оператора полностью и не тратит секунды на
 *     молчащий резолвер. Разные IP разнесены по разным именам ([AppApi.HOSTS]),
 *     а параллельный опрос хостов сам выбирает живой вход;
 *  2. системный резолвер (штатный путь, уважает private DNS/VPN-профили);
 *  3. публичные DNS по UDP напрямую мимо туннеля (1.1.1.1, 8.8.8.8, 77.88.8.8,
 *     9.9.9.9) — это обходит и подмену DNS, и «пустой ответ»;
 *  4. адреса, известные заранее ([FALLBACK_KNOWN]) — последняя линия, когда DNS
 *     не отвечает вообще.
 *
 * IPv4-адреса всегда идут раньше IPv6: на мобильных сетях IPv6-маршрут часто
 * объявлен, но не работает, а OkHttp перебирает адреса по порядку.
 *
 * Найденное (кроме [FIXED]) кэшируется на 10 минут: после смены сети первый же
 * запрос платит одну попытку, остальные идут из кэша.
 */
object ResilientDns : Dns {

    /** VpnService.protect(DatagramSocket): DNS-запросы должны уходить мимо туннеля. */
    @Volatile
    var protectDatagram: ((DatagramSocket) -> Boolean)? = null

    private const val TTL_MS = 10 * 60 * 1000L
    private const val SYSTEM_TIMEOUT_MS = 3_000L
    private const val UDP_TIMEOUT_MS = 2_200

    private class Cached(val addrs: List<InetAddress>, val at: Long)

    private val cache = ConcurrentHashMap<String, Cached>()

    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "jb-resilient-dns").apply { isDaemon = true }
    }

    /** Публичные резолверы. Порядок важен: сначала самые доступные из РФ. */
    private val SERVERS = listOf("1.1.1.1", "8.8.8.8", "77.88.8.8", "9.9.9.9")

    /**
     * Жёсткая привязка доменов кабинета к проверенным IP.
     *
     * Каждая строка — отдельный физический вход. Все имена отдают один и тот же
     * /app/v1 на биллинге, а TLS-сертификат каждого имени валиден на его IP.
     * Так оператор не может убрать кабинет блокировкой DNS или одного IP:
     * AppApi опрашивает все входы параллельно и берёт первый ответивший.
     *
     *  - billing.jbvpn.ru  → 85.198.69.11    (billing, RU Beget; порт 2053/443)
     *  - jbvpn.ru          → 179.254.95.117  (s1 NL)
     *  - lk.jbvpn.ru       → 201.58.140.242  (standby)
     *  - www.jbvpn.ru      → 191.223.137.131 (relay)
     *  - jbvpn.art         → 62.217.177.27   (art edge)
     *  - jbvpn.online      → 185.225.34.141  (online edge)
     *
     * При смене IP входа обновлять этот словарь и пины в AppApi.
     */
    private val FIXED: Map<String, List<String>> = mapOf(
        "billing.jbvpn.ru" to listOf("85.198.69.11"),
        "jbvpn.ru" to listOf("179.254.95.117"),
        "lk.jbvpn.ru" to listOf("201.58.140.242"),
        "www.jbvpn.ru" to listOf("191.223.137.131"),
        "jbvpn.art" to listOf("62.217.177.27"),
        "jbvpn.online" to listOf("185.225.34.141")
    )

    /**
     * Адреса наших доменов, известные заранее (последняя линия, если системный
     * и публичный DNS не ответили). Для FIXED-хостов сюда не попадаем — они
     * разрешаются мгновенно выше.
     */
    private val FALLBACK_KNOWN: Map<String, List<String>> = mapOf(
        "jbvpn.art" to listOf("62.217.177.27", "179.254.95.117", "85.198.69.11", "201.58.140.242"),
        "www.jbvpn.art" to listOf("62.217.177.27", "85.198.69.11", "201.58.140.242"),
        "jbvpn.online" to listOf("185.225.34.141"),
        "www.jbvpn.online" to listOf("185.225.34.141"),
        "art.jbvpn.ru" to listOf("62.217.177.27"),
        "art.jbvpn.online" to listOf("62.217.177.27"),
        "jbvpn.ru" to listOf("179.254.95.117", "185.225.34.141", "85.198.69.11", "201.58.140.242", "191.223.137.131"),
        "www.jbvpn.ru" to listOf("179.254.95.117", "185.225.34.141", "85.198.69.11", "201.58.140.242", "191.223.137.131"),
        "lk.jbvpn.ru" to listOf("179.254.95.117", "185.225.34.141", "85.198.69.11", "201.58.140.242", "191.223.137.131"),
        "lk.jbvpn.art" to listOf("179.254.95.117"),
        "billing.jbvpn.ru" to listOf("85.198.69.11", "201.58.140.242", "191.223.137.131")
    )

    private fun literal(ip: String): InetAddress? =
        runCatching { InetAddress.getByName(ip) }.getOrNull()

    private fun ipv4First(addrs: List<InetAddress>): List<InetAddress> =
        addrs.sortedBy { if (it is java.net.Inet4Address) 0 else 1 }

    override fun lookup(hostname: String): List<InetAddress> {
        val fixed = FIXED[hostname]
        if (fixed != null) {
            val addrs = fixed.mapNotNull(::literal)
            if (addrs.isNotEmpty()) return remember(hostname, addrs)
        }
        // Уже разрешённый адрес живёт 10 минут: не дёргаем DNS на каждый запрос.
        cache[hostname]?.let {
            if (System.currentTimeMillis() - it.at < TTL_MS) return it.addrs
        }

        val system = systemLookup(hostname)
        if (system != null) return remember(hostname, ipv4First(system))

        // Системный DNS молчит. Дальше — публичные резолверы по UDP.
        for (server in SERVERS) {
            val addrs = udpLookup(hostname, server)
            if (addrs != null) {
                Diag.warn("dns", "$hostname разрешён через $server (системный DNS не ответил)")
                return remember(hostname, ipv4First(addrs))
            }
        }

        // Последняя линия: известные адреса наших домов.
        val known = FALLBACK_KNOWN[hostname]
        if (known != null) {
            val addrs = known.mapNotNull(::literal)
            if (addrs.isNotEmpty()) {
                Diag.warn(
                    "dns",
                    "$hostname: DNS не ответил ни одним способом — беру известный адрес " +
                        addrs.joinToString(", ") { it.hostAddress ?: "?" }
                )
                return remember(hostname, addrs)
            }
        }

        Diag.error("dns", "не удалось разрешить $hostname (системный, публичные UDP, известные)", null)
        throw UnknownHostException("$hostname: DNS недоступен")
    }

    /** Системный резолвер с жёстким лимитом времени: он умеет «висеть» минутами. */
    private fun systemLookup(host: String): List<InetAddress>? = try {
        val future = pool.submit(Callable {
            InetAddress.getAllByName(host).toList()
        })
        future.get(SYSTEM_TIMEOUT_MS, TimeUnit.MILLISECONDS).ifEmpty { null }
    } catch (t: Throwable) {
        runCatching { Diag.warn("dns", "системный DNS: $host — ${t.javaClass.simpleName}") }
        null
    }

    private fun remember(host: String, addrs: List<InetAddress>): List<InetAddress> {
        cache[host] = Cached(addrs, System.currentTimeMillis())
        return addrs
    }

    /** DNS-запрос A-записи по UDP. null — сервер не ответил или ответ битый. */
    private fun udpLookup(host: String, server: String): List<InetAddress>? {
        var sock: DatagramSocket? = null
        try {
            val s = DatagramSocket()
            sock = s
            // Мимо туннеля: при поднятом VPN системный DNS уходит в узел, а нам
            // нужен прямой ответ сети оператора.
            runCatching { protectDatagram?.invoke(s) }
            s.soTimeout = UDP_TIMEOUT_MS
            val id = (System.nanoTime() and 0xFFFF).toInt()
            val query = buildQuery(host, id)
            if (query.isEmpty()) return null
            s.send(DatagramPacket(query, query.size, InetAddress.getByName(server), 53))
            val buf = ByteArray(1500)
            val packet = DatagramPacket(buf, buf.size)
            s.receive(packet)
            return parseAnswer(buf, packet.length).ifEmpty { null }
        } catch (t: Throwable) {
            return null
        } finally {
            runCatching { sock?.close() }
        }
    }

    private fun buildQuery(host: String, id: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u8(v: Int) = out.write(v and 0xFF)
        fun u16(v: Int) {
            u8(v shr 8)
            u8(v)
        }
        u16(id)
        u16(0x0100) // обычный рекурсивный запрос
        u16(1)
        u16(0)
        u16(0)
        u16(0)
        for (label in host.split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            if (bytes.isEmpty() || bytes.size > 63) return ByteArray(0)
            u8(bytes.size)
            out.write(bytes)
        }
        u8(0)
        u16(1) // тип A
        u16(1) // класс IN
        return out.toByteArray()
    }

    private fun parseAnswer(buf: ByteArray, len: Int): List<InetAddress> {
        if (len < 12) return emptyList()
        fun u8(i: Int) = buf[i].toInt() and 0xFF
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)

        val answers = u16(6)
        if (answers <= 0) return emptyList()
        var pos = 12
        repeat(u16(4)) {
            pos = skipName(buf, pos, len)
            if (pos < 0 || pos + 4 > len) return emptyList()
            pos += 4
        }
        val out = mutableListOf<InetAddress>()
        repeat(answers) {
            pos = skipName(buf, pos, len)
            if (pos < 0 || pos + 10 > len) return out
            val type = u16(pos)
            val rdLength = u16(pos + 8)
            pos += 10
            if (pos + rdLength > len) return out
            if (type == 1 && rdLength == 4) {
                runCatching {
                    out.add(InetAddress.getByAddress(buf.copyOfRange(pos, pos + 4)))
                }
            }
            pos += rdLength
        }
        return out
    }

    /** Пропуск имени в ответе (в т.ч. сжатого указателем 0xC0). */
    private fun skipName(buf: ByteArray, start: Int, len: Int): Int {
        var pos = start
        while (pos < len) {
            val l = buf[pos].toInt() and 0xFF
            if (l == 0) return pos + 1
            if (l and 0xC0 == 0xC0) return pos + 2
            pos += 1 + l
        }
        return -1
    }

    /** Забыть кэш (после смены сети он может врать). */
    fun clear() = cache.clear()
}
