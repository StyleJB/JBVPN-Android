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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.data.model.SessionItem
import com.jbvpn.app.ui.SecurityStage
import com.jbvpn.app.ui.SecurityViewModel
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * «Пароль и устройства» — нативный экран безопасности аккаунта.
 *
 * Смена пароля в два шага: текущий пароль + новый → код на почту → код.
 * После смены сервер гасит остальные сеансы, текущий остаётся живым.
 * Ниже — список активных сеансов и две кнопки: «на других устройствах» и «везде».
 */
@Composable
fun SecurityScreen(
    vm: SecurityViewModel,
    onBack: () -> Unit,
    onLoggedOut: () -> Unit
) {
    val stage by vm.stage.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val info by vm.info.collectAsState()
    val email by vm.email.collectAsState()
    val cool by vm.cool.collectAsState()
    val triesLeft by vm.triesLeft.collectAsState()
    val sessions by vm.sessions.collectAsState()
    val sessionsLoading by vm.sessionsLoading.collectAsState()
    val changed by vm.changed.collectAsState()
    val loggedOut by vm.loggedOut.collectAsState()

    var curPwd by remember { mutableStateOf("") }
    var newPwd by remember { mutableStateOf("") }
    var newPwd2 by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var askRevokeAll by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(Unit) { vm.refresh() }

    // «Выйти везде» погасило и текущий сеанс — уводим на вход.
    androidx.compose.runtime.LaunchedEffect(loggedOut) {
        if (loggedOut) onLoggedOut()
    }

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
                "Безопасность",
                color = JBTextPrimary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(18.dp))

        /* ---------------- смена пароля ---------------- */
        SectionTitle("Смена пароля")
        NeonCard {
            if (changed) {
                Text("Пароль изменён", color = JBGreen, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Новый пароль действует сразу. Если это устройство осталось в списке ниже — " +
                        "остальные уже разлогинены.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = { vm.backToForm(); onBack() }) {
                    Text("Готово", color = JBViolet, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            } else if (stage == SecurityStage.FORM) {
                Text(
                    "Сначала подтвердите текущий пароль — код придёт на почту аккаунта. " +
                        "Открытый пароль нигде не хранится.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
                var showPwd_curPwd by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = curPwd,
                    onValueChange = { curPwd = it; vm.clearMessages() },
                    label = { Text("Текущий пароль") },
                    leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    singleLine = true,
                    visualTransformation = if (showPwd_curPwd) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPwd_curPwd = !showPwd_curPwd }) {
                            Icon(
                                imageVector = if (showPwd_curPwd) JbIcons.EyeOff else JbIcons.Eye,
                                contentDescription = if (showPwd_curPwd) "Скрыть пароль" else "Показать пароль",
                                tint = JBTextSecondary
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    colors = secFieldColors(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                var showPwd_newPwd by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = newPwd,
                    onValueChange = { newPwd = it; vm.clearMessages() },
                    label = { Text("Новый пароль (от 8 символов)") },
                    leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    singleLine = true,
                    visualTransformation = if (showPwd_newPwd) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPwd_newPwd = !showPwd_newPwd }) {
                            Icon(
                                imageVector = if (showPwd_newPwd) JbIcons.EyeOff else JbIcons.Eye,
                                contentDescription = if (showPwd_newPwd) "Скрыть пароль" else "Показать пароль",
                                tint = JBTextSecondary
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    colors = secFieldColors(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                var showPwd_newPwd2 by remember { mutableStateOf(false) }
                OutlinedTextField(
                    value = newPwd2,
                    onValueChange = { newPwd2 = it; vm.clearMessages() },
                    label = { Text("Повторите новый пароль") },
                    leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                    singleLine = true,
                    visualTransformation = if (showPwd_newPwd2) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPwd_newPwd2 = !showPwd_newPwd2 }) {
                            Icon(
                                imageVector = if (showPwd_newPwd2) JbIcons.EyeOff else JbIcons.Eye,
                                contentDescription = if (showPwd_newPwd2) "Скрыть пароль" else "Показать пароль",
                                tint = JBTextSecondary
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    colors = secFieldColors(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                SecPrimaryButton("ПОЛУЧИТЬ КОД", loading) {
                    vm.start(curPwd, newPwd, newPwd2)
                }
            } else {
                Text(
                    "Код отправлен на ${email.ifBlank { "почту" }}",
                    color = JBTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Введите 6 цифр из письма. Код действует 15 минут" +
                        if (triesLeft > 0) ", осталось попыток: $triesLeft" else ".",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.filter(Char::isDigit).take(8); vm.clearMessages() },
                    label = { Text("Код из письма") },
                    leadingIcon = { Icon(JbIcons.VpnKey, contentDescription = null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    colors = secFieldColors(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                SecPrimaryButton("СМЕНИТЬ ПАРОЛЬ", loading) { vm.confirm(code) }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    TextButton(onClick = { vm.resend() }, enabled = cool == 0 && !loading) {
                        Text(
                            if (cool > 0) "Отправить снова через $cool с" else "Отправить код ещё раз",
                            color = if (cool > 0) JBTextSecondary else JBPink,
                            fontSize = 13.sp
                        )
                    }
                    TextButton(onClick = { vm.cancel(); curPwd = ""; newPwd = ""; newPwd2 = ""; code = "" },
                        enabled = !loading) {
                        Text("Отмена", color = JBTextSecondary, fontSize = 13.sp)
                    }
                }
            }

            if (error != null) {
                Spacer(Modifier.height(10.dp))
                Text(error!!, color = JBRed, fontSize = 12.sp)
            }
            if (info != null && !changed) {
                Spacer(Modifier.height(10.dp))
                Text(info!!, color = JBGreen, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(18.dp))

        /* ---------------- активные сеансы ---------------- */
        SectionTitle("Активные сеансы")
        NeonCard {
            if (sessions.isEmpty()) {
                Text(
                    if (sessionsLoading) "Загрузка…" else "Других активных сеансов нет",
                    color = JBTextSecondary,
                    fontSize = 13.sp
                )
            } else {
                sessions.forEachIndexed { i, s ->
                    if (i > 0) Spacer(Modifier.height(10.dp))
                    SessionRow(s)
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "«Выйти на других устройствах» оставит вход только здесь. " +
                    "«Выйти везде» потребует ввести пароль заново на всех устройствах, включая это.",
                color = JBTextSecondary,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextAction(
                    "Выйти на других",
                    enabled = !sessionsLoading,
                    modifier = Modifier.weight(1f)
                ) { vm.revokeOthers() }
                OutlinedTextAction(
                    "Выйти везде",
                    enabled = !sessionsLoading,
                    danger = true,
                    modifier = Modifier.weight(1f)
                ) { askRevokeAll = true }
            }
        }

        Spacer(Modifier.height(28.dp))
    }

    if (askRevokeAll) {
        AlertDialog(
            onDismissRequest = { askRevokeAll = false },
            title = { Text("Выйти везде?") },
            text = {
                Text(
                    "Все сеансы будут закрыты, включая это устройство. " +
                        "Чтобы вернуться, понадобится e-mail и пароль."
                )
            },
            confirmButton = {
                TextButton(onClick = { askRevokeAll = false; vm.revokeAll() }) {
                    Text("Выйти везде", color = JBRed, fontWeight = FontWeight.Medium)
                }
            },
            dismissButton = {
                TextButton(onClick = { askRevokeAll = false }) {
                    Text("Остаться", color = JBTextSecondary)
                }
            },
            containerColor = JBBgCard
        )
    }
}

@Composable
private fun SessionRow(s: SessionItem) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0x1F7C4DFF)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                JbIcons.Shield,
                contentDescription = null,
                tint = if (s.current) JBGreen else JBCyan,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    s.device.ifBlank { "устройство" },
                    color = JBTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                if (s.current) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x2222E39A))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("это устройство", color = JBGreen, fontSize = 10.sp)
                    }
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "вход ${fmt(s.createdAt)} · действует до ${fmt(s.expiresAt)}",
                color = JBTextSecondary,
                fontSize = 11.sp
            )
        }
    }
}

@Composable
private fun OutlinedTextAction(
    text: String,
    enabled: Boolean = true,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val color = if (danger) JBRed else JBViolet
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Transparent)
            .border(1.dp, color.copy(alpha = if (enabled) 0.55f else 0.25f), RoundedCornerShape(14.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = color.copy(alpha = if (enabled) 1f else 0.5f), fontSize = 12.sp,
            fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SecPrimaryButton(text: String, loading: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = !loading,
        shape = RoundedCornerShape(50),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 15.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.linearGradient(listOf(JBViolet, JBPink)), RoundedCornerShape(50))
    ) {
        if (loading) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        } else {
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
    }
}

@Composable
private fun secFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = JBViolet,
    unfocusedBorderColor = JBBorder,
    focusedTextColor = JBTextPrimary,
    unfocusedTextColor = JBTextPrimary,
    focusedLabelColor = JBViolet,
    unfocusedLabelColor = JBTextSecondary,
    cursorColor = JBPink
)

private fun fmt(ts: Long): String {
    if (ts <= 0) return "—"
    val f = SimpleDateFormat("d MMM, HH:mm", Locale("ru"))
    return f.format(Date(ts * 1000))
}
