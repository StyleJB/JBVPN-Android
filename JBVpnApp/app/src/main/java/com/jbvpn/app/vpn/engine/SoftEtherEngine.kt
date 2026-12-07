package com.jbvpn.app.vpn.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * SoftEther SSL-VPN.
 *
 * Реализовано: установка транспорта до шлюза —
 *  - напрямую (TLS на 443/992),
 *  - либо через вышестоящий HTTP-прокси методом CONNECT (режим «VPN over HTTPS»),
 *    что позволяет проходить сквозь корпоративные фильтры и NAT.
 *
 * Дальше по каналу идёт служебный протокол SoftEther (аналог SSTP).
 * Его разбор требует нативного ядра (SoftEther Client Library) или
 * tun2socks для передачи IP-пакетов — поэтому session.ready = false,
 * пока ядро не подключено. Приложение никогда не рапортует «подключено», 
 * если канал не может нести трафик.
 */
class SoftEtherEngine : TunnelEngine {

    override val kind = TunnelKind.SOFTETHER
    private var session: EngineSession? = null

    override suspend fun connect(cfg: TunnelConfig, protect: (Socket) -> Boolean): EngineSession =
        withContext(Dispatchers.IO) {
            close()
            val raw = openTransport(cfg, protect)
            val tls = wrapTls(raw, cfg)
            val s = EngineSession(
                describe = "SoftEther SSL-VPN: TLS-транспорт до ${cfg.sniHost ?: cfg.host}:${cfg.port}" +
                        (cfg.proxy?.let { " через HTTP-прокси ${it.host}:${it.port}" } ?: "") +
                        " (${tls.session.cipherSuite})",
                ready = false,
                transport = tls
            )
            session = s
            s
        }

    private fun openTransport(cfg: TunnelConfig, protect: (Socket) -> Boolean): Socket {
        val proxy = cfg.proxy
        if (proxy == null) {
            val s = Socket()
            if (!protect(s)) throw EngineException("Не удалось защитить сокет (VpnService.protect)")
            try {
                s.connect(InetSocketAddress(cfg.host, cfg.port), CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                runCatching { s.close() }
                throw EngineException("Нет соединения с ${cfg.host}:${cfg.port}", e)
            }
            return s
        }

        // HTTP CONNECT через прокси
        val s = Socket()
        if (!protect(s)) throw EngineException("Не удалось защитить сокет прокси")
        try {
            s.connect(InetSocketAddress(proxy.host, proxy.port), CONNECT_TIMEOUT_MS)
            val out = s.getOutputStream()
            val req = buildString {
                append("CONNECT ${cfg.host}:${cfg.port} HTTP/1.1\r\n")
                append("Host: ${cfg.host}:${cfg.port}\r\n")
                append("User-Agent: JBVPN-Android/1.0\r\n")
                if (!cfg.username.isNullOrBlank()) {
                    val creds = android.util.Base64.encodeToString(
                        "${cfg.username}:${cfg.password}".toByteArray(), android.util.Base64.NO_WRAP
                    )
                    append("Proxy-Authorization: Basic $creds\r\n")
                }
                append("Proxy-Connection: Keep-Alive\r\n\r\n")
            }
            out.write(req.toByteArray(Charsets.US_ASCII))
            out.flush()

            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
            val status = reader.readLine() ?: throw EngineException("Прокси закрыл соединение")
            if (!status.contains(" 200")) throw EngineException("Прокси ответил: $status")
            // добираем заголовки до пустой строки
            var line = reader.readLine()
            var guard = 0
            while (line != null && line.isNotEmpty() && guard++ < 100) line = reader.readLine()
        } catch (e: Exception) {
            runCatching { s.close() }
            throw if (e is EngineException) e else EngineException("Ошибка HTTP CONNECT через прокси", e)
        }
        return s
    }

    private fun wrapTls(raw: Socket, cfg: TunnelConfig): SSLSocket {
        return try {
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, null, null)
            val ssl = ctx.socketFactory.createSocket(
                raw, cfg.sniHost ?: cfg.host, cfg.port, true
            ) as SSLSocket
            ssl.startHandshake()
            ssl
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw EngineException("TLS-рукопожатие не удалось (${cfg.sniHost ?: cfg.host})", e)
        }
    }

    override suspend fun close() {
        session?.close()
        session = null
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
    }
}
