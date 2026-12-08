# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.60 (117)** — arm64, 08.12.2026

- APK: `JBVpn-1.6.60-arm64.apk` (18,1 МБ)
- SHA-256: `5d2cca2e2898e32b0bab4622763e112faa9bd68cdbad668233da82f89d39b686`
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html)

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Официальный стиль щита: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходники Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/build.gradle.kts` — versionCode 117, versionName 1.6.60
- `release-1.6.60.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — официальный стиль щита и анимации

## Сборка

Требуются JDK 17, Android SDK и Gradle. Инструкция — в `JBVpnApp/BUILD.md`.

## Секреты

В репозитории нет ключей, паролей и баз: только код и конфиги-шаблоны. `keystore.properties` и `local.properties` в репозиторий не попадают.
