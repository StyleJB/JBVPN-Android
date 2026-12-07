package com.jbvpn.app.vpn

import android.content.Context

/**
 * Счётчик неудачных фоновых попыток поднять туннель.
 *
 * Зачем отдельное хранилище в SharedPreferences, а не DataStore: значение нужно
 * ЧИТАТЬ СИНХРОННО в двух местах, где корутину запускать уже нельзя — в
 * [JbVpnService.fail] (перед stopSelf) и в `onDestroy`, где [androidx.lifecycle]
 * scope уже отменяется. DataStore асинхронный, и запись оттуда просто не успевала
 * примениться — из-за этого пауза между повторами не росла, и при устойчивой
 * блокировке приложение долбило сеть каждые 30 секунд.
 *
 * Смысл счётчика: первая неудача — быстрый повтор через 30 с (чаще всего это
 * случайный обрыв), дальше пауза растёт до 10 минут. Так туннель продолжает
 * подниматься сам, но не выжигает батарею, если у оператора режется транспорт.
 */
object HealState {

    private const val FILE = "jbvpn_heal"
    private const val KEY = "streak"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun streak(ctx: Context): Int = runCatching { sp(ctx).getInt(KEY, 0) }.getOrDefault(0)

    /** Увеличивает счётчик и возвращает новое значение. */
    fun bump(ctx: Context): Int {
        val next = streak(ctx) + 1
        runCatching { sp(ctx).edit().putInt(KEY, next).apply() }
        return next
    }

    fun reset(ctx: Context) {
        runCatching { sp(ctx).edit().putInt(KEY, 0).apply() }
    }
}
