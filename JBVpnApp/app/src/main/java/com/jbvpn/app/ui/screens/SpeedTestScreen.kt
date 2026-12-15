package com.jbvpn.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.components.NeonCard
import com.jbvpn.app.ui.components.SectionTitle
import com.jbvpn.app.ui.components.pingColor
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBGreen
import com.jbvpn.app.ui.theme.JBRed
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet
import com.jbvpn.app.vpn.ConnStatus
import com.jbvpn.app.vpn.engine.SpeedTest
import com.jbvpn.app.util.IpMask

/**
 * «Тест соединения»: пинг/потери/джиттер и скорость скачивания-отдачи через
 * текущий туннель. Раньше единственной цифрой был пинг узла, измеренный ДО
 * подключения (TCP-коннект к порту) — он ничего не говорил о том, что реально
 * происходит с трафиком внутри VPN. Здесь замер идёт через поднятый туннель.
 */
@Composable
fun SpeedTestScreen(vm: AppViewModel, onBack: () -> Unit) {
    val state by vm.vpnState.collectAsState()
    val speed by vm.speed.collectAsState()
    val connected = state.status == ConnStatus.CONNECTED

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

        SectionTitle("Что проверяем")
        NeonCard {
            TestRow("Туннель", if (connected) "подключён" else "выключен",
                if (connected) JBGreen else JBTextSecondary)
            TestRow("Узел", state.serverTitle ?: "—")
            TestRow("Внешний IP", IpMask.display(state.exitIp))
            TestRow("Пинг (последний)", if (state.lastPingMs > 0) "${state.lastPingMs} мс" else "—")
            if (!connected) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "VPN выключен — замер покажет ваше обычное подключение. " +
                        "Чтобы проверить именно туннель, сначала подключитесь.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --------------------------- Проверка туннеля --------------------- */
        SectionTitle("Проверка туннеля")
        NeonCard {
            val ok = speed.checkOk
            if (ok != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (ok) "Трафик идёт через узел" else "Туннель не выпускает трафик",
                        color = if (ok) JBGreen else JBRed,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Spacer(Modifier.height(8.dp))
                TestRow("Выходной IP", IpMask.display(speed.checkExitIp),
                    if (ok) JBGreen else JBTextSecondary)
                TestRow("Отклик", if (speed.checkMs > 0) "${speed.checkMs} мс" else "—")
                if (!ok) {
                    Spacer(Modifier.height(6.dp))
                    Text(speed.checkDetail, color = JBTextSecondary, fontSize = 11.sp)
                }
                Spacer(Modifier.height(12.dp))
            } else {
                Text(
                    "Один контрольный запрос внутри VPN: подтверждает, что трафик " +
                        "действительно выходит через сервер.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
            }
            ActionButton(
                text = if (speed.checking) "Проверяю…" else "Проверить сейчас",
                enabled = !speed.checking && connected,
                onClick = { vm.runTunnelCheck() }
            )
        }

        Spacer(Modifier.height(16.dp))

        /* ------------------------------ Пинг ------------------------------ */
        SectionTitle("Пинг и потери")
        NeonCard {
            val p = speed.ping
            if (p != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Metric("Средний", if (p.received > 0) "${p.avg} мс" else "—",
                        pingColor(p.avg), Modifier.weight(1f))
                    Metric("Джиттер", if (p.received > 0) "${p.jitter} мс" else "—",
                        if (p.jitter <= 30) JBGreen else JBTextPrimary, Modifier.weight(1f))
                    Metric("Потери", "${p.lossPct}%",
                        when {
                            p.lossPct == 0 -> JBGreen
                            p.lossPct < 15 -> JBTextPrimary
                            else -> JBRed
                        }, Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "min ${p.min} мс · max ${p.max} мс · ответов ${p.received} из ${p.sent} · ${p.quality}",
                    color = JBTextSecondary,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(12.dp))
            } else {
                Text(
                    "Задержка TCP-подключения через туннель (чистый RTT без TLS/HTTP). " +
                        "7 коротких проверок, трафик почти нулевой.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
            }
            ActionButton(
                text = if (speed.running && speed.ping == null) "Проверяю…" else "Проверить пинг",
                enabled = !speed.running,
                onClick = { vm.runPingTest() }
            )
        }

        Spacer(Modifier.height(16.dp))

        /* ----------------------------- Скорость --------------------------- */
        SectionTitle("Скорость через VPN")
        NeonCard {
            if (speed.downBps > 0 || speed.upBps > 0) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Metric("Скачивание", "${SpeedTest.mbit(speed.downBps)} Мбит/с",
                        JBViolet, Modifier.weight(1f))
                    Metric(
                        "Отдача",
                        if (speed.upBps > 0) "${SpeedTest.mbit(speed.upBps)} Мбит/с" else "—",
                        JBGreen, Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "≈ ${"%.1f".format(speed.downBps / 1024.0 / 1024.0)} МБ/с входящий" +
                        if (speed.upBps > 0)
                            " · ${"%.1f".format(speed.upBps / 1024.0 / 1024.0)} МБ/с исходящий"
                        else "",
                    color = JBTextSecondary,
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(12.dp))
            } else {
                Text(
                    "Скачивание 8 МБ и отдача 3 МБ через туннель. " +
                        "Показывает реальную скорость узла, а не «до узла».",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
            }
            if (speed.running) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = JBViolet, strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        speed.phase.ifBlank { "Измеряю…" },
                        color = JBTextSecondary, fontSize = 12.sp
                    )
                }
                if (speed.progress >= 0f) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(50))
                            .background(JBBorder)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(speed.progress.coerceIn(0f, 1f))
                                .height(6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(JBViolet)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            ActionButton(
                text = if (speed.running) "Идёт замер…" else "Измерить скорость",
                enabled = !speed.running,
                onClick = { vm.runFullSpeedTest() }
            )
        }

        if (speed.error != null) {
            Spacer(Modifier.height(12.dp))
            NeonCard {
                Text("Замер не удался", color = JBRed, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(speed.error ?: "", color = JBTextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Проверьте, что туннель подключён, и повторите. " +
                        "Если ошибка повторяется — пришлите журнал из «Диагностики».",
                    color = JBTextSecondary, fontSize = 11.sp
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Text(
            "Замер идёт через VPN и расходует трафик тарифа (до 11 МБ за полный тест).",
            color = JBTextSecondary,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun TestRow(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color = JBTextPrimary) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = JBTextSecondary, fontSize = 12.sp)
        Text(value, color = valueColor, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Metric(
    label: String,
    value: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(label, color = JBTextSecondary, fontSize = 11.sp)
        Spacer(Modifier.height(3.dp))
        Text(value, color = color, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ActionButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) JBViolet.copy(alpha = 0.18f) else JBBorder)
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = if (enabled) JBViolet else JBTextSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
