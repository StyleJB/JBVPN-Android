# JB VPN Android 1.6.62 (119)

Дата: 10.12.2026

## Что нового

- **Исправлен guard.** Обновлены эталонные SHA-256 `classes.dex` и сертификата подписи в `libjbguard.so`: предупреждение `[guard] нативная проверка артефактов устарела` больше не появляется.
- **Функциональных изменений VPN нет.** Xray/Reality, Hysteria 2, split-tunnel, kill-switch и настройки не менялись.
- **Подпись и целостность.** APK подписан тем же release-ключом (CN=Jeka Berzinsh, JB VPN); `apksigner verify` и `zipalign` проходят.

## Артефакт

- APK: `JBVpn-1.6.62-arm64.apk`
- Размер: 18 079 133 байт
- SHA-256: `92568e5836572fc7ce20d16350c0347e9bdc3665a08294c720e84413db34415a`
- versionCode 119, versionName 1.6.62
- Сертификат SHA-256: `5f7a54cbd6269e9e8a61a618a03205b6fc2830eeb7f26218ae91602b9f893f34`
- `classes.dex` SHA-256: `e0ed06eee4bce21ad4e90f2a9b1c96466e3a92422561a9eef77b96cf92382c20`

## Проверено

- В `.so` эталон dex = `e0ed06…`, эталон cert = `5f7a54…`; они совпадают с APK.
- `apksigner verify` — OK; `zipalign -c -p 4` — OK.
- Сборка: Gradle 8.11.1, JDK 17, SDK build-tools 35.0.0, release keystore `C:\Users\Public\jbvpn-release.jks`.

## Примечание

Для следующих релизов эталон guard нужно обновлять после сборки APK: `tools/gen_expected.py --dex <sha256 classes.dex> --cert <sha256 сертификата> --key <attest.key>` и пересобирать `libjbguard.so`; иначе снова появится безопасный fallback-предупреждение.
