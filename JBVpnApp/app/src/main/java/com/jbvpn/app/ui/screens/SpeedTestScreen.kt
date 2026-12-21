package com.jbvpn.app.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.components.NeonCard
import com.jbvpn.app.ui.components.SectionTitle
import com.jbvpn.app.ui.components.pingColor
import com.jbvpn.app.ui.theme.JBBlue
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBCyan
import com.jbvpn.app.ui.theme.JBGreen
import com.jbvpn.app.ui.theme.JBRed
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet
import com.jbvpn.app.vpn.ConnStatus
import com.jbvpn.app.vpn.engine.SpeedTest
import com.jbvpn.app.util.IpMask
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * «Тест скорости»: единый визуальный дашборд вместо четырёх разрозненных карточек.
 *
 * В одном блоке:
 *  - статус туннеля и выбранный узел (пульсирующий индикатор);
 *  - круговая шкала скорости (скачивание/отдача) с анимированной дугой;
 *  - плитки «Пинг» и «Отдача» + внешний IP;
 *  - мини-график последних замеров пинга и строка min/max/джиттер/потери;
 *  - проверка выхода через узел (контрольный HTTPS-запрос внутри VPN);
 *  - одна главная кнопка «Проверить всё» и быстрые действия по каждому замеру.
 *
 * Пинг в приложении — чистый RTT TCP-рукопожатия через туннель (без TLS/HTTP), поэтому
 * здесь и в главном экране показываются честные единицы latency, а не время TLS-пробы.
 */
@Composable
fun SpeedTestScreen(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    val state by vm.vpnState.collectAsState()
    val speed by vm.speed.collectAsState()
    val connected = state.status == ConnStatus.CONNECTED
    val busy = speed.running || speed.checking

    val transition = rememberInfiniteTransition(label = "speedLab")
    val pulse by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    val shimmer by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)),
        label = "shimmer"
    )

    val ping = speed.ping
    val pingAvg = ping?.avg?.takeIf { it > 0 } ?: state.lastPingMs.takeIf { it > 0 }
    val downMbps = if (speed.downBps > 0) speed.downBps * 8.0 / 1_000_000.0 else null
    val upMbps = if (speed.upBps > 0) speed.upBps * 8.0 / 1_000_000.0 else null
    val downSeries = speed.downSeries

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val back = onBack
            if (back != null) {
                Text(
                    "Назад",
                    color = JBViolet,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { back() }
                        .padding(vertical = 6.dp, horizontal = 4.dp)
                )
                Spacer(Modifier.weight(1f))
            }
            Text(
                "Тест скорости",
                color = JBTextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(16.dp))

        SectionTitle("Проверка скорости")
        NeonCard {
            /* ---------- Шапка: статус туннеля + узел ---------- */
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot(color = if (connected) JBGreen else JBTextSecondary, pulse = pulse)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (connected) "Трафик идёт через VPN" else "VPN выключен",
                        color = if (connected) JBGreen else JBTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        state.serverTitle ?: "Узел не выбран",
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                StatusPill(
                    text = if (connected) "ONLINE" else "OFFLINE",
                    color = if (connected) JBGreen else JBTextSecondary
                )
            }

            Spacer(Modifier.height(16.dp))

            /* ---------- Круговая шкала скорости + ключевые метрики ---------- */
            Row(verticalAlignment = Alignment.CenterVertically) {
                SpeedGauge(
                    modifier = Modifier.size(154.dp),
                    running = speed.running,
                    phase = speed.phase,
                    progress = speed.progress,
                    downMbps = downMbps,
                    upMbps = upMbps,
                    series = downSeries,
                    pulse = pulse,
                    shimmer = shimmer
                )
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    MetricBadge(
                        label = "Пинг",
                        value = pingAvg?.let { "$it" } ?: "—",
                        unit = "мс",
                        color = pingAvg?.let { pingColor(it) } ?: JBTextSecondary,
                        hint = when {
                            ping == null && pingAvg != null -> "последний замер"
                            ping == null -> "не измерен"
                            ping.lossPct == 0 -> "0% потерь · ${ping.quality}"
                            else -> "${ping.lossPct}% потерь · ${ping.quality}"
                        }
                    )
                    MetricBadge(
                        label = "Отдача",
                        value = upMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "—",
                        unit = "Мбит/с",
                        color = JBGreen,
                        hint = if (upMbps != null) "исходящая через VPN" else "не измерена"
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Внешний IP", color = JBTextSecondary, fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        Text(
                            IpMask.display(state.exitIp),
                            color = if (connected) JBTextPrimary else JBTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            /* ---------- Профиль скорости: живой график потока ---------- */
            LabPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Поток скорости", color = JBTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    val flowColor = when {
                        speed.running -> JBCyan
                        downSeries.isNotEmpty() -> JBGreen
                        else -> JBTextSecondary
                    }
                    Text(
                        when {
                            speed.running -> speed.phase.ifBlank { "ЗАМЕР" }
                            downSeries.isNotEmpty() -> "ПРОФИЛЬ"
                            else -> "ОЖИДАНИЕ"
                        },
                        color = flowColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
                SpeedSparkline(
                    series = downSeries,
                    downMbps = downMbps,
                    upMbps = upMbps,
                    running = speed.running,
                    pulse = pulse,
                    shimmer = shimmer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(62.dp)
                )
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            speed.running && speed.phase.contains("Отдача") ->
                                "Отдача: отправляю ${SpeedTest.UP_BYTES / (1024 * 1024)} МБ через узел…"
                            speed.running ->
                                "Снимаю профиль канала по мере поступления данных…"
                            downSeries.isNotEmpty() ->
                                "Скачивание: ${downMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "—"} Мбит/с" +
                                    (upMbps?.let { " · отдача ${String.format(Locale.US, "%.1f", it)} Мбит/с" } ?: "")
                            else ->
                                "Живой график Мбит/с появится во время замера скорости."
                        },
                        color = JBTextSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            /* ---------- Пинг: мини-график + статистика ---------- */
            LabPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Пинг и потери", color = JBTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    val badgeColor = when {
                        ping == null -> JBTextSecondary
                        ping.lossPct >= 25 -> JBRed
                        ping.avg <= 60 && ping.jitter <= 25 -> JBGreen
                        ping.avg <= 120 -> JBCyan
                        else -> Color(0xFFFFB020)
                    }
                    Text(
                        ping?.quality ?: if (pingAvg != null) "по TCP" else "нет данных",
                        color = badgeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(8.dp))
                PingWave(
                    ping = ping,
                    pulse = pulse,
                    shimmer = shimmer,
                    accent = ping?.let { pingColor(it.avg) } ?: JBCyan,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        ping != null ->
                            "min ${ping.min} мс · max ${ping.max} мс · джиттер ${ping.jitter} мс · " +
                                "потери ${ping.lossPct}% · ответов ${ping.received}/${ping.sent}"
                        pingAvg != null ->
                            "Последний пинг: $pingAvg мс · полный замер покажет min/max/джиттер и потери."
                        else ->
                            "6 замеров + прогрев: чистый RTT TCP-рукопожатия через туннель, без TLS/HTTP. Трафик почти нулевой."
                    },
                    color = JBTextSecondary,
                    fontSize = 11.sp
                )
            }

            Spacer(Modifier.height(10.dp))

            /* ---------- Контрольная проверка выхода через узел ---------- */
            LabPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val routeOk = speed.checkOk
                    val routeColor = when (routeOk) {
                        true -> JBGreen
                        false -> JBRed
                        null -> if (speed.checking) JBCyan else JBTextSecondary
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(50))
                            .background(routeColor.copy(alpha = 0.14f))
                            .border(1.dp, routeColor.copy(alpha = 0.45f), RoundedCornerShape(50)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            when (routeOk) {
                                true -> "✓"
                                false -> "!"
                                null -> if (speed.checking) "…" else "↻"
                            },
                            color = routeColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            when (routeOk) {
                                true -> "Трафик идёт через узел"
                                false -> "Туннель не выпускает трафик"
                                null -> "Проверка выхода через узел"
                            },
                            color = routeColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            when {
                                speed.checking -> "Выполняю контрольный HTTPS-запрос внутри VPN…"
                                routeOk == false -> speed.checkDetail.ifBlank { "Контрольный запрос не прошёл" }.take(140)
                                routeOk == true -> "Подтверждено контрольным запросом внутри VPN"
                                else -> "Один запрос внутри VPN: подтверждает, что трафик выходит через сервер"
                            },
                            color = JBTextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    SmallActionChip(
                        text = if (speed.checking) "…" else "Проверить",
                        enabled = connected && !speed.checking && !speed.running,
                        color = JBCyan,
                        onClick = { vm.runTunnelCheck() }
                    )
                }
                if (speed.checkOk != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniInfoChip("Выходной IP", IpMask.display(speed.checkExitIp))
                        MiniInfoChip("Отклик", if (speed.checkMs > 0) "${speed.checkMs} мс" else "—")
                    }
                }
            }

            /* ---------- Конвейер проверки: 4 этапа с бегущим импульсом ---------- */
            Spacer(Modifier.height(12.dp))
            val busyNow = speed.running || speed.checking
            val pingNow = speed.ping
            val stages = listOf(
                StageItem("Туннель", when {
                    speed.checking -> StageState.ACTIVE
                    speed.checkOk == true -> StageState.DONE
                    speed.checkOk == false -> StageState.FAIL
                    else -> StageState.PENDING
                }),
                StageItem("Пинг", when {
                    busyNow && speed.phase.startsWith("Пинг") -> StageState.ACTIVE
                    pingNow != null && pingNow.received == 0 -> StageState.FAIL
                    pingNow != null -> StageState.DONE
                    else -> StageState.PENDING
                }),
                StageItem("Загрузка", when {
                    busyNow && speed.phase.startsWith("Скачивание") -> StageState.ACTIVE
                    downMbps != null && downMbps > 0.0 -> StageState.DONE
                    else -> StageState.PENDING
                }),
                StageItem("Отдача", when {
                    busyNow && speed.phase.startsWith("Отдача") -> StageState.ACTIVE
                    upMbps != null && upMbps > 0.0 -> StageState.DONE
                    else -> StageState.PENDING
                })
            )
            LabPanel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Конвейер проверки", color = JBTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.weight(1f))
                    val progressText = if (speed.running && speed.progress >= 0f) {
                        "${(speed.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
                    } else ""
                    Text(
                        when {
                            speed.checking -> "ТУННЕЛЬ"
                            speed.running -> "ЗАМЕР" + if (progressText.isNotBlank()) " · $progressText" else ""
                            speed.finishedAt > 0L -> "ГОТОВО"
                            else -> "ОЖИДАНИЕ"
                        },
                        color = if (busyNow) JBCyan else if (speed.finishedAt > 0L) JBGreen else JBTextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
                Spacer(Modifier.height(8.dp))
                StageTracker(
                    stages = stages,
                    running = busyNow,
                    pulse = pulse,
                    shimmer = shimmer,
                    modifier = Modifier.fillMaxWidth()
                )
                if (busyNow && speed.running && speed.progress >= 0f) {
                    Spacer(Modifier.height(8.dp))
                    LabProgressBar(
                        fraction = speed.progress.coerceIn(0f, 1f),
                        shimmer = shimmer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                    )
                }
            }

            if (speed.error != null) {
                Spacer(Modifier.height(10.dp))
                LabPanel {
                    Text("Замер не удался", color = JBRed, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(4.dp))
                    Text(speed.error ?: "", color = JBTextSecondary, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Проверьте, что туннель подключён, и повторите. Если ошибка повторяется — пришлите журнал из «Диагностики».",
                        color = JBTextSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            /* ---------- Действия ---------- */
            PrimaryActionButton(
                text = when {
                    speed.running -> speed.phase.ifBlank { "Идёт замер…" }
                    speed.checking -> "Проверяю туннель…"
                    else -> "Проверить всё"
                },
                enabled = !busy,
                shimmer = shimmer,
                onClick = { vm.runAllChecks() }
            )
            Spacer(Modifier.height(9.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuickAction(
                    text = "Туннель",
                    enabled = connected && !busy,
                    active = speed.checking,
                    color = JBCyan,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.runTunnelCheck() }
                )
                QuickAction(
                    text = "Пинг",
                    enabled = !busy,
                    active = speed.running && speed.ping == null,
                    color = JBViolet,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.runPingTest() }
                )
                QuickAction(
                    text = "Скорость",
                    enabled = !busy,
                    active = speed.running,
                    color = JBGreen,
                    modifier = Modifier.weight(1f),
                    onClick = { vm.runFullSpeedTest() }
                )
            }

            if (!connected) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "VPN выключен — замер покажет ваше обычное подключение. " +
                        "Чтобы проверить именно туннель, сначала подключитесь.",
                    color = JBTextSecondary,
                    fontSize = 11.sp
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            "Замер идёт через VPN и расходует трафик тарифа (до 11 МБ за полный тест). " +
                "«Проверить всё» = контроль выхода + пинг + скорость.",
            color = JBTextSecondary,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(28.dp))
    }
}

/* ============================ Визуальные элементы ============================ */

private enum class StageState { DONE, ACTIVE, FAIL, PENDING }

private data class StageItem(val label: String, val state: StageState)

@Composable
private fun SpeedGauge(
    running: Boolean,
    phase: String,
    progress: Float,
    downMbps: Double?,
    upMbps: Double?,
    series: List<Float>,
    pulse: Float,
    shimmer: Float,
    modifier: Modifier = Modifier
) {
    val scaleMax = when {
        downMbps == null || downMbps <= 0.0 -> 100.0
        downMbps <= 10.0 -> 10.0
        downMbps <= 100.0 -> 100.0
        downMbps <= 500.0 -> 500.0
        else -> 1000.0
    }
    val speedFraction = downMbps?.let { (it / scaleMax).toFloat().coerceIn(0f, 1f) } ?: 0f
    val peakMbps = maxOf(series.maxOrNull() ?: 0f, downMbps?.toFloat() ?: 0f)
    val target = when {
        running && progress >= 0f -> progress.coerceIn(0f, 1f)
        speedFraction > 0f -> speedFraction.coerceIn(0.07f, 1f)
        else -> 0.025f
    }
    val fraction by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(650),
        label = "gaugeFraction"
    )
    val peakFraction = if (peakMbps > 0f) (peakMbps / scaleMax.toFloat()).coerceIn(0f, 1f) else 0f
    val centerValue = when {
        downMbps != null && downMbps > 0 -> String.format(Locale.US, "%.1f", downMbps)
        running && progress >= 0f -> "${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
        running -> "…"
        else -> "—"
    }
    val centerSub = when {
        downMbps != null && downMbps > 0 -> "Мбит/с ↓ · 0–${scaleMax.toInt()}"
        running -> phase.ifBlank { "замер" }
        else -> "скорость ↓"
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 10.dp.toPx()
            val w = size.width
            val h = size.height
            val c = Offset(w / 2f, h / 2f)
            val r = (minOf(w, h) / 2f - 15.dp.toPx()).coerceAtLeast(8.dp.toPx())
            val arcTopLeft = Offset(c.x - r, c.y - r)
            val arcSize = Size(r * 2f, r * 2f)

            // Радарная развёртка внутри шкалы во время замера.
            if (running) {
                withTransform({ rotate(360f * shimmer, pivot = c) }) {
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(Color.Transparent, JBCyan.copy(alpha = 0.13f), Color.Transparent),
                            center = c
                        ),
                        startAngle = 0f,
                        sweepAngle = 52f,
                        useCenter = true,
                        topLeft = arcTopLeft,
                        size = arcSize
                    )
                }
            }

            // 48 делений: активные подсвечиваются по мере заполнения шкалы.
            val ticks = 48
            for (i in 0..ticks) {
                val tf = i / ticks.toFloat()
                val ang = Math.toRadians(135.0 + 270.0 * tf)
                val major = i % 4 == 0
                val lit = fraction > 0.03f && tf <= fraction + 0.002f
                val inner = r + 4.5.dp.toPx()
                val outer = r + if (major) 8.5.dp.toPx() else 6.dp.toPx()
                drawLine(
                    color = when {
                        lit && running -> JBCyan.copy(alpha = 0.80f)
                        lit -> JBGreen.copy(alpha = 0.55f)
                        major -> JBBorder.copy(alpha = 0.72f)
                        else -> JBBorder.copy(alpha = 0.30f)
                    },
                    start = Offset(c.x + cos(ang).toFloat() * inner, c.y + sin(ang).toFloat() * inner),
                    end = Offset(c.x + cos(ang).toFloat() * outer, c.y + sin(ang).toFloat() * outer),
                    strokeWidth = if (major) 1.4.dp.toPx() else 1.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // Фоновая дуга шкалы (270°).
            drawArc(
                color = JBBorder.copy(alpha = 0.85f),
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )

            // Заполненная дуга: ореол + неоновый градиент + бегущие искры + пик.
            if (fraction > 0.001f) {
                drawArc(
                    color = JBCyan.copy(alpha = 0.16f),
                    startAngle = 135f,
                    sweepAngle = 270f * fraction,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = stroke * 1.9f, cap = StrokeCap.Round)
                )
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(JBViolet, JBBlue, JBCyan, JBGreen, JBCyan, JBViolet),
                        center = c
                    ),
                    startAngle = 135f,
                    sweepAngle = 270f * fraction,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
                if (running || speedFraction > 0.01f) {
                    val dotCount = 7
                    for (i in 0 until dotCount) {
                        val f = (((shimmer * 1.35f) + i.toFloat() / dotCount) % 1f) * fraction
                        val da = Math.toRadians(135.0 + 270.0 * f)
                        val p = Offset(c.x + cos(da).toFloat() * r, c.y + sin(da).toFloat() * r)
                        val trail = 0.30f + 0.70f * (i.toFloat() / dotCount)
                        drawCircle(color = JBCyan.copy(alpha = 0.22f * trail), radius = 5.5.dp.toPx(), center = p)
                        drawCircle(color = Color.White.copy(alpha = 0.82f * trail), radius = 1.5.dp.toPx(), center = p)
                    }
                }
                val endAng = Math.toRadians(135.0 + 270.0 * fraction)
                val endPos = Offset(c.x + cos(endAng).toFloat() * r, c.y + sin(endAng).toFloat() * r)
                drawCircle(color = JBCyan.copy(alpha = 0.25f), radius = 10.dp.toPx(), center = endPos)
                drawCircle(color = Color.White.copy(alpha = 0.95f), radius = 3.0.dp.toPx(), center = endPos)
            }
            if (peakFraction > 0.02f) {
                val pa = Math.toRadians(135.0 + 270.0 * peakFraction)
                val p1 = Offset(c.x + cos(pa).toFloat() * (r - 6.dp.toPx()), c.y + sin(pa).toFloat() * (r - 6.dp.toPx()))
                val p2 = Offset(c.x + cos(pa).toFloat() * (r + 7.dp.toPx()), c.y + sin(pa).toFloat() * (r + 7.dp.toPx()))
                drawLine(Color.White.copy(alpha = 0.85f), p1, p2, 2.dp.toPx(), StrokeCap.Round)
                drawCircle(color = JBGreen.copy(alpha = 0.30f), radius = 4.5.dp.toPx(), center = p2)
            }

            // Внутренняя дуга отдачи (0–100 Мбит/с).
            val r2 = r - 12.dp.toPx()
            if (r2 > 4.dp.toPx()) {
                val innerTopLeft = Offset(c.x - r2, c.y - r2)
                val innerSize = Size(r2 * 2f, r2 * 2f)
                drawArc(
                    color = JBBorder.copy(alpha = 0.45f),
                    startAngle = 135f,
                    sweepAngle = 270f,
                    useCenter = false,
                    topLeft = innerTopLeft,
                    size = innerSize,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
                val upFrac = ((upMbps ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
                if (upFrac > 0.001f) {
                    drawArc(
                        color = JBGreen.copy(alpha = 0.18f),
                        startAngle = 135f,
                        sweepAngle = 270f * upFrac,
                        useCenter = false,
                        topLeft = innerTopLeft,
                        size = innerSize,
                        style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                    )
                    drawArc(
                        color = JBGreen.copy(alpha = 0.90f),
                        startAngle = 135f,
                        sweepAngle = 270f * upFrac,
                        useCenter = false,
                        topLeft = innerTopLeft,
                        size = innerSize,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    )
                    val ua = Math.toRadians(135.0 + 270.0 * upFrac)
                    val up = Offset(c.x + cos(ua).toFloat() * r2, c.y + sin(ua).toFloat() * r2)
                    drawCircle(color = Color.White.copy(alpha = 0.90f), radius = 2.dp.toPx(), center = up)
                }
            }

            // Мягкое дыхание в центре.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        JBViolet.copy(alpha = 0.22f * pulse),
                        JBCyan.copy(alpha = 0.06f * pulse),
                        Color.Transparent
                    ),
                    center = c,
                    radius = r * 0.85f
                ),
                radius = r * 0.85f,
                center = c
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                centerValue,
                color = JBTextPrimary,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                style = TextStyle(
                    shadow = Shadow(color = JBCyan.copy(alpha = 0.55f), blurRadius = 14f)
                )
            )
            Spacer(Modifier.height(2.dp))
            Text(centerSub, color = JBTextSecondary, fontSize = 10.sp, letterSpacing = 0.6.sp, textAlign = TextAlign.Center)
        }
    }
}

/**
 * Живой профиль скорости (Мбит/с): плавная кривая с заливкой, светящимся
 * остриём и бегущей линией сканера. Пока данных нет — две волны-сканера.
 */
@Composable
private fun SpeedSparkline(
    series: List<Float>,
    downMbps: Double?,
    upMbps: Double?,
    running: Boolean,
    pulse: Float,
    shimmer: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val left = 8.dp.toPx()
        val right = w - 8.dp.toPx()
        val top = 6.dp.toPx()
        val bottom = h - 6.dp.toPx()

        for (i in 1..3) {
            val y = top + (bottom - top) * i / 4f
            drawLine(color = JBBorder.copy(alpha = 0.16f), start = Offset(left, y), end = Offset(right, y), strokeWidth = 1.dp.toPx())
        }
        for (i in 1..5) {
            val x = left + (right - left) * i / 6f
            drawLine(color = JBBorder.copy(alpha = 0.08f), start = Offset(x, top), end = Offset(x, bottom), strokeWidth = 1.dp.toPx())
        }
        val scanX = left + (right - left) * ((shimmer + 0.18f) % 1f)
        drawLine(
            color = JBCyan.copy(alpha = if (running) 0.22f else 0.08f),
            start = Offset(scanX, top),
            end = Offset(scanX, bottom),
            strokeWidth = 1.2.dp.toPx()
        )

        val data = series.takeLast(36)
        if (data.isEmpty()) {
            val midY = (top + bottom) * 0.56f
            for (k in 0..1) {
                val path = Path()
                val steps = 48
                for (i in 0..steps) {
                    val f = i / steps.toFloat()
                    val x = left + (right - left) * f
                    val amp = (bottom - top) * (if (k == 0) 0.22f else 0.14f) *
                        (if (k == 0) 0.65f + 0.35f * pulse else 1f)
                    val y = midY + sin(f * 9.5f + shimmer * 7.2f + k * 2.1f) * amp
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = if (k == 0) JBCyan.copy(alpha = 0.60f) else JBViolet.copy(alpha = 0.32f),
                    style = Stroke(
                        width = if (k == 0) 2.2.dp.toPx() else 1.4.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }
            return@Canvas
        }

        val maxVal = maxOf(data.maxOrNull() ?: 1f, 1f)
        fun yOf(v: Float): Float = bottom - (bottom - top) * ((v / maxVal).coerceIn(0f, 1f))
        val n = data.size
        val pts = List(n) { i ->
            val fx = if (n == 1) 1f else i / (n - 1f)
            Offset(left + (right - left) * fx, yOf(data[i]))
        }
        val line = Path()
        if (n == 1) {
            line.moveTo(pts[0].x - 1f, pts[0].y)
            line.lineTo(pts[0].x + 1f, pts[0].y)
        } else {
            line.moveTo(pts[0].x, pts[0].y)
            val firstMid = Offset((pts[0].x + pts[1].x) / 2f, (pts[0].y + pts[1].y) / 2f)
            line.quadraticBezierTo(pts[0].x, pts[0].y, firstMid.x, firstMid.y)
            for (i in 1 until n - 1) {
                val cur = pts[i]
                val nxt = pts[i + 1]
                val mid = Offset((cur.x + nxt.x) / 2f, (cur.y + nxt.y) / 2f)
                line.quadraticBezierTo(cur.x, cur.y, mid.x, mid.y)
            }
            val last = pts[n - 1]
            line.quadraticBezierTo(last.x, last.y, last.x, last.y)
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(pts.last().x, bottom)
            lineTo(pts.first().x, bottom)
            close()
        }
        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                colors = listOf(JBCyan.copy(alpha = 0.28f), JBBlue.copy(alpha = 0.10f), Color.Transparent),
                startY = top,
                endY = bottom
            )
        )
        drawPath(
            path = line,
            color = JBCyan.copy(alpha = 0.18f),
            style = Stroke(width = 7.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawPath(
            path = line,
            brush = Brush.horizontalGradient(
                colors = listOf(JBViolet, JBCyan, JBGreen, Color.White.copy(alpha = 0.92f)),
                startX = left,
                endX = right
            ),
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        for (i in 0 until n step 3) {
            drawCircle(color = JBCyan.copy(alpha = 0.55f), radius = 1.4.dp.toPx(), center = pts[i])
        }
        val head = pts.last()
        drawCircle(color = JBCyan.copy(alpha = 0.25f * (0.7f + 0.3f * pulse)), radius = 7.5.dp.toPx(), center = head)
        drawCircle(color = Color.White.copy(alpha = 0.95f), radius = 2.4.dp.toPx(), center = head)
    }
}

/**
 * Конвейер проверки: 4 узла (Туннель → Пинг → Загрузка → Отдача) на линии
 * с бегущим импульсом. Пройденные — зелёные, активный — пульсирующий cyan.
 */
@Composable
private fun StageTracker(
    stages: List<StageItem>,
    running: Boolean,
    pulse: Float,
    shimmer: Float,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxWidth().height(34.dp)) {
            if (stages.isEmpty()) return@Canvas
            val w = size.width
            val y = size.height * 0.5f
            val step = w / stages.size
            val centers = stages.indices.map { step * (it + 0.5f) }
            val activeIdx = stages.indexOfFirst { it.state == StageState.ACTIVE }
            for (i in 0 until stages.size - 1) {
                val x1 = centers[i]
                val x2 = centers[i + 1]
                val done = stages[i].state == StageState.DONE
                val activeSeg = activeIdx == i ||
                    (activeIdx == -1 && stages[i].state == StageState.DONE && stages[i + 1].state == StageState.DONE)
                drawLine(
                    color = if (done) JBCyan.copy(alpha = 0.65f) else JBBorder.copy(alpha = 0.65f),
                    start = Offset(x1, y),
                    end = Offset(x2, y),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
                if (activeSeg && running) {
                    val f = (shimmer * 1.6f + i * 0.33f) % 1f
                    val px = x1 + (x2 - x1) * f
                    drawLine(
                        color = JBCyan.copy(alpha = 0.35f),
                        start = Offset(x1, y),
                        end = Offset(px, y),
                        strokeWidth = 2.4.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawCircle(color = JBCyan.copy(alpha = 0.30f), radius = 5.2.dp.toPx(), center = Offset(px, y))
                    drawCircle(color = Color.White.copy(alpha = 0.95f), radius = 2.1.dp.toPx(), center = Offset(px, y))
                }
            }
            stages.forEachIndexed { i, st ->
                val color = when (st.state) {
                    StageState.DONE -> JBGreen
                    StageState.ACTIVE -> JBCyan
                    StageState.FAIL -> JBRed
                    StageState.PENDING -> JBBorder
                }
                val center = Offset(centers[i], y)
                val rad = 9.dp.toPx()
                if (st.state == StageState.ACTIVE) {
                    drawCircle(
                        color = color.copy(alpha = 0.16f + 0.10f * pulse),
                        radius = rad + 4.dp.toPx() * pulse,
                        center = center
                    )
                    drawCircle(color = color.copy(alpha = 0.35f), radius = rad + 2.dp.toPx(), center = center)
                }
                drawCircle(color = Color(0xFF0B1324), radius = rad, center = center)
                drawCircle(color = color, radius = rad, center = center, style = Stroke(width = 2.dp.toPx()))
                when (st.state) {
                    StageState.DONE -> {
                        drawCircle(color = color.copy(alpha = 0.25f), radius = 4.5.dp.toPx(), center = center)
                        drawCircle(color = Color.White.copy(alpha = 0.92f), radius = 2.dp.toPx(), center = center)
                    }
                    StageState.ACTIVE -> {
                        drawCircle(color = Color.White.copy(alpha = 0.92f), radius = 3.dp.toPx(), center = center)
                    }
                    StageState.FAIL -> {
                        drawCircle(color = JBRed, radius = 2.6.dp.toPx(), center = center)
                    }
                    StageState.PENDING -> {
                        drawCircle(color = JBBorder.copy(alpha = 0.85f), radius = 1.8.dp.toPx(), center = center)
                    }
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            stages.forEach { st ->
                val color = when (st.state) {
                    StageState.DONE -> JBGreen
                    StageState.ACTIVE -> JBCyan
                    StageState.FAIL -> JBRed
                    StageState.PENDING -> JBTextSecondary
                }
                Text(
                    text = st.label,
                    color = color,
                    fontSize = 10.sp,
                    fontWeight = if (st.state == StageState.ACTIVE) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/**
 * «Пинг и потери»: плавная неоновая волна вместо столбиков.
 *
 * Точки замеров соединены сглаженной кривой с мягким свечением и светящимися
 * узлами; пунктир показывает средний уровень. Пока замер идёт (данных ещё нет),
 * по полю бежит спокойная волна-сканер. При потерях 100% — ровная красная линия.
 */
@Composable
private fun PingWave(
    ping: SpeedTest.PingStats?,
    pulse: Float,
    shimmer: Float,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val samples = ping?.samples.orEmpty()

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val padX = 10.dp.toPx()
        val padY = 8.dp.toPx()
        val left = padX
        val right = w - padX
        val top = padY
        val bottom = h - padY

        // Лёгкая подложка-сетка: две горизонтальные линии.
        drawLine(
            color = JBBorder.copy(alpha = 0.28f),
            start = Offset(left, bottom),
            end = Offset(right, bottom),
            strokeWidth = 1.dp.toPx()
        )
        drawLine(
            color = JBBorder.copy(alpha = 0.16f),
            start = Offset(left, top + (bottom - top) * 0.5f),
            end = Offset(right, top + (bottom - top) * 0.5f),
            strokeWidth = 1.dp.toPx()
        )

        if (ping == null) {
            // Идёт замер / ещё не мерили: две плавные волны-сканера.
            fun placeholderPath(phaseShift: Double, ampMul: Float, ampScale: Float): Path {
                val path = Path()
                val steps = 44
                val midY = (top + bottom) * 0.52f
                val amp = (bottom - top) * 0.24f * ampMul
                for (i in 0..steps) {
                    val f = i / steps.toFloat()
                    val x = left + (right - left) * f
                    val ph = f * 2.9f + shimmer * 2f * Math.PI.toFloat() + phaseShift.toFloat()
                    val y = midY + sin(ph) * amp * ampScale
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                return path
            }
            val wave1 = placeholderPath(0.0, 1f, 0.55f + 0.45f * pulse)
            val wave2 = placeholderPath(2.1, 0.62f, 0.75f)
            drawPath(
                path = wave2,
                color = JBViolet.copy(alpha = 0.28f),
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawPath(
                path = wave1,
                color = JBCyan.copy(alpha = 0.20f),
                style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawPath(
                path = wave1,
                brush = Brush.linearGradient(
                    colors = listOf(JBCyan.copy(alpha = 0.75f), JBViolet.copy(alpha = 0.75f)),
                    start = Offset(left, 0f),
                    end = Offset(right, 0f)
                ),
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            // Бегущая искра по волне.
            val sf = ((shimmer * 1.25f) % 1f)
            val sx = left + (right - left) * sf
            val sph = sf * 2.9f + shimmer * 2f * Math.PI.toFloat()
            val sy = (top + bottom) * 0.52f + sin(sph) * (bottom - top) * 0.24f * (0.55f + 0.45f * pulse)
            drawCircle(color = JBCyan.copy(alpha = 0.22f), radius = 8.dp.toPx(), center = Offset(sx, sy))
            drawCircle(color = Color.White.copy(alpha = 0.9f), radius = 2.6.dp.toPx(), center = Offset(sx, sy))
            return@Canvas
        }

        if (samples.isEmpty()) {
            // Ответов нет вообще (100% потерь): ровная красная линия.
            val y = (top + bottom) * 0.52f
            drawLine(
                color = JBRed.copy(alpha = 0.7f),
                start = Offset(left, y),
                end = Offset(right, y),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
            return@Canvas
        }

        val scaleMax = (samples.maxOrNull()?.toFloat() ?: 1f).coerceAtLeast(1f) * 1.18f
        fun yOf(v: Float): Float {
            val f = (v / scaleMax).coerceIn(0f, 1f)
            return bottom - (bottom - top) * f
        }

        // Точки равномерно по ширине (1..6 замеров).
        val n = samples.size
        val pts = List(n) { i ->
            val fx = if (n == 1) 0.5f else i / (n - 1f)
            Offset(left + (right - left) * fx, yOf(samples[i].toFloat()))
        }

        // Пунктир среднего уровня.
        val avgY = yOf(ping.avg.toFloat())
        var dashX = left
        val dash = 7.dp.toPx()
        val gap = 6.dp.toPx()
        while (dashX < right) {
            drawLine(
                color = JBTextSecondary.copy(alpha = 0.32f),
                start = Offset(dashX, avgY),
                end = Offset((dashX + dash).coerceAtMost(right), avgY),
                strokeWidth = 1.dp.toPx()
            )
            dashX += dash + gap
        }

        // Сглаженная кривая через середины отрезков (квадратичные Безье).
        val line = Path()
        if (n == 1) {
            line.moveTo(pts[0].x - 1f, pts[0].y)
            line.lineTo(pts[0].x + 1f, pts[0].y)
        } else {
            line.moveTo(pts[0].x, pts[0].y)
            val firstMid = Offset((pts[0].x + pts[1].x) / 2f, (pts[0].y + pts[1].y) / 2f)
            line.quadraticBezierTo(pts[0].x, pts[0].y, firstMid.x, firstMid.y)
            for (i in 1 until n - 1) {
                val cur = pts[i]
                val nxt = pts[i + 1]
                val mid = Offset((cur.x + nxt.x) / 2f, (cur.y + nxt.y) / 2f)
                line.quadraticBezierTo(cur.x, cur.y, mid.x, mid.y)
            }
            val last = pts[n - 1]
            line.quadraticBezierTo(last.x, last.y, last.x, last.y)
        }

        // Мягкая заливка под кривой.
        val fill = Path().apply {
            addPath(line)
            lineTo(pts.last().x, h)
            lineTo(pts.first().x, h)
            close()
        }
        drawPath(
            path = fill,
            brush = Brush.verticalGradient(
                colors = listOf(accent.copy(alpha = 0.22f), accent.copy(alpha = 0.02f), Color.Transparent),
                startY = top,
                endY = h
            )
        )
        // Свечение + основная линия.
        drawPath(
            path = line,
            color = accent.copy(alpha = 0.20f),
            style = Stroke(width = 7.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawPath(
            path = line,
            brush = Brush.linearGradient(
                colors = listOf(JBCyan, accent, Color.White.copy(alpha = 0.9f)),
                start = Offset(left, 0f),
                end = Offset(right, 0f)
            ),
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // Светящиеся узлы замеров.
        for (i in 0 until n) {
            val p = pts[i]
            val c = pingColor(samples[i])
            drawCircle(color = c.copy(alpha = 0.22f), radius = 8.dp.toPx(), center = p)
            drawCircle(color = Color(0xFF0B1324), radius = 4.2.dp.toPx(), center = p)
            drawCircle(color = c, radius = 2.8.dp.toPx(), center = p)
            drawCircle(color = Color.White.copy(alpha = 0.85f), radius = 1.2.dp.toPx(), center = p)
        }
    }
}

@Composable
private fun LabPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF0B1324))
            .border(1.dp, JBBorder.copy(alpha = 0.75f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
        content = content
    )
}

@Composable
private fun MetricBadge(
    label: String,
    value: String,
    unit: String,
    color: Color,
    hint: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x14101829))
            .border(1.dp, JBBorder.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(label, color = JBTextSecondary, fontSize = 10.sp, letterSpacing = 0.6.sp)
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, color = color, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            if (unit.isNotBlank() && value != "—") {
                Spacer(Modifier.width(4.dp))
                Text(
                    unit,
                    color = JBTextSecondary,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }
        }
        Spacer(Modifier.height(1.dp))
        Text(hint, color = JBTextSecondary, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
private fun PulsingDot(color: Color, pulse: Float) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color = color.copy(alpha = 0.16f * pulse), radius = size.minDimension / 2f, center = c)
        drawCircle(color = color.copy(alpha = 0.38f * pulse), radius = size.minDimension / 3.4f, center = c)
        drawCircle(color = color, radius = size.minDimension / 5.6f, center = c)
    }
}

@Composable
private fun StatusPill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    }
}

@Composable
private fun MiniInfoChip(label: String, value: String) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0x14101829))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = JBTextSecondary, fontSize = 10.sp)
        Spacer(Modifier.width(6.dp))
        Text(value, color = JBTextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SmallActionChip(
    text: String,
    enabled: Boolean,
    color: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (enabled) color.copy(alpha = 0.16f) else JBBorder.copy(alpha = 0.35f))
            .border(
                1.dp,
                if (enabled) color.copy(alpha = 0.48f) else JBBorder.copy(alpha = 0.45f),
                RoundedCornerShape(50)
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (enabled) color else JBTextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun QuickAction(
    text: String,
    enabled: Boolean,
    active: Boolean,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tint = when {
        active -> color
        enabled -> JBTextPrimary
        else -> JBTextSecondary
    }
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(if (active) color.copy(alpha = 0.18f) else Color(0x14101829))
            .border(
                1.dp,
                if (active) color.copy(alpha = 0.55f) else JBBorder.copy(alpha = 0.7f),
                RoundedCornerShape(13.dp)
            )
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = tint, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun PrimaryActionButton(
    text: String,
    enabled: Boolean,
    shimmer: Float,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (enabled) {
                    Brush.linearGradient(
                        colors = listOf(JBViolet, JBBlue, JBCyan),
                        start = Offset.Zero,
                        end = Offset(1200f * (0.75f + 0.25f * shimmer), 0f)
                    )
                } else {
                    Brush.linearGradient(listOf(JBBorder, JBBorder))
                }
            )
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (enabled) Color.White else JBTextSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.4.sp
        )
    }
}

@Composable
private fun LabProgressBar(
    fraction: Float,
    shimmer: Float,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(JBBorder)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(6.dp)
                .clip(RoundedCornerShape(50))
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            JBViolet,
                            JBCyan,
                            Color.White.copy(alpha = 0.65f + 0.35f * shimmer),
                            JBCyan
                        )
                    )
                )
        )
    }
}
