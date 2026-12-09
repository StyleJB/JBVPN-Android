# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.61 (118)** — arm64, 09.12.2026

- APK: `JBVpn-1.6.61-arm64.apk` (18,1 МБ)
- SHA-256: `d2807e85681835ca7b5aef0375a85a5df22e93f22a8815a42ad26e7cdce0122c`
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.online/download.html)

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.online/download.html](https://jbvpn.online/download.html).
Официальный стиль щита: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходники Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/build.gradle.kts` — versionCode 118, versionName 1.6.61
- `release-1.6.61.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — официальный стиль щита и анимации

## Сборка

Требуются JDK 17, Android SDK и Gradle. Инструкция — в `JBVpnApp/BUILD.md`.

## Секреты

В репозитории нет ключей, паролей и баз: только код и конфиги-шаблоны. `keystore.properties` и `local.properties` в репозиторий не попадают.
