# JB VPN — сборка

Android-приложение: Kotlin + Jetpack Compose (Material 3), namespace/appId `com.jbvpn.app`,
minSdk **26**, targetSdk **34**, compileSdk **35**, versionName **1.0.0**.

## Требования
- JDK **17**
- Android SDK с build-tools **35.0.0**
- Gradle **8.11.1** (wrapper не поставляется — используется системный `gradle`)
- Путь к SDK — в `local.properties` (`sdk.dir=/opt/android-sdk`)

## Обычная сборка (машина с ≥2 ГБ свободной RAM)
```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
gradle :app:assembleDebug --offline
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## Сборка на слабой машине (фазовая) — `run_build.sh`
Контейнер, где собирался проект, имеет бюджет ~600–650 МБ на build-JVM. Один длинный
JVM копит metaspace (AGP + Kotlin + D8) и упирается в commit-бюджет хоста → OOM-killer.
`run_build.sh` запускает **каждую фазу в отдельном свежем JVM**, поэтому пик памяти =
максимум по фазе, а не сумма.

```bash
bash run_build.sh                  # с фазы compile
START_PHASE=dex-merge-lib bash run_build.sh   # возобновление с нужной фазы
```
Фазы: `compile` → `javac` → `dex-app` → `dex-ext` → `dex-merge-proj` → `dex-merge-lib` →
`package` → `assemble`. Результаты: `build.log`, `build.status`, `mem.log` (замер памяти раз в 5 с).

JVM-опции подобраны под жёсткий лимит: `-Xmx320m` (Kotlin) / `-Xmx448m` (D8),
`-XX:MaxMetaspaceSize`, `-XX:MaxDirectMemorySize` (D8 нужны прямые буферы),
`-XX:ActiveProcessorCount=1`, `-XX:+UseSerialGC`, `-XX:TieredStopAtLevel=1`.

## Release-сборка (подписанная)
1. Создайте ключ (один раз, храните отдельно, **не коммитьте**):
```bash
keytool -genkeypair -v -keystore jbvpn-release.jks -alias jbvpn \
        -keyalg RSA -keysize 2048 -validity 10000
```
2. Скопируйте `keystore.properties.example` → `keystore.properties` в корень проекта и
   заполните `storeFile` (абсолютный путь), `storePassword`, `keyAlias`, `keyPassword`.
3. ```bash
   gradle :app:assembleRelease
   # APK: app/build/outputs/apk/release/app-release.apk
   ```
Если `keystore.properties` нет — release собирается **неподписанным** (debug не затрагивается).

> Release включает R8 (`isMinifyEnabled=true`, `isShrinkResources=true`) и требует
> заметно больше RAM (~1.5–2 ГБ), чем debug; на слабом контейнере его не собрать.

## Перед публикацией
- `data/net/ApiClient.kt` → `PINNED_HOSTS`: вставить реальные SPKI-хеши домена API
  (сейчас пиннинг включается только в release, `BuildConfig.SSL_PINNING=true`).
- `API_BASE_URL` задаётся в `app/build.gradle.kts` (`buildConfigField`, сейчас `https://jbvpn.art/`).
- Заменить debug-ключ на собственный release-ключ.
