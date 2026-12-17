# JB VPN — Android

JB VPN для Android: Kotlin + Jetpack Compose, VpnService, встроенное ядро Xray, VLESS/Reality и Hysteria 2.

Репозиторий организации [StyleJB](https://github.com/StyleJB). Source-available: код открыт для проверки безопасности. См. [LICENSE](LICENSE) и [SECURITY.md](SECURITY.md).

## Актуальная версия

**1.6.71 (131)** — arm64, 17.12.2026

- APK: `JBVpn-1.6.71-arm64.apk` (18 104 961 байт)
- SHA-256: `3a36ac1955011bf1289524394af9d6ed3dd33bc429128088bb3b11d2fe851090`
- «Тест соединения» в технологичном стиле: шкала скорости с адаптивным диапазоном, peak-hold меткой, бегущими искрами по дуге и радарной развёрткой; живой график «Поток скорости» (Мбит/с во время скачивания); конвейер этапов `Туннель → Пинг → Загрузка → Отдача` с бегущим импульсом.
- Главный экран: глобус с вращающейся радарной развёрткой и дугой-лимбом, импульс-кольца, неоновый ореол орбит; внутри щита — техно-сетка и бегущая сканирующая полоса, на контуре — голова энергетического импульса. Вся анимация идёт только при включённом VPN/подключении.
- Исправлены контрольные адреса: пробы ходят на собственные `https://jbvpn.ru/app/version.json`, `https://jbvpn.art/app/version.json`, `https://jbvpn.online/app/version.json` вместо блокируемых gstatic/detectportal/firefox.
- 5 активных локаций: Амстердам, Хельсинки, Бухарест, Франкфурт, Прага; все 5 протоколов; цены и бизнес-логика не менялись.
- Для 32-битных устройств: `JBVpn-1.6.28.apk` на [странице загрузки](https://jbvpn.ru/download.html).

Скачать: [последний релиз](https://github.com/StyleJB/JBVPN-Android/releases/latest) или [jbvpn.ru/download.html](https://jbvpn.ru/download.html).
Оформление и анимация: [docs/BRAND-ANIMATION.md](docs/BRAND-ANIMATION.md).

## Состав

- `JBVpnApp/` — исходник Android-приложения
- `JBVpnApp/app/src/main/java/com/jbvpn/app/vpn/` — VpnService, Xray, OpenVPN, L2TP
- `JBVpnApp/app/build.gradle.kts` — versionCode 131, versionName 1.6.71
- `release-1.6.71.md` — описание текущего релиза
- `docs/BRAND-ANIMATION.md` — рекомендации по анимации и иконкам

## Сборка

Нужны JDK 17, Android SDK и Gradle. Подробности — в `JBVpnApp/BUILD.md`.

## Безопасность

В репозиторий не коммитятся ключи, пароли и токены: `keystore.properties` и `local.properties` игнорируются.
