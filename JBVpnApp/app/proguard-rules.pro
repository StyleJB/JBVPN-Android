# JB VPN — правила ProGuard/R8 (release)

# Gson: DTO-классы десериализуются по именам полей
-keep class com.jbvpn.app.data.model.** { *; }
-keepattributes Signature
-keepattributes *Annotation*
-dontwarn sun.misc.**

# Retrofit / OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn javax.annotation.**
-keepclasseswithmembers class * {
    @retrofit2.http.* <methods>;
}

# --- OpenVPN 3 (libopenvpn3.jar + jniLibs/*/libovpn3.so) ---------------------
# Ядро — SWIG-обёртка над нативным кодом: классы net.openvpn.ovpn3.* и наши
# подклассы вызываются из C++ через JNI по именам. R8 не должен их трогать:
# переименование или удаление «неиспользуемых» методов сломает вызовы из натива
# (CallBooleanMethod по имени/signature) — упадёт уже в рантайме, не при сборке.
-keep class net.openvpn.ovpn3.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
# callbacks ядра: tun_builder_*, socket_protect, event, log, external_pki_*
-keep class com.jbvpn.app.vpn.engine.openvpn.** { *; }
-keepclassmembers class com.jbvpn.app.vpn.engine.openvpn.** {
    <methods>;
}
-keepclasseswithmembers class * extends net.openvpn.ovpn3.ClientAPI_TunBuilderBase {
    <methods>;
}

# Kotlin coroutines
-dontwarn kotlinx.coroutines.**

# --- libXray (Xray-core через gomobile: libxray.jar + libgojni.so) ------------
# Классы libXray.LibXray / go.Seq находятся из нативного кода по JNI-именам
# (Java_libXray_LibXray_*). Переименование или удаление «неиспользуемых»
# участников сломает вызовы из натива — упадёт в рантайме, а не при сборке.
-keep class libXray.** { *; }
-keep class go.** { *; }
-keepclassmembers class libXray.** { *; }

# --- Отсутствующие compile-only аннотации ------------------------------------
# androidx.security:security-crypto тянет google-crypto-tink, чьи классы
# помечены аннотациями com.google.errorprone.annotations.*, которых нет в
# рантайме. Без этих правил release-сборка падает на minifyReleaseWithR8
# («Missing classes detected while running R8»).
-dontwarn com.google.errorprone.annotations.**

# --- Защита клиента (guard) ------------------------------------------------
# Имена JNI-методов ищутся libjbguard.so по строке
# Java_com_jbvpn_app_guard_NativeGuard_*, поэтому R8 не должен их трогать.
-keepclasseswithmembers,allowoptimization class com.jbvpn.app.guard.NativeGuard {
    native <methods>;
}
# Класс целиком: статический инициализатор делает System.loadLibrary, а
# <clinit> при переименовании класса всё равно выполнится — но имя класса
# в JNI-таблице должно совпасть, поэтому держим и сам класс.
-keep class com.jbvpn.app.guard.NativeGuard { *; }
