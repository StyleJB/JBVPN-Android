package com.jbvpn.app.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * VPN на уровне операционной системы.
 *
 * Встроенный узел (Франкфурт, L2TP/IPsec) приложение поднять не может: Android
 * VpnService не умеет L2TP, поэтому профиль добавляется один раз в системных
 * настройках и туннель держит сама ОС. Признак такого туннеля — активная сеть
 * с транспортом `TRANSPORT_VPN` (её же видит и собственный туннель приложения).
 *
 * Нужно это, чтобы отличать два разных случая при проверке выхода: «профиль
 * подключён, но выход не тот» (ошибка в параметрах) от «профиль вообще не
 * поднят» (пользователь ещё не нажал подключение в системных настройках).
 */
object SystemVpn {

    private fun cm(context: Context): ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    /**
     * Сеть ОПЕРАТОРА, лежащая под нашим VPN, — а не сам VPN.
     *
     * Важно понимать разницу. Когда туннель поднят, `cm.activeNetwork` — это наш
     * собственный TUN: он помечен `TRANSPORT_VPN` и при этом наследует транспорты
     * нижележащей сети. Отсюда в отчётах 1.6.14 строка «сеть cellular+vpn,
     * cellular=true» — хотя физически сеть одна, сотовая. И отсюда же главная
     * беда: всё, что привязывается к `activeNetwork`, уходит в собственный TUN.
     *
     * Возвращаем именно физическую сеть: к ней привязываются сокеты «мимо VPN»
     * (`Network.bindSocket`) и по ней резолвятся имена (`Network.getAllByName`).
     *
     * null = физической сети не видно (нет покрытия или ОС ещё не объявила сеть);
     * это отдельный случай, и вызывающий обязан его учитывать, а не считать,
     * что «сети нет вовсе».
     */
    fun physical(context: Context): Network? {
        val cm = cm(context) ?: return null
        val active = cm.activeNetwork
        if (active != null) {
            val caps = cm.getNetworkCapabilities(active)
            if (caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return active
        }
        // Активна наша VPN-сеть — ищем сеть оператора среди всех сетей.
        val found = cm.allNetworks.mapNotNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
            val isPhysical = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!isPhysical) return@mapNotNull null
            // Проверенная сеть важнее типа: Wi-Fi без интернета (или с captive
            // portal) не должен перебивать живую сотовую. Именно из-за слепого
            // приоритета Wi-Fi сокеты «мимо VPN» уходили в мёртвый Wi-Fi, и
            // кабинет/узел выглядели заблокированными.
            val validated = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 10 else 0
            val transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 3
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 2
                else -> 1
            }
            net to (validated + transport)
        }
        return found.maxByOrNull { it.second }?.first
    }

    /**
     * Короткое имя КОНКРЕТНОЙ сети для журнала: \wifi/wlan0\, \cellular/rmnet0\.
     *
     * Нужно, чтобы отличать «Wi-Fi» от «Wi-Fi»: после прыжков сети приложение
     * пересобирало туннель на прежнем Wi-Fi, где узел не открывался (отчёт
     * 30.11 21:47), и в журнале это было не видно — обе сети писались «wifi».
     */
    fun describe(network: Network, context: Context): String = try {
        val cm = cm(context)
        val caps = cm?.getNetworkCapabilities(network)
        val transport = when {
            caps == null -> "unknown"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "net"
        }
        val handle = network.networkHandle
        transport + "/" + (handle and 0xFFFF).toString(16)
    } catch (_: Exception) {
        "unknown"
    }
    /** Активна ли сейчас сеть, помеченная ОС как VPN. */
    fun isActive(context: Context): Boolean = try {
        val cm = cm(context)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    } catch (_: Exception) {
        false
    }

    /**
     * Активна ли сейчас сотовая сеть оператора.
     *
     * Нужно не из любопытства: у мобильных операторов IPv6-маршрут до узла часто
     * объявлен, но трафик по нему дропается, и ядро «висит» на неверной семье
     * адресов вместо подключения. На сотовой сети поэтому начинаем с вариантов
     * TUN «только IPv4» и резолвим адрес узла только в IPv4.
     *
     * Смотрим ФИЗИЧЕСКУЮ сеть, а не активную: активная при поднятом туннеле —
     * наш VPN, и его capabilities наследуют транспорт оператора.
     */
    fun isCellular(context: Context): Boolean = try {
        val cm = cm(context)
        val caps = physical(context)?.let { cm?.getNetworkCapabilities(it) }
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    } catch (_: Exception) {
        false
    }

    /** Текстовое описание активной сети для журнала (без него в логе не видно, какая сеть была). */
    fun describeActive(context: Context): String = try {
        val cm = cm(context)
        val caps = physical(context)?.let { cm?.getNetworkCapabilities(it) }
        if (caps == null) {
            "нет сети оператора (виден только VPN)"
        } else {
            buildList {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cellular")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ethernet")
                if (isEmpty()) add("unknown")
                // Отдельно и явно: под нашим туннелем физическая сеть всё равно
                // та же. Раньше здесь дописывался «+vpn» и читалось как вторая сеть.
                if (isActive(context)) add("под VPN")
            }.joinToString("+")
        }
    } catch (_: Exception) {
        "unknown"
    }
}
