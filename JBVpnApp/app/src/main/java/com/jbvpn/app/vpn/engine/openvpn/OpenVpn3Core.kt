package com.jbvpn.app.vpn.engine.openvpn

import android.util.Log
import net.openvpn.ovpn3.ClientAPI_Config
import net.openvpn.ovpn3.ClientAPI_Event
import net.openvpn.ovpn3.ClientAPI_LogInfo
import net.openvpn.ovpn3.ClientAPI_OpenVPNClient
import net.openvpn.ovpn3.ClientAPI_StringVec

/**
 * Нативное ядро OpenVPN 3 (`libovpn3.so` + `libopenvpn3.jar` из app/libs).
 *
 * Зачем: Reality/xtls-rprx-vision на сотовых операторах РФ режется DPI — в логе с
 * телефона туннель поднимался, а трафик не шёл. OpenVPN/uotp-канал выглядит для
 * оператора как обычный UDP-поток и проходит там, где Reality не проходит.
 *
 * Как работает (это документированный контракт OpenVPN 3 ClientAPI, НЕ отсебятина):
 *  1. `System.loadLibrary("ovpn3")` — грузим ядро. Обязательно ДО первого обращения
 *     к классам `net.openvpn.ovpn3.*`: их статический инициализатор вызывает
 *     нативный `swig_module_init()`, и без загруженной библиотеки падает
 *     `UnsatisfiedLinkError`. В AAR io.github.tim06:openvpn это делал
 *     `OpenVPNThreadv3`; в нашем приложении роль загрузчика играет этот объект.
 *  2. `ClientAPI_Config`: setContent(профиль) + настройки платформы,
 *     затем `eval_config()` — быстрый отказ на битом профиле.
 *  3. Подкласс [Client] переопределяет callbacks ядра. Ядро само просит создать
 *     TUN (`tun_builder_establish()`), поэтому fd нашего VpnService отдаётся
 *     наружу через [TunFactory], а исходящие сокеты ядра уходят в
 *     `VpnService.protect()` через [protectFd] — иначе петля.
 *  4. `connect()` БЛОКИРУЮЩИЙ и держится до разрыва: он крутится в отдельном
 *     потоке, а `clock_tick()` дёргается тикером каждые [TICK_MS].
 *  5. Статистика — `transport_stats()` (bytesIn/bytesOut), а не metrics-endpoint:
 *     у OpenVPN своего HTTP-endpoint нет.
 *
 * Библиотека грузится с проверкой: если в APK её нет (сборка без jniLibs),
 * [available] вернёт false, и приложение честно скажет, что движок недоступен,
 * вместо падения.
 */
object OpenVpn3Core {

    private const val TAG = "JBVpn"

    /** Период `clock_tick()`: ядру нужен внешний такт для таймаутов и keepalive. */
    private const val TICK_MS = 200L

    private val LIB_NAME = "ovpn3"

    /**
     * Есть ли в .ovpn клиентский сертификат/ключ — инлайн (`<cert>`, `<key>`,
     * `<pkcs12>`) или файлом (`cert foo.crt`, `key foo.key`).
     *
     * От этого зависит флаг `disableClientCert`: профили кабинета JB VPN собраны
     * БЕЗ сертификата (доступ по логину/паролю), и для них ядро OpenVPN 3 нужно
     * явно уведомить, что клиентского сертификата не будет, — иначе оно падает
     * до сети с «Missing External PKI alias» (см. [start]).
     */
    private val PROFILE_HAS_CERT = Regex(
        """(?mi)^\s*(<\s*(cert|key|pkcs12)\s*>|(cert|key|pkcs12)\s+\S+)"""
    )

    /** Результат создания TUN: fd интерфейса и адрес, который выдал сервер. */
    data class TunSpec(
        val addresses: List<Address>,
        val mtu: Int,
        val dnsServers: List<String>,
        val sessionName: String
    )

    data class Address(val ip: String, val prefix: Int, val ipv6: Boolean)

    /** Передаёт спецификацию TUN владельцу сервиса и получает fd интерфейса. */
    fun interface TunFactory {
        /** @return fd созданного TUN либо -1 при отказе. */
        fun establish(spec: TunSpec): Int
    }

    @Volatile
    private var loadError: String? = null

    @Volatile
    private var loaded = false

    private var client: Client? = null
    private var runner: Thread? = null
    private var ticker: Thread? = null

    @Volatile
    private var connecting = false

    /** Последнее событие ядра (CONNECTED / DISCONNECTED / AUTH_FAILED / …). */
    @Volatile
    var lastEvent: String? = null
        private set

    /** Ошибка ядра (из ClientAPI_Status/Event), если соединение не удалось. */
    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var isRunning: Boolean = false
        private set

    /** Ядро в принципе доступно в этой сборке (библиотека загрузилась). */
    fun available(): Boolean {
        ensureLoaded()
        return loaded
    }

    fun unavailableReason(): String? {
        ensureLoaded()
        return loadError
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                System.loadLibrary(LIB_NAME)
                loaded = true
                loadError = null
                Log.i(TAG, "OpenVPN3 core: lib$LIB_NAME.so загружен")
            } catch (t: Throwable) {
                loadError = "${t.javaClass.simpleName}: ${t.message ?: "нет данных"}"
                Log.e(TAG, "OpenVPN3 core недоступен: $loadError")
            }
        }
    }

    /**
     * Поднимает туннель. Возвращает управление сразу: `connect()` работает в фоне,
     * в сервис прилетают события и строки журнала.
     *
     * @param profile   текст .ovpn (уже с встроенными ca/auth-user-pass)
     * @param tunFactory создаёт TUN через VpnService.Builder и возвращает fd
     * @param protectFd защищает fd исходящих сокетов ядра (VpnService.protect)
     * @param onLog     строка журнала ядра (можно писать в Diag)
     */
    fun start(
        profile: String,
        tunFactory: TunFactory,
        protectFd: (Int) -> Boolean,
        onLog: (String) -> Unit
    ): Boolean {
        if (!available()) {
            lastError = "ядро OpenVPN3 недоступно (${loadError ?: "библиотека не найдена"})"
            return false
        }
        stop()

        lastError = null
        lastEvent = null
        connecting = true

        val c = Client(
            tunFactory = tunFactory,
            protectFd = protectFd,
            onLog = onLog,
            onEvent = { name -> lastEvent = name }
        )

        // Профиль проверяем ДО знати: eval_config возвращает понятную ошибку
        // («не удалось разобрать конфиг») вместо зависания на connect().
        val cfg = ClientAPI_Config().apply {
            setContent(profile)
            // Сервер отдаёт AES-256-CBC + auth SHA1 + tls-version-min 1.0 —
            // это «наследные» алгоритмы, которые ядро по умолчанию отвергает.
            setEnableLegacyAlgorithms(true)
            setCompressionMode("asym")
            // TUN переживает переподключение ядра: сервис владеет дескриптором и
            // закрывает его сам, ядру не за чем пересоздавать интерфейс.
            setTunPersist(true)
            setInfo(true)
            setAllowLocalLanAccess(false)
            setRetryOnAuthFailed(true)
            setSynchronousDnsLookup(true)
            setGoogleDnsFallback(false)
            setClockTickMS(TICK_MS)
            setGuiVersion("JB VPN Android")
            setPlatformVersion(android.os.Build.VERSION.RELEASE)
            // Профили JB VPN авторизуют по логину/паролю (в .ovpn есть ca и
            // auth-user-pass, клиентского cert/key нет). Ядро OpenVPN 3 считает
            // такой профиль «внешним PKI» (eval.externalPki) и, если alias не
            // задан, обрывает подключение ДО сети с ошибкой
            // «Missing External PKI alias» (client/ovpncli.cpp:964-987).
            //
            // Штатный выход даёт сам ядро: ClientAPI_Config.disableClientCert
            // («If true, don't send client cert/key to peer») — с ним ветка
            // external PKI пропускается целиком, и ядро идёт на сервер по
            // логину/паролю, как OpenVPN 2.x. Проверено с этого же сервера
            // клиентом OpenVPN 2.6: TLS 1.3 + «Initialization Sequence Completed»
            // без клиентского сертификата.
            //
            // Если в профиле cert ВСЁ ЖЕ есть (импортированный вручную) — флаг не
            // ставим: там сертификат нужен и должен уйти на сервер.
            if (!PROFILE_HAS_CERT.containsMatchIn(profile)) setDisableClientCert(true)
        }
        val eval = runCatching { c.eval_config(cfg) }.getOrElse { t ->
            lastError = "ядро не разобрало профиль: ${t.javaClass.simpleName}: ${t.message ?: "нет данных"}"
            Log.e(TAG, lastError!!, t)
            connecting = false
            return false
        }
        if (eval.error) {
            lastError = "профиль OpenVPN отклонён ядром: ${eval.message}"
            Log.e(TAG, lastError!!)
            connecting = false
            return false
        }
        onLog("OpenVPN3: профиль принят ядром (${eval.message.take(120)})")

        // Логин/пароль передаём ядру явно, а не только через инлайн-блок в профиле:
        // так аутентификация работает независимо от того, как ядро разбирает
        // `<auth-user-pass>` внутри файла.
        credentialsFrom(profile)?.let { (user, pass) ->
            runCatching {
                val creds = net.openvpn.ovpn3.ClientAPI_ProvideCreds()
                creds.username = user
                creds.password = pass
                creds.cachePassword = false
                creds.replacePasswordWithSessionID = false
                c.provide_creds(creds)
            }.onFailure {
                Log.w(TAG, "provide_creds не сработал: ${it.javaClass.simpleName}: ${it.message}")
            }
            onLog("OpenVPN3: логин узла передан ядру (пользователь «$user»)")
        }

        client = c
        isRunning = true

        runner = Thread({
            val status = try {
                c.connect()
            } catch (t: Throwable) {
                Log.e(TAG, "OpenVPN3 connect() упал", t)
                lastError = "ядро OpenVPN3: ${t.javaClass.simpleName}: ${t.message ?: "нет данных"}"
                null
            }
            connecting = false
            isRunning = false
            if (status != null && status.error) {
                lastError = "${status.status}: ${status.message}"
                Log.w(TAG, "OpenVPN3 connect() завершился ошибкой: $lastError")
                onLog("OpenVPN3: ошибка — $lastError")
            } else {
                onLog("OpenVPN3: сессия завершена")
            }
        }, "openvpn3-run").apply {
            isDaemon = true
            start()
        }

        // Внешний такт ядра: без clock_tick() OpenVPN3 не отрабатывает таймауты и
        // keepalive. Прежний клиент (com.tim) тикер не запускал — здесь он есть.
        ticker = Thread({
            while (isRunning && !Thread.currentThread().isInterrupted) {
                runCatching { client?.clock_tick() }
                try {
                    Thread.sleep(TICK_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "openvpn3-tick").apply {
            isDaemon = true
            start()
        }
        return true
    }

    /**
     * Логин/пароль из инлайн-блока профиля:
     *   <auth-user-pass>
     *   логин
     *   пароль
     *   </auth-user-pass>
     * Возвращает null, если блока нет.
     */
    fun credentialsFrom(profile: String): Pair<String, String>? {
        val block = Regex(
            """<auth-user-pass>\s*([^\r\n<]+)\s*[\r\n]+\s*([^\r\n<]+)\s*</auth-user-pass>""",
            RegexOption.IGNORE_CASE
        ).find(profile) ?: return null
        val user = block.groupValues[1].trim()
        val pass = block.groupValues[2].trim()
        return if (user.isNotEmpty() && pass.isNotEmpty()) user to pass else null
    }

    /**
     * Директива `remote host port` из профиля — для строки состояния и журнала.
     * Возвращает null, если в профиле адрес не задан (тогда точку входа знает
     * только сервис, из заявки на подключение).
     */
    fun profileRemote(profile: String): String? = profile.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith("remote ", ignoreCase = true) }
        ?.split(' ', '\t')
        ?.filter { it.isNotBlank() }
        ?.takeIf { it.size >= 3 }
        ?.let { "${it[1]}:${it[2]}" }

    /** Гасит сессию: `stop()` ядра + ожидание выхода потоков. */
    fun stop(waitMs: Long = 2500) {
        val c = client
        client = null
        isRunning = false
        connecting = false
        if (c != null) {
            runCatching { c.stop() }
        }
        // stop() асинхронный: даём потоку connect() возможность выйти и освободить UDP-сокет
        runner?.let { t ->
            runCatching { t.join(waitMs) }
            if (t.isAlive) runCatching { t.interrupt() }
        }
        ticker?.let { runCatching { it.interrupt() } }
        runner = null
        ticker = null
        if (c != null) runCatching { c.delete() }
        lastEvent = null
    }

    /** Байты, прошедшие через транспорт ядра: (отправлено, принято). */
    fun transportStats(): Pair<Long, Long>? {
        val c = client ?: return null
        return runCatching {
            val s = c.transport_stats()
            s.bytesOut to s.bytesIn
        }.getOrNull()
    }

    /**
     * Callbacks ядра OpenVPN3. Набор переопределений повторяет эталон из
     * io.github.tim06:openvpn (`com.tim.openvpn.OpenVPNThreadv3`), чтобы ядро
     * получило ровно тот контракт, на который рассчитано.
     */
    private class Client(
        private val tunFactory: TunFactory,
        private val protectFd: (Int) -> Boolean,
        private val onLog: (String) -> Unit,
        private val onEvent: (String) -> Unit
    ) : ClientAPI_OpenVPNClient() {

        private val addresses = mutableListOf<Address>()
        private val dnsServers = mutableListOf<String>()
        private var mtu = 1500
        private var sessionName = "JB VPN"

        /** fd, уже отданный сервису: TUN переиспользуется при переподключении ядра. */
        private var establishedFd = -1

        override fun tun_builder_new(): Boolean {
            addresses.clear()
            dnsServers.clear()
            return true
        }

        override fun tun_builder_set_layer(layer: Int): Boolean = true

        override fun tun_builder_set_remote_address(address: String, ipv6: Boolean): Boolean = true

        override fun tun_builder_set_mtu(mtu: Int): Boolean {
            if (mtu > 0) this.mtu = mtu
            return true
        }

        override fun tun_builder_set_session_name(name: String): Boolean {
            if (name.isNotBlank()) sessionName = name
            return true
        }

        override fun tun_builder_add_address(
            address: String,
            prefixLength: Int,
            gateway: String,
            ipv6: Boolean,
            net30: Boolean
        ): Boolean {
            addresses += Address(address, prefixLength, ipv6)
            return true
        }

        override fun tun_builder_add_dns_server(address: String, ipv6: Boolean): Boolean {
            dnsServers += address
            return true
        }

        /**
         * Маршруты и «reroute gw» ядра намеренно игнорируем: маршрутизацию
         * задаём сами в VpnService.Builder (0.0.0.0/0 либо исключения RU-подсетей
         * при включённом «Открывать российские приложения»). Так правила split
         * tunnel и Kill Switch остаются такими же, как на Xray-транспорте.
         */
        override fun tun_builder_add_route(
            address: String,
            prefixLength: Int,
            metric: Int,
            ipv6: Boolean
        ): Boolean = true

        override fun tun_builder_exclude_route(
            address: String,
            prefixLength: Int,
            metric: Int,
            ipv6: Boolean
        ): Boolean = true

        override fun tun_builder_reroute_gw(ipv4: Boolean, ipv6: Boolean, flags: Long): Boolean = true

        override fun tun_builder_add_search_domain(domain: String): Boolean = true

        override fun tun_builder_set_proxy_http(host: String, port: Int): Boolean = true

        override fun tun_builder_set_proxy_https(host: String, port: Int): Boolean = true

        /**
         * Ядро допускает прямой отказ от локальных сетей, но вернуть null нельзя:
         * C++ разворачивает результат в указатель и получит падение. Пустой вектор
         * означает «локальных сетей нет» — маршрутами внутрь LAN мы не управляем.
         */
        override fun tun_builder_get_local_networks(ipv6: Boolean): ClientAPI_StringVec =
            ClientAPI_StringVec()

        /** Ядро просит интерфейс — создаём TUN в сервисе и отдаём то, что он вернул. */
        override fun tun_builder_establish(): Int {
            if (establishedFd >= 0) return establishedFd
            val spec = TunSpec(
                addresses = addresses.toList(),
                mtu = mtu,
                dnsServers = dnsServers.toList(),
                sessionName = sessionName
            )
            onLog(
                "OpenVPN3: TUN — адреса " +
                    addresses.joinToString(",") { "${it.ip}/${it.prefix}${if (it.ipv6) " (v6)" else ""}" } +
                    ", mtu $mtu, dns ${dnsServers.joinToString(",").ifBlank { "—" }}"
            )
            val fd = runCatching { tunFactory.establish(spec) }.getOrElse { t ->
                Log.e(TAG, "не удалось создать TUN для OpenVPN3", t)
                -1
            }
            establishedFd = fd
            return fd
        }

        override fun tun_builder_teardown(pullRemovedRoutes: Boolean) {
            // Дескриптором владеет сервис: ядру интерфейс не отдаём и не закрываем.
        }

        /** Исходящие сокеты ядра не должны попасть в наш же TUN — иначе петля. */
        override fun socket_protect(socket: Int, remote: String, ipv6: Boolean): Boolean =
            runCatching { protectFd(socket) }.getOrDefault(false)

        override fun log(info: ClientAPI_LogInfo) {
            info.text?.trim()?.takeIf { it.isNotEmpty() }?.let(onLog)
        }

        override fun event(ev: ClientAPI_Event) {
            val name = ev.name ?: "?"
            onEvent(name)
            val info = ev.info?.takeIf { it.isNotBlank() }
            if (ev.error || ev.fatal) {
                lastError = buildString {
                    append(name)
                    if (info != null) append(": ").append(info)
                }
                Log.w(TAG, "OpenVPN3 событие: $name ${info ?: ""}")
            }
            onLog("OpenVPN3 событие: $name${info?.let { " — $it" } ?: ""}")
        }

        /** Не висеть на «pause on connection timeout» — пробуем восстановиться сами. */
        override fun pause_on_connection_timeout(): Boolean = false

        override fun external_pki_cert_request(req: net.openvpn.ovpn3.ClientAPI_ExternalPKICertRequest) {
            // Сюда попадаем только если профиль объявил внешний PKI (сертификат в
            // файле не лежит). У профилей JB VPN клиентского сертификата нет —
            // отвечаем ядру понятной причиной, а не молчанием: с молчанием ядро
            // само печатает сухое «Missing External PKI alias» без объяснений.
            req.setError(true)
            req.setErrorText("клиентского сертификата нет: доступ по логину/паролю (.ovpn без cert)")
        }

        override fun external_pki_sign_request(req: net.openvpn.ovpn3.ClientAPI_ExternalPKISignRequest) {
            // Внешней подписи нет: ключа вне профиля не выдаём (см. выше).
            req.setError(true)
            req.setErrorText("внешний ключ подписи не используется: .ovpn с логином/паролем")
        }
    }
}
