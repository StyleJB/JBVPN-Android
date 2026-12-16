package com.jbvpn.app.vpn

import android.util.Log
import libXray.DialerController
import libXray.LibXray
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Data-plane приложения: Xray-core (VLESS) через libXray.
 *
 * Поддерживаемые транспорты — все прогнаны через `xray run -test` на том же
 * xray-core (26.3.27), что вшит в сборку, поэтому заведомо невалидных ключей
 * конфига здесь нет:
 *  - `tcp` + `reality` (+ `xtls-rprx-vision`) — основной; предупреждений ядра 0;
 *  - `xhttp` + `reality|tls` (`mode` = auto|stream-up|packet-up) — то, что Xray 26.x
 *    сам рекомендует вместо ws/gRPC (H2/H3); предупреждений 0;
 *  - `ws` + `tls` и `grpc` + `tls` — работают, но ядро помечает их deprecated
 *    («migrate to XHTTP H2 & H3», «unnecessary costs»), поэтому держим их только
 *    для совместимости со старыми узлами.
 *
 * Схема работы:
 *  1. VpnService создаёт TUN (android.net.VpnService.Builder) и отдаёт его fd;
 *  2. fd передаётся ядру через env["xray.tun.fd"] в корне Xray-конфига;
 *  3. DialerController.protectFd() защищает исходящие сокеты ядра, чтобы они
 *     не ушли в собственный туннель (иначе петля);
 *  4. статистика читается с локального metrics-endpoint ядра (/debug/vars).
 *
 * Проверено на стенде: тот же конфиг (socks-инбаунд вместо tun) на Xray 26.3.27
 * реально пропускает трафик через узел VLESS/Reality.
 */
object XrayTunnel {

    /** Порт локального metrics-сервера ядра (только loopback). */
    const val METRICS_PORT = 49227

    /**
     * Локальный SOCKS-порт ядра. Нужен не для пользователя, а для честной проверки:
     * именно через него приложение делает контрольный запрос и убеждается, что трафик
     * реально выходит через узел (а не «Подключено» без интернета).
     */
    const val SOCKS_PORT = 10808

    private const val TUN_TAG = "tun-in"
    private const val PROBE_TAG = "probe-in"
    private const val PROXY_TAG = "proxy"

    /**
     * Контрольные адреса «есть ли интернет вообще».
     *
     * Раньше здесь был единственный `https://1.1.1.1/cdn-cgi/trace`. Это адрес
     * **Cloudflare**, а его диапазоны в РФ с июня 2025 блокируются/режутся у
     * операторов — то есть проба падала НЕ из-за отсутствия интернета, а из-за
     * самого контрольного адреса. Приложение в этот момент показывало
     * «не проходит и обычный HTTPS без VPN — интернета нет» и не пробовало другие
     * узлы, хотя сеть была рабочая. Теперь адреса НЕ Cloudflare и их несколько:
     * проходим, если ответил хотя бы один.
     */
    private val CONNECTIVITY_URLS = listOf(
        // Только HTTPS. Раньше первые адреса были http:// и Android с
        // network_security_config (cleartextTrafficPermitted=false) обрывал их
        // с UnknownServiceException: CLEARTEXT ... not permitted. Проба считала
        // это отказом сети, сторож объявлял «канал мёртв» и переподключался
        // каждые ~2 минуты при полностью рабочем туннеле.
        // 204 — самый дешёвый ответ: тело не передаётся вовсе.
        // Три адреса: пул из трёх потоков опрашивает их одной волной, без второго
        // круга таймаутов на мёртвом канале.
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://www.gstatic.com/generate_204",
        "https://detectportal.firefox.com/success.txt"
    )

    /**
     * Быстрый контрольный адрес для сторожевой проверки.
     *
     * Отдельный короткий список принципиален: сторож обязан укладываться в
     * секунды, а полный перебор с IP-эхом занимал до 17 секунд (ровно это видно
     * в отчёте с телефона: «проба: 16904 мс»). Пока проба «думает», туннель
     * считается непроверенным, и сторож принимает решения по устаревшим данным.
     */
    private val QUICK_PROBE_URLS = listOf(
        // HTTPS обязателен: см. комментарий к CONNECTIVITY_URLS выше.
        // Только Google-адреса: в отчёте 1.6.10 (Android 16, realme) сторож три
        // раза подряд получал SSLHandshakeException «connection closed» от
        // captive.apple.com и detectportal.firefox.com ПРИ ЖИВОМ туннеле
        // («трафик через TUN есть» за минуту до этого) и пересобирал рабочий
        // туннель. Домены-«каптивы» ради этого держать в быстрой пробе нельзя.
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://www.gstatic.com/generate_204",
        "https://www.google.com/generate_204"
    )

    /**
     * Адреса для показа внешнего IP. Тоже с запасом и тоже не только Cloudflare:
     * если единственный источник IP заблокирован, «Ваш IP» пустовал при живом туннеле.
     */
    private val IP_ECHO_URLS = listOf(
        "https://api.ipify.org",
        "https://ifconfig.me/ip",
        "https://ipinfo.io/ip"
    )

    private val IPV4_RE = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")

    /**
     * Таймауты прямой проверки узла.
     *
     * Было 3 с / 5 с, и в отчёте 1.6.15 (код 72, realme, мобильный оператор) это
     * давало ложные «узел недоступен»: за 40 с до вердикта та же проба до того же
     * узла показала «TCP 145 мс … TLS 4882 мс», а вердиктная упёрлась в 3000 мс
     * TCP и объявила узел мёртвым. Рукопожатие TLS на сотовой сети реально
     * занимает 4–6 с, поэтому дефолт обязан быть больше измеренного, а не
     * «чтобы не ждать зря».
     */
    private const val TCP_PROBE_TIMEOUT_MS = 20_000
    private const val TLS_PROBE_TIMEOUT_MS = 20_000

    /** Цели грубой проверки «сеть оператора жива»: только IP, без DNS и TLS. */
    private val TCP_ALIVE_TARGETS = listOf("1.1.1.1" to 443, "8.8.8.8" to 443, "77.88.8.8" to 443)

    /**
     * Минимальная версия ядра клиента, проверенная против боевых узлов.
     *
     * Узлы работают на Xray 26.9.30. В сборку вшит libXray с версией обёртки
     * v1.260327.1 (`app/libs/libxray.jar` + `libgojni.so`) — это версия ОБЁРТКИ,
     * а не ядра: на устройстве `xrayVersion` возвращает ядро **Xray 26.10.10**
     * (см. строку журнала «ядро: Xray 26.10.10»), то есть клиент даже новее узлов.
     * Живой тест с чистого IP подтвердил, что Reality с `xtls-rprx-vision`
     * проходит на этой версии, тогда как клиент 25.1.1 падает с
     * «REALITY: processed invalid connection». Поэтому НЕЛЬЗЯ откатывать
     * `app/libs/libxray.jar` и нативные библиотеки
     * `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/libgojni.so` ниже 26.3.27 —
     * иначе приложение перестанет подключаться к узлам, хотя сами узлы исправны.
     *
     * Фактическую версию ядра приложение пишет в журнал при каждом старте
     * (`Xray 26.x запущен на TunFd=…`) — по ней в отчёте с телефона сразу видно,
     * какой сборке принадлежит лог.
     */
    const val MIN_CORE_VERSION = "26.3.27"

    @Volatile
    var isRunning: Boolean = false
        private set

    /**
     * Разобранная vless://-ссылка.
     *
     * Поля с значениями по умолчанию добавлены для мульти-транспорта: старые
     * ссылки узлов (`type=tcp&security=reality`) разбираются ровно так же, как
     * раньше, а ws/gRPC/xhttp-ссылки приходят с `type`, `path`, `host`,
     * `serviceName`, `mode`, `alpn`.
     */
    class VlessLink(
        val uuid: String,
        val host: String,
        val port: Int,
        val network: String,
        val pbk: String,
        val sid: String,
        val sni: String,
        val fp: String,
        val flow: String,
        val spx: String,
        /** reality | tls | none */
        val security: String = "reality",
        /** ws / xhttp: путь; по умолчанию "/" */
        val path: String = "/",
        /** ws: Host-заголовок; xhttp: host — обычно совпадает с SNI */
        val wsHost: String = "",
        /** grpc: имя сервиса */
        val serviceName: String = "",
        /** xhttp: auto | stream-up | packet-up */
        val mode: String = "auto",
        /** tls: список ALPN (например h2, http/1.1) */
        val alpn: List<String> = emptyList(),
        /**
         * tls: ссылка требует `allowInsecure`/`insecure`.
         *
         * В Xray 26.x этот ключ УДАЛЁН: конфиг с ним ядро не грузит вообще
         * («The feature "allowInsecure" has been removed and migrated to
         * "pinnedPeerCertSha256"»). Поэтому держим флаг только для журнала и
         * НИКОГДА не пишем в конфиг; замена — [pinnedPeerCertSha256] и
         * [verifyPeerCertByName].
         */
        val allowInsecure: Boolean = false,
        /** tls: SHA256 сертификата узла (hex, 64 символа) — замена allowInsecure */
        val pinnedPeerCertSha256: String = "",
        /** tls: проверять сертификат по этому имени (нужно, когда в ссылке IP) */
        val verifyPeerCertByName: String = "",
        /** mux.cool на аутбаунде — снижает число TCP-соединений к узлу */
        val mux: Boolean = false,
        val muxConcurrency: Int = 8
    ) {
        /**
         * flow (`xtls-rprx-vision`) применим ТОЛЬКО к raw-TCP: ядро отвергает
         * конфиг с flow на ws/gRPC/xhttp, поэтому для остальных транспортов
         * поле принудительно пустое.
         */
        val effectiveFlow: String get() = if (network == "tcp") flow else ""

        /**
         * mux.cool несовместим с `xtls-rprx-vision`: ядро отвергает такой конфиг
         * целиком, и подключение падает ещё до сети. Поэтому mux применяем только
         * когда vision не используется, а конфликт показываем в журнале.
         */
        val effectiveMux: Boolean get() = mux && effectiveFlow.isEmpty()

        /** Хост для ws/xhttp: заданный явно, иначе SNI. */
        val transportHost: String get() = wsHost.ifBlank { sni }

        /**
         * SHA256 сертификата узла в том виде, в каком его примет ядро: только
         * валидный hex из 64 символов. Иначе ядро падает с «incorrect
         * pinnedPeerCertSha256 length», поэтому мусор из ссылки отбрасываем.
         */
        val pin: String
            get() = pinnedPeerCertSha256.replace(":", "").trim().lowercase()
                .takeIf { it.length == 64 && it.all { c -> c in "0123456789abcdef" } } ?: ""

        /** Однострочное описание для журнала: какой транспорт реально поднимаем. */
        fun describe(): String = buildString {
            append(network).append('/').append(security)
            if (effectiveFlow.isNotEmpty()) append('+').append(effectiveFlow)
            append(' ').append(host).append(':').append(port)
            // Путь обязателен для ws/xhttp: без него в отчёте не видно, в какой
            // именно инбаунд ушёл клиент (у узлов /jbws, /jbws2, /jbws3, /jbws4),
            // и жалоба «ws не работает» проверяется наугад.
            if (network == "ws" || network == "xhttp") {
                append(' ').append(if (path.isBlank()) "/" else path)
            }
            append(" sni=").append(sni)
            if (alpn.isNotEmpty()) append(" alpn=").append(alpn.joinToString(","))
            if (effectiveMux) append(" mux=").append(muxConcurrency)
            if (mux && !effectiveMux) append(" mux=отключён(vision)")
        }

        /**
         * Замечания по транспорту — их видно в журнале приложения сразу после
         * разбора ссылки, до попытки подключения. Так «узкий» транспорт из
         * панели не превращается в загадку при разборе жалобы.
         */
        fun warnings(): List<String> = buildList {
            // ws намеренно НЕ ругаем: это наш штатный резервный транспорт через
            // TLS-фасад (wss.jbvpn.ru + nginx → релей на узлы). Предупреждение
            // «ws deprecated в Xray 26.x — лучше xhttp» пугало в журнале и в
            // отчётах с телефона, хотя ядро ws поддерживает, а xhttp на узлах
            // не поднят — советовать нечего.
            if (network == "grpc") add("gRPC помечен в Xray 26.x как deprecated — лучше xhttp")
            if (mux && effectiveFlow.isNotEmpty()) {
                add("mux несовместим с flow=$flow — mux отключён, иначе ядро отвергло бы конфиг")
            }
            if (flow.isNotEmpty() && effectiveFlow.isEmpty()) {
                add("flow=$flow поддержан только на tcp — для $network сброшен")
            }
            if (security == "tls" && allowInsecure && pin.isEmpty()) {
                add(
                    "ссылка требует allowInsecure, но Xray 26.x удалил этот ключ " +
                        "(конфиг с ним не грузится вообще) — попросите узел отдать " +
                        "pcs=<SHA256 сертификата>"
                )
            }
            if (security == "tls" && pin.isNotEmpty()) add("сертификат узла закреплён по SHA256")
            if (security == "tls" && pinnedPeerCertSha256.isNotEmpty() && pin.isEmpty()) {
                add("pcs в ссылке не похож на SHA256-hex — закрепление пропущено")
            }
            if (security == "reality" && pbk.isBlank()) add("reality без publicKey — подключение не пройдёт")
        }
    }

    /** Приводим `type` из ссылки к тому, что понимает ядро. */
    private fun normalizeNetwork(type: String): String = when (type.lowercase()) {
        "tcp", "raw", "http" -> "tcp"
        "ws", "websocket" -> "ws"
        "grpc", "gun" -> "grpc"
        "xhttp", "splithttp" -> "xhttp"
        else -> "tcp"
    }

    private fun normalizeSecurity(security: String?): String = when (security?.lowercase()) {
        "reality" -> "reality"
        "tls", "xtls" -> "tls"
        else -> "none"
    }

    /**
     * Разбор vless://-ссылки.
     *
     * Базовый вид (боевые узлы):
     *   vless://uuid@host:port?type=tcp&security=reality&pbk=..&sid=..&sni=..&fp=..&flow=..
     * Транспортные варианты:
     *   ...?type=ws&security=tls&path=/p&host=example.com&alpn=h2,http/1.1
     *   ...?type=grpc&security=tls&serviceName=grpcsvc
     *   ...?type=xhttp&security=tls&path=/x&host=example.com&mode=stream-up
     */
    fun parse(url: String): VlessLink? {
        val raw = url.trim()
        if (raw.startsWith("hysteria2://", ignoreCase = true) ||
            raw.startsWith("hy2://", ignoreCase = true)
        ) {
            return parseHysteria(raw)
        }
        if (!raw.startsWith("vless://", ignoreCase = true)) return null
        return try {
            val uri = URI(raw)
            val uuid = uri.rawUserInfo?.let { URLDecoder.decode(it, "UTF-8") } ?: return null
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 443
            val q = HashMap<String, String>()
            uri.rawQuery?.split('&')?.forEach { pair ->
                if (pair.isEmpty()) return@forEach
                val i = pair.indexOf('=')
                if (i <= 0) return@forEach
                val k = pair.substring(0, i).lowercase()
                val v = URLDecoder.decode(pair.substring(i + 1), "UTF-8")
                q[k] = v
            }
            val network = normalizeNetwork(q["type"] ?: q["net"] ?: "tcp")
            val alpn = (q["alpn"] ?: "")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            // Для ws/xhttp `host` — это и Host-заголовок, и (обычно) SNI.
            val transportHost = q["host"] ?: ""
            VlessLink(
                uuid = uuid,
                host = host,
                port = port,
                network = network,
                pbk = q["pbk"] ?: q["publickey"] ?: "",
                sid = q["sid"] ?: q["shortid"] ?: "",
                sni = q["sni"] ?: transportHost.ifBlank { host },
                fp = q["fp"] ?: q["fingerprint"] ?: "chrome",
                flow = q["flow"] ?: "",
                spx = q["spx"] ?: q["spiderx"] ?: "/",
                security = normalizeSecurity(q["security"]),
                path = q["path"] ?: "/",
                wsHost = transportHost,
                serviceName = q["servicename"] ?: q["serviceName"] ?: "",
                // Ядро знает ровно эти режимы xhttp; мусор в mode роняет конфиг.
                mode = (q["mode"] ?: "auto").lowercase()
                    .takeIf { it in setOf("auto", "stream-up", "packet-up", "stream-one") } ?: "auto",
                alpn = alpn,
                allowInsecure = (q["allowinsecure"] ?: q["insecure"] ?: "").lowercase() in setOf("1", "true"),
                pinnedPeerCertSha256 = q["pcs"] ?: q["pinnedpeercertsha256"] ?: q["pinsha256"] ?: "",
                verifyPeerCertByName = q["vcn"] ?: q["verifypeercertbyname"] ?: "",
                mux = (q["mux"] ?: "").lowercase() in setOf("1", "true"),
                muxConcurrency = q["muxconcurrency"]?.toIntOrNull()?.coerceIn(1, 128) ?: 8
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Разбор `hysteria2://uuid@host:8443?sni=...&insecure=0#name`.
     *
     * Отдельного ядра не нужно: Xray 26.x умеет Hysteria2 как транспорт
     * (`protocol: hysteria` + `hysteriaSettings`), поэтому ссылка едет по тому же
     * пути, что и VLESS, — TUN, SOCKS-проба, статистика и Kill Switch общие.
     */
    private fun parseHysteria(raw: String): VlessLink? {
        return try {
            val uri = URI(raw)
            val auth = uri.rawUserInfo?.let { URLDecoder.decode(it, "UTF-8") } ?: return null
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 8443
            val q = HashMap<String, String>()
            uri.rawQuery?.split('&')?.forEach { pair ->
                if (pair.isEmpty()) return@forEach
                val i = pair.indexOf('=')
                if (i <= 0) return@forEach
                val k = pair.substring(0, i).lowercase()
                q[k] = URLDecoder.decode(pair.substring(i + 1), "UTF-8")
            }
            val alpn = (q["alpn"] ?: "")
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            VlessLink(
                uuid = auth,
                host = host,
                port = port,
                network = "hysteria",
                pbk = "",
                sid = "",
                sni = q["sni"] ?: host,
                fp = q["fp"] ?: "chrome",
                flow = "",
                spx = "/",
                security = "tls",
                alpn = alpn,
                allowInsecure = (q["insecure"] ?: q["allowinsecure"] ?: "")
                    .lowercase() in setOf("1", "true")
            )
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Xray-конфиг: TUN-инбаунд + VLESS-аутбаунд (транспорт из ссылки) + metrics.
     *
     * @param forceIpv4 резолвить адрес узла только в IPv4
     *   (`sockopt.domainStrategy=UseIPv4`). На сотовых сетях IPv6-маршрут до узла
     *   часто присутствует, но трафик по нему дропается — тогда ядро «висит» на
     *   неверной семье адресов вместо подключения. Проверено ядром: ключ принят.
     */
    fun buildConfig(
        link: VlessLink,
        tunFd: Int,
        dns: String,
        forceIpv4: Boolean = false
    ): String {
        val tunSettings = JSONObject()
            .put("name", "tun0")
            .put("mtu", 1400)
            .put("gateway", JSONArray().put("10.8.0.1/32"))
            .put("dns", JSONArray().put(dns))

        val tunInbound = JSONObject()
            .put("tag", TUN_TAG)
            .put("protocol", "tun")
            .put("settings", tunSettings)

        // Второй инбаунд — loopback-SOCKS: через него идёт контрольная проба трафика.
        // Наружу порт не слушает (127.0.0.1), трафик по нему уходит теми же правилами в proxy.
        val socksInbound = JSONObject()
            .put("tag", PROBE_TAG)
            .put("listen", "127.0.0.1")
            .put("port", SOCKS_PORT)
            .put("protocol", "socks")
            .put("settings", JSONObject()
                .put("auth", "noauth")
                .put("udp", false))

        val proxy: JSONObject
        if (link.network == "hysteria") {
            // Hysteria 2 — штатный outbound Xray 26.x. Сертификат узла выписан
            // на wss.jbvpn.art, поэтому SNI берём из ссылки, а адрес — публичный
            // IP конкретной локации: каждая нода выходит через свою страну.
            val hyTls = JSONObject().put("serverName", link.sni)
            if (link.alpn.isNotEmpty()) hyTls.put("alpn", JSONArray(link.alpn))
            proxy = JSONObject()
                .put("tag", PROXY_TAG)
                .put("protocol", "hysteria")
                .put("settings", JSONObject()
                    .put("version", 2)
                    .put("address", link.host)
                    .put("port", link.port))
                .put("streamSettings", JSONObject()
                    .put("network", "hysteria")
                    .put("security", "tls")
                    .put("tlsSettings", hyTls)
                    .put("hysteriaSettings", JSONObject()
                        .put("version", 2)
                        .put("auth", link.uuid)))
        } else {
            val user = JSONObject()
                .put("id", link.uuid)
                .put("encryption", "none")
            // flow только для raw-TCP: иначе ядро отвергнет конфиг целиком.
            if (link.effectiveFlow.isNotEmpty()) user.put("flow", link.effectiveFlow)

            val vnext = JSONObject()
                .put("address", link.host)
                .put("port", link.port)
                .put("users", JSONArray().put(user))

            val stream = JSONObject()
                .put("network", link.network)
                .put("security", link.security)

            when (link.security) {
                "reality" -> stream.put("realitySettings", JSONObject()
                    .put("serverName", link.sni)
                    .put("fingerprint", link.fp)
                    .put("publicKey", link.pbk)
                    .put("shortId", link.sid)
                    .put("spiderX", link.spx))
                "tls" -> {
                    val tls = JSONObject()
                        .put("serverName", link.sni)
                        .put("fingerprint", link.fp)
                    if (link.alpn.isNotEmpty()) tls.put("alpn", JSONArray(link.alpn))
                    // allowInsecure в 26.x удалён — конфиг с ним не грузится ЦЕЛИКОМ,
                    // поэтому в конфиг он не попадает никогда. Замена: закрепление
                    // сертификата узла по SHA256 (pcs=) или проверка по имени (vcn=).
                    if (link.pin.isNotEmpty()) tls.put("pinnedPeerCertSha256", link.pin)
                    if (link.verifyPeerCertByName.isNotEmpty()) {
                        tls.put("verifyPeerCertByName", link.verifyPeerCertByName)
                    }
                    stream.put("tlsSettings", tls)
                }
            }

            when (link.network) {
                // Xray 26.x: у ws `host` — самостоятельное поле; старый headers.Host
                // помечен ядром как deprecated и будет удалён.
                "ws" -> stream.put("wsSettings", JSONObject()
                    .put("path", link.path)
                    .put("host", link.transportHost))
                "grpc" -> stream.put("grpcSettings", JSONObject()
                    .put("serviceName", link.serviceName)
                    .put("multiMode", false))
                "xhttp" -> stream.put("xhttpSettings", JSONObject()
                    .put("path", link.path)
                    .put("host", link.transportHost)
                    .put("mode", link.mode))
                else -> stream.put("tcpSettings", JSONObject()
                    .put("header", JSONObject().put("type", "none")))
            }

            val vlessProxy = JSONObject()
                .put("tag", PROXY_TAG)
                .put("protocol", "vless")
                .put("settings", JSONObject().put("vnext", JSONArray().put(vnext)))
                .put("streamSettings", stream)

            if (link.effectiveMux) {
                vlessProxy.put("mux", JSONObject()
                    .put("enabled", true)
                    .put("concurrency", link.muxConcurrency))
            }
            proxy = vlessProxy
        }

        if (link.network != "hysteria") {
            val sockopt = JSONObject()
                .put("tcpNoDelay", true)
                .put("tcpFastOpen", false)
            // Keepalive на исходящих TCP к узлу: без него NAT/оператор выбрасывают
            // «молчащее» соединение через 5–15 минут простоя, и туннель умирает ровно
            // тогда, когда телефон лежит в кармане. Имена полей — из sockopt Xray
            // (проверено `xray run -test`): idle/interval в секундах, userTimeout в мс.
                .put("tcpKeepAliveIdle", 30)
                .put("tcpKeepAliveInterval", 10)
            // Было 60 с: после смены сети (Wi-Fi → LTE) исходящее соединение к узлу
            // уходило в мёртвый путь, и ядро ждало подтверждений минуту, прежде чем
            // переоткрыть сокет — снаружи это выглядело как «VPN завис». 10 с —
            // компромисс: короткий сбой связи (метро, лифт) ещё переживаем, а
            // реально мёртвый путь отваливается за секунды.
                .put("tcpUserTimeout", 10_000)
            if (forceIpv4) sockopt.put("domainStrategy", "UseIPv4")
            proxy.put("sockopt", sockopt)
        }

        val outbounds = JSONArray()
            .put(proxy)
            .put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
            .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))

        val rules = JSONArray()
            .put(JSONObject()
                .put("type", "field")
                // Приватные/локальные сети — мимо туннеля.
                // Явные CIDR, а не geoip:private: geoip.dat в APK нет.
                .put("ip", JSONArray()
                    .put("10.0.0.0/8")
                    .put("172.16.0.0/12")
                    .put("192.168.0.0/16")
                    .put("127.0.0.0/8")
                    .put("169.254.0.0/16")
                    .put("224.0.0.0/4")
                    .put("fc00::/7")
                    .put("fe80::/10"))
                .put("outboundTag", "direct"))
            .put(JSONObject()
                .put("type", "field")
                .put("network", "tcp,udp")
                .put("outboundTag", PROXY_TAG))

        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            // fd известен только в рантайме — ядро читает его отсюда
            .put("env", JSONObject().put("xray.tun.fd", tunFd.toString()))
            .put("stats", JSONObject())
            .put("metrics", JSONObject().put("listen", "127.0.0.1:$METRICS_PORT"))
            .put("policy", JSONObject().put("system", JSONObject()
                .put("statsInboundUplink", true)
                .put("statsInboundDownlink", true)
                .put("statsOutboundUplink", true)
                .put("statsOutboundDownlink", true)))
            .put("inbounds", JSONArray().put(tunInbound).put(socksInbound))
            .put("outbounds", outbounds)
            .put("routing", JSONObject()
                .put("domainStrategy", "AsIs")
                .put("rules", rules))
            .toString()
    }

    /**
     * Поднять ядро на готовом TUN-fd.
     * @param forceIpv4 гнать трафик к узлу только по IPv4 (сотовая сеть).
     * @param protectFd VpnService.protect(int) — защита сокетов ядра.
     * @return версия ядра (для диагностики в UI).
     */
    fun start(
        link: VlessLink,
        tunFd: Int,
        dns: String,
        forceIpv4: Boolean = false,
        protectFd: (Int) -> Boolean
    ): String {
        // Новое ядро нельзя поднимать поверх старого: процесс уже держит порты
        // metrics/SOCKS, runXray упадёт на занятом порту, а UI покажет это как
        // «не удалось подключиться» и уведёт пользователя на другой узел.
        // Проверяем не только свой флаг, но и сами порты: isRunning мог разойтись
        // с реальностью, если ядро упало само или поднялось наполовину.
        if (isRunning || !portFree(METRICS_PORT) || !portFree(SOCKS_PORT)) {
            Log.w("JBVpn", "start() при занятых портах (isRunning=$isRunning) — гашу старое ядро")
            stopHard()
        }
        runCatching { LibXray.touch() }

        val controller = DialerController { fd -> protectFd(fd.toInt()) }
        LibXray.registerDialerController(controller)
        LibXray.registerListenerController(controller)
        // Go-резолвер внутри процесса должен ходить через DNS VPN и мимо туннеля
        runCatching { LibXray.setDNS(controller, dns.withPort()) }

        val payload = JSONObject().put("xrayJson", buildConfig(link, tunFd, dns, forceIpv4))
        val request = JSONObject()
            .put("apiVersion", LibXray.LibXrayAPIVersion)
            .put("method", "runXray")
            .put("payload", payload)

        val response = JSONObject(LibXray.invoke(request.toString()))
        if (!response.optBoolean("success", false)) {
            val err = response.optString("error").ifBlank { "Xray вернул ошибку" }
            // Полу-поднятый процесс не должен держать порты для следующей попытки.
            runCatching { stop() }
            throw IllegalStateException(err)
        }
        isRunning = true
        return version()
    }

    /**
     * Останов ядра + сброс DNS-резолвера процесса.
     *
     * stopXray вызывается ВСЕГДА, а не только когда мы считаем ядро живым: флаг
     * isRunning может разойтись с реальностью (ядро упало само или поднялось
     * наполовину), и тогда пропущенный останов оставляет слушателей на портах
     * 49227/10808 — следующая попытка поднять ядро падает на занятом порту.
     */
    fun stop() {
        runCatching {
            val req = JSONObject()
                .put("apiVersion", LibXray.LibXrayAPIVersion)
                .put("method", "stopXray")
            LibXray.invoke(req.toString())
        }
        runCatching { LibXray.resetDNS() }
        isRunning = false
    }

    /** Свободен ли локальный порт — значит, ядро действительно отпустило слушателя. */
    private fun portFree(port: Int): Boolean = try {
        java.net.ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", port))
        }
        true
    } catch (t: Throwable) {
        false
    }

    /**
     * Жёсткий останов: гасит ядро и ждёт, пока освободятся порты metrics и SOCKS.
     * Обязателен перед стартом нового ядра (смена узла, переподключение, повтор
     * при Kill Switch) — иначе новый процесс встаёт на занятые порты и падает.
     *
     * @return true, если оба порта освободились за отведённое время.
     */
    fun stopHard(tries: Int = 10, waitMs: Long = 120): Boolean {
        stop()
        var free = false
        repeat(tries) {
            val metricsFree = portFree(METRICS_PORT)
            val socksFree = portFree(SOCKS_PORT)
            free = metricsFree && socksFree
            if (free) return true
            Log.w("JBVpn", "ждём освобождения портов: metrics=$metricsFree socks=$socksFree")
            try {
                Thread.sleep(waitMs)
            } catch (t: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return free
    }

    /** Версия ядра: устойчиво к разной форме ответа. */
    fun version(): String = try {
        val req = JSONObject()
            .put("apiVersion", LibXray.LibXrayAPIVersion)
            .put("method", "xrayVersion")
        val res = JSONObject(LibXray.invoke(req.toString()))
        val data = res.optJSONObject("data")
        val v = when {
            data == null -> null
            data.opt("version") is String -> data.optString("version")
            data.optJSONObject("version") != null -> data.optJSONObject("version")?.optString("version")
            else -> null
        }
        "Xray ${v ?: "26.x"}"
    } catch (e: Exception) {
        "Xray"
    }

    /** Суммарные счётчики трафика с /debug/vars. */
    data class Counters(val up: Long, val down: Long)

    /** Парсит ответ expvar: stats.outbound.proxy.{uplink,downlink}. */
    fun parseCounters(body: String): Counters {
        var up = 0L
        var down = 0L
        runCatching {
            val root = JSONObject(body)
            val stats = root.optJSONObject("stats") ?: return@runCatching
            // Формат /debug/vars (Xray 26.x): stats.{inbound,outbound,user}<tag>.{uplink,downlink}.
            // Туннельный трафик берём с outbound "proxy"; если его нет — суммируем inbound.
            val proxy = stats.optJSONObject("outbound")?.optJSONObject(PROXY_TAG)
            if (proxy != null) {
                up += proxy.optLong("uplink")
                down += proxy.optLong("downlink")
            } else {
                val inbound = stats.optJSONObject("inbound")
                if (inbound != null) {
                    for (tag in inbound.keys()) {
                        // probe-in — наш собственный контрольный трафик, в статистике не нужен
                        if (tag == PROBE_TAG) continue
                        val t = inbound.optJSONObject(tag) ?: continue
                        up += t.optLong("uplink")
                        down += t.optLong("downlink")
                    }
                }
            }
        }
        return Counters(up, down)
    }

    // ---------------------------------------------------------------- проба трафика

    /** Результат контрольной проверки: идёт ли трафик через узел и какой у него выходной IP. */
    data class Probe(
        val ok: Boolean,
        val exitIp: String?,
        val latencyMs: Long,
        val detail: String
    )

    @Volatile
    private var probeClient: OkHttpClient? = null

    /**
     * Сбросить пулы соединений контрольных клиентов.
     *
     * После смены сети старые keep-alive соединения в пуле держат сокеты на
     * прежний маршрут: проба пытается переиспользовать такое соединение,
     * получает сброс, и вердикт «нет связи» приходит при живом туннеле
     * (отчёт 30.11 20:46). Вызывается вместе со сбросом кэша DNS.
     */
    fun resetProbeClients() {
        for (c in listOfNotNull(probeClient, fastClient, ipClient)) {
            runCatching { c.dispatcher.cancelAll() }
            runCatching { c.connectionPool.evictAll() }
        }
    }

    /**
     * Резолвер «только IPv4» для контрольных запросов.
     *
     * Зачем это нужно (найдено по логу с телефона на МТС): в режиме «сначала IPv4»
     * TUN несёт только IPv4, а IPv6-адрес на интерфейсе оператора живой и уходит
     * МИМО туннеля. Проба, выбравшая AAAA-адрес контрольного сервера, отвечала
     * 2xx напрямую (утечка), и приложение писало «трафик проверен: да», хотя в
     * туннеле не шло ничего. С IPv4-only резолвером ответ 2xx может прийти только
     * из туннеля — то есть проверка снова что-то значит.
     *
     * Потерь нет: у всех контрольных адресов (gstatic, apple, cloudflare, ifconfig)
     * есть A-записи, а узел всё равно IPv4.
     */
    private val IPV4_ONLY_DNS: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            InetAddress.getAllByName(hostname).filterIsInstance<Inet4Address>()
                .ifEmpty { throw java.net.UnknownHostException("нет IPv4-адреса: $hostname") }
    }

    private fun client(): OkHttpClient {
        probeClient?.let { return it }
        val created = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SOCKS_PORT)))
            .dns(IPV4_ONLY_DNS)
            // Таймауты намеренно короткие: живой туннель отвечает за <1 c, а «мёртвая»
            // ступень лестницы должна падать быстро, иначе проба съедает общий бюджет
            // подключения (TOTAL_BUDGET_MS) и пользователь ждёт впустую.
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        probeClient = created
        return created
    }

    /**
     * Клиент для сторожевой проверки: жёстко короткие таймауты (3 c на запрос).
     *
     * Live-туннель отвечает за 200–600 мс. Если ответа нет за 3 секунды, канал
     * для сторожа мёртв — и ждать 8 секунд, как в общем клиенте, незачем: за это
     * время пользователь уже видит «интернета нет».
     */
    @Volatile
    private var fastClient: OkHttpClient? = null

    private fun fast(): OkHttpClient {
        fastClient?.let { return it }
        val created = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SOCKS_PORT)))
            .dns(IPV4_ONLY_DNS)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        fastClient = created
        return created
    }

    /**
     * Внешний IP отдельным клиентом и с коротким бюджетом.
     *
     * Раньше IP добывался тем же клиентом с callTimeout 8 c и ПОследовательно по
     * трём адресам: при заблокированных источниках это добавляло к пробе до
     * 24 секунд. IP нужен только для надписи в интерфейсе — он не должен
     * задерживать вердикт «туннель живой».
     */
    @Volatile
    private var ipClient: OkHttpClient? = null

    private fun ipHttp(): OkHttpClient {
        ipClient?.let { return it }
        val created = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SOCKS_PORT)))
            .dns(IPV4_ONLY_DNS)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(2500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
        ipClient = created
        return created
    }

    /** Извлекает внешний IP из ответа /cdn-cgi/trace. */
    private fun exitIpOf(body: String): String? = body.lineSequence()
        .firstOrNull { it.startsWith("ip=") }
        ?.substringAfter('=')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    /** Похоже ли значение на IP-адрес (а не на HTML или текст ошибки). */
    private fun looksLikeIp(value: String): Boolean {
        val v = value.trim()
        if (IPV4_RE.matches(v)) return true
        return v.contains(':') && v.length in 3..45 &&
            v.all { it.isDigit() || it in "abcdefABCDEF" || it == ':' || it == '.' }
    }

    /** Один запрос: код ответа и тело. */
    private fun get(client: OkHttpClient, url: String, userAgent: String): Pair<Int, String> =
        client.newCall(Request.Builder().url(url).header("User-Agent", userAgent).build())
            .execute().use { r -> r.code to r.body?.string().orEmpty() }

    /**
     * Внешний IP — украшение отчёта, а НЕ признак живости сети.
     *
     * Раньше IP брался только из Cloudflare-адреса, и если тот заблокирован,
     * «Ваш IP» пустовал при полностью рабочем туннеле. Теперь источников
     * несколько, а null означает лишь «не узнали», но не «интернета нет».
     */
    private fun currentExitIp(client: OkHttpClient, userAgent: String): String? {
        // Общий бюджет на все источники: 4 c. Не узнали IP — не беда, узнаем позже.
        val deadline = System.currentTimeMillis() + 4_000
        for (url in IP_ECHO_URLS) {
            if (System.currentTimeMillis() > deadline) break
            try {
                val (code, body) = get(ipHttp(), url, userAgent)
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
     * Контрольный запрос: перебираем CONNECTIVITY_URLS, пока какой-нибудь не ответит
     * 2xx. Живым считается туннель, через который прошёл ХОТЯ БЫ ОДИН контрольный
     * адрес — блокировка одного из них (например, Cloudflare в РФ) не должна
     * выглядеть как «интернета нет».
     */
    private fun runProbe(
        client: OkHttpClient,
        userAgent: String,
        throughTunnel: Boolean,
        withIp: Boolean = true
    ): Probe {
        val started = System.currentTimeMillis()
        // Общий бюджет пробы. Раньше адреса перебирались по очереди, и на медленном
        // канале (отчёт с телефона: RTT ~470 мс) первый контрольный запрос занимал
        // 5.5 с. Теперь адреса опрашиваются параллельно — вердикт по первому 2xx.
        val deadline = started + 9_000
        val details = java.util.Collections.synchronizedList(mutableListOf<String>())
        val success = java.util.concurrent.atomic.AtomicBoolean(false)
        val pending = java.util.concurrent.atomic.AtomicInteger(CONNECTIVITY_URLS.size)
        val allDone = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(3, CONNECTIVITY_URLS.size))
        try {
            CONNECTIVITY_URLS.forEach { url ->
                pool.execute {
                    try {
                        if (success.get()) return@execute
                        val (code, _) = get(client, url, userAgent)
                        if (code in 200..299) {
                            success.set(true)
                            allDone.countDown()
                        } else {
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
            allDone.await(maxOf(0L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS)
        } finally {
            pool.shutdownNow()
        }
        if (success.get()) {
            val exitIp = if (withIp) currentExitIp(client, userAgent) else null
            return Probe(true, exitIp, System.currentTimeMillis() - started, "ok")
        }
        val lastDetail = details.joinToString("; ").ifEmpty { "контрольные адреса недоступны" }
        Log.w(
            "JBVpn",
            "проба (${if (throughTunnel) "через туннель" else "напрямую"}) не прошла ни по одному адресу: $lastDetail"
        )
        return Probe(false, null, System.currentTimeMillis() - started, lastDetail)
    }

    /**
     * Контрольный запрос ЧЕРЕЗ туннель (SOCKS на локальный порт ядра). Успешный
     * ответ = трафик действительно уходит в узел, а не «Подключено» без интернета.
     */
    fun probe(): Probe {
        if (!isRunning) return Probe(false, null, 0, "ядро не запущено")
        return runProbe(client(), "JBVpn-probe/1", throughTunnel = true)
    }

    /**
     * Сторожевая проверка: 1–2 адреса, короткие таймауты, без запроса IP.
     * Возвращает вердикт за ~3 c в худшем случае (раньше — до 17 c).
     */
    /**
     * HTTPS-запрос сторожа с ОДНИМ повтором.
     *
     * «Сброс соединения» по всем контрольным адресам бывает разовым: это
     * фильтр/очередь на новой сети, а не мёртвый туннель. В отчёте 30.11 20:46
     * проба получила сброс по пяти адресам, а через 10 с тот же канал ответил
     * «ок» за 476 мс. Повтор идёт на уникальный адрес (`?t=`), чтобы ответ не
     * пришёл из кэша, и стоит не больше 2–3 с.
     */
    private fun quickGet(client: OkHttpClient, url: String, userAgent: String): Pair<Int, String>? {
        try {
            return get(client, url, userAgent)
        } catch (first: Throwable) {
            Log.w("JBVpn", "probe retry: ${first.javaClass.simpleName}: ${first.message ?: "нет данных"}")
        }
        try {
            Thread.sleep(200)
            val u = url + (if (url.contains('?')) "&" else "?") + "t=" + System.nanoTime()
            return get(client, u, userAgent)
        } catch (second: Throwable) {
            Log.w("JBVpn", "probe: ${second.javaClass.simpleName}: ${second.message ?: "нет данных"}")
            return null
        }
    }

    fun quickProbe(): Probe {
        if (!isRunning) return Probe(false, null, 0, "ядро не запущено")
        val started = System.currentTimeMillis()
        var lastDetail = "контрольные адреса недоступны"
        for (url in QUICK_PROBE_URLS) {
            val res = quickGet(fast(), url, "JBVpn-watchdog/1")
            if (res == null) {
                lastDetail = "соединение сброшено, повтор тоже ($url)"
                continue
            }
            val (code, _) = res
            if (code in 200..299) {
                return Probe(true, null, System.currentTimeMillis() - started, "ok")
            }
            lastDetail = "HTTP $code ($url)"
        }
        // Ни один HTTPS-контроль не ответил. Это ещё НЕ значит, что туннель мёртв:
        // в отчёте 1.6.10 сторож получал SSLHandshakeException от контрольных
        // доменов при живом канале. Поэтому последним шагом проверяем сам канал
        // грубо и без TLS — обычный TCP-коннект через SOCKS-инбаунд ядра. Если
        // ядро открывает TCP до чужого адреса, транспорт возит, и рвать сессию
        // из-за капризов контрольных доменов нельзя.
        if (socksTcpOk()) {
            return Probe(
                true, null, System.currentTimeMillis() - started,
                "ok (TCP через ядро; HTTP-контроль не ответил: $lastDetail)"
            )
        }
        return Probe(false, null, System.currentTimeMillis() - started, lastDetail)
    }

    /**
     * TCP-коннект через SOCKS-порт ядра по голым IP (без DNS и без TLS).
     *
     * Нужен как «второе мнение» сторожа: HTTPS-проба может упасть на рукопожатии
     * с конкретным доменом, хотя канал жив. Адреса — любые публичные DNS-over-TLS
     * (1.1.1.1:443, 8.8.8.8:443): если хоть один открылся, ядро выпускает трафик.
     */
    private fun socksTcpOk(): Boolean {
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", SOCKS_PORT))
        for ((host, port) in listOf("1.1.1.1" to 443, "8.8.8.8" to 443)) {
            val sock = Socket(proxy)
            try {
                sock.connect(InetSocketAddress(host, port), 3_000)
                if (sock.isConnected) return true
            } catch (_: Throwable) {
                // пробуем следующий адрес
            } finally {
                runCatching { sock.close() }
            }
        }
        return false
    }

    /** Отдельно: узнать внешний IP (для надписи в UI), короткий бюджет. */
    fun fetchExitIp(): String? = currentExitIp(ipHttp(), "JBVpn-ip/1")

    /**
     * Тот же контрольный запрос, но В ОБХОД нашего туннеля — системным стеком.
     *
     * Сокет создаётся здесь и защищается снаружи (`VpnService.protect(Socket)`),
     * поэтому пакеты уходят напрямую оператору, а не в TUN. Нужен для вердикта
     * при полном сбое подключения:
     *  - прямой запрос проходит, а через туннель нет → оператор режет именно
     *    VPN-транспорт (DPI), сеть и узел при этом живы;
     *  - не проходит и прямой запрос → интернета нет вовсе (сеть/оператор/лимит),
     *    узел тут ни при чём, менять транспорт бессмысленно.
     *
     * @param protectSocket VpnService.protect(Socket): true — сокет ушёл мимо VPN.
     */
    fun directProbe(
        protectSocket: (Socket) -> Boolean,
        /** Резолвер «мимо VPN»: имена тоже должны идти в сеть оператора, см. [nodeProbe]. */
        dns: Dns = IPV4_ONLY_DNS
    ): Probe {
        val protectedFactory = object : SocketFactory() {
            override fun createSocket(): Socket = Socket().also { runCatching { protectSocket(it) } }

            override fun createSocket(host: String, port: Int): Socket =
                createSocket().also { it.connect(InetSocketAddress(host, port)) }

            override fun createSocket(
                host: String,
                port: Int,
                localHost: InetAddress,
                localPort: Int
            ): Socket = createSocket().also {
                it.bind(InetSocketAddress(localHost, localPort))
                it.connect(InetSocketAddress(host, port))
            }

            override fun createSocket(host: InetAddress, port: Int): Socket =
                createSocket().also { it.connect(InetSocketAddress(host, port)) }

            override fun createSocket(
                address: InetAddress,
                port: Int,
                localAddress: InetAddress,
                localPort: Int
            ): Socket = createSocket().also {
                it.bind(InetSocketAddress(localAddress, localPort))
                it.connect(InetSocketAddress(address, port))
            }
        }
        val direct = OkHttpClient.Builder()
            .socketFactory(protectedFactory)
            // Тот же IPv4-only резолвер, что и у пробы через туннель: иначе прямое
            // сравнение «идёт мимо / идёт через» сравнивает разные семейства адресов
            // и вердикт «оператор режет транспорт» становится случайным.
            .dns(dns)
            // Было 4/5/8 с. В отчёте 1.6.15 (код 72) все прямые пробы упали
            // ровно по таймауту 4 с, хотя TLS до того же узла на той же сети
            // занимал 4.9 с: бюджет был меньше реального рукопожатия, и вердикт
            // «интернета нет вовсе» получался из арифметики, а не из сети.
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        return runProbe(direct, "JBVpn-direct/1", throughTunnel = false)
    }

    /**
     * Грубая проверка «у сети оператора есть выход в мир»: голый TCP по IP,
     * без DNS, без TLS и без HTTP.
     *
     * Зачем отдельно от [directProbe]. В отчёте 1.6.15 (код 72) прямой HTTPS не
     * прошёл ни по одному контрольному адресу — три таймаута по 4 с и TLS-алерт
     * от captive.apple.com, — и приложение объявило «интернета нет вовсе». Но
     * TLS-алерт приходит ПОСЛЕ установленного TCP-соединения: сеть была, резался
     * только HTTPS/SNI. Такой вердикт запрещает менять узел и транспорт — то есть
     * уводит пользователя в тупик на рабочей сети.
     *
     * Поэтому перед приговором «интернета нет» проверяем самое грубое, что может
     * проверить приложение: открывается ли TCP до публичных DNS-адресов.
     */
    fun tcpReachableDirect(
        protectSocket: (Socket) -> Boolean,
        timeoutMs: Int = 12_000
    ): Boolean {
        for ((host, port) in TCP_ALIVE_TARGETS) {
            val sock = Socket()
            try {
                // Привязка к сети оператора обязательна: без неё коннект уйдёт в
                // наш же TUN, где Kill Switch режет всё, и «нет сети» получится
                // из нашей же маршрутизации.
                if (!protectSocket(sock)) continue
                sock.connect(InetSocketAddress(host, port), timeoutMs)
                if (sock.isConnected) {
                    Log.i("JBVpn", "tcp alive: $host:$port открылся напрямую — сеть есть")
                    return true
                }
            } catch (t: Throwable) {
                Log.w("JBVpn", "tcp alive: $host:$port — ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                runCatching { sock.close() }
            }
        }
        return false
    }

    /** Итог прямой проверки самого узла (в обход нашего туннеля). */
    data class NodeProbe(
        /** Смогли открыть TCP до адреса узла. false = режут адрес/порт. */
        val tcpOk: Boolean,
        /** Прошло TLS-рукопожатие с SNI узла поверх открытого TCP. */
        val tlsOk: Boolean,
        val detail: String,
        /** Полное время пробы: TCP + TLS (для диагностики/таймаутов, НЕ для «Пинга»). */
        val latencyMs: Long,
        /** Чистый RTT TCP-рукопожатия (connect), мс — это и есть «Пинг» узла. */
        val tcpMs: Long = 0L,
    )

    /**
     * Виден ли САМ УЗЕЛ с текущей сети — напрямую, мимо нашего туннеля.
     *
     * Нужен, чтобы развести внешне одинаковые сбои («ядро поднялось, а трафик не
     * идёт»): причина и лечение у них разные.
     *  - TCP до узла не открывается → оператор режет адрес/порт узла; поможет
     *    ДРУГОЙ узел, транспорт менять не нужно;
     *  - TCP открыт, TLS-рукопожатие рвётся → режут TLS/SNI до узла;
     *  - TCP и TLS проходят, а трафик через туннель не идёт → блокируется сам
     *    транспорт (подпись Reality), нужен узел с xhttp/ws+TLS.
     *
     * Сертификат намеренно НЕ проверяется: у Reality узел отдаёт сертификат
     * маскируемого сайта, и для проверки доступности важно, может ли клиент
     * договориться о TLS вообще, а не цепочка доверия.
     */
    fun nodeProbe(
        link: VlessLink,
        protectSocket: (Socket) -> Boolean,
        /**
         * Резолв имени узла ЧЕРЕЗ СЕТЬ ОПЕРАТОРА (`Network.getAllByName`).
         *
         * Обычный `getByName` резолвит через текущую сеть процесса, а это наш
         * поднятый TUN: в отчёте 1.6.14 проба «напрямую, мимо VPN» потратила
         * 12–36 с на одно имя и вернула «узел недоступен» на живом узле —
         * запросы DNS уходили в мёртвый туннель, а не в сеть оператора.
         * null = резолвить системно (когда VPN не поднят, это одно и то же).
         */
        resolve: ((String) -> Array<InetAddress>)? = null
    ): NodeProbe {
        val started = System.currentTimeMillis()
        if (link.host.isBlank() || link.port <= 0) {
            return NodeProbe(false, false, "в ссылке нет адреса/порта узла", 0)
        }
        // Hysteria 2 — UDP/QUIC: TCP-проба к 8443 ничего не докажет и только
        // покажет ложное «узел недоступен». Туннель поднимаем сразу, а качество
        // проверяет обычная проба трафика после старта.
        if (link.network == "hysteria") {
            return NodeProbe(true, true, "Hysteria 2 (UDP ${link.port}) — TCP-проба не применима", 0)
        }
        // Адрес узла получаем ДО сокета: connect(InetSocketAddress(InetAddress, …))
        // уже не делает DNS и не может уйти в туннель.
        val address = try {
            val list = resolve?.invoke(link.host)?.asList() ?: InetAddress.getAllByName(link.host).asList()
            list.firstOrNull()
                ?: return NodeProbe(
                    false, false, "не удалось разрешить имя узла ${link.host}", 0
                )
        } catch (t: Throwable) {
            val d = "${t.javaClass.simpleName}: ${t.message ?: "нет данных"}"
            Log.w("JBVpn", "node probe: DNS ${link.host} — $d")
            return NodeProbe(
                false, false, "DNS ${link.host} — $d", System.currentTimeMillis() - started
            )
        }
        // TCP пробуем ДВАЖДЫ. В отчёте 1.6.15 (код 72) одиночный таймаут TCP
        // объявлял узел недоступным через 40 с после того, как он же ответил за
        // 145 мс: на сотовой сети один потерянный SYN — обычное дело, а вердикт
        // «оператор режет адрес/порт узла» уводит пользователя на другой узел.
        var probeSocket = Socket().also { runCatching { protectSocket(it) } }
        var tcpSock: Socket? = null
        var tcpError: String? = null
        var tcpLocal: String? = null
        for (attempt in 1..2) {
            tcpError = null
            try {
                probeSocket.apply {
                    soTimeout = TCP_PROBE_TIMEOUT_MS
                    connect(InetSocketAddress(address, link.port), TCP_PROBE_TIMEOUT_MS)
                }
                tcpSock = probeSocket
                break
            } catch (t: Throwable) {
                tcpError = "${t.javaClass.simpleName}: ${t.message ?: "нет данных"}"
                // Локальный адрес пробы — главная улика: если это адрес нашего TUN,
                // проба ушла В ТУННЕЛЬ, а не «мимо VPN», и её вердикт ничего не значит.
                tcpLocal = runCatching { probeSocket.localAddress?.hostAddress }.getOrNull()
                runCatching { probeSocket.close() }
                Log.w(
                    "JBVpn",
                    "node probe: TCP ${link.host}:${link.port} ($address) " +
                        "local=$tcpLocal попытка $attempt/2 — $tcpError"
                )
                if (attempt == 1) {
                    Thread.sleep(700)
                    probeSocket = Socket().also { runCatching { protectSocket(it) } }
                }
            }
        }
        val tcp = tcpSock ?: return NodeProbe(
            false, false,
            "TCP ${link.host}:${link.port} — $tcpError (2 попытки)" +
                (tcpLocal?.let { " (локальный адрес пробы $it)" } ?: ""),
            System.currentTimeMillis() - started
        )
        val tcpMs = System.currentTimeMillis() - started
        val localIp = runCatching { tcp.localAddress?.hostAddress }.getOrNull()
        val sni = link.sni.ifBlank { link.host }
        return try {
            // Проверка доступности узла: TLS-рукопожатие с SNI без обмена данными и без
            // передачи секретов, поэтому сертификат здесь сознательно не валидируется —
            // реальный трафик идёт через Xray, который проверяет сертификат узла.
            @Suppress("CustomX509TrustManager")
            val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            })
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, trustAll, SecureRandom())
            val ssl = ctx.socketFactory
                .createSocket(tcp, link.host, link.port, true) as SSLSocket
            ssl.use {
                it.soTimeout = TLS_PROBE_TIMEOUT_MS
                it.sslParameters = it.sslParameters.apply { serverNames = listOf(SNIHostName(sni)) }
                it.startHandshake()
            }
            val ms = System.currentTimeMillis() - started
            Log.i(
                "JBVpn",
                "node probe: ${link.host}:${link.port} tcp=${tcpMs}ms tls=${ms - tcpMs}ms sni=$sni local=$localIp"
            )
            // Локальный адрес в детали не для красоты: по нему в отчёте видно,
            // что проба действительно вышла в сеть оператора, а не в свой TUN.
            NodeProbe(
                true, true,
                "TCP $tcpMs мс" + (localIp?.let { " с $it" } ?: "") + ", TLS с SNI $sni — ок",
                ms,
                tcpMs = tcpMs
            )
        } catch (t: Throwable) {
            val ms = System.currentTimeMillis() - started
            val d = "${t.javaClass.simpleName}: ${t.message ?: "нет данных"}"
            Log.w("JBVpn", "node probe: TLS ${link.host}:${link.port} sni=$sni — $d")
            runCatching { tcp.close() }
            NodeProbe(true, false, "TCP $tcpMs мс, TLS с SNI $sni — $d", ms, tcpMs = tcpMs)
        }
    }

    private fun String.withPort(): String = if (contains(':')) this else "$this:53"
}
