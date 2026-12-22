package com.jbvpn.app.data.repo

import com.jbvpn.app.core.Diag
import com.jbvpn.app.data.model.AppConfig
import com.jbvpn.app.data.model.DeviceInfo
import com.jbvpn.app.data.model.DevicesInfo
import com.jbvpn.app.data.model.ServerDto
import com.jbvpn.app.data.model.VlessKey
import com.jbvpn.app.data.model.Json
import com.jbvpn.app.data.model.Maps
import com.jbvpn.app.data.net.AppApi
import com.jbvpn.app.data.net.OvpnFile
import com.jbvpn.app.data.store.PrefsStore
import com.jbvpn.app.data.store.SecureStore
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Данные аккаунта/нод/устройств из боевого App API (/app/v1).
 * /config отдаёт всё разом: аккаунт, подписку, ключ, ноды, тарифы, устройства.
 */
class VpnRepository(
    private val api: AppApi,
    private val secure: SecureStore,
    private val prefs: PrefsStore
) {
    /**
     * Последний успешный /config из локального кэша — БЕЗ сети.
     *
     * Нужен для мгновенного показа подписки/узлов при холодном старте и при
     * переключении на мобильную сеть: UI не должен ждать сетевой таймаут и
     * показывать «Нет активной подписки», пока кабинет перечитывается.
     * Актуальность тарифа считается по expires_at внутри Subscription.active.
     */
    suspend fun cachedConfig(): AppConfig? = withContext(Dispatchers.IO) {
        val cached = prefs.configCache(secure.email) ?: return@withContext null
        runCatching { Json.config(JSONObject(cached.first)) }.getOrNull()
    }

    /**
     * /config + локальный кэш блока devices.
     *
     * Кэш нужен, чтобы холодный старт без сети показывал последние известные
     * подписку, ключи и узлы, а не «нет активной подписки». Сетевой вызов
     * теперь параллельный (см. AppApi.get), поэтому при недоступном кабинете
     * ожидание ограничено секундами, но кэш всё равно последний рубеж.
     */
    suspend fun config(): Result<AppConfig> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = api.configRaw()
                raw.optJSONObject("devices")
                    ?.takeIf { it.length() > 0 }
                    ?.let { prefs.setDevicesCache(it.toString()) }
                // Кэшируем весь ответ: подписку, ключ, узлы и тарифы. Иначе при
                // недоступном кабинете (LTE, блок DNS/SNI) интерфейс показывал
                // «нет подписки» человеку с оплаченным тарифом.
                prefs.setConfigCache(raw.toString(), secure.email)
                Json.config(raw)
            }.recoverCatching { e ->
                val cached = prefs.configCache(secure.email) ?: throw e
                val age = System.currentTimeMillis() - cached.second
                Diag.warn(
                    "api",
                    "кабинет недоступен (${e.message}) — показываю последние известные " +
                        "данные, возраст ${age / 60_000} мин"
                )
                Json.config(JSONObject(cached.first))
            }
        }

    /** Ноды в виде UI-модели (с флагами/названиями). */
    suspend fun servers(): Result<List<ServerDto>> =
        withContext(Dispatchers.IO) { runCatching { Maps.servers(api.servers()) } }

    /** Закрепить узел на сервере и получить его персональную ссылку. */
    suspend fun selectNode(serverId: String): Result<ServerDto?> =
        withContext(Dispatchers.IO) { runCatching { api.selectNode(serverId) } }

    suspend fun devices(): Result<DevicesInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = api.devicesRaw()
                // Кэшируем только успешный ответ: иначе «пустой» список затрёт
                // нормальный кэш при сбое.
                if (raw.optJSONArray("devices") != null) prefs.setDevicesCache(raw.toString())
                Json.devices(raw)
            }.recoverCatching { e ->
                // Кабинет недоступен — отдаём последний известный список.
                val cached = prefs.devicesCache()
                if (cached.isNullOrBlank()) throw e
                Json.devices(JSONObject(cached))
            }
        }

    /** Последний сохранённый список устройств — без сети (для экрана «Ключи»). */
    suspend fun cachedDevices(): DevicesInfo? = withContext(Dispatchers.IO) {
        runCatching {
            prefs.devicesCache()?.takeIf { it.isNotBlank() }?.let { Json.devices(JSONObject(it)) }
        }.getOrNull()
    }

    suspend fun addDevice(label: String): Result<DevicesInfo> =
        withContext(Dispatchers.IO) { runCatching { api.addDevice(label) } }

    suspend fun removeDevice(id: Long): Result<DevicesInfo> =
        withContext(Dispatchers.IO) { runCatching { api.removeDevice(id) } }

    suspend fun setPrimary(id: Long): Result<DevicesInfo> =
        withContext(Dispatchers.IO) { runCatching { api.setPrimary(id) } }

    suspend fun rotateDevice(id: Long): Result<DeviceInfo?> =
        withContext(Dispatchers.IO) { runCatching { api.rotateDevice(id) } }

    /**
     * Отметить, каким приложением сейчас пользуется файл устройства.
     * Узел держит только одно подключение на файл: копия выбивает первую сессию,
     * поэтому метка нужна, чтобы человек видел, где файл «живой».
     */
    suspend fun useDevice(id: Long, app: String): Result<DevicesInfo> =
        withContext(Dispatchers.IO) { runCatching { api.useDevice(id, app) } }

    /** Занять слот устройства за этим телефоном (см. AppApi.autoDevice). */
    suspend fun autoDevice(fp: String): Result<Unit> =
        withContext(Dispatchers.IO) { runCatching { api.autoDevice(fp) } }.map { }

    /** Перевыпуск VLESS-ключа аккаунта. */
    suspend fun rotateKey(): Result<VlessKey?> =
        withContext(Dispatchers.IO) { runCatching { api.rotateKey() } }

    /** Скачать .ovpn устройства и заодно положить профиль в защищённое хранилище. */
    suspend fun ovpn(deviceId: Long): Result<OvpnFile> = withContext(Dispatchers.IO) {
        runCatching {
            val f = api.ovpn(deviceId)
            secure.ovpnProfile = String(f.data, Charsets.UTF_8)
            f
        }
    }
}
