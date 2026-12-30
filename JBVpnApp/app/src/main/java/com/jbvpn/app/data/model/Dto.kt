package com.jbvpn.app.data.model

import org.json.JSONArray
import org.json.JSONObject

/*
 * Модели и парсинг под БОЕВОЙ App API: https://jbvpn.art/app/v1
 *
 * Источник истины — cabinet_server.py::_app() + vpncore/app_api.py:
 *   /health /pricing /register /verify /verify/resend /verify/state /verify/tg
 *   /login /logout /config /subscription /servers /devices /devices/remove
 *   /devices/rotate /ovpn /ip /rotate /delete /report
 *
 * Все ответы — конверт {"ok": true, ...} либо {"ok": false, "error": "<код>"}.
 * Разбор — через org.json (без Gson/Retrofit), как в проверенном старом клиенте.
 */

/* ================= UI-модели (используются экранами) ================= */

/** Локация для UI. id — стабильный локальный ключ, sid — строковый id боевого API. */
data class ServerDto(
    val id: Long,
    val country: String,
    val city: String? = null,
    val ipAddress: String,
    val port: Int? = null,
    val load: Int = 0,
    val ping: Int = 0,
    val protocol: String? = null,
    val countryCode: String? = null,
    val sid: String? = null,
    /** "vless" — ядро Xray в приложении; "builtin" — встроенный VPN ОС (L2TP/IPsec). */
    val kind: String? = null,
    /**
     * Персональная VLESS-ссылка узла — уходит в сервис (EXTRA_VLESS). Именно она
     * делает выбор сервера настоящим: каждый узел подключается своей ссылкой.
     */
    val vless: String? = null,
    /** Резервная ссылка того же узла: VLESS+WS+TLS (когда Reality режется оператором). */
    val vlessWs: String? = null,
    /** Резервный адрес WS-фронта: тот же Host/SNI, другой IP для TCP. */
    val vlessWsAlt: String? = null,
    /** Hysteria 2 (UDP 8443) для этого узла — тот же UUID, другое ядро-транспорт. */
    val hysteria: String? = null,
    /** Публичный IP узла — ожидаемый выход; сверяем с фактическим после подъёма. */
    val exitIp: String? = null,
    /** Жив ли узел (health-замер сервера) — мёртвые не показываем как рабочие. */
    val online: Boolean = true,
    /** Задержка узла по замеру сервера (мс); локальный [ping] может быть ещё не измерен. */
    val latencyMs: Int = 0,
    /** Потери пакетов до узла по замеру сервера (%), 0 — норма. */
    val lossPct: Double = 0.0,
    /** Узел отвечает, но канал деградировал (задержка/потери) — авто-выбор его обходит. */
    val degraded: Boolean = false
) {
    val title: String get() = if (city.isNullOrBlank()) country else "$country · $city"

    /** Встроенный (L2TP/SoftEther) узел — туннель поднимает сама ОС, не приложение. */
    val isBuiltin: Boolean get() = kind == "builtin" || protocol == "l2tp-ipsec"

    /** Готов ли узел к подключению: живой и с персональной ссылкой. */
    val isConnectable: Boolean get() = !isBuiltin && online &&
        (!vless.isNullOrBlank() || !vlessWs.isNullOrBlank())

    /** Пинг для сортировки/авто-выбора: локальный, если он есть, иначе серверный. */
    val effectivePing: Int get() = when {
        ping > 0 -> ping
        latencyMs > 0 -> latencyMs
        else -> Int.MAX_VALUE
    }

    /** Живой, не деградировавший узел, пригодный для авто-выбора (не builtin). */
    val isStable: Boolean get() = !isBuiltin && online && !degraded
}

/** Устройство (персональный профиль .ovpn) в терминах старого экрана «Подключения». */
data class VpnKeyDto(
    val id: Long,
    val host: String? = null,
    val active: Boolean = false,
    val label: String? = null,
    val code: String? = null
)

data class KeysDto(
    val keysTotal: Int = 1,
    val keysUsed: Int = 0,
    val keys: List<VpnKeyDto> = emptyList()
)

data class TariffDto(
    val name: String,
    val expiresAt: Long? = null,
    val daysLeft: Int = 0,
    val active: Boolean = true
)

data class ProfileDto(
    val email: String,
    val tariff: TariffDto? = null,
    val balance: Double = 0.0
)

/* ================= Модели боевого App API ================= */

data class Account(val id: Long, val email: String, val verified: Int = 0)

data class Subscription(
    val status: String,
    val expiresAt: Long,
    val daysLeft: Int,
    val devices: Int
) {
    val active: Boolean get() = status == "active" && expiresAt > System.currentTimeMillis() / 1000
}

data class VlessKey(
    val server: String,
    val serverName: String,
    val uuid: String,
    val email: String,
    val vless: String?,
    val vlessWsAlt: String? = null,
    val links: List<String>
)

data class ServerInfo(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val protocol: String,
    val enabled: Boolean,
    /** "vless" | "builtin" (встроенный L2TP/IPsec). */
    val kind: String = "vless",
    /** Явные метаданные локации от API (для builtin-узла имя не вида «Город-XX»). */
    val country: String = "",
    val city: String = "",
    val countryCode: String = "",
    /**
     * Персональная VLESS-ссылка ЭТОГО узла. Раньше её в ответе не было, поэтому
     * приложение подключалось к серверу по умолчанию из `/config.key.vless` —
     * выбор сервера в интерфейсе ни на что не влиял.
     */
    val vless: String = "",
    /**
     * Резервная ссылка ТОГО ЖЕ узла, но другим транспортом — VLESS+WebSocket+TLS
     * (обычный HTTPS-вид снаружи). Нужна, когда оператор режет Reality по подписи:
     * узел остаётся тем же, меняется только транспорт (поле `vless_ws` от API).
     */
    val vlessWs: String = "",
    /**
     * Резервный WS-фронт: та же ссылка/путь/Host/SNI, но другой IP для TCP.
     * Нужен, когда основной IP фасада блокируют, а домен и сертификат живы.
     */
    val vlessWsAlt: String = "",
    /** Hysteria 2 (UDP 8443) — ссылка `hysteria2://` того же узла и UUID. */
    val hysteria: String = "",
    /** Публичный IP узла: по нему проверяем, что выход реально через выбранный сервер. */
    val exitIp: String = "",
    /** Жив ли узел по последнему health-замеру сервера. */
    val online: Boolean = true,
    /** Сколько клиентов на узле (свободнее — меньше). */
    val clients: Int = 0,
    /** Задержка узла по замеру сервера, мс. */
    val latencyMs: Int = 0,
    /** Потери пакетов до узла по замеру сервера (%), 0 — норма. */
    val lossPct: Double = 0.0,
    /** Деградация канала по health-замеру сервера (высокая задержка/потери). */
    val degraded: Boolean = false
)

/** Персональные параметры встроенного L2TP/IPsec (поле `conn` в /config). */
data class L2tpConn(
    val type: String,
    val server: String,
    val psk: String,
    val login: String,
    val password: String,
    val personal: Boolean = false
)

data class PlanInfo(
    val code: String,
    val name: String,
    val monthly: Int,
    val devices: Int,
    val badge: String,
    val features: List<String>
)

data class TermInfo(val months: Int, val discount: Int)

data class Pricing(val packages: List<PlanInfo>, val terms: List<TermInfo>)

data class DeviceInfo(
    val id: Long,
    val slot: Int,
    val label: String,
    val login: String,
    val node: String,
    val status: String,
    val createdAt: Long,
    val lastIssuedAt: Long,
    val code: String?,
    val issued: Boolean,
    val passwordSet: Boolean,
    /**
     * Каким клиентом открыт этот файл: "" (не отмечен) | "jbvpn" | "openvpn".
     * Правило сервиса: один файл обслуживает ОДНО приложение одновременно — если
     * тот же .ovpn подключить в другом клиенте, сервер обрывает прежнюю сессию.
     */
    val boundApp: String = "",
    /** Когда файл отмечен за приложением (unix-время, 0 — метки нет). */
    val boundAt: Long = 0,
    /**
     * Тип устройства: "app" — слот приложения со СВОИМ VLESS-UUID (файла .ovpn
     * не существует, ключ привязан к аккаунту), "openvpn" — персональный .ovpn.
     */
    val kind: String = "openvpn",
    /** Готовые VLESS-ссылки слота по узлам (только для kind = "app"). */
    val vless: Map<String, String> = emptyMap(),
    /**
     * Основное устройство аккаунта. Основное всегда одно: его ключ и файл
     * показываются первыми в кабинете, остальные слоты продолжают работать.
     * Отметку можно перенести на другой слот, ключи и подписка при этом не меняются.
     */
    val main: Boolean = false
) {
    val isApp: Boolean get() = kind == "app"

    val active: Boolean get() = status == "active"

    /** Человекочитаемое имя приложения, к которому привязан файл. */
    val boundAppTitle: String
        get() = when (boundApp) {
            "jbvpn" -> "JB VPN"
            "openvpn" -> "OpenVPN"
            else -> ""
        }
}

data class DevicesInfo(
    val limit: Int,
    val used: Int,
    val total: Int,
    val canAdd: Boolean,
    val active: Boolean,
    val devices: List<DeviceInfo>,
    /** id основного устройства (сервер отдаёт в ответе на смену основного). */
    val mainId: Long = 0
)

data class PayInfo(val phone: String, val card: String, val window: String)

data class Session(val token: String, val expiresAt: Long, val account: Account?)

/**
 * Незавершённая смена пароля из приложения (GET /password/change).
 * Нужна, чтобы после сворачивания/перезапуска форма возвращалась на шаг кода,
 * а кнопка «отправить снова» не ловила 429 в первые [wait] секунд.
 */
data class PwdChangeState(
    val pending: Boolean,
    val email: String? = null,
    val expiresIn: Int = 0,
    val wait: Int = 0,
    val triesLeft: Int = 0
)

/** Ответ /password/change/start|resend: письмо ушло, кулдаун повтора и срок жизни кода. */
data class PwdChangeSent(
    val email: String? = null,
    val wait: Int = 0,
    val expiresIn: Int = 0
)

/** Один активный сеанс аккаунта (GET /sessions). Токен сервер наружу не отдаёт. */
data class SessionItem(
    val current: Boolean,
    val device: String,
    val createdAt: Long,
    val expiresAt: Long
)

data class SessionsInfo(val sessions: List<SessionItem>, val count: Int)

/** Полный ответ /config — аккаунт, подписка, ключ, ноды, тарифы, устройства. */
data class AppConfig(
    val account: Account?,
    val subscription: Subscription?,
    val key: VlessKey?,
    val servers: List<ServerInfo>,
    val pricing: Pricing?,
    val hasKey: Boolean,
    val devices: DevicesInfo?,
    /** Персональные L2TP/IPsec-параметры (сервер/логин/пароль/PSK) для builtin-узла. */
    val conn: L2tpConn? = null
)

/** Ошибка API с машинным кодом (unauthorized/bad_credentials/email_not_verified/...). */
class ApiException(val code: String, val detail: String? = null) :
    Exception(detail?.takeIf { it.isNotBlank() } ?: code)

/* ================= Парсинг ================= */

object Json {

    /** Конверт ответа: достаём JSONObject, бросаем ApiException при ok=false. */
    fun envelope(text: String): JSONObject {
        val obj = try {
            if (text.isBlank()) JSONObject() else JSONObject(text)
        } catch (e: Exception) {
            throw ApiException("bad_response", text.take(200))
        }
        if (!obj.optBoolean("ok", false)) {
            throw ApiException(
                obj.optString("error", "server_error"),
                obj.optString("detail", "").ifBlank { null }
            )
        }
        return obj
    }

    fun account(o: JSONObject?): Account? {
        o ?: return null
        if (o.isNull("email")) return null
        return Account(o.optLong("id", 0), o.optString("email", ""), o.optInt("verified", 0))
    }

    fun subscription(o: JSONObject?): Subscription? {
        if (o == null || o.isNull("status")) return null
        return Subscription(
            status = o.optString("status", ""),
            expiresAt = o.optLong("expires_at", 0),
            daysLeft = o.optInt("days_left", 0),
            devices = o.optInt("devices", 1)
        )
    }

    fun key(o: JSONObject?): VlessKey? {
        if (o == null || o.isNull("uuid")) return null
        val links = ArrayList<String>()
        o.optJSONArray("links")?.let { a -> for (i in 0 until a.length()) links.add(a.optString(i)) }
        val vless = if (o.isNull("vless")) null else o.optString("vless", null)
        return VlessKey(
            server = o.optString("server", ""),
            serverName = o.optString("server_name", ""),
            uuid = o.optString("uuid", ""),
            email = o.optString("email", ""),
            vless = vless?.ifBlank { null },
            vlessWsAlt = if (o.isNull("vless_ws_alt")) null
                else o.optString("vless_ws_alt", "").ifBlank { null },
            links = links
        )
    }

    fun servers(a: JSONArray?): List<ServerInfo> {
        a ?: return emptyList()
        val out = ArrayList<ServerInfo>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            out.add(
                ServerInfo(
                    id = o.optString("id", ""),
                    name = o.optString("name", ""),
                    host = o.optString("host", ""),
                    port = o.optInt("port", 0),
                    protocol = o.optString("protocol", ""),
                    enabled = o.optBoolean("enabled", true),
                    kind = o.optString("kind", "vless"),
                    country = o.optString("country", ""),
                    city = o.optString("city", ""),
                    countryCode = o.optString("country_code", ""),
                    vless = if (o.isNull("vless")) "" else o.optString("vless", ""),
                    vlessWs = if (o.isNull("vless_ws")) "" else o.optString("vless_ws", ""),
                    vlessWsAlt = if (o.isNull("vless_ws_alt")) ""
                        else o.optString("vless_ws_alt", ""),
                    hysteria = if (o.isNull("hysteria")) "" else o.optString("hysteria", ""),
                    exitIp = o.optString("exit_ip", ""),
                    online = o.optBoolean("online", true),
                    clients = o.optInt("clients", 0),
                    latencyMs = o.optInt("latency_ms", 0),
                    lossPct = if (o.isNull("loss_pct")) 0.0 else
                        o.optDouble("loss_pct", 0.0).let { if (it.isNaN()) 0.0 else it },
                    degraded = o.optBoolean("degraded", false)
                )
            )
        }
        return out
    }

    fun pricing(o: JSONObject?): Pricing? {
        o ?: return null
        val pkgs = ArrayList<PlanInfo>()
        o.optJSONArray("packages")?.let { arr ->
            for (i in 0 until arr.length()) {
                val p = arr.optJSONObject(i) ?: continue
                val feats = ArrayList<String>()
                p.optJSONArray("features")?.let { f ->
                    for (j in 0 until f.length()) feats.add(f.optString(j))
                }
                pkgs.add(
                    PlanInfo(
                        code = p.optString("code", ""),
                        name = p.optString("name", ""),
                        monthly = p.optInt("monthly", 0),
                        devices = p.optInt("devices", 1),
                        badge = p.optString("badge", ""),
                        features = feats
                    )
                )
            }
        }
        val terms = ArrayList<TermInfo>()
        o.optJSONArray("terms")?.let { arr ->
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                terms.add(TermInfo(t.optInt("months", 1), t.optInt("discount", 0)))
            }
        }
        return Pricing(pkgs, terms)
    }

    fun device(o: JSONObject?): DeviceInfo? {
        o ?: return null
        if (o.isNull("id")) return null
        return DeviceInfo(
            id = o.optLong("id", 0),
            slot = o.optInt("slot", 0),
            label = o.optString("label", ""),
            login = o.optString("login", ""),
            node = o.optString("node", ""),
            status = o.optString("status", ""),
            createdAt = o.optLong("created_at", 0),
            lastIssuedAt = o.optLong("last_issued_at", 0),
            code = if (o.isNull("code")) null else o.optString("code", null)?.ifBlank { null },
            issued = o.optBoolean("issued", false),
            passwordSet = o.optBoolean("password_set", false),
            boundApp = o.optString("bound_app", ""),
            boundAt = o.optLong("bound_at", 0),
            kind = o.optString("kind", "openvpn"),
            vless = run {
                val m = LinkedHashMap<String, String>()
                o.optJSONObject("vless")?.let { obj ->
                    obj.keys().forEach { k -> m[k] = obj.optString(k, "") }
                }
                m
            },
            main = o.optBoolean("main", false)
        )
    }

    fun devices(o: JSONObject): DevicesInfo {
        val list = ArrayList<DeviceInfo>()
        o.optJSONArray("devices")?.let { a ->
            for (i in 0 until a.length()) device(a.optJSONObject(i))?.let { list.add(it) }
        }
        return DevicesInfo(
            limit = o.optInt("limit", 0),
            used = o.optInt("used", list.count { it.active }),
            total = o.optInt("total", list.size),
            canAdd = o.optBoolean("can_add", false),
            active = o.optBoolean("active", o.optInt("limit", 0) > 0),
            devices = list,
            mainId = o.optLong("main_id", 0)
        )
    }

    fun pwdChangeState(o: JSONObject): PwdChangeState = PwdChangeState(
        pending = o.optBoolean("pending", false),
        email = o.optString("email", "").ifBlank { null },
        expiresIn = o.optInt("expires_in", 0),
        wait = o.optInt("wait", 0),
        triesLeft = o.optInt("tries_left", 0)
    )

    fun pwdChangeSent(o: JSONObject): PwdChangeSent = PwdChangeSent(
        email = o.optString("email", "").ifBlank { null },
        wait = o.optInt("wait", 0),
        expiresIn = o.optInt("expires_in", 0)
    )

    fun sessions(o: JSONObject): SessionsInfo {
        val list = ArrayList<SessionItem>()
        o.optJSONArray("sessions")?.let { a ->
            for (i in 0 until a.length()) {
                val s = a.optJSONObject(i) ?: continue
                list.add(
                    SessionItem(
                        current = s.optBoolean("current", false),
                        device = s.optString("device", ""),
                        createdAt = s.optLong("created_at", 0),
                        expiresAt = s.optLong("expires_at", 0)
                    )
                )
            }
        }
        return SessionsInfo(list, o.optInt("count", list.size))
    }

    fun pay(o: JSONObject?): PayInfo? {
        o ?: return null
        return PayInfo(
            phone = o.optString("phone", ""),
            card = o.optString("card", ""),
            window = o.optString("window", "")
        )
    }

    fun l2tpConn(o: JSONObject?): L2tpConn? {
        o ?: return null
        if (o.isNull("server")) return null
        val server = o.optString("server", "")
        if (server.isBlank()) return null
        return L2tpConn(
            type = o.optString("type", "L2TP/IPsec"),
            server = server,
            psk = o.optString("psk", ""),
            login = o.optString("login", ""),
            password = o.optString("password", ""),
            personal = o.optBoolean("personal", false)
        )
    }

    fun config(obj: JSONObject): AppConfig = AppConfig(
        account = account(obj.optJSONObject("account")),
        subscription = subscription(obj.optJSONObject("subscription")),
        key = key(obj.optJSONObject("key")),
        servers = servers(obj.optJSONArray("servers")),
        pricing = pricing(obj.optJSONObject("pricing")),
        hasKey = obj.optBoolean("has_key", false),
        devices = obj.optJSONObject("devices")?.let { devices(it) },
        conn = l2tpConn(obj.optJSONObject("conn"))
    )
}

/* ================= Мапперы live → UI ================= */

object Maps {

    private fun flagOfName(name: String): String? {
        val last = name.substringAfterLast('-', "")
        return if (last.length == 2 && last.all { it in 'A'..'Z' }) last else null
    }

    fun server(s: ServerInfo): ServerDto {
        // Имя ноды вида "Amsterdam-NL" / "Frankfurt-DE". Для builtin-узла API
        // может прислать явные country/city/country_code (имя «Франкфурт» кода не даёт).
        val parts = s.name.split('-')
        val code: String? = if (s.countryCode.isNotBlank()) s.countryCode else flagOfName(s.name)
        val derivedCountry =
            if (code != null && parts.size > 1) parts.dropLast(1).joinToString("-") else s.name
        val country = s.country.ifBlank { derivedCountry }
        val cityOrNull = s.city.ifBlank {
            if (code != null && s.country.isBlank()) code else ""
        }.takeIf { it.isNotBlank() }
        return ServerDto(
            id = s.id.hashCode().toLong(),
            country = country.ifBlank { s.name },
            city = cityOrNull,
            ipAddress = s.host,
            port = s.port.takeIf { it > 0 },
            load = s.clients,
            ping = s.latencyMs,
            protocol = s.protocol,
            countryCode = code,
            sid = s.id,
            kind = s.kind.ifBlank { "vless" },
            vless = s.vless.ifBlank { null },
            vlessWs = s.vlessWs.ifBlank { null },
            vlessWsAlt = s.vlessWsAlt.ifBlank { null },
            hysteria = s.hysteria.ifBlank { null },
            exitIp = s.exitIp.ifBlank { null },
            online = s.online,
            latencyMs = s.latencyMs,
            lossPct = s.lossPct,
            degraded = s.degraded
        )
    }

    fun servers(list: List<ServerInfo>): List<ServerDto> =
        list.filter { it.enabled }.map { server(it) }

    /**
     * Разбор ответа `POST /node` (закрепление узла на сервере). Сервер помечает
     * узел основным и отдаёт свежий список нод — берём из него выбранный узел,
     * вместе с его персональной ссылкой.
     */
    fun nodeSelection(o: JSONObject): ServerDto? {
        val id = o.optString("server", "")
        if (id.isBlank()) return null
        return servers(Json.servers(o.optJSONArray("servers"))).firstOrNull { it.sid == id }
    }

    fun profile(cfg: AppConfig, fallbackEmail: String?): ProfileDto {
        val sub = cfg.subscription
        val tariff = if (sub != null) {
            TariffDto(
                name = "JB VPN · ${sub.devices} устр.",
                expiresAt = sub.expiresAt,
                daysLeft = sub.daysLeft,
                active = sub.active
            )
        } else {
            TariffDto(name = "Нет активной подписки", daysLeft = 0, active = false)
        }
        return ProfileDto(
            email = cfg.account?.email ?: fallbackEmail.orEmpty(),
            tariff = tariff,
            balance = 0.0                 // в боевом API баланса в рублях нет
        )
    }

    fun keys(devs: DevicesInfo?): KeysDto {
        if (devs == null) return KeysDto()
        return KeysDto(
            keysTotal = devs.limit.coerceAtLeast(1),
            keysUsed = devs.used,
            keys = devs.devices.map {
                VpnKeyDto(
                    id = it.id,
                    host = if (it.login.isBlank()) it.node else it.login,
                    active = it.active,
                    label = it.label,
                    code = it.code
                )
            }
        )
    }
}
