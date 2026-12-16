# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.67 (126)** — arm64, 16.12.2026

- APK: `JBVpn-1.6.67-arm64.apk` (18 095 837 байт)
- SHA-256: `ff92a4e638f91fa92e3a84de89d1b29d38b292a4410dd227747dca345a31429d`
- Главный экран: неоновый щит JB перед каркасным земным шаром; вокруг по разным наклонным траекториям вращаются энергетические орбиты с искрами и вспышками (своя скорость, направление и цвет у каждой).
- «Тест соединения» объединён в один визуальный блок: статус туннеля и узел, круговая шкала скорости, плитки «Пинг»/«Отдача», внешний IP, плавная неоновая волна пинга с узлами замеров, проверка выхода через узел, прогресс; кнопка «Проверить всё» (туннель → пинг → скорость) и быстрые действия.
- Исправлен «Пинг»: в состояние и интерфейс идёт чистый RTT TCP-рукопожатия через туннель, а не полное время TCP+TLS (раньше при смене сети могло показываться 2000+ мс).
- 5 активных локаций: Амстердам, Хельсинки, Бухарест, Франкфурт, Прага; США (Финикс) — в резерве.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/build.gradle.kts` — versionCode 126, versionName 1.6.67
- `release-1.6.67.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
