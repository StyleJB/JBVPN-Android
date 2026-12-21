# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.74 (134)** — arm64, 21.12.2026

- APK: `JBVpn-1.6.74-arm64.apk` (18,106,189 байт)
- SHA-256: `6ebe8cd44b0eada07c9093e8d7446f7ad5e04d3ce73c055153d1fb25da8bca6e`
- **Автоматический Hysteria 2 fallback:** если VLESS/Reality не поднялся, приложение на том же узле пробует Hysteria 2 (UDP 8443), затем WS+TLS. На сотовой сети оставлен проверенный WS-first, после него — Reality и Hysteria 2; при ручном выборе Hysteria 2 она пробуется первой.
- **Hysteria 2 в fallback-цепочке** сохранена в prefs и передаётся в сервис (включая автозапуск после перезагрузки); при обрыве watchdog/лечение переводят транспорт по циклу Reality → Hysteria 2 → WS+TLS.
- **«Тест скорости» — отдельная вкладка** в нижнем меню приложения.
- **Реферальная программа убрана из приложения** (поле «Код приглашения» и карточка «Приглашайте друзей» отсутствуют).
- 5 активных локаций: Амстердам, Хельсинки, Бухарест, Франкфурт, Прага; все 5 протоколов; цены и бизнес-логика не менялись.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/src/main/java/com/jbvpn/app/ui/screens/SpeedTestScreen.kt` — вкладка «Тест скорости»
- `JBVpnApp/app/build.gradle.kts` — versionCode 134, versionName 1.6.74
- `release-1.6.74.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
