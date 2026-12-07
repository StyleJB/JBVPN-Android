package com.jbvpn.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.BuildConfig
import com.jbvpn.app.guard.AppGuard
import com.jbvpn.app.core.Diag
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.components.NeonCard
import com.jbvpn.app.ui.components.SectionTitle
import com.jbvpn.app.ui.theme.JBBgCard
import com.jbvpn.app.ui.theme.JBPink
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet
import com.jbvpn.app.util.IpMask

/**
 * Экран «Диагностика»: живой журнал ядра и сети + отправка отчёта в поддержку.
 * Нужен, чтобы проблему «Подключено, но интернета нет» можно было разобрать
 * без adb и переписки «а что у вас на экране».
 */
@Composable
fun DiagnosticsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val state by vm.vpnState.collectAsState()
    val settings by vm.settings.collectAsState()

    // Счётчик обновлений: журнал живёт вне Compose, поэтому перерисовываем вручную.
    var tick by remember { mutableIntStateOf(0) }
    val lines = remember(tick) { Diag.snapshot() }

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
                "Диагностика",
                color = JBTextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(16.dp))

        SectionTitle("Состояние")
        NeonCard {
            DiagRow("Версия", "JB VPN ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            DiagRow("Статус", state.status.name)
            DiagRow("Узел", "${state.serverTitle ?: "—"} · " + IpMask.host(state.serverIp))
            DiagRow("Ядро", state.coreVersion ?: "—")
            DiagRow("Трафик проверен", if (state.verified) "да" else "нет")
            // Вердикт локальных проверок: пользователь видит, что мы «увидели»
            // в его среде (root/хуки/пересборка APK) — без обвинений и блокировок.
            DiagRow("Целостность", AppGuard.verdict.describe())
            DiagRow(
                "Счётчики",
                when {
                    !state.isOn -> "—"
                    state.statsOk -> "читаются"
                    state.statsError != null -> "нет данных: ${state.statsError}"
                    else -> "ожидание ядра…"
                }
            )
            DiagRow("Попыток поднять TUN", state.attempts.toString())
            DiagRow("Внешний IP", IpMask.display(state.exitIp))
            if (state.error != null) DiagRow("Ошибка", state.error ?: "")
            DiagRow("Kill Switch", if (settings.killSwitch) "включён" else "выключен")
            DiagRow("Split tunneling", if (settings.splitTunnelEnabled) "включён" else "выключен")
            DiagRow("Автопереподключение", if (settings.autoReconnect) "включено" else "выключено")
            DiagRow("Устройство", Diag.device())
            DiagRow("ABI", Diag.abis())
        }

        Spacer(Modifier.height(16.dp))

        SectionTitle("Действия")
        NeonCard {
            DiagButton("Обновить журнал") { tick++ }
            DiagButton("Отправить в поддержку") { vm.sendDiagnostics(context) }
            DiagButton("Поделиться журналом") {
                Diag.share(context, vm.diagSnapshot())
            }
            DiagButton("Очистить журнал") {
                vm.clearDiagnostics()
                tick++
            }
        }

        Spacer(Modifier.height(16.dp))

        SectionTitle("Журнал (${lines.size})")
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(JBBgCard)
                .padding(12.dp)
        ) {
            if (lines.isEmpty()) {
                Text("Пока пусто", color = JBTextSecondary, fontSize = 12.sp)
            } else {
                lines.forEach { line ->
                    Text(
                        text = line,
                        color = if (line.contains(" × [")) JBPink else JBTextSecondary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 1.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun DiagRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = JBTextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            color = JBTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1.2f)
        )
    }
}

@Composable
private fun DiagButton(title: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(JBBgCard)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(title, color = JBTextPrimary, fontSize = 15.sp)
    }
    Spacer(Modifier.height(8.dp))
}
