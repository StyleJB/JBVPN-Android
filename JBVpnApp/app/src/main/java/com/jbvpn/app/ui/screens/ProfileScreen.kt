package com.jbvpn.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.jbvpn.app.data.model.DeviceInfo
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.AuthViewModel
import com.jbvpn.app.ui.components.NeonCard
import com.jbvpn.app.ui.components.SectionTitle
import com.jbvpn.app.ui.icons.JbIcons
import com.jbvpn.app.ui.theme.JBBgCard
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBCyan
import com.jbvpn.app.ui.theme.JBGreen
import com.jbvpn.app.ui.theme.JBPink
import com.jbvpn.app.ui.theme.JBRed
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet

/**
 * Личный кабинет: подписка, устройства (персональные .ovpn-профили), реферальная программа.
 * Данные — из боевого /app/v1, аккаунт общий с веб-кабинетом и Telegram-ботом.
 */
@Composable
fun ProfileScreen(
    vm: AppViewModel,
    auth: AuthViewModel,
    onOpenSecurity: () -> Unit = {}
) {
    val context = LocalContext.current
    val profile by vm.profile.collectAsState()
    val devices by vm.devices.collectAsState()
    val loading by vm.loading.collectAsState()
    val notice by vm.notice.collectAsState()
    // Слот, который пользователь выбрал основным: показываем подтверждение —
    // смена основного затрагивает весь аккаунт, случайным нажатием не нужна.
    var confirmPrimary by remember { mutableStateOf<DeviceInfo?>(null) }

    // Устройства грузим при входе на экран (в /config они уже есть, но обновим).
    LaunchedEffect(Unit) { vm.devicesRefresh() }

    LaunchedEffect(notice) {
        notice?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.clearNotice()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))
        Text("Кабинет", color = JBTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(18.dp))

        /* --- Аккаунт --- */
        SectionTitle("Аккаунт")
        NeonCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(JBViolet.copy(alpha = 0.35f), JBPink.copy(alpha = 0.25f))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(JbIcons.Shield, contentDescription = null, tint = JBPink, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        profile?.email?.takeIf { it.isNotBlank() } ?: "—",
                        color = JBTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        profile?.tariff?.name ?: "Нет активной подписки",
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --- Подписка --- */
        SectionTitle("Подписка")
        NeonCard {
            val tariff = profile?.tariff
            val active = tariff?.active == true
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = if (active) "Активна" else "Не активна",
                        color = if (active) JBGreen else JBRed,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (active && tariff != null) "Осталось ${tariff.daysLeft} дн." else "Оформите тариф на jbvpn.art",
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                val used = devices?.used ?: 0
                val limit = devices?.limit ?: 0
                Text(
                    text = "Устройства: $used / $limit",
                    color = JBTextPrimary,
                    fontSize = 13.sp
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --- Мои устройства --- */
        SectionTitle("Мои устройства")
        NeonCard {
            Text(
                "У каждого устройства свой ключ: «приложение» — ключ живёт только в этом " +
                    "приложении и передать его нельзя, «.ovpn» — файл для сторонних клиентов " +
                    "и работает в одном приложении одновременно.",
                color = JBTextSecondary,
                fontSize = 12.sp
            )
        }
        Spacer(Modifier.height(10.dp))

        val list = devices?.devices.orEmpty()
        if (list.isEmpty()) {
            NeonCard {
                Text(
                    text = if (loading) "Загрузка…" else "Устройств пока нет",
                    color = JBTextSecondary,
                    fontSize = 13.sp
                )
            }
        } else {
            list.forEach { d ->
                DeviceCard(
                    device = d,
                    busy = loading,
                    onGetOvpn = { vm.issueOvpn(context, d.id) },
                    onConnect = { vm.connectViaOvpn(context, d.id) },
                    onRotate = { vm.rotateDevice(d.id) },
                    onMakePrimary = { confirmPrimary = d },
                    onRemove = { vm.removeDevice(d.id) },
                    onUseHere = { vm.markDeviceUsed(d.id, "jbvpn") },
                    onUseOpenVpn = { vm.markDeviceUsed(d.id, "openvpn") },
                    onRelease = { vm.markDeviceUsed(d.id, "") }
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        if (devices?.canAdd == true) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(JBBgCard)
                    .border(1.dp, JBBorder, RoundedCornerShape(16.dp))
                    .clickable(enabled = !loading) { vm.addDevice() }
                    .padding(14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (loading) {
                    CircularProgressIndicator(color = JBViolet, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                } else {
                    Icon(JbIcons.PersonAdd, contentDescription = null, tint = JBViolet, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Добавить устройство", color = JBViolet, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        // Подтверждение смены основного устройства.
        confirmPrimary?.let { target ->
            val current = list.firstOrNull { it.main }
            AlertDialog(
                onDismissRequest = { confirmPrimary = null },
                title = { Text("Сделать основным?", color = JBTextPrimary) },
                text = {
                    Text(
                        buildString {
                            append("Основное устройство — то, с которым вы работаете чаще: ")
                            append("его ключ и файл показываются первыми в кабинете. ")
                            append("Остальные слоты продолжат работать.")
                            current?.let {
                                append("\n\nСейчас основное — «")
                                append(it.label.ifBlank { "Устройство #${it.slot}" })
                                append("», оно станет дополнительным.")
                            }
                        },
                        color = JBTextSecondary,
                        fontSize = 13.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        val id = target.id
                        confirmPrimary = null
                        vm.makePrimary(id)
                    }) { Text("Сделать основным", color = JBViolet) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmPrimary = null }) {
                        Text("Отмена", color = JBTextSecondary)
                    }
                }
            )
        }

        Spacer(Modifier.height(16.dp))

        /* --- Реферальная программа --- */
        val code = profile?.referralCode
        if (!code.isNullOrBlank()) {
            SectionTitle("Приглашайте друзей")
            NeonCard {
                Text(
                    "Ваш реферальный код",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(code, color = JBTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { copy(context, code) }) {
                        Icon(JbIcons.ContentCopy, contentDescription = null, tint = JBPink, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Код", color = JBPink, fontSize = 13.sp)
                    }
                    val link = profile?.referralLink
                    if (!link.isNullOrBlank()) {
                        TextButton(onClick = { copy(context, link) }) {
                            Text("Ссылка", color = JBViolet, fontSize = 13.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        /* --- Безопасность --- */
        SectionTitle("Безопасность")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(JBBgCard)
                .border(1.dp, JBBorder, RoundedCornerShape(16.dp))
                .clickable { onOpenSecurity() }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(JbIcons.Shield, contentDescription = null, tint = JBCyan, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Пароль и устройства", color = JBTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Text(
                    "Сменить пароль, посмотреть сеансы, выйти на других",
                    color = JBTextSecondary,
                    fontSize = 11.sp
                )
            }
            Text("›", color = JBTextSecondary, fontSize = 20.sp)
        }

        Spacer(Modifier.height(16.dp))

        /* --- Выход --- */
        SectionTitle("Сессия")
        NeonCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x1FFF4D6D))
                    .clickable { auth.logout() }
                    .padding(14.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                Text("Выйти из аккаунта", color = JBRed, fontWeight = FontWeight.Medium)
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun DeviceCard(
    device: DeviceInfo,
    busy: Boolean,
    onGetOvpn: () -> Unit,
    onConnect: () -> Unit,
    onRotate: () -> Unit,
    onMakePrimary: () -> Unit,
    onRemove: () -> Unit,
    onUseHere: () -> Unit,
    onUseOpenVpn: () -> Unit,
    onRelease: () -> Unit
) {
    NeonCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.label.ifBlank { "Устройство #${device.slot}" },
                    color = JBTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = device.node.ifBlank { device.login }.ifBlank { "—" },
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
            }
            if (device.main) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x2222E39A))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("основное", color = JBGreen, fontSize = 11.sp)
                }
                Spacer(Modifier.width(6.dp))
            }
            val active = device.active
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (active) Color(0x2222E39A) else Color(0x14FFFFFF))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (active) "активно" else device.status.ifBlank { "—" },
                    color = if (active) JBGreen else JBTextSecondary,
                    fontSize = 11.sp
                )
            }
        }

        // Где сейчас занят файл: вторая сессия тем же файлом оборвёт первую.
        val busyIn = device.boundAppTitle
        if (busyIn.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text("Файл занят: $busyIn", color = JBCyan, fontSize = 11.sp)
        }

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (device.isApp) {
                Text(
                    text = "Ключ приложения · передать нельзя",
                    color = JBCyan,
                    fontSize = 11.sp
                )
            } else {
                TextButton(onClick = onGetOvpn, enabled = !busy) {
                    Icon(JbIcons.Description, contentDescription = null, tint = JBPink, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Получить .ovpn", color = JBPink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onConnect, enabled = !busy) {
                Text("Подключиться", color = JBViolet, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!device.isApp) {
                if (busyIn.isNotBlank()) {
                    TextButton(onClick = onRelease, enabled = !busy) {
                        Text("Снять метку", color = JBTextSecondary, fontSize = 12.sp)
                    }
                } else {
                    TextButton(onClick = onUseHere, enabled = !busy) {
                        Text("Отметить: JB VPN", color = JBTextSecondary, fontSize = 12.sp)
                    }
                }
                TextButton(onClick = onUseOpenVpn, enabled = !busy) {
                    Text("Отметить: OpenVPN", color = JBTextSecondary, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            if (!device.main && device.active) {
                TextButton(onClick = onMakePrimary, enabled = !busy) {
                    Text("Сделать основным", color = JBViolet, fontSize = 12.sp)
                }
            }
            if (!device.isApp) {
                TextButton(onClick = onRotate, enabled = !busy) {
                    Text("Сбросить пароль", color = JBTextSecondary, fontSize = 12.sp)
                }
            }
            TextButton(onClick = onRemove, enabled = !busy) {
                Text("Удалить", color = JBRed, fontSize = 12.sp)
            }
        }
    }
}

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("JB VPN", text))
    Toast.makeText(context, "Скопировано", Toast.LENGTH_SHORT).show()
}
