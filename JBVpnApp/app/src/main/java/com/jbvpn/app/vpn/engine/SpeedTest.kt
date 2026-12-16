package com.jbvpn.app.vpn.engine

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Замер качества канала через текущий туннель.
 *
 * Всё ходит ОБЫЧНЫМИ сокетами (без привязки к SOCKS-порту ядра): при поднятом
 * TUN пакеты и так уходят через узел — значит замер честно показывает то, что
 * получает пользователь, и одинаково работает для Reality, SoftEther и OpenVPN.
 *
 * ПОЧЕМУ ТОЧЕК ЗАМЕРА НЕСКОЛЬКО
 * ----------------------------
 * Раньше единственной точкой был `jbvpn.art/speedtest/` — а он живёт на
 * биллинге в Хельсинки. Выходной узел (например, Румыния) скачивал файл
 * ОБРАТНО в Хельсинки: пакет шёл телефон → Хельсинки → Румыния → Хельсинки,
 * RTT удваивался, и замер показывал 0.4–1.8 Мбит/с на канале, который сам по
 * себе отдаёт десятки МБ/с. Это была не скорость VPN, а «петля» маршрута.
 *
 * Теперь основной источник — `speed.cloudflare.com` (широкое пиринг-присутствие,
 * почти всегда рядом с узлом), а `jbvpn.art` остался запасным. Переключение
 * автоматическое: какая точка ответила — та и меряет.
 */
object SpeedTest {

    /** Сколько скачиваем за один замер (дальше обрываем, чтобы не жечь трафик). */
    private const val DOWN_LIMIT = 8L * 1024 * 1024

    /**
     * Размер тела для замера отдачи. 1 МБ вместо 3 МБ: на слабом мобильном
     * uplink (0.3–1 Мбит/с) прежние 3 МБ не успевали за таймаут и замер
     * заканчивался ошибкой «отдача не измерилась». 1 МБ даёт честную цифру
     * и укладывается в 20–30 с даже на медленном канале.
     */
    const val UP_BYTES = 1 * 1024 * 1024

    private data class Target(
        val label: String,
        val ping: String,
        val down: String,
        val up: String
    )

    private val TARGETS = listOf(
        // Основная точка: CDN рядом с выходным узлом, без обратной петли.
        Target(
            label = "Cloudflare",
            ping = "https://speed.cloudflare.com/__down?bytes=1",
            down = "https://speed.cloudflare.com/__down?bytes=$DOWN_LIMIT",
            up = "https://speed.cloudflare.com/__up"
        ),
        // Запасная точка: свой сервер (на случай, если Cloudflare недоступен с узла).
        Target(
            label = "jbvpn.art",
            ping = "https://jbvpn.art/speedtest/ping.txt",
            down = "https://jbvpn.art/speedtest/10mb.bin",
            up = "https://jbvpn.art/speedtest/up.php"
        )
    )

    /** Какая точка работает сейчас: запоминаем, чтобы не перебирать каждый раз. */
    @Volatile
    private var targetIndex = 0

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /**
     * Точки для честного TCP-пинга: IP-литералы, чтобы в замер не попадали DNS,
     * TLS и HTTP. Один connect() = один RTT через текущий туннель (или напрямую,
     * если VPN выключен). Название в UI остаётся «Пинг».
     */
    private data class PingTarget(val label: String, val host: String, val port: Int)

    private val PING_TARGETS = listOf(
        PingTarget("Cloudflare", "1.1.1.1", 443),
        PingTarget("Google", "8.8.8.8", 443)
    )

    @Volatile
    private var pingTargetIndex = 0

    private fun tcpPingOnce(target: PingTarget, timeoutMs: Int = 4_000): Int {
        val sock = Socket()
        try {
            val t0 = System.nanoTime()
            sock.connect(InetSocketAddress(target.host, target.port), timeoutMs)
            return ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        } finally {
            runCatching { sock.close() }
        }
    }

    /** Найти доступную точку TCP-пинга (первый успешный connect — прогрев). */
    private fun resolvePingTarget(): PingTarget? {
        val start = pingTargetIndex
        for (i in PING_TARGETS.indices) {
            val k = (start + i) % PING_TARGETS.size
            val t = PING_TARGETS[k]
            try {
                tcpPingOnce(t)
                if (k != pingTargetIndex) {
                    pingTargetIndex = k
                    Log.i("JBVpn", "ping: точка замера переключена на ${t.label}")
                }
                return t
            } catch (th: Throwable) {
                Log.w("JBVpn", "ping ${t.label}: ${th.javaClass.simpleName}: ${th.message}")
            }
        }
        return null
    }

    /** Статистика пинга: min/avg/max/jitter в мс, потери в процентах. */
    data class PingStats(
        val min: Int,
        val avg: Int,
        val max: Int,
        val jitter: Int,
        val lossPct: Int,
        val sent: Int,
        val received: Int,
        /** Все успешные замеры по порядку (мс) — для мини-графика в UI. */
        val samples: List<Int> = emptyList()
    ) {
        /** Оценка «годится ли канал» — для цветной плашки в UI. */
        val quality: String
            get() = when {
                received == 0 -> "нет связи"
                lossPct >= 25 -> "плохо"
                avg <= 60 && jitter <= 25 -> "отлично"
                avg <= 120 && jitter <= 60 -> "хорошо"
                else -> "слабый канал"
            }
    }

    /**
     * Выполнить операцию по первой живой точке замера; при ошибке — следующая.
     * Индекс запоминается, чтобы следующие замеры сразу шли по рабочей точке.
     */
    private fun <T> runWithFallback(op: (Target) -> T): T {
        var last: Throwable? = null
        val start = targetIndex
        for (i in TARGETS.indices) {
            val k = (start + i) % TARGETS.size
            val t = TARGETS[k]
            try {
                val result = op(t)
                if (k != targetIndex) {
                    targetIndex = k
                    Log.i("JBVpn", "speedtest: точка замера переключена на ${t.label}")
                }
                return result
            } catch (th: Throwable) {
                last = th
                Log.w("JBVpn", "speedtest ${t.label}: ${th.javaClass.simpleName}: ${th.message}")
            }
        }
        throw (last ?: IllegalStateException("нет доступных точек замера"))
    }

    /** Найти точку, которая отвечает, коротким запросом (без расхода трафика). */
    private fun resolveTarget(): Target? {
        val start = targetIndex
        for (i in TARGETS.indices) {
            val k = (start + i) % TARGETS.size
            val t = TARGETS[k]
            try {
                val req = Request.Builder()
                    .url(t.ping)
                    .header("Cache-Control", "no-cache")
                    .header("User-Agent", "JBVpn-speedtest/1")
                    .build()
                client.newCall(req).execute().use { resp ->
                    resp.body?.bytes()
                    if (resp.isSuccessful) {
                        targetIndex = k
                        return t
                    }
                }
            } catch (th: Throwable) {
                Log.w("JBVpn", "speedtest ping ${t.label}: ${th.javaClass.simpleName}: ${th.message}")
            }
        }
        return null
    }

    /**
     * Пинг: [count] замеров TCP-рукопожатия (connect) через текущий туннель.
     * Метрика — чистая сетевая задержка (1 RTT), без TLS/HTTP; в UI и журнале
     * по-прежнему называется «Пинг». Первый connect — прогрев точки и в
     * статистику не идёт.
     */
    suspend fun ping(count: Int = 6, onProgress: (Int) -> Unit = {}): PingStats = withContext(Dispatchers.IO) {
        onProgress(0)
        val target = resolvePingTarget()
            ?: return@withContext PingStats(0, 0, 0, 0, 100, count, 0)
        val samples = mutableListOf<Int>()
        var sent = 0
        for (i in 0 until count) {
            onProgress(i + 1)
            sent++
            val ms = try {
                tcpPingOnce(target)
            } catch (t: Throwable) {
                -1
            }
            if (ms >= 0) samples += ms
            // Небольшая пауза между пробами: так видно джиттер, а не поток подряд.
            kotlinx.coroutines.delay(180)
        }
        val n = samples.size
        if (n == 0) return@withContext PingStats(0, 0, 0, 0, 100, sent, 0)
        val avg = samples.average().roundToInt()
        val jitter = if (n < 2) 0 else
            samples.zipWithNext { a, b -> abs(a - b) }.average().roundToInt()
        val loss = ((sent - n) * 100.0 / sent.coerceAtLeast(1)).roundToInt()
        PingStats(
            min = samples.min(),
            avg = avg,
            max = samples.max(),
            jitter = jitter,
            lossPct = loss,
            sent = sent,
            received = n,
            samples = samples.toList()
        )
    }

    /**
     * Скачивание: читаем поток и считаем байты/время. Ограничение [DOWN_LIMIT]
     * и по времени (12 с) — на медленном канале замер не должен висеть минуту.
     * @return байт в секунду (0 при ошибке — ошибку бросаем исключением).
     */
    suspend fun download(onProgress: (Long) -> Unit = {}): Long = withContext(Dispatchers.IO) {
        runWithFallback { target ->
            val req = Request.Builder()
                .url("${target.down}${if (target.down.contains('?')) "&" else "?"}t=${System.nanoTime()}")
                .header("Cache-Control", "no-cache")
                .build()
            val t0 = System.nanoTime()
            var total = 0L
            val buf = ByteArray(64 * 1024)
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val stream = resp.body?.byteStream() ?: error("пустой ответ")
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    onProgress(total)
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                    if (total >= DOWN_LIMIT || elapsedMs > 12_000) break
                }
            }
            val secs = (System.nanoTime() - t0) / 1e9
            if (total <= 0 || secs <= 0.0) error("сервер не отдал данные")
            (total / secs).toLong()
        }
    }

    /**
     * Отдача: POST [bytes] случайных байт. Размер тела ограничен, чтобы замер
     * не съедал мобильный трафик; для оценки uplink этого достаточно.
     * @return байт в секунду.
     */
    suspend fun upload(bytes: Int = UP_BYTES, onProgress: (Long) -> Unit = {}): Long = withContext(Dispatchers.IO) {
        val body = ByteArray(bytes) { (it * 31 + 7).toByte() }
        runWithFallback { target ->
            val req = Request.Builder()
                .url(target.up)
                .header("Cache-Control", "no-cache")
                .post(body.toRequestBody("application/octet-stream".toMediaType()))
                .build()
            val t0 = System.nanoTime()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.bytes()
            }
            val secs = (System.nanoTime() - t0) / 1e9
            onProgress(bytes.toLong())
            if (secs <= 0.0) error("слишком быстрый ответ сервера")
            (bytes / secs).toLong()
        }
    }

    /** Байт/с → Мбит/с (одна цифра после запятой). */
    fun mbit(bytesPerSec: Long): String =
        String.format(java.util.Locale.US, "%.1f", bytesPerSec * 8.0 / 1_000_000.0)
}
