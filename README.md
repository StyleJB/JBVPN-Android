# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.65 (122)** — arm64, 15.12.2026

- APK: `JBVpn-1.6.65-arm64.apk` (18,079,429 байт)
- SHA-256: `af553454e0ea9b52c1a3e8b335886ce9dd2df6d77dee3d433e4c90c810a37f88`
- «Пинг» в тесте соединения теперь измеряет задержку TCP-рукопожатия через туннель (чистый RTT без TLS/HTTP), название в интерфейсе осталось «Пинг».
- Пинг локаций при поднятом VPN измеряется через физическую сеть (мимо TUN), поэтому список серверов и авто-выбор не искажаются.
- 5 активных локаций: Амстердам, Хельсинки, Бухарест, Франкфурт, Прага; США (Финикс) — в резерве.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/build.gradle.kts` — versionCode 122, versionName 1.6.65
- `release-1.6.65.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
