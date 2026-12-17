package com.jbvpn.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.ui.theme.JBBlue
import com.jbvpn.app.ui.theme.JBCyan
import com.jbvpn.app.ui.theme.JBPink
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Параметры энергетической орбиты вокруг Земли и щита.
 * rx/ry — полуоси эллипса в координатах 1024×1024, tilt — наклон траектории,
 * dir — направление движения искры (+1 / -1), speed — скорость обхода.
 */
private data class OrbitSpec(
    val rx: Float,
    val ry: Float,
    val tilt: Float,
    val color: Color,
    val glow: Color,
    val speed: Float,
    val phase: Float,
    val dir: Float,
    val width: Float,
    /** Сколько полных оборотов вокруг шара делает сама орбита за цикл (может быть <0 — в обратную сторону). */
    val drift: Float
)

private val SHIELD_ORBITS = listOf(
    OrbitSpec(452f, 166f, -22f, JBCyan, Color.White, 0.86f, 0.06f, 1f, 4.6f, 1f),
    OrbitSpec(444f, 150f, 31f, Color(0xFFE9F6FF), JBCyan, 0.68f, 0.56f, -1f, 4.2f, -1f),
    OrbitSpec(460f, 132f, -52f, Color(0xFFFF8A5C), JBPink, 0.78f, 0.80f, 1f, 4.4f, 2f),
    OrbitSpec(430f, 176f, 57f, JBViolet, JBCyan, 0.60f, 0.34f, -1f, 3.8f, -2f),
    OrbitSpec(468f, 142f, 8f, Color(0xFF7FE7FF), JBBlue, 0.94f, 0.92f, 1f, 3.2f, 1f)
)

/**
 * Главная кнопка приложения — неоновый щит JB (как в предыдущей версии) перед
 * каркасным земным шаром: тёмный океан, параллели и вращающиеся меридианы,
 * световая волна-сканер и неоновая обводка. Вокруг Земли и щита по разным
 * наклонным траекториям летят энергетические искры с вспышками: часть орбит
 * проходит за шаром, часть — перед ним. Яркость и скорость зависят от VPN.
 * Когда VPN выключен (и нет подключения), вся анимация полностью замирает.
 */
@Composable
fun ShieldConnectButton(
    connected: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shieldSize: Dp = 280.dp,
    /**
     * false — подключаться нельзя (нет активного тарифа или не импортирован .ovpn):
     * щит гаснет, нажатие не уходит в движок. Подпись и причина — на экране.
     */
    enabled: Boolean = true,
    /**
     * Идёт подключение. Такой щит ОСТАЁТСЯ нажимаемым и работает как «Отмена».
     */
    connecting: Boolean = false
) {
    // Анимация идёт только при включённом VPN (или во время подключения).
    // При отключении кадр замирает на текущем положении — никаких скачков.
    val running = connected || connecting
    var phase by remember { mutableFloatStateOf(0f) }
    var spin by remember { mutableFloatStateOf(0f) }
    var pulse by remember { mutableFloatStateOf(0.82f) }
    // Медленный оборот самих орбит вокруг шара: у каждой свой наклон, направление и число оборотов.
    var orbitAngle by remember { mutableFloatStateOf(0f) }
    var pulseT by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0f, 0.1f)
            last = now
            phase = (phase + dt / 2.4f) % 1f
            spin = (spin + dt / 9f) % 1f
            orbitAngle = (orbitAngle + dt / 18f) % 1f
            pulseT = (pulseT + dt / 3.2f) % 1f
            pulse = 0.82f + 0.18f * (1f - abs(pulseT * 2f - 1f))
        }
    }

    // Геометрия Земли в координатах 1024×1024 — как в предыдущем варианте (каркасный шар).
    val globeR = 318f

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Box(
            modifier = Modifier
                .size(shieldSize)
                .clickable(enabled = enabled && (!busy || connecting)) { onClick() },
            contentAlignment = Alignment.Center
        ) {
            val shield = remember { PathParser().parsePathString(ShieldArt.SHIELD_PATH_1024).toPath() }
            val jb = remember { PathParser().parsePathString(ShieldArt.JB_PATH_1024).toPath() }
            val measure = remember(shield) { PathMeasure().apply { setPath(shield, false) } }

            Canvas(modifier = Modifier.size(shieldSize)) {
                val k = size.width / 1024f
                val cx = 512f
                val cy = 512f
                val len = measure.length
                val center = Offset(cx, cy)
                val activity = (when {
                    connected -> 1f
                    connecting -> 0.92f
                    enabled -> 0.66f
                    else -> 0.42f
                }) * (if (enabled || connecting) 1f else 0.55f)
                val beams = when {
                    connected -> 1f
                    connecting -> 0.85f
                    else -> 0.5f
                }

                val rim = Brush.linearGradient(
                    colors = listOf(JBCyan, JBBlue, JBViolet),
                    start = Offset(0f, 0f),
                    end = Offset(1024f, 1024f)
                )
                val jbBrush = Brush.linearGradient(
                    colors = listOf(Color(0xFF45D6F5), Color(0xFF6FA8FF), Color(0xFFA78BFA)),
                    start = Offset(300f, 330f),
                    end = Offset(740f, 640f)
                )
                val globeClip = Path().apply {
                    addOval(Rect(cx - globeR, cy - globeR, cx + globeR, cy + globeR))
                }
                val twoPi = 2.0 * Math.PI

                // Текущий наклон орбиты: базовая траектория + собственное вращение (drift — целое,
                // поэтому в конце 18-секундного цикла картинка бесшовно повторяется).
                fun tiltOf(o: OrbitSpec): Float = o.tilt + orbitAngle * 360f * o.drift

                // Точка на орбите + признак «перед Землёй» (нижняя половина эллипса НА ЭКРАНЕ).
                fun orbitPoint(o: OrbitSpec, t: Float): Pair<Offset, Boolean> {
                    val lx = o.rx * cos(t.toDouble())
                    val ly = o.ry * sin(t.toDouble())
                    val rad = Math.toRadians(tiltOf(o).toDouble())
                    val ct = cos(rad)
                    val st = sin(rad)
                    val dx = (lx * ct - ly * st).toFloat()
                    val dy = (lx * st + ly * ct).toFloat()
                    val wx = cx + dx
                    val wy = cy + dy
                    // Передняя дуга — та, что ниже центра шара на экране; так орбиты
                    // остаются пространственно корректными при любом угле поворота.
                    return Offset(wx, wy) to (dy >= 0f)
                }

                // Вспышка-звезда (как на референсе) в точке орбиты.
                fun drawFlare(p: Offset, o: OrbitSpec, strength: Float, radius: Float) {
                    if (strength <= 0.04f) return
                    val s = strength.coerceIn(0f, 1f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.88f * s),
                                o.glow.copy(alpha = 0.48f * s),
                                Color.Transparent
                            ),
                            center = p,
                            radius = radius
                        ),
                        radius = radius,
                        center = p
                    )
                    drawCircle(color = Color.White.copy(alpha = 0.96f * s), radius = radius * 0.17f, center = p)
                    val ray = radius * 0.58f
                    drawLine(
                        color = Color.White.copy(alpha = 0.58f * s),
                        start = Offset(p.x - ray, p.y), end = Offset(p.x + ray, p.y),
                        strokeWidth = 1.7f, cap = StrokeCap.Round
                    )
                    drawLine(
                        color = Color.White.copy(alpha = 0.58f * s),
                        start = Offset(p.x, p.y - ray), end = Offset(p.x, p.y + ray),
                        strokeWidth = 1.7f, cap = StrokeCap.Round
                    )
                }

                fun drawOrbitBase(o: OrbitSpec) {
                    withTransform({ rotate(degrees = tiltOf(o), pivot = center) }) {
                        // Весь эллипс — тонкая орбита (задняя часть скрывается шаром).
                        drawOval(
                            color = o.color.copy(alpha = (0.17f + 0.16f * activity) * pulse),
                            topLeft = Offset(cx - o.rx, cy - o.ry),
                            size = Size(o.rx * 2f, o.ry * 2f),
                            style = Stroke(width = o.width * 0.70f)
                        )
                    }
                }

                fun drawOrbitFront(o: OrbitSpec) {
                    // Передняя (нижняя на экране) половина орбиты — строим по тем же
                    // точкам orbitPoint, что и искры, поэтому дуга и вспышки всегда совпадают
                    // при любом угле вращения орбиты.
                    val frontPath = Path()
                    val steps = 72
                    var drawing = false
                    for (i in 0..steps) {
                        val t = i.toFloat() / steps * (2f * Math.PI.toFloat())
                        val (p, front) = orbitPoint(o, t)
                        if (front) {
                            if (drawing) frontPath.lineTo(p.x, p.y) else frontPath.moveTo(p.x, p.y)
                            drawing = true
                        } else {
                            drawing = false
                        }
                    }
                    // Мягкий неоновый ореол под передней дугой — глубина и объём.
                    drawPath(
                        path = frontPath,
                        color = o.color.copy(alpha = (0.13f * activity + 0.03f).coerceIn(0f, 0.5f)),
                        style = Stroke(width = o.width * 1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    drawPath(
                        path = frontPath,
                        color = o.color.copy(alpha = (0.42f * activity + 0.12f).coerceIn(0f, 0.95f)),
                        style = Stroke(width = o.width * 0.96f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                    // Две статичные звёздочки на передней дуге (мерцают).
                    for (i in 0 until 2) {
                        val t = (o.phase * twoPi + i * 2.37 + o.tilt.toDouble() * 0.02).toFloat()
                        val (p, front) = orbitPoint(o, t)
                        if (front) {
                            val tw = (0.55f + 0.45f * sin(spin * twoPi + i * 1.9).toFloat()).coerceIn(0.25f, 1f)
                            drawFlare(p, o, strength = 0.50f * activity * tw, radius = 20f)
                        }
                    }
                }

                fun drawComet(o: OrbitSpec) {
                    val raw = o.phase * twoPi + spin.toDouble() * o.speed * o.dir * twoPi
                    val headT = (((raw % twoPi) + twoPi) % twoPi)
                    val trail = 0.66
                    val steps = 16
                    var prevP: Offset? = null
                    var prevFront = false
                    for (i in 0..steps) {
                        val t = headT - trail * i / steps
                        val (p, front) = orbitPoint(o, t.toFloat())
                        if (i > 0 && prevP != null && front && prevFront) {
                            val f = 1f - i.toFloat() / steps
                            val alpha = (f * f * 0.95f * activity).coerceIn(0f, 1f)
                            drawLine(
                                color = o.color.copy(alpha = alpha),
                                start = prevP,
                                end = p,
                                strokeWidth = (o.width * (0.35f + 0.65f * f)),
                                cap = StrokeCap.Round
                            )
                        }
                        prevP = p
                        prevFront = front
                    }
                    val (headP, headFront) = orbitPoint(o, (headT % twoPi).toFloat())
                    if (headFront) {
                        drawFlare(headP, o, strength = 0.95f * activity, radius = 30f)
                    }
                }

                withTransform({ scale(k, k, pivot = Offset.Zero) }) {
                    /* 0) Атмосферное свечение вокруг Земли и орбит. */
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                JBViolet.copy(alpha = 0.16f * activity * pulse),
                                JBCyan.copy(alpha = 0.13f * activity * pulse),
                                Color.Transparent
                            ),
                            center = center,
                            radius = 500f
                        ),
                        radius = 500f,
                        center = center
                    )

                    /* 1) Задние части орбит (за Землёй). */
                    SHIELD_ORBITS.forEach { drawOrbitBase(it) }

                    /* 2) Земной шар — прежний каркасный вариант: океан, параллели и вращающиеся меридианы. */
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFF1B4B9C).copy(alpha = 0.92f),
                                Color(0xFF0B2150),
                                Color(0xFF050B1E),
                                Color(0xFF03050E)
                            ),
                            center = Offset(cx - 100f, cy - 115f),
                            radius = globeR * 1.55f
                        ),
                        radius = globeR,
                        center = center
                    )
                    clipPath(globeClip) {
                        // Параллели (горизонтальные эллипсы).
                        val lats = listOf(-0.62f, -0.34f, 0f, 0.34f, 0.62f)
                        for (lf in lats) {
                            val y = cy + lf * globeR
                            val halfW = sqrt((globeR * globeR - (lf * globeR) * (lf * globeR)).coerceAtLeast(0f).toDouble()).toFloat() * 0.99f
                            if (halfW > 12f) {
                                val h = halfW * 0.20f
                                drawOval(
                                    color = JBCyan.copy(
                                        alpha = (0.13f + 0.12f * activity) * (if (lf == 0f) 1.35f else 1f)
                                    ),
                                    topLeft = Offset(cx - halfW, y - h / 2f),
                                    size = Size(halfW * 2f, h),
                                    style = Stroke(width = if (lf == 0f) 3.4f else 2.2f)
                                )
                            }
                        }
                        // Меридианы: при движении spin шар «вращается».
                        for (i in 0 until 6) {
                            val lon = i * Math.PI / 6.0 + spin * 2.0 * Math.PI
                            val halfW = globeR * abs(sin(lon)).toFloat()
                            val edgeBoost = (0.45f + 0.55f * abs(cos(lon)).toFloat())
                            drawOval(
                                color = JBCyan.copy(alpha = (0.10f + 0.13f * activity) * edgeBoost),
                                topLeft = Offset(cx - halfW, cy - globeR),
                                size = Size(halfW * 2f, globeR * 2f),
                                style = Stroke(width = 2.2f)
                            )
                        }
                        // Мягкий блик сверху слева и тень снизу.
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color.White.copy(alpha = 0.14f), Color.Transparent),
                                center = Offset(cx - 120f, cy - 140f),
                                radius = 270f
                            ),
                            radius = 270f,
                            center = Offset(cx - 120f, cy - 140f)
                        )
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)),
                                startY = cy + 40f,
                                endY = cy + globeR
                            ),
                            topLeft = Offset(cx - globeR, cy - globeR),
                            size = Size(globeR * 2f, globeR * 2f)
                        )
                        // Медленная световая волна-сканер по диску.
                        val scanX = cx - globeR + (spin * 2f % 1f) * globeR * 2f
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    JBCyan.copy(alpha = 0.08f * activity),
                                    Color.Transparent
                                ),
                                startX = scanX - 70f,
                                endX = scanX + 70f
                            ),
                            topLeft = Offset(cx - globeR, cy - globeR),
                            size = Size(globeR * 2f, globeR * 2f)
                        )
                        // Вращающаяся радарная развёртка по диску (только при активном VPN).
                        if (running) {
                            withTransform({ rotate(degrees = (orbitAngle * 720f) % 360f - 90f, pivot = center) }) {
                                drawArc(
                                    brush = Brush.sweepGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            JBCyan.copy(alpha = 0.16f * activity),
                                            JBCyan.copy(alpha = 0.03f * activity),
                                            Color.Transparent
                                        ),
                                        center = center
                                    ),
                                    startAngle = 0f,
                                    sweepAngle = 58f,
                                    useCenter = true,
                                    topLeft = Offset(cx - globeR, cy - globeR),
                                    size = Size(globeR * 2f, globeR * 2f)
                                )
                            }
                            // Тонкая световая дуга-лимб по верхней кромке.
                            val arcA = (orbitAngle * 360f) % 360f
                            drawArc(
                                color = JBCyan.copy(alpha = 0.30f * activity),
                                startAngle = arcA,
                                sweepAngle = 52f,
                                useCenter = false,
                                topLeft = Offset(cx - globeR + 26f, cy - globeR + 26f),
                                size = Size((globeR - 26f) * 2f, (globeR - 26f) * 2f),
                                style = Stroke(width = 2.4f, cap = StrokeCap.Round)
                            )
                        }
                    }
                    // Неоновая атмосфера-обводка Земли.
                    drawCircle(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                JBCyan.copy(alpha = 0.72f * activity + 0.08f),
                                JBBlue.copy(alpha = 0.45f * activity + 0.06f),
                                JBViolet.copy(alpha = 0.60f * activity + 0.06f)
                            ),
                            start = Offset(cx - globeR, cy - globeR),
                            end = Offset(cx + globeR, cy + globeR)
                        ),
                        radius = globeR,
                        center = center,
                        style = Stroke(width = 5f)
                    )

                    // Расходящиеся импульс-кольца от щита/Земли при активном VPN.
                    if (running) {
                        val ring1 = phase
                        val ring2 = (phase + 0.5f) % 1f
                        drawCircle(
                            color = JBCyan.copy(alpha = (1f - ring1) * 0.20f * activity),
                            radius = globeR + 24f + ring1 * 120f,
                            center = center,
                            style = Stroke(width = 3.2f)
                        )
                        drawCircle(
                            color = JBViolet.copy(alpha = (1f - ring2) * 0.16f * activity),
                            radius = globeR + 24f + ring2 * 120f,
                            center = center,
                            style = Stroke(width = 2.4f)
                        )
                    }

                    /* 3) Передние дуги орбит и летящие по ним энергетические искры. */
                    SHIELD_ORBITS.forEach {
                        drawOrbitFront(it)
                        drawComet(it)
                    }

                    /* 4) Щит JB перед Землёй — оставляем таким же, как в тестовой сборке. */
                    withTransform({ scale(0.54f, 0.54f, pivot = Offset(512f, 512f)) }) {
                        val glow = (when {
                            connected -> 0.66f
                            connecting -> 0.52f
                            else -> 0.24f
                        }) * pulse * (if (enabled || connecting) 1f else 0.45f)
                        drawPath(
                            path = shield,
                            color = JBViolet.copy(alpha = 0.07f * glow),
                            style = Stroke(width = 120f, cap = StrokeCap.Round)
                        )
                        drawPath(
                            path = shield,
                            color = JBCyan.copy(alpha = 0.10f * glow),
                            style = Stroke(width = 86f, cap = StrokeCap.Round)
                        )
                        drawPath(
                            path = shield,
                            color = JBViolet.copy(alpha = 0.15f * glow),
                            style = Stroke(width = 52f, cap = StrokeCap.Round)
                        )
                        drawPath(
                            path = shield,
                            color = JBCyan.copy(alpha = 0.22f * glow),
                            style = Stroke(width = 24f, cap = StrokeCap.Round)
                        )

                        drawPath(
                            path = shield,
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color(0xFF121A46),
                                    Color(0xFF0A1030),
                                    Color(0xFF040818)
                                ),
                                startY = 56f,
                                endY = 988f
                            )
                        )
                        drawPath(
                            path = shield,
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.06f),
                                    Color.Transparent
                                ),
                                startY = 56f,
                                endY = 563f
                            )
                        )
                        clipPath(shield) {
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)),
                                    startY = 470f,
                                    endY = 990f
                                )
                            )
                            drawOval(
                                brush = Brush.radialGradient(
                                    colors = listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                                    center = Offset(360f, 320f),
                                    radius = 300f
                                ),
                                topLeft = Offset(140f, 140f),
                                size = Size(520f, 420f)
                            )
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(Color.White.copy(alpha = 0.10f), Color.Transparent),
                                    startX = 262f,
                                    endX = 360f
                                ),
                                topLeft = Offset(262f, 232f),
                                size = Size(100f, 520f)
                            )
                        }
                        if (connected) {
                            clipPath(shield) {
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            JBCyan.copy(alpha = 0.20f),
                                            JBBlue.copy(alpha = 0.14f),
                                            JBViolet.copy(alpha = 0.22f)
                                        )
                                    )
                                )
                            }
                        }
                        // Техно-сетка и бегущая сканирующая полоса внутри щита.
                        clipPath(shield) {
                            val gridAlpha = (0.035f + 0.045f * activity)
                            for (gx in 1..7) {
                                val x = 120f + gx * 98f
                                drawLine(
                                    color = JBCyan.copy(alpha = gridAlpha),
                                    start = Offset(x, 70f),
                                    end = Offset(x, 970f),
                                    strokeWidth = 1.6f
                                )
                            }
                            for (gy in 1..8) {
                                val y = 70f + gy * 100f
                                drawLine(
                                    color = JBCyan.copy(alpha = gridAlpha),
                                    start = Offset(110f, y),
                                    end = Offset(914f, y),
                                    strokeWidth = 1.6f
                                )
                            }
                            if (running) {
                                val scanY = 70f + ((spin * 2f) % 1f) * 900f
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            JBCyan.copy(alpha = 0.11f * activity),
                                            Color.Transparent
                                        ),
                                        startY = scanY - 65f,
                                        endY = scanY + 65f
                                    ),
                                    topLeft = Offset(100f, scanY - 65f),
                                    size = Size(824f, 130f)
                                )
                            }
                        }
                        drawPath(
                            path = shield,
                            brush = rim,
                            style = Stroke(width = 14f, cap = StrokeCap.Round)
                        )
                        drawPath(
                            path = shield,
                            color = Color.White.copy(alpha = 0.18f),
                            style = Stroke(width = 4f)
                        )
                        withTransform({ translate(-6f, -8f) }) {
                            drawPath(path = jb, color = Color.White.copy(alpha = 0.22f))
                        }
                        drawPath(
                            path = jb,
                            brush = jbBrush,
                            alpha = when {
                                connected -> 1f
                                connecting -> 0.9f
                                enabled -> 0.72f
                                else -> 0.38f
                            }
                        )
                        val count = when {
                            connected -> 20
                            connecting -> 14
                            else -> 8
                        }
                        for (i in 0 until count) {
                            val f = ((phase + i.toFloat() / count) % 1f)
                            val pos = measure.getPosition(f * len)
                            val trail = 1f - i.toFloat() / count
                            drawCircle(
                                color = JBCyan.copy(alpha = (0.25f + 0.75f * trail) * beams),
                                radius = (8f + 9f * trail) * beams,
                                center = pos
                            )
                        }
                        // Голова энергетического импульса на контуре щита.
                        val headPos = measure.getPosition((phase % 1f) * len)
                        drawCircle(color = JBCyan.copy(alpha = 0.20f * beams), radius = 26f * beams, center = headPos)
                        drawCircle(color = Color.White.copy(alpha = 0.82f * beams), radius = 6.5f * beams, center = headPos)
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text(
            text = when {
                !enabled && !connecting -> "НЕДОСТУПНО"
                connecting -> "ОТМЕНА"
                connected -> "CONNECT"
                else -> "DISCONNECT"
            },
            color = if ((connected || connecting) && enabled) JBCyan else JBTextSecondary,
            fontWeight = FontWeight.Bold,
            fontSize = 18.sp,
            letterSpacing = 4.sp
        )
    }
}

/* Небольшой помощник — декоративная точка на дуге (используется в анимации статуса) */
internal fun ringPoint(center: Offset, radius: Float, angleDeg: Float): Offset {
    val rad = Math.toRadians(angleDeg.toDouble())
    return Offset(
        center.x + radius * cos(rad).toFloat(),
        center.y + radius * sin(rad).toFloat()
    )
}
