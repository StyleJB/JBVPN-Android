# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality, WS+TLS и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.77 (137)** — arm64, 30.12.2026

- APK: `JBVpn-1.6.77-arm64.apk` (18,114,041 байт)
- SHA-256: `0674ad7ffa085816fc4ee58aac7a22885770318448521d85268d988f754ef6e7`
- **Автовыбор узла с учётом качества канала:** сервер передаёт в `/config` `latency_ms`, `loss_pct` и `degraded` (потери ICMP ≥ 25 %, задержка ≥ 150 мс или неудачная health-проверка). Приложение разбирает эти поля, ставит деградировавшие локации в конец списка и помечает их «нестабилен»; для сортировки используется локальный TCP-пинг, а до его завершения — серверная задержка.
- **«Авто» и failover:** первичный автовыбор, кнопка «Авто» и переключение при обрыве/смене транспорта сначала рассматривают только живые стабильные VLESS-узлы (деградировавшие — запасной вариант); если выбранный узел деградировал или не отвечает, пока VPN не подключён, приложение само переходит на лучший стабильный узел и обновляет ссылки.
- **Тихое обновление health-статусов:** раз в 5 минут `/config` перечитывается без индикатора загрузки, чтобы `online/degraded/loss_pct` были свежими; локальные замеры пинга сохраняются.
- **Сохранено из 1.6.76:** исправление входа в кабинет (только общие входы billing, `401` завершает сеанс лишь когда ответили все входы), кэш подписки и узлов, параллельный опрос входов, WS+TLS первым на соте, смена сети Wi-Fi ↔ LTE, 5 активных локаций и 5 протоколов, «Тест скорости»; цены и бизнес-логика не менялись.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/src/main/java/com/jbvpn/app/data/net/` — сетевой слой кабинета и ResilientDns
- `JBVpnApp/app/src/main/java/com/jbvpn/app/ui/screens/SpeedTestScreen.kt` — вкладка «Тест скорости»
- `JBVpnApp/app/build.gradle.kts` — versionCode 137, versionName 1.6.77
- `release-1.6.77.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
