package com.jbvpn.app.vpn.engine

import java.io.Closeable
import java.net.Socket

enum class TunnelKind { SOFTETHER, OPENVPN, L2TP }

/** Необязательный вышестоящий HTTP-прокси (режим «VPN over HTTPS»). */
data class ProxyConfig(val host: String, val port: Int)

data class TunnelConfig(
    val kind: TunnelKind,
    val host: String,
    val port: Int,
    val username: String? = null,
    val password: String? = null,
    /** SNI / имя хоста для TLS (может отличаться от IP). */
    val sniHost: String? = null,
    /** Содержимое импортированного .ovpn-профиля (для OpenVPN). */
    val ovpnProfile: String? = null,
    val proxy: ProxyConfig? = null
)

/**
 * Результат установки туннеля.
 * ready == true  — канал готов передавать IP-пакеты.
 * ready == false — установлен только транспорт; для передачи трафика
 *                  нужно нативное ядро (см. README, раздел «Данные-плоскость»).
 */
class EngineSession(
    val describe: String,
    val ready: Boolean,
    val transport: Socket? = null,
    private val onClose: () -> Unit = {}
) : Closeable {
    override fun close() {
        runCatching { transport?.close() }
        runCatching { onClose() }
    }
}

class EngineException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Общий контракт для всех VPN-протоколов. */
interface TunnelEngine {
    val kind: TunnelKind

    /**
     * Устанавливает соединение со шлюзом.
     * @param protect передаёт сокет в VpnService.protect(), чтобы он не ушёл в собственный туннель.
     */
    suspend fun connect(cfg: TunnelConfig, protect: (Socket) -> Boolean): EngineSession

    suspend fun close()
}

object EngineFactory {
    fun of(kind: TunnelKind): TunnelEngine = when (kind) {
        TunnelKind.SOFTETHER -> SoftEtherEngine()
        TunnelKind.OPENVPN -> OpenVpnEngine()
        TunnelKind.L2TP -> L2tpEngine()
    }

    fun of(protocolKey: String): TunnelEngine = when (protocolKey.lowercase()) {
        "openvpn", "ovpn" -> of(TunnelKind.OPENVPN)
        "l2tp", "l2tp/ipsec" -> of(TunnelKind.L2TP)
        else -> of(TunnelKind.SOFTETHER)
    }
}
