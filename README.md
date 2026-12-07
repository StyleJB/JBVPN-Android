# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.58 (115)** — arm64, 08.12.2026

- APK: `JBVpn-1.6.58-arm64.apk` (17,8 МБ)
- SHA-256: `b261534db0a8d5f7805403ccb35351fd8068403e9c5d2105caf69965f607e9f2`
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html)

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).

## Состав

- `JBVpnApp/` — исходники Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/build.gradle.kts` — versionCode 115, versionName 1.6.58
- `release-1.6.58.md` — описание текущего релиза

## Сборка

Требуются JDK 17, Android SDK и Gradle. Инструкция — в `JBVpnApp/BUILD.md`.

## Секреты

В репозитории нет ключей, паролей и баз: только код и конфиги-шаблоны. `keystore.properties` и `local.properties` в репозиторий не попадают.
