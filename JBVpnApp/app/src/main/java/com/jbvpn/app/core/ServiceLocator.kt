package com.jbvpn.app.core

import android.content.Context
import android.provider.Settings
import com.jbvpn.app.data.net.AppApi
import com.jbvpn.app.data.repo.AuthRepository
import com.jbvpn.app.data.repo.VpnRepository
import com.jbvpn.app.data.store.PrefsStore
import com.jbvpn.app.data.store.SecureStore

/** Простой DI-локатор: один экземпляр на процесс. */
object ServiceLocator {

    private lateinit var secureStore: SecureStore
    private lateinit var prefsStore: PrefsStore
    private lateinit var appApi: AppApi

    val secure: SecureStore get() = secureStore
    val prefs: PrefsStore get() = prefsStore
    val api: AppApi get() = appApi

    val auth: AuthRepository by lazy { AuthRepository(api, secure, prefsStore) }
    val vpn: VpnRepository by lazy { VpnRepository(api, secure, prefsStore) }

    fun init(context: Context) {
        if (::secureStore.isInitialized) return
        val app = context.applicationContext
        secureStore = SecureStore(app)
        prefsStore = PrefsStore(app)
        appApi = AppApi(secureStore)
        appApi.deviceFp = runCatching {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
    }
}
