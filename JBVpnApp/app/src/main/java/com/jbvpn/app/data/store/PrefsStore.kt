package com.jbvpn.app.data.store

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "jbvpn_prefs")

/** Пользовательские настройки приложения. */
data class AppSettings(
    val splitTunnelEnabled: Boolean = false,
    val openRuApps: Boolean = true,
    val killSwitch: Boolean = false,
    val autoStart: Boolean = false,
    /** Автопереподключение и переход на другой узел при обрыве. */
    val autoReconnect: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val selectedApps: Set<String> = emptySet(),
    val autoServer: Boolean = true,
    val selectedServerId: Long? = null,
    /**
     * Выбранный протокол подключения. В приложении их три:
     * Reality (`PROTO_VLESS`, основной), SoftEther (`PROTO_SOFTETHER`) и
     * OpenVPN (`PROTO_OPENVPN`). По умолчанию — Reality.
     */
    val protocol: String = PROTO_VLESS,
    /**
     * «Только IPv4»: не поднимать IPv6 в TUN и резолвить адрес узла лишь в IPv4.
     * Нужно на сетях, где IPv6-маршрут до узла объявлен, но трафик по нему
     * дропается (ядро «висит» на неверной семье адресов). На сотовой сети режим
     * включается автоматически, но пользователь может включить его и сам
     * (домашний Wi-Fi с «полуживым» IPv6).
     */
    val ipv4Only: Boolean = false,
    /** Последний сервер — нужен автозапуску после перезагрузки. */
    val resumeHost: String? = null,
    val resumePort: Int = 443,
    /** VLESS-ссылка последнего узла — чтобы автозапуск поднимал именно его. */
    val resumeVless: String? = null,
    /** Резервная ссылка ТОГО ЖЕ узла (VLESS+WS+TLS): сторож переходит на неё,
     *  если Reality не поднимается несколько попыток подряд. */
    val resumeVlessWs: String? = null,
    /** Резервный адрес того же WS-фронта (второй IP, Host/SNI не меняются). */
    val resumeVlessWsAlt: String? = null,
    /** Резервная Hysteria 2-ссылка того же узла: автоматический fallback, если Reality/WS не поднялись. */
    val resumeHysteria: String? = null,
    /** Название/страна/транспорт последнего узла — чтобы после выгрузки процесса
     *  сторож поднял туннель с теми же подписями, а не «безымянный сервер». */
    val resumeTitle: String? = null,
    val resumeCountry: String? = null,
    val resumeProtocol: String? = null,
    /**
     * Ожидаемый выход узла (`exit_ip` из каталога) последнего подключения.
     *
     * Хранится отдельно, потому что самовосстановление собирает intent заново и
     * раньше теряло это поле. Без него сверка выхода не работала: приложение
     * объявляло «выход подтверждён узлом» на ЛЮБОМ внешнем IP — в отчёте 1.6.18
     * так «подтвердился» адрес оператора 146.66.201.56 при живом узле 78.17.187.4.
     */
    val resumeExit: String? = null,
    /** Момент окончания подписки (автопродление не делаем). */
    val sessionStartedAt: Long = 0L,
    /**
     * «Держать соединение постоянно» (по умолчанию включено).
     *
     * Лечит главную жалобу «через 5–15 минут VPN сам отключается»: служба держит
     * Wi-Fi-lock и частичный wake-lock, а внешний будильник поднимает её обратно,
     * если система всё-таки выгрузила процесс. Выключить можно в настройках —
     * тогда приложение ведёт себя как обычный VPN «на время».
     */
    val keepAlive: Boolean = true,
    /**
     * Туннель ДОЛЖЕН быть поднят: true при подключении, false при отключении
     * пользователем. По этому флагу будильник-«лекарь» понимает, что обрыв был
     * нежелательным и соединение надо восстановить, а не оставить выключенным.
     */
    val wantConnected: Boolean = false
) {
    companion object {
        /** Основной протокол: VLESS + Reality (ядро Xray внутри приложения). */
        const val PROTO_VLESS = "vless"
        /** Hysteria 2 через то же ядро Xray: UDP 8443, быстрее на мобильных сетях. */
        const val PROTO_HYSTERIA = "hysteria"
        const val PROTO_SOFTETHER = "softether"
        const val PROTO_OPENVPN = "openvpn"

        /**
         * L2TP/IPsec больше не выбирается в приложении (осталось четыре протокола:
         * Reality, Hysteria 2, SoftEther, OpenVPN). Константа сохранена только для
         * миграции старого сохранённого значения — см. [PrefsStore.settings].
         */
        @Deprecated("L2TP убран из списка протоколов приложения")
        const val PROTO_L2TP = "l2tp"
    }
}

class PrefsStore(private val context: Context) {

    val settings: Flow<AppSettings> = context.dataStore.data
        // Повреждённый файл DataStore (или недоступный каталог) не должен ронять
        // приложение при старте: отдаём значения по умолчанию.
        .catch { t ->
            if (t is IOException) emit(emptyPreferences()) else throw t
        }
        .map { p ->
        AppSettings(
            splitTunnelEnabled = p[K_SPLIT] ?: false,
            openRuApps = p[K_RU] ?: true,
            killSwitch = p[K_KILL] ?: false,
            autoStart = p[K_AUTOSTART] ?: false,
            autoReconnect = p[K_RECONNECT] ?: true,
            notificationsEnabled = p[K_NOTIF] ?: true,
            selectedApps = p[K_APPS] ?: emptySet(),
            autoServer = p[K_AUTO] ?: true,
            selectedServerId = p[K_SERVER],
            // Миграция: сохранённый ранее «l2tp» больше не предлагается — переводим
            // такого пользователя на основной протокол Reality.
            protocol = (p[K_PROTO] ?: AppSettings.PROTO_VLESS)
                .let { if (it == AppSettings.PROTO_L2TP) AppSettings.PROTO_VLESS else it },
            ipv4Only = p[K_IPV4] ?: false,
            resumeHost = p[K_RESUME_HOST],
            resumePort = p[K_RESUME_PORT] ?: 443,
            resumeVless = p[K_RESUME_VLESS],
            resumeVlessWs = p[K_RESUME_WS],
            resumeVlessWsAlt = p[K_RESUME_WS_ALT],
            resumeHysteria = p[K_RESUME_HYSTERIA],
            resumeTitle = p[K_RESUME_TITLE],
            resumeCountry = p[K_RESUME_COUNTRY],
            resumeProtocol = p[K_RESUME_PROTO],
            resumeExit = p[K_RESUME_EXIT],
            sessionStartedAt = p[K_SESSION_START] ?: 0L,
            keepAlive = p[K_KEEPALIVE] ?: true,
            wantConnected = p[K_WANT] ?: false
        )
    }

    suspend fun setSplitTunnel(v: Boolean) = edit { it[K_SPLIT] = v }
    suspend fun setOpenRuApps(v: Boolean) = edit { it[K_RU] = v }
    suspend fun setKillSwitch(v: Boolean) = edit { it[K_KILL] = v }
    suspend fun setAutoStart(v: Boolean) = edit { it[K_AUTOSTART] = v }
    suspend fun setAutoReconnect(v: Boolean) = edit { it[K_RECONNECT] = v }
    suspend fun setNotifications(v: Boolean) = edit { it[K_NOTIF] = v }
    suspend fun setSelectedApps(v: Set<String>) = edit { it[K_APPS] = v }
    suspend fun setAutoServer(v: Boolean) = edit { it[K_AUTO] = v }
    suspend fun setSelectedServer(id: Long?) = edit { if (id == null) it.remove(K_SERVER) else it[K_SERVER] = id }
    suspend fun setProtocol(v: String) = edit { it[K_PROTO] = v }
    suspend fun setIpv4Only(v: Boolean) = edit { it[K_IPV4] = v }
    suspend fun setKeepAlive(v: Boolean) = edit { it[K_KEEPALIVE] = v }

    /**
     * Последний известный список устройств/ключей (сырой JSON ответа /devices).
     *
     * Нужен не для красоты: без кэша экран «Ключи» на холодном старте без сети
     * (или в момент, когда кабинет недоступен) выглядел как «нет действующих
     * ключей» при живом ключе. Кэш только для показа — все действия идут в сеть.
     */
    suspend fun setDevicesCache(json: String?) = edit {
        if (json.isNullOrBlank()) it.remove(K_DEVICES) else it[K_DEVICES] = json
    }

    suspend fun devicesCache(): String? =
        context.dataStore.data.catch { t ->
            if (t is IOException) emit(emptyPreferences()) else throw t
        }.map { it[K_DEVICES] }.first()

    /**
     * Последний УСПЕШНЫЙ ответ /config целиком (аккаунт, подписка, ключ, узлы,
     * тарифы) вместе со временем получения.
     *
     * Зачем: на мобильной сети оператор режет DNS/SNI до нашего домена, и
     * приложение показывало «нет активной подписки» человеку с оплаченным
     * тарифом — просто потому, что не смогло перечитать /config. С кэшем
     * интерфейс показывает последнее известное состояние, а не пустоту.
     */
    suspend fun setConfigCache(json: String?, owner: String? = null) = edit {
        if (json.isNullOrBlank()) {
            it.remove(K_CONFIG)
            it.remove(K_CONFIG_AT)
            it.remove(K_CONFIG_OWNER)
        } else {
            it[K_CONFIG] = json
            it[K_CONFIG_AT] = System.currentTimeMillis()
            if (owner.isNullOrBlank()) it.remove(K_CONFIG_OWNER)
            else it[K_CONFIG_OWNER] = owner.trim().lowercase()
        }
    }

    /**
     * Кэш /config: JSON и момент сохранения (мс).
     *
     * [owner] — e-mail текущего аккаунта: кэш другого пользователя не отдаём,
     * иначе после смены аккаунта без сети показывалась бы чужая подписка.
     * Возраст не ограничиваем: актуальность тарифа определяется его expires_at
     * в самой модели, а без сети последние известные данные лучше пустого экрана.
     */
    suspend fun configCache(owner: String? = null): Pair<String, Long>? =
        context.dataStore.data.catch { t ->
            if (t is IOException) emit(emptyPreferences()) else throw t
        }.map { p ->
            val json = p[K_CONFIG]
            val savedOwner = p[K_CONFIG_OWNER]
            val want = owner?.trim()?.lowercase().orEmpty()
            if (json == null) {
                null
            } else if (want.isNotEmpty() && !savedOwner.isNullOrBlank() && savedOwner != want) {
                null
            } else {
                json to (p[K_CONFIG_AT] ?: 0L)
            }
        }.first()

    /** Очистить кэш аккаунта при явном выходе/смене пользователя. */
    suspend fun clearAccountCache() = edit {
        it.remove(K_CONFIG)
        it.remove(K_CONFIG_AT)
        it.remove(K_CONFIG_OWNER)
        it.remove(K_DEVICES)
    }

    /** Отметка «туннель должен быть поднят» — по ней работает самовосстановление. */
    suspend fun setWantConnected(v: Boolean) = edit { it[K_WANT] = v }

    suspend fun setResume(host: String, port: Int, vless: String? = null) = edit {
        it[K_RESUME_HOST] = host
        it[K_RESUME_PORT] = port
        if (vless.isNullOrBlank()) it.remove(K_RESUME_VLESS) else it[K_RESUME_VLESS] = vless
        it[K_SESSION_START] = System.currentTimeMillis()
    }

    /**
     * Резервная (WS) ссылка последнего узла. Отдельно от основной: сторож должен
     * иметь возможность переключить транспорт, не теряя исходный Reality-адрес.
     */
    suspend fun setResumeWs(vless: String?) = edit {
        if (vless.isNullOrBlank()) it.remove(K_RESUME_WS) else it[K_RESUME_WS] = vless
    }

    /** Второй IP того же WS-фронта — чтобы пережить смерть процесса. */
    suspend fun setResumeWsAlt(vless: String?) = edit {
        if (vless.isNullOrBlank()) it.remove(K_RESUME_WS_ALT) else it[K_RESUME_WS_ALT] = vless
    }

    /** Hysteria 2-ссылка того же узла — автоматический fallback после Reality/WS. */
    suspend fun setResumeHysteria(link: String?) = edit {
        if (link.isNullOrBlank()) it.remove(K_RESUME_HYSTERIA) else it[K_RESUME_HYSTERIA] = link
    }

    /** Ожидаемый выход узла — чтобы сверка выхода жила и после выгрузки процесса. */
    suspend fun setResumeExit(exitIp: String?) = edit {
        if (exitIp.isNullOrBlank()) it.remove(K_RESUME_EXIT) else it[K_RESUME_EXIT] = exitIp
    }

    /** Подписи/транспорт последнего узла — для восстановления после выгрузки процесса. */
    suspend fun setResumeMeta(title: String?, country: String?, protocol: String?) = edit {
        if (title.isNullOrBlank()) it.remove(K_RESUME_TITLE) else it[K_RESUME_TITLE] = title
        if (country.isNullOrBlank()) it.remove(K_RESUME_COUNTRY) else it[K_RESUME_COUNTRY] = country
        if (protocol.isNullOrBlank()) it.remove(K_RESUME_PROTO) else it[K_RESUME_PROTO] = protocol
    }

    /** Снимок настроек для сервиса (одноразовое чтение). */
    suspend fun snapshot(): AppSettings = settings.first()

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.dataStore.edit(block)
    }

    private companion object {
        val K_SPLIT = booleanPreferencesKey("split_tunnel")
        val K_RU = booleanPreferencesKey("open_ru_apps")
        val K_KILL = booleanPreferencesKey("kill_switch")
        val K_AUTOSTART = booleanPreferencesKey("autostart")
        val K_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val K_NOTIF = booleanPreferencesKey("notifications")
        val K_APPS = stringSetPreferencesKey("selected_apps")
        val K_AUTO = booleanPreferencesKey("auto_server")
        val K_SERVER = longPreferencesKey("selected_server")
        val K_PROTO = stringPreferencesKey("protocol")
        val K_IPV4 = booleanPreferencesKey("ipv4_only")
        val K_RESUME_HOST = stringPreferencesKey("resume_host")
        val K_RESUME_PORT = intPreferencesKey("resume_port")
        val K_RESUME_VLESS = stringPreferencesKey("resume_vless")
        val K_RESUME_WS = stringPreferencesKey("resume_vless_ws")
        val K_RESUME_WS_ALT = stringPreferencesKey("resume_vless_ws_alt")
        val K_RESUME_HYSTERIA = stringPreferencesKey("resume_hysteria")
        val K_RESUME_TITLE = stringPreferencesKey("resume_title")
        val K_RESUME_COUNTRY = stringPreferencesKey("resume_country")
        val K_RESUME_PROTO = stringPreferencesKey("resume_protocol")
        val K_RESUME_EXIT = stringPreferencesKey("resume_exit")
        val K_SESSION_START = longPreferencesKey("session_started_at")
        val K_KEEPALIVE = booleanPreferencesKey("keep_alive")
        val K_WANT = booleanPreferencesKey("want_connected")
        val K_DEVICES = stringPreferencesKey("devices_cache")
        val K_CONFIG = stringPreferencesKey("config_cache")
        val K_CONFIG_AT = longPreferencesKey("config_cache_at")
        val K_CONFIG_OWNER = stringPreferencesKey("config_cache_owner")
    }
}
