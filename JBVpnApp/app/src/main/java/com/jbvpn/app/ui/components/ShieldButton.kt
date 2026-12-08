package com.jbvpn.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.ui.theme.JBBlue
import com.jbvpn.app.ui.theme.JBCyan
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Главная кнопка приложения — неоновый щит с монограммой JB.
 *
 * Щит и монограмма JB — вектор (Path), те же пути, что в иконке приложения
 * (res/drawable/ic_shield_foreground.xml, ShieldArt). Растровых картинок нет,
 * поэтому на любой плотности экрана нет пикселизации и «мыла».
 * Поверх — фирменное неоновое свечение, контур cyan → синий → фиолетовый
 * и «бегущие пиксели» по периметру (метафора работающего туннеля).
 *
 * OFF: щит приглушён, свечение спокойное; ON: щит горит в полную силу + больше бегущих пикселей.
 */
@Composable
fun ShieldConnectButton(
    connected: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shieldSize: Dp = 230.dp,
    /**
     * false — подключаться нельзя (нет активного тарифа или не импортирован .ovpn):
     * щит гаснет, нажатие не уходит в движок. Подпись и причина — на экране.
     */
    enabled: Boolean = true,
    /**
     * Идёт подключение. Такой щит ОСТАЁТСЯ нажимаемым и работает как «Отмена»:
     * раньше `busy` глушил клик, и человек, у которого оператор режет транспорт,
     * две минуты смотрел на «ПОДКЛЮЧЕНИЕ…» без возможности остановить перебор.
     */
    connecting: Boolean = false
) {
    val transition = rememberInfiniteTransition(label = "shield")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing)),
        label = "phase"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.82f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Box(
            modifier = Modifier
                .size(shieldSize)
                .clickable(enabled = enabled && (!busy || connecting)) { onClick() },
            contentAlignment = Alignment.Center
        ) {
            // Пути парсим один раз на композицию (вне draw-лямбды: remember —
            // @Composable и внутри Canvas недоступен).
            val shield = remember { PathParser().parsePathString(ShieldArt.SHIELD_PATH_1024).toPath() }
            val jb = remember { PathParser().parsePathString(ShieldArt.JB_PATH_1024).toPath() }
            val measure = remember(shield) { PathMeasure().apply { setPath(shield, false) } }

            Canvas(modifier = Modifier.size(shieldSize)) {
                // Вся графика — в системе координат иконки (1024x1024) и один раз
                // масштабируется под размер кнопки: геометрия и монограмма
                // совпадают с ярлыком приложения пиксель в пиксель.
                val k = size.width / 1024f
                val len = measure.length

                // Фирменный неон: cyan → синий → фиолетовый.
                val rim = Brush.linearGradient(
                    colors = listOf(JBCyan, JBBlue, JBViolet),
                    start = Offset(0f, 0f),
                    end = Offset(1024f, 1024f)
                )

                withTransform({ scale(k, k, pivot = Offset.Zero) }) {
                    // 0) Официальная подложка: чёрный скруглённый квадрат,
                    // как на иконке приложения. Щит внутри неё не «плавает»
                    // на фоне экрана, а выглядит единым знаком бренда.
                    val plateInset = 18f
                    val plateSize = 1024f - plateInset * 2f
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0xFF0B0820), Color(0xFF03020A)),
                            startY = 0f,
                            endY = 1024f
                        ),
                        topLeft = Offset(plateInset, plateInset),
                        size = Size(plateSize, plateSize),
                        cornerRadius = CornerRadius(220f, 220f)
                    )
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.07f),
                        topLeft = Offset(plateInset, plateInset),
                        size = Size(plateSize, plateSize),
                        cornerRadius = CornerRadius(220f, 220f),
                        style = Stroke(width = 2f)
                    )
                    val ringBase = when {
                        connected -> 0.95f
                        connecting -> 0.75f
                        else -> 0.38f
                    }
                    drawRoundRect(
                        brush = rim,
                        topLeft = Offset(8f, 8f),
                        size = Size(1008f, 1008f),
                        cornerRadius = CornerRadius(232f, 232f),
                        style = Stroke(width = 4f),
                        alpha = ringBase * (0.75f + 0.25f * pulse) * (if (enabled || connecting) 1f else 0.45f)
                    )

                    // Щит внутри подложки: оставляем поля, как на официальном знаке.
                    withTransform({ scale(0.84f, 0.84f, pivot = Offset(512f, 512f)) }) {
                    // 1) Неоновое свечение вокруг щита.
                    val glow = (when {
                        connected -> 0.62f
                        // Подключение: щит «дышит» ярче обычного — видно, что идёт работа.
                        connecting -> 0.48f
                        else -> 0.24f
                    }) * pulse * (if (enabled || connecting) 1f else 0.45f)
                    drawPath(
                        path = shield,
                        color = JBViolet.copy(alpha = 0.07f * glow),
                        style = Stroke(width = 64f, cap = StrokeCap.Round)
                    )
                    drawPath(
                        path = shield,
                        color = JBCyan.copy(alpha = 0.10f * glow),
                        style = Stroke(width = 46f, cap = StrokeCap.Round)
                    )
                    drawPath(
                        path = shield,
                        color = JBViolet.copy(alpha = 0.14f * glow),
                        style = Stroke(width = 28f, cap = StrokeCap.Round)
                    )
                    drawPath(
                        path = shield,
                        color = JBCyan.copy(alpha = 0.20f * glow),
                        style = Stroke(width = 14f, cap = StrokeCap.Round)
                    )

                    // 2) Внутренняя заливка — тот же градиент, что на иконке.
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
                    // мягкий блик сверху — объём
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

                    // 2a) Объём: нижняя внутренняя тень + блик слева сверху.
                    // Без них щит выглядит плоским; с ними — как 3D-иконка.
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
                            size = androidx.compose.ui.geometry.Size(520f, 420f)
                        )
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.White.copy(alpha = 0.10f), Color.Transparent),
                                startX = 262f,
                                endX = 360f
                            ),
                            topLeft = Offset(262f, 232f),
                            size = androidx.compose.ui.geometry.Size(100f, 520f)
                        )
                    }

                    // 2b) ПОДКЛЮЧЕНО: щит дополнительно «загорается» фирменным неоном.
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

                    // 3) Неоновый контур.
                    drawPath(
                        path = shield,
                        brush = rim,
                        style = Stroke(width = 8f, cap = StrokeCap.Round)
                    )
                    drawPath(
                        path = shield,
                        color = Color.White.copy(alpha = 0.18f),
                        style = Stroke(width = 2f)
                    )

                    // 3b) Монограмма JB — те же пути, что на иконке.
                    // Светлая копия со сдвигом даёт эффект выдавленных букв.
                    withTransform({ translate(-4f, -5f) }) {
                        drawPath(path = jb, color = Color.White.copy(alpha = 0.22f))
                    }
                    drawPath(
                        path = jb,
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0xFF45D6F5), Color(0xFF6FA8FF), Color(0xFFA78BFA)),
                            start = Offset(300f, 330f),
                            end = Offset(740f, 640f)
                        ),
                        alpha = when {
                            connected -> 1f
                            connecting -> 0.9f
                            enabled -> 0.72f
                            else -> 0.38f
                        }
                    )

                    // 4) Бегущие пиксели по периметру (усилены при подключении).
                    val count = when {
                        connected -> 20
                        connecting -> 14
                        else -> 8
                    }
                    val beams = if (connected || connecting) 1f else 0.45f
                    for (i in 0 until count) {
                        val f = ((phase + i.toFloat() / count) % 1f)
                        val pos = measure.getPosition(f * len)
                        val trail = 1f - i.toFloat() / count
                        val radius = (1.8f + 2.2f * trail) * density * beams / k
                        drawCircle(
                            color = JBCyan.copy(alpha = (0.25f + 0.75f * trail) * beams),
                            radius = radius,
                            center = pos
                        )
                    }
                    } // закрываем масштаб щита внутри подложки
                }
            }

            // Монограмма JB рисуется в Canvas теми же путями, что и на иконке —
            // поэтому кнопка и ярлык приложения выглядят одинаково.
        }

        Spacer(Modifier.height(18.dp))
        // Подпись = состояние щита: CONNECT — подключено, DISCONNECT — отключено,
        // ОТМЕНА — идёт подключение (то же нажатие его останавливает).
        // Без активного тарифа/профиля щит неактивен — об этом и говорим.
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

/* Небольшой помощник — декоративная дуга (используется в анимации статуса) */
internal fun ringPoint(center: Offset, radius: Float, angleDeg: Float): Offset {
    val rad = Math.toRadians(angleDeg.toDouble())
    return Offset(
        center.x + radius * cos(rad).toFloat(),
        center.y + radius * sin(rad).toFloat()
    )
}
