package com.jbvpn.app.vpn

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.launch
import android.net.VpnService
import com.jbvpn.app.core.Diag
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.data.model.ServerDto

/** Хелпер запуска/остановки туннеля из UI. */
object VpnController {

    /** null — согласие уже выдано; иначе Intent для запроса разрешения BIND_VPN_SERVICE. */
    fun consentIntent(context: Context): Intent? = VpnService.prepare(context)

    /**
     * @param vlessOverride ссылка, которую надо использовать вместо `server.vless`.
     *   Нужна для резервного транспорта того же узла (Reality → WS+TLS): узел не
     *   меняется, меняется только транспорт, поэтому ссылку подставляем явно.
     */
    fun connect(context: Context, server: ServerDto, protocol: String, vlessOverride: String? = null) {
        val intent = Intent(context, JbVpnService::class.java)
            .setAction(JbVpnService.ACTION_CONNECT)
            // Метка запроса: служба сравнит её с моментом последней отмены и не
            // поднимет туннель, если пользователь уже нажал «отменить» (например,
            // система доставила CONNECT с задержкой после DISCONNECT).
            .putExtra(JbVpnService.EXTRA_REQ_AT, System.currentTimeMillis())
            .putExtra(JbVpnService.EXTRA_HOST, server.ipAddress)
            .putExtra(JbVpnService.EXTRA_PORT, server.port ?: defaultPort(protocol))
            .putExtra(JbVpnService.EXTRA_TITLE, server.title)
            .putExtra(JbVpnService.EXTRA_COUNTRY, server.country)
            .putExtra(JbVpnService.EXTRA_PROTOCOL, protocol)
            // Ссылка ИМЕННО выбранного узла: без неё сервис брал общий ключ аккаунта
            // (привязанный к серверу по умолчанию) и выбор сервера ничего не менял.
            .putExtra(JbVpnService.EXTRA_VLESS, (vlessOverride ?: server.vless) ?: "")
            // Резервная ссылка того же узла (VLESS+WS+TLS). Без неё фоновый сторож
            // знал только Reality-адрес и после серии неудач повторял его же —
            // переключить транспорт умел лишь открытый экран. Теперь сервис сам
            // уходит на WS, если Reality не поднимается.
            .putExtra(JbVpnService.EXTRA_VLESS_WS, server.vlessWs ?: "")
            // Второй IP того же WS-фронта: если основной адрес заблокирован,
            // сервис пробует резерв, не меняя Host/SNI/ключ.
            .putExtra(JbVpnService.EXTRA_VLESS_WS_ALT, server.vlessWsAlt ?: "")
            // Hysteria 2 того же узла: автоматический fallback, если Reality/WS
            // не поднимаются (UDP 8443, самый быстрый первый ответ по замерам).
            .putExtra(JbVpnService.EXTRA_HYSTERIA, server.hysteria ?: "")
            // Reality-ссылка узла — всегда, даже когда подключаемся через WS:
            // иначе сторож не сможет вернуться с WS на Reality, если релей перестал везти.
            .putExtra(JbVpnService.EXTRA_VLESS_REALITY, server.vless ?: "")
            // Ожидаемый публичный IP узла — сервис сверит его с фактическим выходом.
            .putExtra(JbVpnService.EXTRA_EXIT_IP, server.exitIp ?: "")
            // Профиль .ovpn для резервного транспорта OpenVPN 3 (импорт в настройках
            // или выгрузка из кабинета). Сервис умеет читать его и сам из SecureStore,
            // но передаём явно: так соединение не зависит от гонки при повторном старте.
            .putExtra(JbVpnService.EXTRA_OVPN, ServiceLocator.secure.ovpnProfile ?: "")
        // Android 12+ запрещает старт Foreground-службы из фона. Во время лимита
        // Kill Switch переподключения идут, когда пользователь уже свернул
        // приложение, — и необработанное ForegroundServiceStartNotAllowedException
        // роняло ПРОЦЕСС: окно «само закрывалось». Ловим и пробуем обычный старт.
        try {
            context.startForegroundService(intent)
        } catch (t: Throwable) {
            Diag.warn(
                "vpn",
                "система отклонила старт службы (${t.javaClass.simpleName}: ${t.message}) — пробую обычный запуск"
            )
            runCatching { context.startService(intent) }
                .onFailure { Diag.warn("vpn", "обычный запуск тоже не прошёл: ${it.message}") }
        }
    }

    fun disconnect(context: Context) {
        // Явное отключение пользователем: снимаем «хочу быть подключён» и сторож
        // СРАЗУ, не дожидаясь службы. Иначе, если процесса уже нет, флаг остался
        // бы true, и будильник вернул туннель против воли пользователя.
        HealScheduler.cancel(context)
        runCatching {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching { ServiceLocator.prefs.setWantConnected(false) }
            }
        }
        // Гасим остатки неудачной попытки: номер ступени, ошибку и флаг Kill Switch.
        // Иначе после отмены на экране остаётся «попытка 3» и красный текст с причиной.
        VpnState.update {
            it.copy(
                status = ConnStatus.DISCONNECTED,
                error = null,
                detail = null,
                attempts = 0,
                verified = false,
                killSwitchBlocked = false,
                exitMismatch = false,
                exitIp = null
            )
        }
        val intent = Intent(context, JbVpnService::class.java)
            .setAction(JbVpnService.ACTION_DISCONNECT)
        runCatching { context.startService(intent) }
    }

    private fun defaultPort(protocol: String) = when (protocol.lowercase()) {
        "openvpn" -> 1194
        "l2tp" -> 1701
        else -> 443
    }
}
