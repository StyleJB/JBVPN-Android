# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.73 (133)** — arm64, 21.12.2026

- APK: `JBVpn-1.6.73-arm64.apk` (18,103,585 байт)
- SHA-256: `b2f657067d5ede984975350d0eb501752fb2a70588472ee5cda36102fd4061f0`
- **Мобильный интернет:** при переключении Wi-Fi ↔ сотовая приложение ждёт подтверждения сети (до 6 с), не начинает подключение по «полусети» и сразу перезапускает его, как только сеть подтвердила выход в интернет.
- **Быстрее резерв WS+TLS:** основной WS-вход `billing:2053`, резервный — тот же фронт по стандартному порту 443 (для всех 5 узлов). При отказе основного приложение сразу переходит на резерв, не тратя время на диагностику первого отказа; на соте не тратит 20 с на предпробу WS-фронта.
- **Кабинет на мобильной сети:** в известные адреса `billing.jbvpn.ru` добавлен резервный `201.58.140.242` (третьим после `85.198.69.11` и `191.223.137.131`); при обновлении каталога сохраняется и резервная WS-ссылка.
- **«Тест скорости» — отдельная вкладка** в нижнем меню приложения (как в 1.6.72).
- **Реферальная программа убрана из приложения** (как в 1.6.72).
- 5 активных локаций: Амстердам, Хельсинки, Бухарест, Франкфурт, Прага; все 5 протоколов; цены и бизнес-логика не менялись.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/src/main/java/com/jbvpn/app/ui/screens/SpeedTestScreen.kt` — вкладка «Тест скорости»
- `JBVpnApp/app/build.gradle.kts` — versionCode 133, versionName 1.6.73
- `release-1.6.73.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
