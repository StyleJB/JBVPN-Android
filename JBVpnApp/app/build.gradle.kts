import java.util.Properties
import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// --- Подпись release ---------------------------------------------------------
// Положите в корень проекта файл keystore.properties:
//   storeFile=/абсолютный/путь/jbvpn-release.jks
//   storePassword=...
//   keyAlias=jbvpn
//   keyPassword=...
// Файла нет -> release собирается неподписанным (debug при этом не затрагивается).
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

// --- Отпечаток сертификата подписи -------------------------------------------
// Нужен рантайм-проверке целостности (AppGuard): нативный модуль libjbguard.so
// собран под конкретную сборку и его «эталон» устаревает с каждым релизом — из-за
// этого на чистом APK появлялось «изменён код, чужая подпись». Теперь клиент сам
// знает, каким сертификатом подписан: совпало — вердикт по артефактам считается
// устаревшим, не совпало (APK переподписан чужим ключом) — флаги остаются.
val signingCertSha256: String = runCatching {
    if (!keystorePropsFile.exists()) return@runCatching ""
    val store = File(keystoreProps.getProperty("storeFile").trim())
    val ks = KeyStore.getInstance(store, keystoreProps.getProperty("storePassword").toCharArray())
    val cert = ks.getCertificate(keystoreProps.getProperty("keyAlias").trim()) ?: return@runCatching ""
    MessageDigest.getInstance("SHA-256")
        .digest(cert.encoded)
        .joinToString("") { "%02x".format(it) }
}.getOrDefault("")

android {
    namespace = "com.jbvpn.app"
    compileSdk = 35

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "com.jbvpn.app"
        minSdk = 26          // Android 8.0 Oreo
        targetSdk = 34       // Android 14
        versionCode = 114
        versionName = "1.6.57"

        // Отпечаток ключа подписи, вычисленный при сборке (см. signingCertSha256).
        buildConfigField("String", "SIGNING_CERT_SHA256", "\"$signingCertSha256\"")

        vectorDrawables { useSupportLibrary = true }

        // --- Честный список ABI -------------------------------------------------
        // Ядро data-plane (libgojni.so, Xray/Reality) собрано ТОЛЬКО под ARM.
        // Под x86/x86_64 его нет, поэтому на таких устройствах приложение
        // устанавливалось, но падало на подключении (UnsatisfiedLinkError).
        // Оставляем лишь реально поддерживаемые архитектуры: уходит ложная
        // поддержка + мусорные .so из зависимостей (androidx/datastore).
        ndk {
            // Если включена упаковка по ABI (splits), abiFilters задавать нельзя —
            // Gradle падает на конфликте «abiFilters vs splits». Архитектуры в этом
            // режиме задаёт splits.include(...) ниже.
            val abiSplitProp = (project.findProperty("abiSplit") as String?)?.trim()
            if (abiSplitProp.isNullOrEmpty()) {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
        }
    }

    // --- Конфигурация бэкенда / безопасности (можно переопределить под прод) ---
    buildTypes {
        debug {
            isMinifyEnabled = false
            buildConfigField("String", "API_BASE_URL", "\"https://jbvpn.art/\"")
            // Пиннинг отключён в debug, чтобы не мешать отладке через прокси
            buildConfigField("boolean", "SSL_PINNING", "false")
        }
        release {
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("String", "API_BASE_URL", "\"https://jbvpn.art/\"")
            buildConfigField("boolean", "SSL_PINNING", "true")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}") }
        // --- Сжатие нативных .so внутри APK (опт-ин) ---------------------------
        // По умолчанию .so лежат БЕЗ сжатия ради быстрого старта (page-aligned,
        // mmap напрямую из APK). Флаг -PcompressLibs=true включает сжатие:
        // APK легче на ~65 % от веса libs (arm64: 45 -> ~16 МБ), но при установке
        // библиотеки распаковываются на устройство -> больше места занимает
        // установленное приложение. Годится для экономии трафика/сайдлоада;
        // для Google Play оставляйте по умолчанию (false).
        //   gradle assembleRelease -PabiSplit=arm64-v8a -PcompressLibs=true
        val compressLibs = (project.findProperty("compressLibs") as String?)?.toBoolean() ?: false
        jniLibs { useLegacyPackaging = compressLibs }
    }

    // --- Опциональная упаковка по ABI (опт-ин, для сайдлоада и проверки размера) --
    // По умолчанию поведение прежнее: один универсальный APK со всеми ABI.
    // Сборка split-вариантов (на arm64-устройство уезжает ~48 МБ вместо ~105 МБ):
    //   gradle assembleRelease -PabiSplit=arm64-v8a           (одна архитектура)
    //   gradle assembleRelease -PabiSplit=arm64-v8a,armeabi-v7a
    // Для публикации в Google Play используйте App Bundle (bundleRelease) —
    // Play сам раздаёт per-ABI/DPI-сплиты.
    val splitAbis = (project.findProperty("abiSplit") as String?)
        ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
    splits {
        abi {
            isEnable = splitAbis.isNotEmpty()
            reset()
            include(*splitAbis.toTypedArray())
            isUniversalApk = false
        }
    }

    lint {
        abortOnError = false
        // На слабом хосте анализ release-сборки падает по Metaspace — сам APK
        // от этого не зависит, а проверки кода идут в debug-цикле.
        checkReleaseBuilds = false
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    // Безопасное хранение токенов
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    // Настройки и множества (split tunneling)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Сеть
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-gson:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")
    implementation("com.google.code.gson:gson:2.10.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Ядро data-plane: libXray (Xray-core, VLESS+Reality).
    // classes.jar из libXray.aar + jniLibs/*/libgojni.so
    implementation(files("libs/libxray.jar"))

    // Ядро data-plane: OpenVPN 3 (net/openvpn/ovpn3 из AAR io.github.tim06:openvpn).
    // Резервный транспорт для сетей, где Reality режется DPI.
    // classes.jar в виде jar + jniLibs/*/libovpn3.so (4 ABI).
    implementation(files("libs/libopenvpn3.jar"))
}
