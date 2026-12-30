package com.jbvpn.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.data.model.ServerDto
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.components.pingColor
import com.jbvpn.app.ui.icons.JbIcons
import com.jbvpn.app.ui.theme.JBBgCard
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBGreen
import com.jbvpn.app.ui.theme.JBRed
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet

@Composable
fun ServersScreen(vm: AppViewModel) {
    val servers by vm.servers.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val settings by vm.settings.collectAsState()
    val selected by vm.selectedServer.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Серверы",
                color = JBTextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            Row {
                TextButton(onClick = { vm.autoSelectNearest() }) {
                    Icon(JbIcons.Bolt, contentDescription = null, tint = JBViolet, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Авто", color = JBViolet, fontSize = 13.sp)
                }
                TextButton(onClick = { vm.refresh() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, tint = JBTextSecondary, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Обновить", color = JBTextSecondary, fontSize = 13.sp)
                }
            }
        }

        if (error != null && servers.isEmpty()) {
            Text(
                text = error ?: "",
                color = JBRed,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
        }

        if (loading && servers.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = JBViolet)
            }
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp, end = 20.dp, top = 4.dp, bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(servers, key = { it.id }) { server ->
                ServerRow(
                    server = server,
                    isSelected = selected?.id == server.id,
                    isAuto = settings.autoServer && selected?.id == server.id,
                    onClick = { vm.selectServer(server) }
                )
            }
            if (servers.isEmpty()) {
                item {
                    Text(
                        "Список серверов пуст. Проверьте соединение с сервером лицензий.",
                        color = JBTextSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ServerRow(
    server: ServerDto,
    isSelected: Boolean,
    isAuto: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (isSelected) JBBgCard else JBBgCard.copy(alpha = 0.55f))
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                brush = if (isSelected) Brush.linearGradient(listOf(JBViolet, com.jbvpn.app.ui.theme.JBPink))
                else Brush.linearGradient(listOf(JBBorder, JBBorder)),
                shape = RoundedCornerShape(16.dp)
            )
            .clickable { onClick() }
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(listOf(JBViolet.copy(alpha = 0.35f), com.jbvpn.app.ui.theme.JBPink.copy(alpha = 0.25f)))),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = flagOf(server.countryCode ?: server.country),
                fontSize = 18.sp
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    server.country,
                    color = JBTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                if (!server.city.isNullOrBlank()) {
                    Text(
                        " · ${server.city}",
                        color = JBTextSecondary,
                        fontSize = 13.sp
                    )
                }
                if (server.isBuiltin) {
                    Spacer(Modifier.width(8.dp))
                    ProtocolBadge("L2TP/IPsec")
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (server.isBuiltin) {
                    // У встроенного узла нет ни порта ядра, ни нагрузки — это системный VPN.
                    Text(
                        "Встроенный узел · системный VPN",
                        color = JBTextSecondary,
                        fontSize = 11.sp
                    )
                } else {
                    // IP-адреса узлов пользователю не показываем: только транспорт.
                    // Так узел нельзя скопировать/передать «своим», а поддержке
                    // адрес всё равно виден в диагностике по названию узла.
                    Text(
                        when {
                            server.kind == "builtin" -> "встроенный VPN"
                            !server.vlessWs.isNullOrBlank() -> "VLESS · Reality / WS"
                            else -> "VLESS · Reality"
                        },
                        color = JBTextSecondary,
                        fontSize = 11.sp
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(width = 42.dp, height = 4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(JBBorder)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(loadFraction(server.load))
                                .height(4.dp)
                                .background(if (server.load < 70) JBGreen else com.jbvpn.app.ui.theme.JBAmber)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = if (server.ping > 0) "${server.ping} мс" else "—",
                color = if (server.degraded) com.jbvpn.app.ui.theme.JBAmber else pingColor(server.ping),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            if (server.degraded) {
                Text(
                    text = "нестабилен",
                    color = com.jbvpn.app.ui.theme.JBAmber,
                    fontSize = 10.sp
                )
            }
            Spacer(Modifier.height(4.dp))
            if (isSelected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = "Выбрано",
                    tint = JBGreen,
                    modifier = Modifier.size(16.dp)
                )
            } else if (isAuto) {
                Icon(
                    JbIcons.Bolt,
                    contentDescription = null,
                    tint = JBViolet,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private fun loadFraction(load: Int): Float = (load.coerceIn(0, 100) / 100f).coerceAtLeast(0.03f)

/** Эмодзи-флаг по коду страны; фолбэк — первая буква названия. */
private fun flagOf(codeOrCountry: String): String {
    val c = codeOrCountry.trim().uppercase()
    if (c.length == 2 && c.all { it in 'A'..'Z' }) {
        val base = 0x1F1E6 - 'A'.code
        return String(Character.toChars(base + c[0].code)) + String(Character.toChars(base + c[1].code))
    }
    return if (codeOrCountry.isBlank()) "🌐" else codeOrCountry.take(2)
}

/** Маленький чип с протоколом узла (например, L2TP/IPsec для встроенного Франкфурта). */
@Composable
private fun ProtocolBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(JBViolet.copy(alpha = 0.18f))
            .border(1.dp, JBViolet.copy(alpha = 0.55f), RoundedCornerShape(50))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(text, color = JBViolet, fontSize = 10.sp, fontWeight = FontWeight.Medium)
    }
}
