package com.jbvpn.app.data.net

import com.jbvpn.app.BuildConfig
import com.jbvpn.app.core.Diag
import com.jbvpn.app.data.model.Account
import com.jbvpn.app.data.model.ApiException
import com.jbvpn.app.data.model.AppConfig
import com.jbvpn.app.data.model.DeviceInfo
import com.jbvpn.app.data.model.DevicesInfo
import com.jbvpn.app.data.model.Json
import com.jbvpn.app.data.model.Maps
import com.jbvpn.app.data.model.PwdChangeSent
import com.jbvpn.app.data.model.PwdChangeState
import com.jbvpn.app.data.model.ServerDto
import com.jbvpn.app.data.model.ServerInfo
import com.jbvpn.app.data.model.Session
import com.jbvpn.app.data.model.SessionsInfo
import com.jbvpn.app.data.model.VlessKey
import com.jbvpn.app.data.store.SecureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.CertificatePinner
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Результат /register: либо сразу сессия, либо нужно подтверждение почты. */
data class RegisterOutcome(
    val account: Account?,
    val needVerify: Boolean,
    val codeSent: Boolean,
    val mailError: String?,
    val session: Session?
)

/** Результат /verify/resend. */
data class ResendInfo(val codeSent: Boolean, val wait: Int, val mailError: String?)

/** Результат /password/reset — код смены пароля отправлен письмом. */
data class ResetInfo(val codeSent: Boolean, val wait: Int, val mailError: String?)

/** /password/state — есть ли ещё живой код сброса и сколько ждать до повторной отправки. */
data class ResetState(val found: Boolean, val wait: Int, val expiresAt: Long)

/** /verify/state — нужен ли код и можно ли подтвердить через Telegram. */
data class VerifyState(
    val found: Boolean,
    val verified: Boolean,
    val tg: Boolean,
    val wait: Int
)

/** Скачанный профиль .ovpn. */
data class OvpnFile(val data: ByteArray, val filename: String)

/**
 * Клиент боевого App API (https://jbvpn.art/app/v1).
 *
 * Тонкая обёртка над OkHttp; сеть — внутри Dispatchers.IO. Авторизация —
 * Bearer-токен из SecureStore. Один backend с веб-кабинетом и ботом
 * (аккаунт/подписка/устройства/платежи — общие).
 */
class AppApi(private val store: SecureStore) {

    /**
     * Отпечаток устройства. Уходит в каждом запросе заголовком
     * X-JB-Device-FP, чтобы /config вернул ключ ИМЕННО этого слота,
     * а не первый ключ аккаунта (из-за этого Android и Windows раньше
     * подключались одним и тем же UUID).
     */
    @Volatile
    var deviceFp: String = ""

    /** Серверный код слота (devices.code), полученный из /device/auto. */
    @Volatile
    var deviceCode: String = ""

    companion object {
        /** База собирается из BuildConfig: "https://jbvpn.art/" -> ".../app/v1". */
        val BASE: String = BuildConfig.API_BASE_URL.trimEnd('/') + "/app/v1"

        /**
         * Хосты кабинета по приоритету. Все обслуживают /app/v1 одним и тем же
         * бэкендом на биллинге, но живут на РАЗНЫХ IP.
         *
         * 1.6.76 (hotfix): только входы, которые проксируют в ОДИН backend
         * (биллинг .11): сам billing.jbvpn.ru (2053/443), jbvpn.ru (s1 .117),
         * jbvpn.art (art .27), jbvpn.online (online .141).
         *
         * lk.jbvpn.ru (.242 standby) и www.jbvpn.ru (.131 relay) исключены:
         * на них запущены локальные копии jbcabinet со СВОИМИ SQLite-базами
         * (/root/app/data/vpn.db), а не прокси на billing. Сессия, выданная
         * billing, для них «неизвестна» → 401. Параллельный опрос таких копий
         * мгновенно приводил к принудительному выходу из аккаунта.
         *
         * GET-запросы идут ко всем входам ПАРАЛЛЕЛЬНО; 401 от одного входа
         * считается окончательным только если ВСЕ входы ответили 401
         * (см. get()/post()). Иначе достаточно одного живого primary/proxy.
         *
         * Для изменяющих POST-запросов перебор последовательный: дублировать
         * побочные эффекты нельзя.
         */
        private val HOSTS: List<String> = listOf(
            "https://billing.jbvpn.ru:2053",
            "https://billing.jbvpn.ru",
            "https://jbvpn.ru",
            "https://jbvpn.art",
            "https://jbvpn.online"
        ).distinct()

        /**
         * Хост, который ответил последним. Ставим его первым в следующем запросе:
         * иначе после блокировки основного домена КАЖДЫЙ вызов платит сначала
         * таймаут соединения, и приложение выглядит «зависшим».
         */
        @Volatile
        private var preferredHost: String? = null

        /**
         * Забыть «лучший» хост. Вызывается после смены сети: адрес, который
         * отвечал на Wi-Fi, на сотовой может быть заблокирован, и запоминать его
         * первым — значит каждый раз начинать с таймаута.
         */
        fun resetPreferredHost() {
            preferredHost = null
        }

        /**
         * Просит систему пустить конкретный UDP-сокет МИМО VPN. Нужен резолверу
         * ([ResilientDns]): DNS-запросы должны уходить в сеть оператора, а не в
         * наш же туннель, иначе при мёртвом ядре не разрешается даже lk.jbvpn.art.
         */
        @Volatile
        var protectDatagram: ((java.net.DatagramSocket) -> Boolean)? = null


        /**
         * Просит систему пустить конкретный сокет МИМО VPN (`VpnService.protect`).
         *
         * Выставляется службой, пока туннель поднят. Зачем: приложение включено в
         * свой же раздельный туннель (без этого контрольная проба через TUN врала
         * бы), поэтому его запросы к нашему API шли внутрь туннеля. Стоило ядру
         * притормозить или ступени пересобираться — и «учёт устройства» падал с
         * connection closed/reset (ровно это в отчёте 1.6.10: «учёт устройства не
         * ответил (null)»). Канал управления (аккаунт, слот устройства, каталог
         * узлов) обязан работать независимо от состояния туннеля, поэтому его
         * соединения выпускаются напрямую.
         *
         * null — служба не запущена, сокеты обычные.
         */
        @Volatile
        var protectSocket: ((java.net.Socket) -> Boolean)? = null
    }

    /** Активные вызовы: смена сети/принудительный refresh отменяет зависшие. */
    private val activeCalls: MutableSet<Call> = ConcurrentHashMap.newKeySet()

    private fun rememberCall(call: Call): Call {
        activeCalls.add(call)
        return call
    }

    fun cancelInFlight() {
        activeCalls.toList().forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    /**
     * Сеть сменилась (Wi-Fi → LTE и т.п.): забываем выбранный вход, рвём старые
     * keep-alive соединения (они привязаны к прежней сети и будут «висеть» до
     * таймаута) и сбрасываем DNS-кэш. Без этого после переключения сети первый
     * /config уходил в мёртвые сокеты и приложение оставалось без подписки.
     */
    fun resetNetworkState() {
        resetPreferredHost()
        cancelInFlight()
        runCatching { http.connectionPool.evictAll() }
        ResilientDns.clear()
    }

    /**
     * Единый выход при 401 на авторизованном запросе.
     *
     * Выставляется один раз (MainActivity): любые данные, полученные с мёртвым
     * токеном, дальше бессмысленны, а пользователь должен увидеть экран входа
     * с понятным текстом, а не пустой список и «подписка не активна».
     */
    @Volatile
    var onUnauthorized: ((String) -> Unit)? = null

    /** Сокеты канала управления: напрямую, если служба умеет protect. */
    private val directFactory = object : SocketFactory() {
        override fun createSocket(): Socket =
            Socket().also { s -> runCatching { protectSocket?.invoke(s) } }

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

    /**
     * Пиннинг TLS (SPKI). Первый пин — лист текущего сертификата, остальные —
     * промежуточные/корневой Let's Encrypt («YE2», «YE1», «Root YE»).
     *
     * Зачем несколько: при продлении сертификата меняется только лист, а пин
     * промежуточного/корневого в цепочке продолжает совпадать — приложение не
     * ломается раз в 90 дней. Одного листа для пиннинга мало (продление = отказ),
     * одного CA мало (любой сертификат этого CA подойдёт), вместе — компромисс.
     *
     * Пересчитать при смене CA: openssl s_client -connect host:443 -showcerts |
     *   openssl x509 -pubkey -noout | openssl pkey -pubin -outform der |
     *   openssl dgst -sha256 -binary | base64
     */
    private val certPinner = CertificatePinner.Builder()
        // 1.6.32: сертификаты перевыпущены (новая цепочка Let's Encrypt:
        // лист → YE1 → Root YE → ISRG Root X2), а в 1.6.29–1.6.31 оставались пины
        // прошлой цепочки. Итог: «Certificate pinning failure» на входе, а без
        // входа не грузились ни подписка, ни список серверов.
        //
        // Пины пересчитаны с ЖИВОГО сервера (SPKI → SHA-256 → Base64 — ровно то,
        // что сравнивает OkHttp). Урок прошлого раза: пинить ЛИСТ нельзя — он
        // меняется каждые 90 дней, и это запирает всех пользователей. Поэтому
        // здесь весь набор текущей цепочки: лист (для строгости) + промежуточный
        // + оба корня. Совпадение с любым сертификатом цепочки = соединение ок,
        // значит продление листа больше не ломает вход.
        // Лист jbvpn.art.
        .add("jbvpn.art", "sha256/guwtPOmeAl2zUBVcI8PRPtQrCtI8fJrXy8zlRxOgqkc=")
        // Промежуточный Let's Encrypt YE1 и корни — живут годами.
        .add("jbvpn.art", "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=")
        .add("jbvpn.art", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("jbvpn.art", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        // jbvpn.online (185.225.34.141) — отдельный IP/провайдер, YE1.
        .add("jbvpn.online", "sha256/wVuNALBSP5D906dUS1/YBTDUiKE2fXCVZsL2uZomE4s=")
        .add("jbvpn.online", "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=")
        .add("jbvpn.online", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("jbvpn.online", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        // lk.jbvpn.art — отдельный лист, та же цепочка.
        .add("lk.jbvpn.art", "sha256/VgWdh6gda8ZhKttlVq0jFLcG7ww5MttJPktjIPAVqnY=")
        .add("lk.jbvpn.art", "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=")
        .add("lk.jbvpn.art", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("lk.jbvpn.art", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        // jbvpn.ru / www.jbvpn.ru: один лист с SAN jbvpn.ru,www.jbvpn.ru.
        // Лист перевыпущен (до 13.03.2027), промежуточный YE1 + YE2 и корни.
        .add("jbvpn.ru", "sha256/ILyjLmsU1nYNWzCnvvQOz2Admm1+WNJViJTjqmTt5to=")
        .add("jbvpn.ru", "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=")
        .add("jbvpn.ru", "sha256/s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y=")
        .add("jbvpn.ru", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("jbvpn.ru", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        .add("www.jbvpn.ru", "sha256/ILyjLmsU1nYNWzCnvvQOz2Admm1+WNJViJTjqmTt5to=")
        .add("www.jbvpn.ru", "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=")
        .add("www.jbvpn.ru", "sha256/s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y=")
        .add("www.jbvpn.ru", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("www.jbvpn.ru", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        // lk.jbvpn.ru (вход на standby 201.58.140.242): отдельный лист, YE1.
        .add("lk.jbvpn.ru", "sha256/Ut2l/CNTId1Xas9ADl+oJ4jbHqnBywKiTZwoSf75PHU=")
        .add("lk.jbvpn.ru", "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=")
        .add("lk.jbvpn.ru", "sha256/s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y=")
        .add("lk.jbvpn.ru", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("lk.jbvpn.ru", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        // art.jbvpn.ru (62.217.177.27) — art edge, YE2.
        .add("art.jbvpn.ru", "sha256/hsqRFVYB9CD7yrVL7EKYX4Np+RZd+USv+qZAnRneUqY=")
        .add("art.jbvpn.ru", "sha256/s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y=")
        .add("art.jbvpn.ru", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("art.jbvpn.ru", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        // billing.jbvpn.ru (прямой вход на биллинг): отдельный IP и лист, YE1.
        .add("billing.jbvpn.ru", "sha256/zj5MdKf3bI2ftfK2uRRTHY9cQtViL0ppQ+HpKWgxJxk=")
        .add("billing.jbvpn.ru", "sha256/brzvtCELCIZUo4sD/qPX0ccRtPsd3DY6RfmxpOU9oB4=")
        .add("billing.jbvpn.ru", "sha256/s/tdAOmUzd8syaTuqfgGvFcn6DzA5Cmb+Vby1ST+U3Y=")
        .add("billing.jbvpn.ru", "sha256/sCkq5UWXjg+7mKu9lMhhYF5bGLsy7VI/UNW3tccdR7w=")
        .add("billing.jbvpn.ru", "sha256/diGVwiVYbubAI3RW4hB9xU8e/CH2GnkuvVFZE8zmgzI=")
        .build()

    private val http = OkHttpClient.Builder()
        .certificatePinner(certPinner)
        .socketFactory(directFactory)
        // Свой резолвер: системный DNS на мобильных сетях отдаёт «No address
        // associated with hostname» даже при живом интернете (см. ResilientDns).
        .dns(ResilientDns)
        // Таймауты на один вход. Раньше было 20/30 с и последовательный перебор
        // семи хостов: на соте с блокировкой это превращалось в минуты ожидания.
        // 14 с хватает даже на медленный первый SYN/TLS (6.9 с в отчёте 1.6.53),
        // а параллельный GET-опрос всех входов укладывается в один такой лимит.
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private fun req(url: String, auth: Boolean = false): Request.Builder {
        val b = Request.Builder().url(url)
        if (auth) {
            val token = store.accessToken?.takeIf { it.isNotBlank() }
            if (token == null) {
                // Токена нет, а запрос должен быть авторизованным: сервер ответит
                // 401. Пишем в журнал — это и есть причина «пустого» интерфейса.
                Diag.warn("api", "нет токена для ${url.substringAfter("/app/v1")}")
            } else {
                b.header("Authorization", "Bearer $token")
            }
        }
        b.header("Accept", "application/json")
        // Представляемся приложением: кабинет и список сеансов показывают
        // «приложение JB VPN · Android 14», а не безликий «okhttp».
        b.header(
            "User-Agent",
            "JBVPN-Android/${BuildConfig.VERSION_NAME} (Android ${android.os.Build.VERSION.RELEASE})"
        )
        val fp = deviceFp.trim()
        if (fp.isNotEmpty()) b.header("X-JB-Device-FP", fp)
        return b
    }

    private fun parse(resp: Response): JSONObject =
        Json.envelope(resp.body?.string().orEmpty())

    private fun urlOn(host: String, path: String) = host + "/app/v1" + path

    private fun logFailure(host: String, e: Throwable) {
        if (e is CancellationException) return
        // В журнале видно КАЖДЫЙ вход, который не ответил. Без этого «кабинет
        // недоступен» скрывал, дошли ли мы до billing или оператор режет и его.
        Diag.warn("api", "$host: ${e.javaClass.simpleName}: ${e.message}")
    }

    /**
     * GET с ПАРАЛЛЕЛЬНЫМ опросом всех входов.
     *
     * Все ссылки ведут в один backend на billing. Раньше перебор шёл
     * последовательно: один заблокированный IP стоил 20–30 с, и /config мог
     * висеть минутами. Теперь запросы стартуют одновременно, побеждает первый
     * успешный ответ, остальные вызовы сразу отменяются.
     *
     * ВАЖНО (hotfix 1.6.76): 401 от отдельного входа НЕ является окончательным,
     * пока не ответили 401 ВСЕ входы. Резервный/промежуточный прокси может
     * смотреть в другую БД/кэш и ошибочно не знать валидную сессию; из-за
     * мгновенного logout по одному такому 401 приложение выкидывало из
     * аккаунта сразу после входа. Ждём успех от любого другого входа; logout
     * только если ВСЕ входы ответили 401 (и ни один не дал сетевую ошибку).
     */
    private suspend fun get(path: String, auth: Boolean = false): JSONObject = coroutineScope {
        val order = (listOfNotNull(preferredHost) + HOSTS).distinct()
        val results = Channel<Pair<String, Result<JSONObject>>>(Channel.UNLIMITED)
        val calls = LinkedHashMap<String, Call>()
        for (host in order) {
            val call = http.newCall(req(urlOn(host, path), auth).get().build())
            calls[host] = call
            rememberCall(call)
        }
        val jobs = order.map { host ->
            launch(Dispatchers.IO) {
                val call = calls.getValue(host)
                val result = runCatching {
                    val resp = call.execute()
                    resp.use { r ->
                        if (r.code >= 500) throw IOException("HTTP ${r.code} from $host")
                        parse(r)
                    }
                }
                activeCalls.remove(call)
                results.trySend(host to result)
            }
        }
        try {
            var received = 0
            var last: Throwable? = null
            var unauthorized = 0
            while (received < order.size) {
                val (host, result) = results.receive()
                received++
                val value = result.getOrNull()
                if (value != null) {
                    if (preferredHost != host) Diag.info("api", "кабинет: выбран вход $host")
                    preferredHost = host
                    return@coroutineScope value
                }
                val e = result.exceptionOrNull() ?: IOException("кабинет недоступен")
                if (e is CancellationException) continue
                if (e is ApiException && e.code == "unauthorized" && auth) {
                    // Возможен устаревший прокси/реплика: ждём остальные входы.
                    unauthorized++
                    logFailure(host, e)
                    last = e
                    continue
                }
                if (e is ApiException && e.code != "bad_response") {
                    // Реальный логический ответ API (не транспортная ошибка).
                    throw e
                }
                logFailure(host, e)
                last = e
            }
            if (unauthorized > 0 && unauthorized == order.size) {
                Diag.warn("api", "401 $path — сеанс недействителен на всех ${order.size} входах")
                runCatching { onUnauthorized?.invoke(path) }
                throw ApiException("unauthorized")
            }
            throw last ?: IOException("кабинет недоступен")
        } finally {
            // Сначала рвём сокеты, чтобы execute() разблокировался, затем задачи.
            calls.values.forEach { runCatching { it.cancel() } }
            jobs.forEach { it.cancel() }
            results.close()
            calls.values.forEach { activeCalls.remove(it) }
        }
    }

    /**
     * POST/изменяющие запросы: последовательный перебор входов. Дублировать
     * побочные эффекты (логин, поворот ключа, привязка слота) нельзя. На каждый
     * вход действует общий callTimeout 15 с; выбранный ранее живой вход идёт
     * первым, поэтому обычный запрос не платит за перебор.
     */
    private suspend fun post(path: String, body: JSONObject, auth: Boolean = false): JSONObject =
        withContext(Dispatchers.IO) {
            var last: Throwable? = null
            var unauthorized = 0
            val order = (listOfNotNull(preferredHost) + HOSTS).distinct()
            for (host in order) {
                if (!currentCoroutineContext().isActive) throw CancellationException()
                var call: Call? = null
                try {
                    val built = req(urlOn(host, path), auth)
                        .post(body.toString().toRequestBody(jsonType))
                        .build()
                    val c = rememberCall(http.newCall(built))
                    call = c
                    val resp = c.execute()
                    val parsed = resp.use { r ->
                        if (r.code >= 500) throw IOException("HTTP ${r.code} from $host")
                        parse(r)
                    }
                    if (preferredHost != host) {
                        Diag.info("api", "кабинет: выбран вход $host")
                    }
                    preferredHost = host
                    return@withContext parsed
                } catch (e: ApiException) {
                    if (e.code == "bad_response") {
                        // HTML/обрыв прокси, а не ответ нашего API — пробуем другой вход.
                        logFailure(host, e)
                        last = e
                        continue
                    }
                    if (e.code == "unauthorized" && auth) {
                        // Не выходим из аккаунта по одному прокси: пробуем остальные,
                        // logout только если ВСЕ входы ответили 401.
                        unauthorized++
                        logFailure(host, e)
                        last = e
                        continue
                    }
                    throw e
                } catch (e: IOException) {
                    logFailure(host, e)
                    last = e
                } finally {
                    call?.let { activeCalls.remove(it) }
                }
            }
            if (unauthorized > 0 && unauthorized == order.size) {
                Diag.warn("api", "401 $path — сеанс недействителен на всех ${order.size} входах")
                runCatching { onUnauthorized?.invoke(path) }
                throw ApiException("unauthorized")
            }
            throw last ?: IOException("кабинет недоступен")
        }

    /* ---------------- публичные ---------------- */

    suspend fun health(): Boolean = try {
        get("/health").optBoolean("ok", false)
    } catch (_: Exception) {
        false
    }

    /* ---------------- авторизация ---------------- */

    suspend fun register(email: String, password: String): RegisterOutcome {
        val o = post(
            "/register",
            JSONObject().put("email", email).put("password", password)
        )
        val need = o.optBoolean("need_verify", false)
        val session = if (!need) {
            Session(o.optString("token", ""), o.optLong("expires_at", 0), Json.account(o.optJSONObject("account")))
                .also { persist(it) }
        } else null
        val mail = o.optJSONObject("mail")
        return RegisterOutcome(
            account = Json.account(o.optJSONObject("account")),
            needVerify = need,
            codeSent = o.optBoolean("code_sent", false),
            mailError = mail?.optString("error", null)?.ifBlank { null },
            session = session?.takeIf { it.token.isNotBlank() }
        )
    }

    suspend fun verify(email: String, code: String): Session {
        val o = post("/verify", JSONObject().put("email", email).put("code", code))
        // В ответе — token/expires_at из _session().
        val res = Session(o.optString("token", ""), o.optLong("expires_at", 0), Json.account(o.optJSONObject("account")))
        persist(res)
        return res
    }

    suspend fun verifyResend(email: String): ResendInfo {
        val o = post("/verify/resend", JSONObject().put("email", email))
        val mail = o.optJSONObject("mail")
        return ResendInfo(
            codeSent = o.optBoolean("code_sent", false),
            wait = o.optInt("wait", 0),
            mailError = mail?.optString("error", null)?.ifBlank { null }
        )
    }

    suspend fun verifyState(email: String): VerifyState {
        val o = get("/verify/state?email=" + android.net.Uri.encode(email))
        return VerifyState(
            found = o.optBoolean("found", false),
            verified = o.optBoolean("verified", false),
            tg = o.optBoolean("tg", false),
            wait = o.optInt("wait", 0)
        )
    }

    /** Возвращает deep-link в Telegram-бота (подтверждение почты без письма) либо null. */
    suspend fun verifyTg(email: String): String? {
        val o = post("/verify/tg", JSONObject().put("email", email))
        return listOf("url", "link", "deep_link", "tg_url")
            .firstNotNullOfOrNull { k -> o.optString(k, null)?.ifBlank { null } }
    }

    /** То же, но через мессенджер MAX (если письмо не дошло и Telegram не подходит). */
    suspend fun verifyMax(email: String): String? {
        val o = post("/verify/max", JSONObject().put("email", email))
        return listOf("url", "link", "deep_link").firstNotNullOfOrNull { k ->
            o.optString(k, null)?.ifBlank { null }
        }
    }

    /* ---------------- сброс пароля (человек ещё не вошёл) ---------------- */

    /**
     * Запросить код смены пароля письмом (POST /password/reset).
     * Второй запрос в течение CODE_RESEND_WAIT (60 с) — не ошибка: сервер отвечает
     * codeSent=true и mailError="cooldown", повторно письмо не уходит.
     */
    suspend fun passwordReset(email: String): ResetInfo {
        val o = post("/password/reset", JSONObject().put("email", email))
        val mail = o.optJSONObject("mail")
        return ResetInfo(
            codeSent = o.optBoolean("code_sent", false),
            wait = o.optInt("wait", 0),
            mailError = mail?.optString("error", null)?.ifBlank { null }
        )
    }

    suspend fun passwordResetState(email: String): ResetState {
        val o = get("/password/state?email=" + android.net.Uri.encode(email))
        return ResetState(
            found = o.optBoolean("found", false),
            wait = o.optInt("wait", 0),
            expiresAt = o.optLong("expires_at", 0)
        )
    }

    /**
     * Сменить пароль по коду из письма (POST /password/reset/confirm).
     * Побочный эффект на сервере: все прежние сессии аккаунта удаляются — после
     * смены пароля вход выполняется заново.
     */
    suspend fun passwordResetConfirm(email: String, code: String, password: String) {
        post(
            "/password/reset/confirm",
            JSONObject().put("email", email).put("code", code).put("password", password)
        )
    }

    suspend fun login(email: String, password: String): Session {
        val o = post("/login", JSONObject().put("email", email).put("password", password))
        val res = Session(o.optString("token", ""), o.optLong("expires_at", 0), Json.account(o.optJSONObject("account")))
        persist(res)
        return res
    }

    suspend fun logout() {
        try {
            post("/logout", JSONObject(), auth = true)
        } catch (_: Exception) {
            /* best-effort: сессию всё равно чистим локально */
        }
        store.clearSession()
    }

    /* ---------------- безопасность аккаунта (нужен вход) ---------------- */

    /**
     * Есть ли незавершённая смена пароля. После повторного открытия экрана
     * возвращаемся сразу на шаг кода и держим кулдаун повтора из [PwdChangeState.wait].
     */
    suspend fun pwdChangeState(): PwdChangeState =
        Json.pwdChangeState(get("/password/change", auth = true))

    /** Шаг 1: текущий пароль + новый → код на e-mail аккаунта. */
    suspend fun pwdChangeStart(currentPassword: String, password: String): PwdChangeSent =
        Json.pwdChangeSent(
            post(
                "/password/change/start",
                JSONObject().put("current_password", currentPassword).put("password", password),
                auth = true
            )
        )

    /** Повторно выслать код в уже открытом окне смены (пароли заново не нужны). */
    suspend fun pwdChangeResend(): PwdChangeSent =
        Json.pwdChangeSent(post("/password/change/resend", JSONObject(), auth = true))

    /** Шаг 2: код из письма. Возвращает число закрытых чужих сеансов. */
    suspend fun pwdChangeConfirm(code: String): Int =
        post("/password/change/confirm", JSONObject().put("code", code), auth = true)
            .optInt("sessions_closed", 0)

    /** Передумал — код перестаёт действовать, пароль остаётся прежним. */
    suspend fun pwdChangeCancel() {
        post("/password/change/cancel", JSONObject(), auth = true)
    }

    /** Активные сеансы: устройство, когда начат, до какого числа живёт. */
    suspend fun sessions(): SessionsInfo = Json.sessions(get("/sessions", auth = true))

    /** «Выйти на других устройствах» — текущий сеанс остаётся. */
    suspend fun revokeOtherSessions(): Int =
        post("/sessions/revoke_others", JSONObject(), auth = true).optInt("revoked", 0)

    /** «Выйти везде» — включая это устройство, нужен повторный вход. */
    suspend fun revokeAllSessions(): Int =
        post("/sessions/revoke_all", JSONObject(), auth = true).optInt("revoked", 0)

    private fun persist(res: Session) {
        if (res.token.isNotBlank()) store.accessToken = res.token
        res.account?.email?.let { store.email = it }
    }

    /* ---------------- авторизованные ---------------- */

    suspend fun config(): AppConfig = Json.config(configRaw())

    /** Сырой /config: из него репозиторий берёт блок devices для локального кэша. */
    suspend fun configRaw(): JSONObject = get("/config", auth = true)

    suspend fun servers(): List<ServerInfo> = Json.servers(get("/servers", auth = true).optJSONArray("servers"))

    /**
     * Закрепить узел за аккаунтом (POST /node). Сервер возвращает свежий список
     * нод с персональными ссылками — берём из него выбранный узел.
     */
    suspend fun selectNode(serverId: String): ServerDto? =
        Maps.nodeSelection(post("/node", JSONObject().put("server", serverId), auth = true))

    suspend fun devices(): DevicesInfo = Json.devices(devicesRaw())

    /** Сырой ответ /devices — его кладём в локальный кэш (экран «Ключи» без сети). */
    suspend fun devicesRaw(): JSONObject = get("/devices", auth = true)

    /**
     * Новое устройство — сразу слотом приложения: сервер выдаёт ему собственный
     * VLESS-UUID (файла .ovpn у такого устройства нет, ключ нельзя передать).
     */
    suspend fun addDevice(label: String): DevicesInfo =
        Json.devices(
            post(
                "/devices",
                JSONObject().put("label", label).put("kind", "app"),
                auth = true
            )
        )

    suspend fun removeDevice(id: Long): DevicesInfo =
        Json.devices(post("/devices/remove", JSONObject().put("id", id), auth = true))

    /**
     * Сделать устройство основным (POST /devices/primary).
     * Сервер сам снимает отметку с прежнего основного — в аккаунте всегда ровно
     * одно основное устройство. Ответ — обновлённый список слотов с флагами main.
     */
    suspend fun setPrimary(id: Long): DevicesInfo =
        Json.devices(post("/devices/primary", JSONObject().put("id", id), auth = true))

    suspend fun rotateDevice(id: Long): DeviceInfo? =
        Json.device(post("/devices/rotate", JSONObject().put("id", id), auth = true).optJSONObject("device"))

    /**
     * Отметить, в каком приложении открыт .ovpn (POST /devices/use).
     * app = "jbvpn" | "openvpn" | "" (снять метку). Ответ — обновлённый список.
     */
    suspend fun useDevice(id: Long, app: String): DevicesInfo =
        Json.devices(
            post(
                "/devices/use",
                JSONObject()
                    .put("id", id)
                    .put("app", app)
                    // Кабинет показывает, на каком телефоне и в каком клиенте файл занят.
                    .put("brand", android.os.Build.MANUFACTURER)
                    .put("model", android.os.Build.MODEL)
                    .put("os", "Android " + android.os.Build.VERSION.RELEASE),
                auth = true
            )
        )

    /**
     * Занять слот устройства на сервере (POST /device/auto). Сервер запоминает
     * телефон по отпечатку (ANDROID_ID) и выдаёт ему ключ; повторный вызов с тем
     * же отпечатком слот не удваивает. Когда слоты тарифа кончились, приходит
     * ApiException("devices_limit_reached") — в туннель не пускаем.
     */
    suspend fun autoDevice(fp: String): JSONObject {
        val res = post(
            "/device/auto",
            JSONObject()
                .put("fp", fp)
                .put("kind", "app")
                .put("client", "jbvpn")
                .put("brand", android.os.Build.MANUFACTURER)
                .put("model", android.os.Build.MODEL)
                .put("os", "Android " + android.os.Build.VERSION.RELEASE),
            auth = true
        )
        res.optString("code", "").takeIf { it.isNotBlank() }?.let { deviceCode = it }
        return res
    }

    /* ---------------- сессии «1 ключ = 1 приложение» ---------------- */

    /**
     * Занять ключ под это приложение. В режиме логирования сервер вернёт
     * busy=true, но ok=true; при включённой блокировке — ошибку session_busy.
     */
    suspend fun sessionClaim(
        fp: String, hwid: String, app: String, node: String, proto: String
    ): JSONObject =
        post(
            "/session/claim",
            JSONObject()
                .put("fp", fp)
                .put("hwid", hwid)
                .put("device_code", deviceCode)
                .put("app", app)
                .put("node", node)
                .put("proto", proto),
            auth = true
        )

    suspend fun sessionHeartbeat(
        fp: String, hwid: String, app: String, node: String, proto: String
    ): JSONObject =
        post(
            "/session/heartbeat",
            JSONObject()
                .put("fp", fp)
                .put("hwid", hwid)
                .put("device_code", deviceCode)
                .put("app", app)
                .put("node", node)
                .put("proto", proto),
            auth = true
        )

    suspend fun sessionRelease(fp: String, hwid: String, app: String): JSONObject =
        post(
            "/session/release",
            JSONObject().put("fp", fp).put("hwid", hwid)
                .put("device_code", deviceCode).put("app", app),
            auth = true
        )

    /**
     * Привязать .ovpn к этому устройству по коду из профиля (POST /device/claim).
     * Код лежит в файле строкой «# Код профиля: JB-…». Если владелец передал файл
     * другу (кабинет → «Передать»), сервер отметит использование у получателя;
     * иначе вернёт code_busy — для «просто пересланного» файла это нормально.
     */
    suspend fun claimDevice(code: String, client: String = "jbvpn") {
        post(
            "/device/claim",
            JSONObject()
                .put("code", code)
                .put("client", client)
                .put("brand", android.os.Build.MANUFACTURER)
                .put("model", android.os.Build.MODEL)
                .put("os", "Android " + android.os.Build.VERSION.RELEASE),
            auth = true
        )
    }

    suspend fun rotateKey(): VlessKey? =
        Json.key(post("/rotate", JSONObject(), auth = true).optJSONObject("key"))

    suspend fun revokeKey(): Boolean =
        post("/delete", JSONObject(), auth = true).optBoolean("revoked", false)

    suspend fun ip(): String = get("/ip", auth = true).optString("ip", "")

    /** .ovpn-профиль устройства (файл, не JSON). deviceId==0 — текущее устройство. */
    suspend fun ovpn(deviceId: Long = 0): OvpnFile = withContext(Dispatchers.IO) {
        val path = if (deviceId > 0) "/ovpn?device=$deviceId" else "/ovpn"
        var last: java.io.IOException? = null
        for (host in (listOfNotNull(preferredHost) + HOSTS).distinct()) {
            try {
                http.newCall(req(urlOn(host, path), auth = true).get().build()).execute().use { r ->
                    val bytes = r.body?.bytes() ?: ByteArray(0)
                    val ctype = r.body?.contentType()?.toString().orEmpty()
                    if (r.code >= 500) throw java.io.IOException("HTTP ${r.code} from $host")
                    if (!r.isSuccessful || bytes.isEmpty() || ctype.contains("json")) {
                        // Ошибку сервер отдаёт JSON-ом даже на файловом эндпоинте.
                        val code = try {
                            Json.envelope(String(bytes, Charsets.UTF_8)).optString("error", "ovpn_error")
                        } catch (e: ApiException) {
                            e.code
                        } catch (_: Exception) {
                            "ovpn_unavailable"
                        }
                        throw ApiException(code)
                    }
                    preferredHost = host
                    return@withContext OvpnFile(
                        bytes,
                        parseFilename(r.header("Content-Disposition")) ?: "jbvpn-profile.ovpn"
                    )
                }
            } catch (e: java.io.IOException) {
                Diag.warn("api", "$host: ${e.javaClass.simpleName}: ${e.message}")
                last = e
            }
        }
        throw last ?: java.io.IOException("кабинет недоступен")
    }

    private fun parseFilename(cd: String?): String? {
        if (cd.isNullOrBlank()) return null
        val star = Regex("filename\\*=UTF-8''([^;]+)").find(cd)?.groupValues?.get(1)
        val plain = Regex("filename=\"?([^\";]+)\"?").find(cd)?.groupValues?.get(1)
        return (star ?: plain)?.trim()?.ifBlank { null }
    }

    suspend fun report(version: String, message: String) {
        try {
            post(
                "/report",
                JSONObject().put("version", version).put("os", "android").put("message", message),
                auth = true
            )
        } catch (_: Exception) {
            /* краш-репорт никогда не должен мешать */
        }
    }

    /**
     * Аттестация клиента (POST /app/v1/attest).
     *
     * Отправляем вердикт проверок целостности и HMAC-подпись от ключа, который
     * живёт только в нативном модуле. Сервер проверяет подпись и складывает
     * историю; без валидной подписи запрос считается «клиент изменён».
     *
     * Никогда не бросает: сеть и отказ сервера не должны мешать работе VPN.
     * Возвращает true, если сервер принял подпись.
     */
    suspend fun attest(
        flags: Int,
        artifacts: Int,
        verdict: String,
        signature: String,
        nonce: String,
        ts: Long
    ): Boolean = try {
        val body = JSONObject()
            .put("v", 1)
            .put("ts", ts)
            .put("nonce", nonce)
            .put("flags", flags)
            .put("artifacts", artifacts)
            .put("verdict", verdict)
            .put("sig", signature)
            .put("version", BuildConfig.VERSION_NAME)
            .put("os", "Android " + android.os.Build.VERSION.RELEASE)
            .put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        post("/attest", body, auth = true).optBoolean("ok", false)
    } catch (e: Exception) {
        Diag.warn("guard", "attest не отправлен: ${e.javaClass.simpleName}: ${e.message}")
        false
    }
}
