package com.jbvpn.app.guard

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import com.jbvpn.app.BuildConfig
import com.jbvpn.app.core.Diag
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Проверка целостности и «чистоты» среды установки.
 *
 * Разделение обязанностей:
 *  - NativeGuard считает хэши и HMAC и решает, доверять ли артефактам;
 *  - этот объект собирает вердикт, объясняет его человеку и отдаёт серверу.
 *
 * Реакция мягкая: приложение продолжает работать (иначе честный пользователь
 * с прошивкой, где есть root-менеджер, теряет доступ), но каждый вердикт
 * уходит на сервер с подписью. Подделанный клиент просто не сможет прислать
 * валидную подпись — и это видно в админке.
 */
object AppGuard {

    /** Итог проверки. [flags] — среда, [artifacts] — целостность APK. */
    data class Verdict(
        val flags: Int = 0,
        val artifacts: Int = 0,
        val debuggable: Boolean = false,
        val loaded: Boolean = false,
        val note: String = "",
        val at: Long = 0L
    ) {
        /** Всё чисто: среда без отладчика/хуков/рута, APK не пересобран. */
        val clean: Boolean get() = loaded && flags == 0 && artifacts == 0 && !debuggable

        /** Короткое человеческое описание для «Диагностики». */
        fun describe(): String {
            if (!loaded) return "нативный модуль не загрузился"
            val bad = buildList {
                if (flags and 1 != 0) add("отладчик")
                if (flags and 2 != 0) add("хукинг")
                if (flags and 4 != 0) add("root")
                if (artifacts and 1 != 0) add("изменён код")
                if (artifacts and 2 != 0) add("чужая подпись")
                if (debuggable) add("debug-сборка")
            }
            return if (bad.isEmpty()) "всё в порядке" else bad.joinToString(", ")
        }
    }

    @Volatile
    var verdict: Verdict = Verdict()
        private set

    @Volatile
    private var evaluated = false

    /** Последний отправленный серверу вердикт (чтобы не спамить при каждом старте). */
    @Volatile
    var lastSentAt: Long = 0L
        private set

    /**
     * Считает вердикт. Тяжело (читает ~10 МБ dex), поэтому вызывать с IO.
     * Кэш в памяти: повторные вызовы бесплатны.
     */
    fun evaluate(context: Context, force: Boolean = false): Verdict {
        if (evaluated && !force) return verdict
        val app = context.applicationContext
        val v = try {
            val pm = app.packageManager
            val info = pm.getApplicationInfo(app.packageName, 0)
            val debuggable = (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

            var flags = NativeGuard.envFlags()
            val cert = signatureDer(pm, app.packageName)
            val dex = dexBytes(info.sourceDir)
            val nativeArtifacts = if (dex != null) {
                NativeGuard.verifyArtifacts(dex, cert)
            } else {
                1
            }
            // Нативный модуль сверяет dex и сертификат с эталоном, вшитым при ЕГО
            // сборке. После каждого нового релиза эталон устаревает, и честный APK
            // получает «изменён код, чужая подпись» — ровно это в журнале 1.6.34:
            // «[guard] attest без подписи: изменён код, чужая подпись». Подпись при
            // этом наша, поэтому проверяем её сами: отпечаток ключа, которым собран
            // APK, вшит при сборке (BuildConfig.SIGNING_CERT_SHA256). Совпал —
            // вердикт нативного модуля по артефактам устарел; не совпал (APK
            // переподписан чужим ключом) — флаги остаются как есть.
            val certHex = cert?.let { sha256Hex(it) }
            val expected = BuildConfig.SIGNING_CERT_SHA256.lowercase()
            val certTrusted = !certHex.isNullOrBlank() &&
                expected.isNotBlank() && certHex == expected
            val artifacts = if (certTrusted) 0 else nativeArtifacts
            if (certTrusted && nativeArtifacts != 0) {
                Diag.info(
                    "guard",
                    "нативная проверка артефактов устарела (флаги $nativeArtifacts), " +
                        "но APK подписан нашим ключом — считаю сборку чистой"
                )
            }

            // Пакет мог быть переустановлен из другого источника, но с той же
            // подписью — это нормально (сайдлоад). Debug-сборку помечаем, но
            // не считаем признаком взлома: она нужна нам самим для тестов.
            val note = buildString {
                append("v").append(BuildConfig.VERSION_CODE)
                append(" ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            }
            Verdict(flags, artifacts, debuggable, true, note, System.currentTimeMillis())
        } catch (t: Throwable) {
            Diag.warn("guard", "проверка не удалась: ${t.javaClass.simpleName}: ${t.message}")
            Verdict(0, 0, false, false, t.message ?: t.javaClass.simpleName,
                System.currentTimeMillis())
        }
        verdict = v
        evaluated = true
        if (!v.clean) Diag.warn("guard", "среда: ${v.describe()}")
        return v
    }

    /**
     * Подпись для сервера. Пустая строка — если проверки не прошли или модуль
     * не загрузился: сервер увидит запрос без подписи и пометит устройство.
     */
    fun sign(payload: String): String = try {
        val v = verdict
        NativeGuard.sign(payload, v.artifacts).also { lastSentAt = System.currentTimeMillis() }
    } catch (t: Throwable) {
        ""
    }

    /** DER сертификата, которым подписан установленный APK (первый signer). */
    private fun signatureDer(pm: PackageManager, pkg: String): ByteArray? = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        }
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        signers?.firstOrNull()?.toByteArray()
    } catch (t: Throwable) {
        null
    }

    /** Содержимое classes.dex из установленного APK (ровно то, что исполняется). */
    private fun dexBytes(apkPath: String): ByteArray? = try {
        ZipFile(File(apkPath)).use { zip ->
            val entry = zip.getEntry("classes.dex") ?: return null
            zip.getInputStream(entry).use { it.readBytes() }
        }
    } catch (t: Throwable) {
        null
    }

    /** Хэш в hex — для отчёта в поддержку (не для сравнения: сравнение в C). */
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
