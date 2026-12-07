package com.jbvpn.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Lock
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.BuildConfig
import com.jbvpn.app.R
import com.jbvpn.app.ui.AuthStage
import com.jbvpn.app.ui.AuthViewModel
import com.jbvpn.app.ui.icons.JbIcons
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBGreen
import com.jbvpn.app.ui.theme.JBPink
import com.jbvpn.app.ui.theme.JBRed
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet

@Composable
fun LoginScreen(
    vm: AuthViewModel,
    onLoggedIn: () -> Unit
) {
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val info by vm.info.collectAsState()
    val loggedIn by vm.loggedIn.collectAsState()
    val stage by vm.stage.collectAsState()
    val pendingEmail by vm.pendingEmail.collectAsState()
    val tgLink by vm.tgLink.collectAsState()
    val resetEmail by vm.resetEmail.collectAsState()
    val resetCodeSent by vm.resetCodeSent.collectAsState()

    val context = LocalContext.current

    LaunchedEffect(loggedIn) { if (loggedIn) onLoggedIn() }

    // Deep-link подтверждения через Telegram — открываем браузером/приложением.
    LaunchedEffect(tgLink) {
        val link = tgLink
        if (!link.isNullOrBlank()) {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ВАЖНО: здесь только растровый ресурс (PNG).
            // painterResource(R.mipmap.ic_launcher) использовать НЕЛЬЗЯ: на API 26+
            // этот mipmap разрешается в adaptive-icon XML (res/mipmap-anydpi-v26/),
            // а векторный парсер Compose падает с IllegalArgumentException
            // "<VectorGraphic> tag requires viewportWidth > 0" и приложение
            // закрывается сразу после сплэша.
            Image(
                painter = painterResource(R.drawable.logo_jb),
                contentDescription = null,
                modifier = Modifier
                    .size(128.dp)
                    .clip(RoundedCornerShape(28.dp))
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "JB VPN",
                color = JBTextPrimary,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "версия " + BuildConfig.VERSION_NAME,
                color = JBTextSecondary,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(6.dp))

            if (stage == AuthStage.VERIFY) {
                VerifyBlock(
                    vm = vm,
                    pendingEmail = pendingEmail,
                    loading = loading,
                    info = info,
                    error = error
                )
            } else if (stage == AuthStage.RESET) {
                ResetBlock(
                    vm = vm,
                    resetEmail = resetEmail,
                    codeSent = resetCodeSent,
                    loading = loading,
                    info = info,
                    error = error
                )
            } else {
                CredentialsBlock(
                    vm = vm,
                    loading = loading,
                    info = info,
                    error = error
                )
            }
        }
    }
}

/* ============================ Шаг 1: вход / регистрация ============================ */

@Composable
private fun CredentialsBlock(
    vm: AuthViewModel,
    loading: Boolean,
    info: String?,
    error: String?
) {
    var registerMode by remember { mutableStateOf(false) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }
    var referral by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }

    Text(
        text = if (registerMode) "Создайте аккаунт" else "Вход в личный кабинет",
        color = JBTextSecondary,
        fontSize = 14.sp
    )
    Spacer(Modifier.height(28.dp))

    OutlinedTextField(
        value = email,
        onValueChange = { email = it; vm.clearMessages() },
        label = { Text("E-mail") },
        leadingIcon = { Icon(Icons.Filled.Email, contentDescription = null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        colors = fieldColors(),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(12.dp))
    var showPwd_password by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = password,
        onValueChange = { password = it; mismatch = false; vm.clearMessages() },
        label = { Text(if (registerMode) "Пароль (от 8 символов)" else "Пароль") },
        leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
        singleLine = true,
        visualTransformation = if (showPwd_password) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { showPwd_password = !showPwd_password }) {
                Icon(
                    imageVector = if (showPwd_password) JbIcons.EyeOff else JbIcons.Eye,
                    contentDescription = if (showPwd_password) "Скрыть пароль" else "Показать пароль",
                    tint = JBTextSecondary
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = if (registerMode) ImeAction.Next else ImeAction.Done
        ),
        colors = fieldColors(),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    )

    if (registerMode) {
        // Пароль вводится дважды: опечатка в единственном поле запирает человека
        // в аккаунте, куда он сам войти не может (почта подтверждена, сброс — письмом).
        Spacer(Modifier.height(12.dp))
        var showPwd_password2 by remember { mutableStateOf(false) }
        OutlinedTextField(
            value = password2,
            onValueChange = { password2 = it; mismatch = false; vm.clearMessages() },
            label = { Text("Повторите пароль") },
            leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
            singleLine = true,
            isError = mismatch,
            visualTransformation = if (showPwd_password2) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showPwd_password2 = !showPwd_password2 }) {
                    Icon(
                        imageVector = if (showPwd_password2) JbIcons.EyeOff else JbIcons.Eye,
                        contentDescription = if (showPwd_password2) "Скрыть пароль" else "Показать пароль",
                        tint = JBTextSecondary
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            colors = fieldColors(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (mismatch) {
            Spacer(Modifier.height(6.dp))
            Text("Пароли не совпадают", color = JBRed, fontSize = 12.sp)
        }

        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = referral,
            onValueChange = { referral = it },
            label = { Text("Код приглашения (необязательно)") },
            supportingText = { Text("Можно оставить пустым", fontSize = 11.sp) },
            leadingIcon = { Icon(JbIcons.PersonAdd, contentDescription = null) },
            singleLine = true,
            colors = fieldColors(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (error != null) {
        Spacer(Modifier.height(14.dp))
        Text(error, color = JBRed, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
    if (info != null) {
        Spacer(Modifier.height(14.dp))
        Text(info, color = JBGreen, fontSize = 13.sp, textAlign = TextAlign.Center)
    }

    Spacer(Modifier.height(22.dp))
    GradientButton(
        text = if (registerMode) "ЗАРЕГИСТРИРОВАТЬСЯ" else "ВОЙТИ",
        loading = loading
    ) {
        if (registerMode) {
            if (password != password2) {
                mismatch = true
            } else {
                vm.register(email, password, referral.ifBlank { null })
            }
        } else {
            vm.login(email, password)
        }
    }

    if (!registerMode) {
        TextButton(onClick = { vm.openReset(email) }, enabled = !loading) {
            Text("Забыли пароль?", color = JBTextSecondary, fontSize = 13.sp)
        }
    }

    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = if (registerMode) "Уже есть аккаунт?" else "Нет аккаунта?",
            color = JBTextSecondary,
            fontSize = 13.sp
        )
        TextButton(onClick = { registerMode = !registerMode; vm.clearMessages() }) {
            Text(
                text = if (registerMode) "Войти" else "Создать",
                color = JBPink,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/* ============================ Шаг 2: код из письма ============================ */

@Composable
private fun VerifyBlock(
    vm: AuthViewModel,
    pendingEmail: String,
    loading: Boolean,
    info: String?,
    error: String?
) {
    var code by remember { mutableStateOf("") }

    Text(
        text = "Подтверждение почты",
        color = JBTextPrimary,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = "Введите код из письма, отправленного на\n$pendingEmail",
        color = JBTextSecondary,
        fontSize = 13.sp,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(24.dp))

    OutlinedTextField(
        value = code,
        onValueChange = { code = it.filter(Char::isDigit).take(8); vm.clearMessages() },
        label = { Text("Код из письма") },
        leadingIcon = { Icon(JbIcons.VpnKey, contentDescription = null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        colors = fieldColors(),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    )

    if (error != null) {
        Spacer(Modifier.height(14.dp))
        Text(error, color = JBRed, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
    if (info != null) {
        Spacer(Modifier.height(14.dp))
        Text(info, color = JBGreen, fontSize = 13.sp, textAlign = TextAlign.Center)
    }

    Spacer(Modifier.height(22.dp))
    GradientButton(text = "ПОДТВЕРДИТЬ", loading = loading) { vm.verify(code) }

    Spacer(Modifier.height(6.dp))
    TextButton(onClick = { vm.resend() }, enabled = !loading) {
        Text("Отправить код ещё раз", color = JBPink, fontSize = 13.sp)
    }
    TextButton(onClick = { vm.requestTelegramVerify() }, enabled = !loading) {
        Text("Подтвердить через Telegram", color = JBViolet, fontSize = 13.sp)
    }
    TextButton(onClick = { vm.requestMaxVerify() }, enabled = !loading) {
        Text("Подтвердить через MAX", color = JBViolet, fontSize = 13.sp)
    }
    TextButton(onClick = { vm.backToCredentials() }, enabled = !loading) {
        Text("← Назад ко входу", color = JBTextSecondary, fontSize = 13.sp)
    }
}

/* ============================ Шаг 3: сброс пароля ============================ */

@Composable
private fun ResetBlock(
    vm: AuthViewModel,
    resetEmail: String,
    codeSent: Boolean,
    loading: Boolean,
    info: String?,
    error: String?
) {
    var email by remember { mutableStateOf(resetEmail) }
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var password2 by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }

    Text(
        text = "Сброс пароля",
        color = JBTextPrimary,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = if (codeSent) {
            "Введите код из письма с $resetEmail и придумайте новый пароль"
        } else {
            "Укажите e-mail аккаунта — пришлём код для смены пароля"
        },
        color = JBTextSecondary,
        fontSize = 13.sp,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(24.dp))

    OutlinedTextField(
        value = email,
        onValueChange = { email = it; vm.clearMessages() },
        label = { Text("E-mail") },
        leadingIcon = { Icon(Icons.Filled.Email, contentDescription = null) },
        singleLine = true,
        enabled = !codeSent,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        colors = fieldColors(),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    )

    if (codeSent) {
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.filter(Char::isDigit).take(8); vm.clearMessages() },
            label = { Text("Код из письма") },
            leadingIcon = { Icon(JbIcons.VpnKey, contentDescription = null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
            colors = fieldColors(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        var showPwd_password3 by remember { mutableStateOf(false) }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it; mismatch = false; vm.clearMessages() },
            label = { Text("Новый пароль (от 8 символов)") },
            leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
            singleLine = true,
            visualTransformation = if (showPwd_password3) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showPwd_password3 = !showPwd_password3 }) {
                    Icon(
                        imageVector = if (showPwd_password3) JbIcons.EyeOff else JbIcons.Eye,
                        contentDescription = if (showPwd_password3) "Скрыть пароль" else "Показать пароль",
                        tint = JBTextSecondary
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
            colors = fieldColors(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        var showPwd_password22 by remember { mutableStateOf(false) }
        OutlinedTextField(
            value = password2,
            onValueChange = { password2 = it; mismatch = false; vm.clearMessages() },
            label = { Text("Повторите новый пароль") },
            leadingIcon = { Icon(Icons.Filled.Lock, contentDescription = null) },
            singleLine = true,
            isError = mismatch,
            visualTransformation = if (showPwd_password22) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showPwd_password22 = !showPwd_password22 }) {
                    Icon(
                        imageVector = if (showPwd_password22) JbIcons.EyeOff else JbIcons.Eye,
                        contentDescription = if (showPwd_password22) "Скрыть пароль" else "Показать пароль",
                        tint = JBTextSecondary
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            colors = fieldColors(),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (mismatch) {
            Spacer(Modifier.height(6.dp))
            Text("Пароли не совпадают", color = JBRed, fontSize = 12.sp)
        }
    }

    if (error != null) {
        Spacer(Modifier.height(14.dp))
        Text(error, color = JBRed, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
    if (info != null) {
        Spacer(Modifier.height(14.dp))
        Text(info, color = JBGreen, fontSize = 13.sp, textAlign = TextAlign.Center)
    }

    Spacer(Modifier.height(22.dp))
    if (codeSent) {
        GradientButton(text = "СМЕНИТЬ ПАРОЛЬ", loading = loading) {
            if (password != password2) mismatch = true
            else vm.confirmReset(resetEmail, code, password, password2)
        }
        Spacer(Modifier.height(6.dp))
        TextButton(onClick = { vm.resendReset() }, enabled = !loading) {
            Text("Отправить код ещё раз", color = JBPink, fontSize = 13.sp)
        }
    } else {
        GradientButton(text = "ПОЛУЧИТЬ КОД", loading = loading) { vm.startReset(email) }
    }

    TextButton(onClick = { vm.cancelReset() }, enabled = !loading) {
        Text("← Назад ко входу", color = JBTextSecondary, fontSize = 13.sp)
    }
}

/* ============================ Общие элементы ============================ */

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = JBViolet,
    unfocusedBorderColor = JBBorder,
    focusedTextColor = JBTextPrimary,
    unfocusedTextColor = JBTextPrimary,
    focusedLabelColor = JBViolet,
    unfocusedLabelColor = JBTextSecondary,
    cursorColor = JBPink
)

@Composable
private fun GradientButton(text: String, loading: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = !loading,
        shape = RoundedCornerShape(50),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 15.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
        modifier = Modifier
            .fillMaxWidth()
            .background(
                brush = Brush.linearGradient(listOf(JBViolet, JBPink)),
                shape = RoundedCornerShape(50)
            )
    ) {
        if (loading) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        } else {
            Text(text, color = Color.White, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
    }
}
