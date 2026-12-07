package com.jbvpn.app.vpn

/**
 * Популярные российские приложения (трафик напрямую, без VPN),
 * когда включён переключатель «Open RU apps and sites without VPN».
 *
 * Список синхронизируем с бэкендом (GET /api/vpn/ru-apps) — здесь
 * лежит встроенный набор «из коробки».
 */
object RuApps {
    val packages: Set<String> = setOf(
        // Яндекс
        "ru.yandex.searchplugin", "com.yandex.browser", "ru.yandex.music", "ru.yandex.taxi",
        "ru.yandex.market", "ru.yandex.metro", "ru.yandex.weather", "com.yandex.mobile.drive",
        "ru.kinopoisk",
        // VK / Mail / OK
        "com.vkontakte.android", "com.vk.vkvideo", "ru.ok.android", "ru.mail.mailapp",
        "ru.mail.cloud", "ru.mail.video", "com.my.mail", "ru.afisha.mail",
        // Финансы
        "ru.sberbankmobile", "com.idamob.tinkoff.android", "ru.tinkoff.investing",
        "ru.alfabank.mobile.android", "ru.vtb24.mobilebanking.android", "ru.gosuslugi.mobileport",
        "ru.rostel",
        // Маркетплейсы и сервисы
        "com.wildberries.ru", "ru.ozon.app.android", "com.avito.android", "ru.dns.shop.android",
        "ru.megamarket.marketplace",
        // Операторы
        "ru.mts.mymts", "ru.beeline.services", "com.megafon.mlk",
        // Госуслуги / прочее
        "ru.auto.ara", "ru.cian.main", "com.domclick.android"
    )

    fun isRuApp(packageName: String): Boolean = packageName in packages
}
