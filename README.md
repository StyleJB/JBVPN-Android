# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality, WS+TLS и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.75 (135)** — arm64, 23.12.2026

- APK: `JBVpn-1.6.75-arm64.apk` (18,111,825 байт)
- SHA-256: `cadbc13ffe01354136efe8a0d322f9f281bae94b55ebf856bb5fcd754a8d187f`
- **Кабинет и подписка на любом соединении:** `/config` сначала мгновенно берётся из локального кэша (подписка, ключи, узлы видны сразу), затем обновляется параллельным опросом 6 независимых входов на разных IP (`billing.jbvpn.ru`, `jbvpn.ru`, `lk.jbvpn.ru`, `www.jbvpn.ru`, `jbvpn.art`, `jbvpn.online`). Один заблокированный адрес или DNS оператора больше не отрезает кабинет; общий лимит опроса — 15 с вместо последовательных минут. Кэш привязан к e-mail аккаунта и не отбрасывается через 14 дней.
- **Смена сети Wi-Fi ↔ LTE:** исправлен антидребезг сетевых колбэков и потеря refresh во время загрузки; старые HTTP-соединения и зависшие запросы отменяются, пул соединений и DNS-кэш сбрасываются, данные перечитываются принудительно. Вместо ложного «Нужен активный тариф» без кэша показывается «Нет связи с кабинетом» с кнопкой «Повторить».
- **VPN на сотовой сети:** всегда первым идёт WS+TLS (даже если на Wi-Fi работала Hysteria 2 или она выбрана вручную), затем Reality и Hysteria 2; бюджет делится между кандидатами. При пропаже Wi-Fi сразу переподключаемся на оставшуюся сеть, после смены сети используются свежие WS/Hysteria-ссылки из prefs.
- **Надёжность TUN и узлов:** `Builder.establish()` при временном отказе повторяется до 3 раз; `pingAll` не меняет выбранный узел, пока VPN подключён/подключается; фоновые переходы транспорта на соте предпочитают WS+TLS.
- **Сохранено:** 5 активных локаций (Амстердам, Хельсинки, Бухарест, Франкфурт, Прага) и 5 протоколов, «Тест скорости» отдельной вкладкой, отсутствие реферальной программы; цены и бизнес-логика не менялись.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/src/main/java/com/jbvpn/app/data/net/` — сетевой слой кабинета и ResilientDns
- `JBVpnApp/app/src/main/java/com/jbvpn/app/ui/screens/SpeedTestScreen.kt` — вкладка «Тест скорости»
- `JBVpnApp/app/build.gradle.kts` — versionCode 135, versionName 1.6.75
- `release-1.6.75.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
