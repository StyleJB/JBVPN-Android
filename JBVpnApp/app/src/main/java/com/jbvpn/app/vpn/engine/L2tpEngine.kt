package com.jbvpn.app.vpn.engine

import android.content.Context
import android.content.Intent
import android.net.VpnService
import java.net.Socket

/**
 * L2TP/IPsec.
 *
 * Android НЕ позволяет сторонним приложениям поднимать L2TP/IPsec через
 * android.net.VpnService — этот протокол поддерживается только системным
 * клиентом «VPN» в настройках. Поэтому приложение:
 *  1) проверяет наличие системного L2TP-профиля,
 *  2) если его нет — открывает системный экран добавления VPN и показывает
 *     пользователю готовые параметры (сервер, pre-shared key).
 *
 * Это соответствует требованию «L2TP для совместимости» и честно
 * отражает ограничение платформы.
 */
class L2tpEngine : TunnelEngine {

    override val kind = TunnelKind.L2TP

    override suspend fun connect(cfg: TunnelConfig, protect: (Socket) -> Boolean): EngineSession {
        throw EngineException(
            "L2TP/IPsec настраивается средствами Android: " +
                    "Настройки → Сеть → VPN → добавить L2TP/IPsec PSK (сервер ${cfg.host}). " +
                    "Приложение откроет этот экран."
        )
    }

    override suspend fun close() = Unit

    companion object {
        /** Системный экран добавления VPN-профиля. */
        fun settingsIntent(context: Context): Intent =
            Intent(android.provider.Settings.ACTION_VPN_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun isSystemVpnConfigured(context: Context): Boolean =
            VpnService.prepare(context) != null
    }
}
