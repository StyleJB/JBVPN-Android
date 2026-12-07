package com.jbvpn.app.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.jbvpn.app.core.Diag

/**
 * Сторожевой будильник туннеля.
 *
 * Зачем: foreground-служба с START_STICKY на бумаге живёт всегда, но на реальных
 * прошивках (MIUI, EMUI, One UI, ColorOS) её выгружают при блокировке экрана или
 * после «свайпа» из недавних — туннель пропадает, а приложение об этом даже не
 * узнаёт, потому что его процесса больше нет. Пользователь видит «через 10 минут
 * VPN сам отключился».
 *
 * Будильник через [AlarmManager.setAndAllowWhileIdle] поднимает процесс обратно
 * (система даёт приложению временный allowlist, поэтому старт службы разрешён),
 * служба проверяет состояние и, если туннель должен быть поднят, поднимает его
 * заново по сохранённым настройкам. Каждое срабатывание переносит будильник
 * вперёд — получается heartbeat раз в 10 минут, почти без расхода батареи.
 */
object HealScheduler {

    private const val REQUEST_CODE = 4201

    /** Период heartbeat. 10 минут — компромисс между отзывчивостью и батареей. */
    private const val INTERVAL_MS = 10 * 60 * 1000L

    private fun pending(ctx: Context): PendingIntent {
        val intent = Intent(ctx, JbVpnService::class.java)
            .setAction(JbVpnService.ACTION_HEAL)
        return PendingIntent.getService(
            ctx,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    fun schedule(ctx: Context) = scheduleIn(ctx, INTERVAL_MS)

    /**
     * Сторож с произвольной задержкой. [delayMs] = 30–60 с используется сразу
     * после системной выгрузки службы: туннель возвращается почти мгновенно,
     * а не через десять минут.
     */
    fun scheduleIn(ctx: Context, delayMs: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val at = System.currentTimeMillis() + delayMs.coerceAtLeast(10_000L)
        runCatching {
            // Точный будильник, если система разрешает (Android 12+ требует
            // отдельного разрешения). Иначе — «разрешённый в Doze» неточный:
            // он не режется в простое и не требует SCHEDULE_EXACT_ALARM.
            val exact = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S ||
                am.canScheduleExactAlarms()
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(ctx))
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(ctx))
            }
        }.onFailure {
            Diag.warn("vpn", "не удалось поставить сторожевой будильник: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(pending(ctx)) }
    }
}
