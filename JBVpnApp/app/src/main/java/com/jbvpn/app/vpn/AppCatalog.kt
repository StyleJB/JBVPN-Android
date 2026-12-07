package com.jbvpn.app.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AppEntry(
    val packageName: String,
    val label: String,
    val icon: Drawable?,
    val isSystem: Boolean,
    val isRu: Boolean = false
)

/**
 * Каталог установленных пользовательских приложений для split tunneling.
 *
 * По умолчанию — приложения с launcher-активностью; с includeSystem=true —
 * все установленные пакеты, включая системные (нужно для выбора служб,
 * у которых нет иконки в меню). Требуется QUERY_ALL_PACKAGES.
 */
object AppCatalog {

    suspend fun load(
        context: Context,
        ownPackage: String,
        includeSystem: Boolean = false
    ): List<AppEntry> = withContext(Dispatchers.IO) {
        val pm = context.packageManager

        // Android 11+ без QUERY_ALL_PACKAGES видит только «видимые» пакеты, поэтому
        // в манифесте запрошен QUERY_ALL_PACKAGES. По умолчанию показываем
        // приложения с иконкой в лончере, а по переключателю — вообще все пакеты,
        // включая системные службы и компоненты без activity.
        val infos: List<ApplicationInfo> = if (includeSystem) {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        } else {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
                .mapNotNull { it.activityInfo?.applicationInfo }
                .distinctBy { it.packageName }
        }

        infos.asSequence()
            .distinctBy { it.packageName }
            .filter { it.packageName != ownPackage }
            .filter { includeSystem || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { ai ->
                AppEntry(
                    packageName = ai.packageName,
                    label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(ai.packageName),
                    icon = runCatching { pm.getApplicationIcon(ai) }.getOrNull(),
                    isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    isRu = RuApps.isRuApp(ai.packageName)
                )
            }
            .sortedBy { it.label.lowercase() }
            .toList()
    }
}
