package com.jbvpn.app.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.jbvpn.app.core.ServiceLocator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Автозапуск VPN при загрузке системы (если включён в настройках).
 * Требует сохранённого «последнего сервера» (resumeHost/resumePort) —
 * иначе пользователь запускает вручную или работает системный Always-on VPN.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = ServiceLocator.prefs.snapshot()
                // Сторожевой будильник НЕ переживает перезагрузку: AlarmManager
                // очищается вместе с системой. Если туннель был поднят, а автозапуск
                // в настройках выключен, раньше после ребута не поднималось ничего —
                // для пользователя это выглядело как «VPN сам отключился».
                if (settings.keepAlive && settings.wantConnected) {
                    HealScheduler.scheduleIn(appContext, 30_000L)
                }
                // Поднимаем туннель, если он был нужен (wantConnected) или включён
                // автозапуск. Согласие на VPN должно быть выдано ранее.
                val shouldConnect = settings.autoStart || (settings.keepAlive && settings.wantConnected)
                if (shouldConnect && !settings.resumeHost.isNullOrBlank() &&
                    VpnController.consentIntent(appContext) == null
                ) {
                    appContext.startForegroundService(
                        Intent(appContext, JbVpnService::class.java)
                            .setAction(JbVpnService.ACTION_CONNECT)
                            .putExtra(JbVpnService.EXTRA_HOST, settings.resumeHost)
                            // Порт обязателен: без него сервис получал :0 «—»
                            // и не мог поднять туннель после перезагрузки.
                            .putExtra(JbVpnService.EXTRA_PORT, settings.resumePort)
                            // Ссылка ИМЕННО последнего узла, а не общий ключ аккаунта.
                            .putExtra(JbVpnService.EXTRA_VLESS, settings.resumeVless ?: "")
                            // Резервный транспорт того же узла: если Reality после
                            // ребута не поднимется, сторож уйдёт на WS сам.
                            .putExtra(JbVpnService.EXTRA_VLESS_WS, settings.resumeVlessWs ?: "")
                            .putExtra(
                                JbVpnService.EXTRA_VLESS_WS_ALT,
                                settings.resumeVlessWsAlt ?: ""
                            )
                            .putExtra(JbVpnService.EXTRA_HYSTERIA, settings.resumeHysteria ?: "")
                            // Транспорт последней сессии, а не «текущий из настроек»:
                            // после WS-переключения именно он и работал.
                            .putExtra(
                                JbVpnService.EXTRA_PROTOCOL,
                                settings.resumeProtocol ?: settings.protocol
                            )
                    )
                }
            } catch (_: Throwable) {
                // Android 12+ может запретить запуск FGS из фона, а DataStore —
                // не успеть отдать настройки: тогда пользователь запустит вручную,
                // либо сработает системный Always-on VPN.
            } finally {
                pending.finish()
            }
        }
    }
}
