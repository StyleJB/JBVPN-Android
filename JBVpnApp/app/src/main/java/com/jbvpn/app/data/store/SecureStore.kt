package com.jbvpn.app.data.store

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Хранилище конфиденциальных данных (JWT, e-mail) в EncryptedSharedPreferences
 * (ключ шифрования — в Android Keystore).
 *
 * ВАЖНО про надёжность. Создание шифрованного хранилища обращается к Android
 * Keystore и к keyset-файлу Tink, и на реальных устройствах это иногда падает:
 * сбой Keystore на части прошивок, повреждённый keyset после переустановки или
 * смены подписи. Раньше исключение из конструктора пробрасывалось в
 * ServiceLocator.init -> Application.onCreate, процесс умирал до первого кадра,
 * и приложение «не запускалось». Теперь конструктор НИКОГДА не бросает:
 *
 *  1. пробуем открыть шифрованное хранилище как раньше;
 *  2. при сбое сбрасываем keyset (файлы prefs + алиасы в Keystore) и пробуем
 *     ещё раз — лечит самый частый случай «битый keyset» (сессия теряется);
 *  3. если и это не помогло — откатываемся на обычные SharedPreferences,
 *     чтобы приложение работало (данные незашифрованы, о чём пишем в лог).
 */
class SecureStore(context: Context) {

    private val app = context.applicationContext

    private val prefs: SharedPreferences = openSafe()

    var accessToken: String?
        get() = prefs.getString(KEY_ACCESS, null)
        set(value) = prefs.edit().putString(KEY_ACCESS, value).apply()

    var refreshToken: String?
        get() = prefs.getString(KEY_REFRESH, null)
        set(value) = prefs.edit().putString(KEY_REFRESH, value).apply()

    var email: String?
        get() = prefs.getString(KEY_EMAIL, null)
        set(value) = prefs.edit().putString(KEY_EMAIL, value).apply()

    /** Импортированный .ovpn-профиль (сырой текст). */
    var ovpnProfile: String?
        get() = prefs.getString(KEY_OVPN, null)
        set(value) = prefs.edit().putString(KEY_OVPN, value).apply()

    /** SoftEther: имя пользователя VPN-сессии, выданное биллингом. */
    var vpnUser: String?
        get() = prefs.getString(KEY_VPN_USER, null)
        set(value) = prefs.edit().putString(KEY_VPN_USER, value).apply()

    var vpnPassword: String?
        get() = prefs.getString(KEY_VPN_PASS, null)
        set(value) = prefs.edit().putString(KEY_VPN_PASS, value).apply()

    val isLoggedIn: Boolean get() = !accessToken.isNullOrBlank()

    fun clearSession() {
        prefs.edit()
            .remove(KEY_ACCESS)
            .remove(KEY_REFRESH)
            .remove(KEY_VPN_USER)
            .remove(KEY_VPN_PASS)
            .apply()
    }

    /** Открывает хранилище с откатами; исключения наружу не выпускает. */
    private fun openSafe(): SharedPreferences {
        // Режим, выбранный однажды, должен сохраняться между запусками. Иначе
        // получался разрыв: Keystore падал при первом запуске → токен уходил в
        // обычные prefs; при следующем запуске шифрованное хранилище открывалось
        // (пустое) → приложение «видело», что вход потерян. Отмечаем откат
        // маркером и дальше всегда читаем тот же файл.
        val plain = app.getSharedPreferences(PLAIN_FILE_NAME, Context.MODE_PRIVATE)
        if (plain.getBoolean(KEY_PLAIN_MODE, false)) return plain
        try {
            return encrypted()
        } catch (t: Throwable) {
            Log.w(TAG, "EncryptedSharedPreferences не открылись — сбрасываю keyset и пробую снова", t)
        }
        resetKeyset()
        try {
            return encrypted()
        } catch (t: Throwable) {
            Log.e(TAG, "Шифрованное хранилище недоступно — работаю на обычных SharedPreferences", t)
        }
        plain.edit().putBoolean(KEY_PLAIN_MODE, true).apply()
        return plain
    }

    private fun encrypted(): SharedPreferences = EncryptedSharedPreferences.create(
        app,
        FILE_NAME,
        MasterKey.Builder(app)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    /** Удаляет keyset: и файлы prefs, и ключи в Android Keystore. */
    private fun resetKeyset() {
        runCatching { app.deleteSharedPreferences(FILE_NAME) }
        runCatching { app.deleteSharedPreferences(FILE_NAME + "_keyset") }
        runCatching {
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            for (alias in KEYSTORE_ALIASES) runCatching { ks.deleteEntry(alias) }
        }
    }

    private companion object {
        const val TAG = "JBVpn"
        const val FILE_NAME = "jbvpn_secure"
        const val PLAIN_FILE_NAME = "jbvpn_secure_plain"

        /** Алиасы keyset-ключей Tink внутри EncryptedSharedPreferences. */
        val KEYSTORE_ALIASES = listOf(
            "__androidx_security_crypto_encrypted_prefs_key_keyset__",
            "__androidx_security_crypto_encrypted_prefs_value_keyset__"
        )

        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EMAIL = "email"
        const val KEY_OVPN = "ovpn_profile"
        const val KEY_VPN_USER = "vpn_user"
        const val KEY_VPN_PASS = "vpn_pass"

        /** Маркер «работаем на обычных prefs» — фиксирует выбранный режим. */
        const val KEY_PLAIN_MODE = "store_plain_mode"
    }
}
