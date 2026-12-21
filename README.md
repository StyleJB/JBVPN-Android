# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.72 (132)** — arm64, 21.12.2026

- APK: `JBVpn-1.6.72-arm64.apk` (18,102,893 байт)
- SHA-256: `e17d70a03c81d1799262978cb8d91e0fd51fa6bbabd9f6ae8c5057f14ffe7df3`
- **«Тест скорости» — отдельная вкладка** в нижнем меню приложения: анимированная проверка соединения и скорости — адаптивная шкала, живой график «Поток скорости», пинг и потери, отдача.
- **Реферальная программа убрана из приложения:** нет поля «Код приглашения» при регистрации и карточки «Приглашайте друзей» в кабинете.
- 5 активных локаций: Амстердам, Хельсинки, Бухарест, Франкфурт, Прага; все 5 протоколов; цены и бизнес-логика не менялись.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/src/main/java/com/jbvpn/app/ui/screens/SpeedTestScreen.kt` — вкладка «Тест скорости»
- `JBVpnApp/app/build.gradle.kts` — versionCode 132, versionName 1.6.72
- `release-1.6.72.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
