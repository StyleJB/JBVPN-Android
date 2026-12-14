package com.jbvpn.app.vpn

/**
 * Утилиты IPv4 CIDR: вычитание подсетей из 0.0.0.0/0,
 * чтобы «российские сайты» шли напрямую, мимо туннеля.
 */
object NetUtils {

    data class Cidr(val network: Long, val prefix: Int)

    fun parse(cidr: String): Cidr? {
        val parts = cidr.trim().split('/')
        if (parts.size != 2) return null
        val ip = parts[0].split('.')
        if (ip.size != 4) return null
        var net = 0L
        for (octet in ip) {
            val v = octet.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            net = (net shl 8) or v.toLong()
        }
        val p = parts[1].toIntOrNull() ?: return null
        if (p !in 0..32) return null
        return Cidr(net and mask(p), p)
    }

    fun mask(prefix: Int): Long =
        if (prefix == 0) 0L else ((-1L shl (32 - prefix)) and 0xFFFFFFFFL)

    fun contains(a: Cidr, b: Cidr): Boolean =
        a.prefix <= b.prefix && (b.network and mask(a.prefix)) == a.network

    private fun overlaps(a: Cidr, b: Cidr) = contains(a, b) || contains(b, a)

    fun format(c: Cidr): String =
        "${(c.network shr 24) and 0xFF}.${(c.network shr 16) and 0xFF}." +
                "${(c.network shr 8) and 0xFF}.${c.network and 0xFF}/${c.prefix}"

    /** Вычитает ex из base (рекурсивное деление префикса). */
    private fun subtractOne(base: Cidr, ex: Cidr): List<Cidr> {
        if (!overlaps(base, ex)) return listOf(base)
        if (contains(ex, base)) return emptyList()
        if (base.prefix >= 32) return emptyList()
        val half = 1L shl (31 - base.prefix)
        val left = Cidr(base.network, base.prefix + 1)
        val right = Cidr(base.network + half, base.prefix + 1)
        return subtractOne(left, ex) + subtractOne(right, ex)
    }

    /**
     * Маршруты для «всё через VPN, кроме перечисленных подсетей».
     * @param maxRoutes защита от взрывного роста — при превышении возвращаем 0.0.0.0/0.
     */
    fun excludeFromDefault(exclude: List<Cidr>, maxRoutes: Int = 900): List<Cidr> {
        val ex = exclude.distinct().filter { it.prefix in 1..32 }
        if (ex.isEmpty()) return listOf(Cidr(0L, 0))
        var result = listOf(Cidr(0L, 0))
        for (e in ex) {
            result = result.flatMap { subtractOne(it, e) }
            if (result.size > maxRoutes) return listOf(Cidr(0L, 0))
        }
        return result
    }
}

/** Подсети популярных российских сервисов (можно дополнять с бэкенда). */
object RuSubnets {

    private const val RAW = """
        5.255.192.0/19 5.255.255.0/24 37.9.64.0/18 37.140.128.0/18 77.88.0.0/18 87.250.224.0/19
        90.156.176.0/22 93.158.128.0/18 95.108.128.0/17 100.36.0.0/16 178.154.128.0/17 213.180.192.0/19
        217.20.144.0/20
        5.61.16.0/20 87.240.128.0/18 93.186.224.0/20 95.142.192.0/20 95.213.0.0/17
        185.32.187.0/24 186.2.160.0/19 217.20.128.0/20
        94.100.176.0/20 94.100.180.0/22 217.69.128.0/20
        194.54.14.0/24 194.54.64.0/19 212.193.128.0/19
        91.194.226.0/23 91.194.84.0/23
        95.163.0.0/16 217.12.192.0/18
        194.186.0.0/16 195.239.0.0/16
        195.218.128.0/17
        92.223.0.0/16
    """

    val cidrs: List<NetUtils.Cidr> by lazy {
        RAW.split(' ', '\n', '\t', '\r')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains('.') }
            .mapNotNull { NetUtils.parse(it) }
    }
}
