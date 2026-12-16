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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
 * «Тест соединения»: единый визуальный дашборд вместо четырёх разрозненных карточек.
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
fun SpeedTestScreen(vm: AppViewModel, onBack: () -> Unit) {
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Назад",
                color = JBViolet,
                fontSize = 14.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onBack() }
                    .padding(vertical = 6.dp, horizontal = 4.dp)
            )
            Spacer(Modifier.weight(1f))
            Text(
                "Тест соединения",
                color = JBTextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(16.dp))

        SectionTitle("Проверка соединения")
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

            /* ---------- Ход выполнения ---------- */
            if (speed.running || speed.checking) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = JBCyan,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    val progressText = if (speed.running && speed.progress >= 0f) {
                        " · ${(speed.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
                    } else ""
                    Text(
                        (if (speed.checking) "Проверяю выход через узел…" else speed.phase.ifBlank { "Измеряю…" }) + progressText,
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                if (speed.running && speed.progress >= 0f) {
                    Spacer(Modifier.height(8.dp))
                    LabProgressBar(
                        fraction = speed.progress.coerceIn(0f, 1f),
                        shimmer = shimmer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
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

@Composable
private fun SpeedGauge(
    running: Boolean,
    phase: String,
    progress: Float,
    downMbps: Double?,
    upMbps: Double?,
    pulse: Float,
    shimmer: Float,
    modifier: Modifier = Modifier
) {
    val target = when {
        running && progress >= 0f -> progress.coerceIn(0f, 1f)
        downMbps != null && downMbps > 0 -> (downMbps / 100.0).toFloat().coerceIn(0.07f, 1f)
        else -> 0.025f
    }
    val fraction by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(650),
        label = "gaugeFraction"
    )
    val centerValue = when {
        downMbps != null && downMbps > 0 -> String.format(Locale.US, "%.1f", downMbps)
        running && progress >= 0f -> "${(progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
        running -> "…"
        else -> "—"
    }
    val centerSub = when {
        downMbps != null && downMbps > 0 -> "Мбит/с ↓"
        running -> phase.ifBlank { "замер" }
        else -> "скорость ↓"
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val stroke = 11.dp.toPx()
            val w = size.width
            val h = size.height
            val c = Offset(w / 2f, h / 2f)
            val r = (minOf(w, h) / 2f - 14.dp.toPx()).coerceAtLeast(8.dp.toPx())
            val arcTopLeft = Offset(c.x - r, c.y - r)
            val arcSize = Size(r * 2f, r * 2f)

            // Деления по внешнему радиусу.
            for (i in 0..24) {
                val ang = Math.toRadians(135.0 + 270.0 * i / 24.0)
                val c0 = cos(ang).toFloat()
                val s0 = sin(ang).toFloat()
                val inner = r + 5.dp.toPx()
                val outer = r + if (i % 2 == 0) 9.dp.toPx() else 7.dp.toPx()
                drawLine(
                    color = JBBorder.copy(alpha = if (i % 2 == 0) 0.65f else 0.32f),
                    start = Offset(c.x + c0 * inner, c.y + s0 * inner),
                    end = Offset(c.x + c0 * outer, c.y + s0 * outer),
                    strokeWidth = 1.2.dp.toPx(),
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

            // Заполненная дуга с неоновым градиентом.
            if (fraction > 0.001f) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(JBViolet, JBBlue, JBCyan, JBGreen, JBViolet),
                        center = c
                    ),
                    startAngle = 135f,
                    sweepAngle = 270f * fraction,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
                val endAng = Math.toRadians(135.0 + 270.0 * fraction)
                val endPos = Offset(
                    c.x + cos(endAng).toFloat() * r,
                    c.y + sin(endAng).toFloat() * r
                )
                drawCircle(color = JBCyan.copy(alpha = 0.22f), radius = 10.dp.toPx(), center = endPos)
                drawCircle(color = Color.White.copy(alpha = 0.92f), radius = 3.2.dp.toPx(), center = endPos)
            }

            // Тонкая внутренняя дуга отдачи (0–100 Мбит/с).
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
                        color = JBGreen.copy(alpha = 0.88f),
                        startAngle = 135f,
                        sweepAngle = 270f * upFrac,
                        useCenter = false,
                        topLeft = innerTopLeft,
                        size = innerSize,
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    )
                }
            }

            // Мягкое дыхание в центре.
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(JBViolet.copy(alpha = 0.22f * pulse), Color.Transparent),
                    center = c,
                    radius = r * 0.82f
                ),
                radius = r * 0.82f,
                center = c
            )

            // Бегущий блик по шкале (лёгкая энергия, не мешает чтению цифр).
            val sparkAng = Math.toRadians(135.0 + 270.0 * (((shimmer + 0.35f) % 1f)))
            val sparkPos = Offset(
                c.x + cos(sparkAng).toFloat() * (r - stroke * 1.5f),
                c.y + sin(sparkAng).toFloat() * (r - stroke * 1.5f)
            )
            drawCircle(color = JBBorder.copy(alpha = 0.35f), radius = 1.6.dp.toPx(), center = sparkPos)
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
            Text(centerSub, color = JBTextSecondary, fontSize = 10.sp, letterSpacing = 0.6.sp)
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
