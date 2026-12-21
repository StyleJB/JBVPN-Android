package com.jbvpn.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.data.store.AppSettings
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.components.NeonCard
import com.jbvpn.app.ui.components.SectionTitle
import com.jbvpn.app.ui.components.SettingSwitch
import com.jbvpn.app.ui.icons.JbIcons
import com.jbvpn.app.ui.theme.JBBgCard
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBPink
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet

@Composable
fun SettingsScreen(
    vm: AppViewModel,
    onOpenSplitTunnel: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSpeedTest: () -> Unit = {},
    onLogout: () -> Unit
) {
    val settings by vm.settings.collectAsState()
    val ovpnReady by vm.ovpnReady.collectAsState()
    val update by vm.update.collectAsState()
    val updateStatus by vm.updateStatus.collectAsState()
    val context = LocalContext.current
    var importMessage by remember { mutableStateOf<String?>(null) }

    val ovpnPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text.isNullOrBlank() || !text.contains("client")) {
            importMessage = "Файл не похож на .ovpn-профиль"
        } else {
            vm.importOvpn(text)
            importMessage = "Профиль импортирован — выбран протокол OpenVPN"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Text("Настройки", color = JBTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(18.dp))

        /* --- Протокол (четыре: Reality, Hysteria 2, SoftEther, OpenVPN) --- */
        SectionTitle("Протокол")
        NeonCard {
            ProtocolRow(
                key = AppSettings.PROTO_VLESS,
                title = "VLESS / Reality",
                subtitle = "Основной; при сбое — Hysteria 2, затем WS+TLS",
                current = settings.protocol,
                onSelect = vm::setProtocol
            )
            ProtocolRow(
                key = AppSettings.PROTO_HYSTERIA,
                title = "Hysteria 2",
                subtitle = "UDP 8443 — быстрее на мобильных сетях, ядро Xray",
                current = settings.protocol,
                onSelect = vm::setProtocol
            )
            ProtocolRow(
                key = AppSettings.PROTO_SOFTETHER,
                title = "SSL-VPN (SoftEther)",
                subtitle = "Маскировка под HTTPS, обход DPI",
                current = settings.protocol,
                onSelect = vm::setProtocol
            )
            ProtocolRow(
                key = AppSettings.PROTO_OPENVPN,
                title = "OpenVPN",
                subtitle = if (ovpnReady) {
                    "Профиль .ovpn загружен — резервный транспорт готов"
                } else {
                    "Импорт .ovpn или ключи из кабинета"
                },
                current = settings.protocol,
                onSelect = vm::setProtocol
            )
        }

        Spacer(Modifier.height(16.dp))

        /* --- Раздельное туннелирование --- */
        SectionTitle("Раздельное туннелирование")
        NeonCard {
            SettingSwitch(
                title = "Split tunneling",
                subtitle = "VPN только для выбранных приложений",
                checked = settings.splitTunnelEnabled,
                onCheckedChange = vm::setSplitTunnel
            )
            SettingSwitch(
                title = "Российские сервисы без VPN",
                subtitle = "Приложения и сайты РФ идут напрямую",
                checked = settings.openRuApps,
                onCheckedChange = vm::setOpenRuApps
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(JBBgCard)
                    .clickable { onOpenSplitTunnel() }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Выбрать приложения",
                    color = JBTextPrimary,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "${settings.selectedApps.size}",
                    color = JBTextSecondary,
                    fontSize = 13.sp
                )
                Icon(
                    JbIcons.ChevronRight,
                    contentDescription = null,
                    tint = JBTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --- Соединение --- */
        SectionTitle("Соединение")
        NeonCard {
            SettingSwitch(
                title = "Kill Switch",
                subtitle = "Блокировать трафик при обрыве туннеля",
                checked = settings.killSwitch,
                onCheckedChange = vm::setKillSwitch
            )
            SettingSwitch(
                title = "Автопереподключение",
                subtitle = "При обрыве вернуть туннель и перейти на другой узел",
                checked = settings.autoReconnect,
                onCheckedChange = vm::setAutoReconnect
            )
            SettingSwitch(
                title = "Держать соединение постоянно",
                subtitle = "Не давать системе усыпить VPN в фоне и поднимать его после выгрузки",
                checked = settings.keepAlive,
                onCheckedChange = vm::setKeepAlive
            )
            SettingSwitch(
                title = "Автозапуск при включении устройства",
                subtitle = "Подключение к последнему серверу",
                checked = settings.autoStart,
                onCheckedChange = vm::setAutoStart
            )
            SettingSwitch(
                title = "Уведомления",
                subtitle = "Статус соединения в шторке",
                checked = settings.notificationsEnabled,
                onCheckedChange = vm::setNotifications
            )
            SettingSwitch(
                title = "Только IPv4",
                subtitle = "Если сеть «висит» на IPv6: TUN без IPv6 и узел по IPv4",
                checked = settings.ipv4Only,
                onCheckedChange = vm::setIpv4Only
            )
        }

        Spacer(Modifier.height(16.dp))

        /* --- Диагностика --- */
        SectionTitle("Диагностика")
        NeonCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenSpeedTest() }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    JbIcons.Bolt,
                    contentDescription = null,
                    tint = JBViolet,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Тест скорости", color = JBTextPrimary, fontSize = 15.sp)
                    Text(
                        "Пинг, потери, джиттер и скорость через туннель",
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                Icon(
                    JbIcons.ChevronRight,
                    contentDescription = null,
                    tint = JBTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenDiagnostics() }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    JbIcons.Tune,
                    contentDescription = null,
                    tint = JBViolet,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Журнал и отправка отчёта", color = JBTextPrimary, fontSize = 15.sp)
                    Text(
                        "Состояние туннеля, ядро, внешний IP, ошибки",
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                Icon(
                    JbIcons.ChevronRight,
                    contentDescription = null,
                    tint = JBTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.height(2.dp))
            // Ручная проверка обновлений: авто-проверка идёт при запуске не чаще
            // раза в 12 ч, а сразу после публикации новой версии хочется увидеть
            // результат, не перезапуская приложение.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        // Есть обновление — сразу ведём на загрузку; нет — проверяем
                        // и показываем результат прямо здесь (раньше текст уходил
                        // в «Профиль», и кнопка выглядела нерабочей).
                        if (update != null) {
                            vm.openUpdate(context)
                            vm.dismissUpdate()
                        } else {
                            vm.checkUpdate(force = true)
                        }
                    }
                    .padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    JbIcons.Shield,
                    contentDescription = null,
                    tint = JBViolet,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (update != null) "Обновить до ${update?.versionName}" else "Проверить обновления",
                        color = JBTextPrimary,
                        fontSize = 15.sp
                    )
                    Text(
                        updateStatus ?: "Версия ${com.jbvpn.app.BuildConfig.VERSION_NAME} · новая — откроется страница загрузки",
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                Icon(
                    JbIcons.ChevronRight,
                    contentDescription = null,
                    tint = JBTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --- Файлы конфигурации --- */
        SectionTitle("Файлы конфигурации")
        NeonCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { ovpnPicker.launch(arrayOf("*/*")) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    JbIcons.Description,
                    contentDescription = null,
                    tint = JBViolet,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Импорт .ovpn", color = JBTextPrimary, fontSize = 15.sp)
                    Text(
                        if (ovpnReady) "Профиль загружен — используется встроенный OpenVPN 3"
                        else "Профиль включается как резервный транспорт в приложении",
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
            if (importMessage != null) {
                Spacer(Modifier.height(8.dp))
                Text(importMessage ?: "", color = JBPink, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --- Аккаунт --- */
        SectionTitle("Аккаунт")
        NeonCard {
            Text(
                "Выход из аккаунта удалит токены и сохранённые ключи с устройства.",
                color = JBTextSecondary,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x1FFF4D6D))
                    .clickable { onLogout() }
                    .padding(14.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                Text("Выйти", color = com.jbvpn.app.ui.theme.JBRed, fontWeight = FontWeight.Medium)
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun ProtocolRow(
    key: String,
    title: String,
    subtitle: String,
    current: String,
    onSelect: (String) -> Unit
) {
    val selected = current == key
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(
                width = if (selected) 1.5.dp else 0.dp,
                brush = if (selected) Brush.linearGradient(listOf(JBViolet, JBPink))
                else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)),
                shape = RoundedCornerShape(12.dp)
            )
            .clickable { onSelect(key) }
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(RoundedCornerShape(50))
                .border(
                    1.5.dp,
                    if (selected) JBPink else JBBorder,
                    RoundedCornerShape(50)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Brush.linearGradient(listOf(JBViolet, JBPink)))
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = JBTextPrimary, fontSize = 15.sp)
            Text(subtitle, color = JBTextSecondary, fontSize = 12.sp)
        }
    }
}
