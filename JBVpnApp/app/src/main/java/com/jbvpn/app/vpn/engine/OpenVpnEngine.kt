package com.jbvpn.app.vpn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Socket

/**
 * Разбор .ovpn-профиля (OpenVPN).
 * Поддерживаются базовые директивы: remote, proto, port, cipher, dev, auth.
 */
data class OvpnProfile(
    val remote: String,
    val port: Int,
    val proto: String,
    val cipher: String?,
    val dev: String?,
    val auth: String?,
    val raw: String
) {
    companion object {
        fun parse(text: String): OvpnProfile? {
            var remote: String? = null
            var port = 1194
            var proto = "udp"
            var cipher: String? = null
            var dev: String? = null
            var auth: String? = null

            text.lineSequence()
                .map { it.substringBefore('#').substringBefore(';').trim() }
                .filter { it.isNotEmpty() }
                .forEach { line ->
                    val parts = line.split(Regex("\\s+"))
                    when (parts[0].lowercase()) {
                        "remote" -> {
                            remote = parts.getOrNull(1)
                            parts.getOrNull(2)?.toIntOrNull()?.let { port = it }
                        }
                        "port" -> parts.getOrNull(1)?.toIntOrNull()?.let { port = it }
                        "proto" -> parts.getOrNull(1)?.let { proto = it.lowercase() }
                        "cipher" -> cipher = parts.getOrNull(1)
                        "dev" -> dev = parts.getOrNull(1)
                        "auth" -> auth = parts.getOrNull(1)
                    }
                }
            val r = remote ?: return null
            return OvpnProfile(r, port, proto, cipher, dev, auth, text)
        }
    }
}

/**
 * OpenVPN. Транспорт: TCP-подключение к remote (для proto tcp) либо
 * подготовка UDP-канала. Полноценный data-plane OpenVPN выполняется
 * нативным ядром OpenVPN3 (libopenvpn3.aar в app/libs) — при его наличии
 * движок загружает ядро рефлексией и передаёт ему профиль.
 */
class OpenVpnEngine : TunnelEngine {

    override val kind = TunnelKind.OPENVPN
    private var session: EngineSession? = null

    override suspend fun connect(cfg: TunnelConfig, protect: (Socket) -> Boolean): EngineSession =
        withContext(Dispatchers.IO) {
            close()

            val profileText = cfg.ovpnProfile
            val profile = profileText?.let { OvpnProfile.parse(it) }
            val host = profile?.remote ?: cfg.host
            val port = profile?.port ?: cfg.port
            val proto = profile?.proto ?: "udp"

            val native = NativeOpenVpn.load()
            if (native != null) {
                val ok = runCatching {
                    native.javaClass.getMethod("start", String::class.java).invoke(native, profileText)
                    true
                }.getOrDefault(false)
                if (ok) {
                    val s = EngineSession("OpenVPN: профиль передан нативному ядру ($native)", ready = true)
                    session = s
                    return@withContext s
                }
            }

            // Нативное ядро отсутствует — поднимаем только транспорт (TCP).
            var transport: Socket? = null
            if (proto.startsWith("tcp")) {
                val s = Socket()
                if (!protect(s)) throw EngineException("Не удалось защитить сокет")
                runCatching { s.connect(java.net.InetSocketAddress(host, port), 15_000) }
                    .onFailure { runCatching { s.close() }; throw EngineException("OpenVPN: нет связи с $host:$port", it) }
                transport = s
            }

            val s = EngineSession(
                describe = "OpenVPN ($proto) → $host:$port. Транспорт готов, " +
                        "нативное ядро OpenVPN3 не найдено (app/libs/libopenvpn3.aar).",
                ready = false,
                transport = transport
            )
            session = s
            s
        }

    override suspend fun close() {
        session?.close()
        session = null
        NativeOpenVpn.unload()
    }
}

/** Мягкая загрузка нативного ядра OpenVPN3, если оно добавлено в проект. */
private object NativeOpenVpn {
    private const val CLS = "net.openvpn.ovpn3.ClientAPI_OpenVPNClient"
    private var instance: Any? = null

    fun load(): Any? {
        if (instance != null) return instance
        return runCatching {
            val c = Class.forName(CLS)
            c.getDeclaredConstructor().newInstance().also { instance = it }
        }.getOrNull()
    }

    fun unload() { instance = null }
}
