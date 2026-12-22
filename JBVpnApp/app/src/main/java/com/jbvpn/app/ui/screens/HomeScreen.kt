package com.jbvpn.app.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.core.UpdateInfo
import com.jbvpn.app.data.model.L2tpConn
import com.jbvpn.app.data.model.ServerDto
import com.jbvpn.app.data.store.AppSettings
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.L2tpExitState
import com.jbvpn.app.ui.L2tpExitStatus
import com.jbvpn.app.ui.components.NeonCard
import com.jbvpn.app.ui.components.SectionTitle
import com.jbvpn.app.ui.components.ShieldConnectButton
import com.jbvpn.app.ui.components.StatTile
import com.jbvpn.app.ui.components.formatSpeed
import com.jbvpn.app.ui.components.pingColor
import com.jbvpn.app.ui.icons.JbIcons
import com.jbvpn.app.ui.theme.JBAmber
import com.jbvpn.app.ui.theme.JBCyan
import com.jbvpn.app.ui.theme.JBGreen
import com.jbvpn.app.ui.theme.JBRed
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.util.IpMask
import com.jbvpn.app.vpn.ConnStatus
import com.jbvpn.app.vpn.engine.L2tpEngine

/** Тарифы на сайте: раздел с ценами (кнопка «Тарифы» на главном экране). */
private const val PRICING_URL = "https://jbvpn.art/#pricing"

@Composable
fun HomeScreen(
    vm: AppViewModel,
    onOpenServers: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenSpeedTest: () -> Unit = {}
) {
    val context = LocalContext.current
    val state by vm.vpnState.collectAsState()
    val server by vm.selectedServer.collectAsState()
    val settings by vm.settings.collectAsState()
    val l2tpNode by vm.l2tpPrompt.collectAsState()
    val l2tpConn by vm.conn.collectAsState()
    val l2tpExit by vm.l2tpExit.collectAsState()
    val profile by vm.profile.collectAsState()
    val ovpnReady by vm.ovpnReady.collectAsState()
    val deviceGate by vm.deviceGate.collectAsState()
    val update by vm.update.collectAsState()
    val slowNode by vm.slowNode.collectAsState()
    val loadError by vm.error.collectAsState()

    /*
     * Кнопка подключения неактивна, пока нечем подключаться:
     *  - для способа «OpenVPN» не сохранён .ovpn (его берут в профиле, «Мои файлы .ovpn»);
     *  - для остальных способов нет активного тарифа (подписки).
     *
     * Важно: .ovpn самодостаточен — логин и пароль устройства уже внутри файла.
     * Поэтому импортированный профиль поднимает туннель и без личного тарифа: так
     * работает файл, выданный на аккаунт владельца и переданный другому человеку.
     * Ограничение «один файл — одно устройство» при этом держит сервер.
     */
    val tariffActive = profile?.tariff?.active == true
    val needsOvpnProfile = settings.protocol == AppSettings.PROTO_OPENVPN
    val canConnect = if (needsOvpnProfile) ovpnReady else tariffActive
    // Идёт подключение: щит обязан оставаться нажимаемым — второе нажатие
    // отменяет перебор попыток (иначе на мёртвом транспорте экран «висит» минутами).
    val connecting = state.status == ConnStatus.CONNECTING

    // Разрешение VPN выдаётся системой (BIND_VPN_SERVICE) с показом бренда приложения.
    val vpnPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) vm.toggle(context)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
    ) {
        Spacer(Modifier.height(12.dp))

        /* --- Верхняя строка --- */
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    "JB VPN",
                    color = JBTextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
                StatusChip(state.status, state.verified)
            }
            Row {
                Icon(
                    JbIcons.Shield,
                    contentDescription = "Профиль",
                    tint = JBTextSecondary,
                    modifier = Modifier
                        .size(24.dp)
                        .clickable { onOpenProfile() }
                )
                Spacer(Modifier.width(18.dp))
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = "Настройки",
                    tint = JBTextSecondary,
                    modifier = Modifier
                        .size(24.dp)
                        .clickable { onOpenSettings() }
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        /* --- Щит --- */
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ShieldConnectButton(
                connected = state.isOn,
                busy = state.isBusy,
                connecting = connecting,
                // Пока идёт подключение, щит активен ВСЕГДА: это кнопка отмены,
                // и она не должна зависеть от тарифа/профиля.
                enabled = canConnect || connecting,
                onClick = {
                    if (connecting) {
                        // Отмена: то же самое нажатие останавливает попытки,
                        // гасит ядро и убирает службу — без запроса разрешения VPN.
                        vm.toggle(context)
                    } else {
                        val intent = com.jbvpn.app.vpn.VpnController.consentIntent(context)
                        if (intent != null) vpnPermission.launch(intent) else vm.toggle(context)
                    }
                }
            )
        }

        // Пока идёт подключение — объясняем, что щит можно нажать ещё раз.
        if (connecting) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Подбираю рабочий маршрут… нажмите щит ещё раз, чтобы отменить",
                color = JBTextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Подключаться нечем — объясняем причину. Если профиль вообще не загружен
        // из-за сети/кабинета, не показываем ложное «Нужен активный тариф»:
        // даём понятную ошибку и кнопку повтора.
        // Во время подключения карточку не показываем: щит работает как «отмена».
        if (!canConnect && !connecting) {
            Spacer(Modifier.height(14.dp))
            val noCabinet = !needsOvpnProfile && profile == null && !loadError.isNullOrBlank()
            NeonCard {
                Text(
                    text = when {
                        needsOvpnProfile -> "Нужен файл .ovpn"
                        noCabinet -> "Нет связи с кабинетом"
                        else -> "Нужен активный тариф"
                    },
                    color = JBTextPrimary,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when {
                        needsOvpnProfile ->
                            "Выбран способ подключения OpenVPN. Возьмите .ovpn в «Мои файлы .ovpn» " +
                                "в профиле — или переключитесь на JB VPN в настройках."
                        noCabinet ->
                            "Не удалось получить подписку: ${loadError ?: "сервер не ответил"}. " +
                                "Проверьте интернет (Wi-Fi или мобильные данные) и повторите — " +
                                "приложение автоматически пробует все входы кабинета."
                        else ->
                            "Кнопка подключения станет активной сразу после оплаты тарифа. " +
                                "Оформить можно на сайте jbvpn.art."
                    },
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(10.dp))
                TextButton(
                    onClick = {
                        if (noCabinet) {
                            vm.refresh(force = true)
                        } else {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(PRICING_URL))
                                )
                            }
                        }
                    },
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Text(
                        if (noCabinet) "Повторить" else "Тарифы на сайте →",
                        color = JBCyan, fontSize = 13.sp
                    )
                }
            }
        }

        // Файл .ovpn уже импортирован, а своего тарифа нет — это нормальный сценарий
        // (файл передан другом). Говорим прямо, что тариф не нужен и подключение доступно.
        if (needsOvpnProfile && ovpnReady && !tariffActive) {
            Spacer(Modifier.height(14.dp))
            NeonCard {
                Text("Подключение по файлу .ovpn", color = JBTextPrimary, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Личный тариф не нужен: профиль уже содержит доступ. " +
                        "Файл работает на одном устройстве — на втором он отключит первое.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        if (state.error != null && state.status == ConnStatus.FAILED) {
            NeonCard {
                Text("Не удалось подключиться", color = JBRed, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Text(state.error ?: "", color = JBTextSecondary, fontSize = 12.sp)
            }
            Spacer(Modifier.height(14.dp))
        }

        // После обрыва приложение само уводит на другой узел — говорим об этом прямо.
        if (state.failoverTo != null && state.status == ConnStatus.CONNECTED) {
            NeonCard {
                Text(
                    "Переключились на ${state.failoverTo}",
                    color = JBGreen,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        /* --- Статистика --- */
        SectionTitle("Соединение")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                icon = JbIcons.Check,
                label = "Ваш IP",
                value = IpMask.displayOr(
                    state.exitIp,
                    if (state.isOn) "неизвестен" else "—"
                ),
                valueColor = if (state.isOn) JBCyan else JBTextSecondary,
                neon = state.isOn,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                icon = JbIcons.Dns,
                label = "Сервер",
                value = server?.country ?: "—",
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(10.dp))
        // Скорость входящего/исходящего трафика в реальном времени (обновление раз в секунду).
        // Пока счётчики ядра ещё не пришли, показываем «…», а не «0 Б/с» — иначе выглядит,
        // будто трафик не идёт вовсе; когда туннель выключен — «—».
        val trafficMeasured = state.downHistory.isNotEmpty() || state.upHistory.isNotEmpty()
        // Счётчики не читаются и это уже подтверждено (5+ неудач подряд) — пишем «н/д»,
        // а не вечные «…». Иначе экран не отличает «ещё не пришло» от «статистика
        // сломана», и жалоба «не показывает трафик» приходит без единой зацепки.
        val statsBroken = state.isOn && !trafficMeasured && !state.statsOk && !state.statsError.isNullOrBlank()
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                icon = JbIcons.ArrowDownward,
                label = "Входящий",
                value = when {
                    !state.isOn -> "—"
                    statsBroken -> "н/д"
                    !trafficMeasured -> "…"
                    else -> formatSpeed(state.downBytesPerSec)
                },
                valueColor = if (state.isOn) JBCyan else JBTextSecondary,
                neon = state.isOn,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                icon = JbIcons.ArrowUpward,
                label = "Исходящий",
                value = when {
                    !state.isOn -> "—"
                    statsBroken -> "н/д"
                    !trafficMeasured -> "…"
                    else -> formatSpeed(state.upBytesPerSec)
                },
                valueColor = if (state.isOn) JBGreen else JBTextSecondary,
                neon = state.isOn,
                modifier = Modifier.weight(1f)
            )
        }
        if (statsBroken) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Счётчики ядра недоступны: ${state.statsError?.take(90)} — " +
                    "подробности в «Диагностике»",
                color = JBAmber,
                fontSize = 11.sp
            )
        }

        // График последних замеров: видно, что трафик реально ходит, а не «просто статус».
        if (state.isOn || state.downHistory.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            NeonCard {
                Text("Скорость за последние ${maxOf(state.downHistory.size, state.upHistory.size)} с",
                    color = JBTextSecondary, fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                SpeedGraph(state.downHistory, state.upHistory, state.isOn)
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --- Тест скорости: пинг/скорость через сам туннель --- */
        SectionTitle("Качество соединения")
        NeonCard(modifier = Modifier.clickable { onOpenSpeedTest() }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Тест скорости",
                        color = JBTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        when {
                            state.lastPingMs > 0 ->
                                "Пинг ${state.lastPingMs} мс · скорость и потери"
                            state.isOn -> "Проверить пинг, скорость и потери через VPN"
                            else -> "Пинг и скорость — до подключения покажет прямое соединение"
                        },
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                val ping = state.lastPingMs
                Box(
                    modifier = Modifier
                        .background(Color(0x14101829), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (state.isOn && ping > 0) "$ping мс" else "→",
                        color = if (state.isOn && ping > 0) pingColor(ping) else JBCyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        /* --- Выбор сервера --- */
        SectionTitle("Локация")
        NeonCard(modifier = Modifier.clickable { onOpenServers() }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = server?.title ?: "Сервер не выбран",
                        color = JBTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = buildString {
                            if (settings.autoServer) append("Автовыбор · ")
                            append(when {
                                settings.splitTunnelEnabled -> "Split tunneling ВКЛ"
                                settings.openRuApps -> "Весь трафик через VPN, кроме RU-сервисов"
                                else -> "Весь трафик через VPN"
                            })
                        },
                        color = JBTextSecondary,
                        fontSize = 12.sp
                    )
                }
                if (server != null) {
                    val ping = server?.ping ?: 0
                    Box(
                        modifier = Modifier
                            .background(Color(0x14101829), RoundedCornerShape(50))
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (ping > 0) "$ping мс" else "—",
                            color = pingColor(ping),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(28.dp))
    }

    // Выбран встроенный узел (Франкфурт, L2TP/IPsec): приложение не может поднять
    // этот туннель само — показываем параметры и открываем системный экран VPN.
    deviceGate?.let { gate ->
        DeviceLimitDialog(
            gate = gate,
            onOpenCabinet = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(gate.cabinetUrl)))
                }
                vm.dismissDeviceGate()
            },
            onRetry = {
                vm.dismissDeviceGate()
                vm.toggle(context)
            },
            onDismiss = { vm.dismissDeviceGate() }
        )
    }

    // Вышла новая версия — предлагаем скачать. Проверка тихая: нет сети, сервер
    // молчит или версия та же — диалога нет вовсе, приложение работает как обычно.
    update?.let { u ->
        UpdateDialog(
            info = u,
            onDownload = {
                vm.openUpdate(context)
                vm.dismissUpdate()
            },
            onDismiss = { vm.dismissUpdate() }
        )
    }

    // Выбранный узел живой, но в разы медленнее другого — предлагаем, не навязываем.
    slowNode?.let { (cur, best) ->
        SlowNodeDialog(
            current = cur,
            better = best,
            onSwitch = { vm.acceptSlowNode() },
            onDismiss = { vm.dismissSlowNode() }
        )
    }

    l2tpNode?.let { node ->
        L2tpDialog(
            node = node,
            conn = l2tpConn,
            exit = l2tpExit,
            onCheck = { vm.checkL2tpExit(node) },
            onRefresh = { vm.refresh() },
            onOpenSettings = { L2tpEngine.settingsIntent(context).let { context.startActivity(it) } },
            onDismiss = { vm.dismissL2tp() }
        )
    }
}

/**
 * Индикатор в левом верхнем углу: ОНЛАЙН, когда туннель поднят, и ОФЛАЙН во всех
 * остальных случаях (в т.ч. обрыв/ошибка — никакой красной «ОШИБКА» здесь больше нет).
 * «ОНЛАЙН» зелёным ставим только у ПОДТВЕРЖДЁННОГО туннеля: если выход узнать не
 * удалось или он не совпал с выбранным узлом, честно показываем «НЕ ПРОВЕРЕН»
 * (раньше здесь горело зелёное «ОНЛАЙН» на полностью мёртвом туннеле).
 */
@Composable
private fun StatusChip(status: ConnStatus, verified: Boolean) {
    val (text, color) = when (status) {
        ConnStatus.CONNECTED ->
            if (verified) "ОНЛАЙН" to JBGreen
            else "ОНЛАЙН · НЕ ПРОВЕРЕН" to JBAmber
        ConnStatus.CONNECTING -> "ПОДКЛЮЧЕНИЕ…" to JBAmber
        else -> "ОФЛАЙН" to JBTextSecondary
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(RoundedCornerShape(50))
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            letterSpacing = 1.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Start
        )
    }
}

private fun copyToClipboard(context: Context, label: String, value: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, value))
}

/**
 * Мини-график входящего (голубой) и исходящего (зелёный) трафика.
 * Данные приходят из счётчиков ядра раз в секунду, история — 40 замеров.
 */
@Composable
private fun SpeedGraph(down: List<Long>, up: List<Long>, active: Boolean) {
    val peak = maxOf(down.maxOrNull() ?: 0L, up.maxOrNull() ?: 0L, 512L).toFloat()
    val downColor = if (active) JBCyan else JBTextSecondary
    val upColor = if (active) JBGreen else JBTextSecondary
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
    ) {
        val w = size.width
        val h = size.height
        fun drawSeries(values: List<Long>, color: Color) {
            if (values.size < 2) return
            val step = w / (values.size - 1).toFloat()
            val path = Path()
            values.forEachIndexed { i, v ->
                val x = i * step
                val y = h - (v / peak) * h
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(width = 3f))
        }
        drawSeries(down, downColor)
        drawSeries(up, upColor)
    }
}

/**
 * Выбранный узел живой, но в разы медленнее другого. Показываем цифры и даём
 * выбрать: задержка до узла — это пол скорости отклика, и разница «50 мс против
 * 300» чувствуется сильнее, чем любая настройка в приложении.
 */
@Composable
private fun SlowNodeDialog(
    current: ServerDto,
    better: ServerDto,
    onSwitch: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Есть узел быстрее",
                color = JBTextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp
            )
        },
        text = {
            Column {
                Text(
                    "«${current.title}» отвечает за ${current.ping} мс, «${better.title}» — за ${better.ping} мс.",
                    color = JBTextPrimary,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Чем меньше задержка до узла, тем отзывчивее интернет. Трафик и подписка не меняются.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSwitch) {
                Text("Переключить", color = JBCyan, fontWeight = FontWeight.Medium)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Оставить", color = JBTextSecondary, fontWeight = FontWeight.Medium)
            }
        }
    )
}

/**
 * Предложение обновиться. Ничего не навязываем: «Позже» закрывает диалог до
 * следующей проверки (через 12 ч), «Скачать» открывает страницу загрузки в
 * браузере — APK ставится поверх, настройки и подписка сохраняются.
 */
@Composable
private fun UpdateDialog(
    info: UpdateInfo,
    onDownload: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Доступна версия ${info.versionName}",
                color = JBTextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp
            )
        },
        text = {
            Column {
                Text(
                    if (info.notes.isNullOrBlank())
                        "Вышло обновление JB VPN. Ставится поверх текущей версии — настройки и подписка сохранятся."
                    else info.notes,
                    color = JBTextPrimary,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "У вас установлена ${com.jbvpn.app.BuildConfig.VERSION_NAME}.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDownload) {
                Text("Скачать", color = JBCyan, fontWeight = FontWeight.Medium)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Позже", color = JBTextSecondary, fontWeight = FontWeight.Medium)
            }
        }
    )
}

/**
 * Отказ во входе: слоты тарифа заняты другими устройствами. Не выбиваем чужую
 * сессию молча — просим освободить слот в кабинете и повторить.
 */
@Composable
private fun DeviceLimitDialog(
    gate: AppViewModel.DeviceGate,
    onOpenCabinet: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Все устройства заняты",
                color = JBTextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp
            )
        },
        text = {
            Column {
                Text(
                    if (gate.limit > 0)
                        "По тарифу доступно ${gate.limit} ${slotsWord(gate.limit)}, и все они уже используются."
                    else
                        "Лимит устройств по тарифу исчерпан.",
                    color = JBTextPrimary,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Этот телефон не подключён. Откройте кабинет → «Устройства», завершите сессию ненужного устройства и нажмите «Повторить». Чужие подключения мы не отключаем автоматически.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenCabinet) {
                Text("Открыть кабинет", color = JBCyan, fontWeight = FontWeight.Medium)
            }
        },
        dismissButton = {
            TextButton(onClick = onRetry) {
                Text("Повторить", color = JBCyan, fontWeight = FontWeight.Medium)
            }
        }
    )
}

/** «1 устройство / 3 устройства / 5 устройств» без кривых форм. */
private fun slotsWord(n: Int): String {
    val tail = n % 100
    val last = n % 10
    return when {
        tail in 11..14 -> "устройств"
        last == 1 -> "устройство"
        last in 2..4 -> "устройства"
        else -> "устройств"
    }
}

/**
 * Параметры встроенного L2TP/IPsec-узла. Приложение не может поднять этот туннель
 * само (Android VpnService не умеет L2TP) — показываем данные для ручного профиля
 * и ведём в системный экран «VPN».
 */
@Composable
private fun L2tpDialog(
    node: ServerDto,
    conn: L2tpConn?,
    exit: L2tpExitState,
    onCheck: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val place = listOfNotNull(
        node.country.takeIf { it.isNotBlank() },
        node.city?.takeIf { it.isNotBlank() }
    ).joinToString(" · ")

    // Диалог открылся — сразу сверяем фактический выход с exit_ip узла: пользователь
    // часто возвращается сюда уже с поднятым в системных настройках профилем.
    LaunchedEffect(node.sid) { onCheck() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Подключение L2TP/IPsec",
                color = JBTextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp
            )
        },
        text = {
            Column {
                if (place.isNotBlank()) {
                    Text(place, color = JBCyan, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    "Встроенный узел. Android не поднимает L2TP/IPsec через приложение — добавьте профиль один раз в системных настройках VPN и подключайтесь там.",
                    color = JBTextSecondary,
                    fontSize = 12.sp
                )
                Spacer(Modifier.height(14.dp))

                if (conn == null) {
                    Text(
                        "Параметры появятся после активации подписки. Обновите профиль.",
                        color = JBAmber,
                        fontSize = 13.sp
                    )
                } else {
                    L2tpRow(context, "Сервер", conn.server)
                    L2tpRow(context, "Тип", "L2TP/IPsec PSK")
                    L2tpRow(context, "Логин", conn.login)
                    L2tpRow(context, "Пароль", conn.password)
                    L2tpRow(context, "IPsec PSK", conn.psk)
                    node.exitIp?.takeIf { it.isNotBlank() }?.let { exitIp ->
                        L2tpRow(
                            context,
                            "Выход",
                            listOfNotNull(IpMask.MASKED, node.countryCode?.takeIf { it.isNotBlank() })
                                .joinToString(" · ")
                        )
                    }
                    if (conn.personal) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Логин и пароль персональные — не передавайте их другим.",
                            color = JBTextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Нажмите на значение, чтобы скопировать.",
                        color = JBTextSecondary,
                        fontSize = 11.sp
                    )
                }

                // Проверка выхода. Приложение не поднимает L2TP само, поэтому
                // единственный честный способ убедиться, что трафик действительно
                // идёт через узел, — сверить фактический внешний IP (его сообщает
                // сервер) с exit_ip узла из конфига.
                if (conn != null && !node.exitIp.isNullOrBlank()) {
                    Spacer(Modifier.height(14.dp))
                    ExitCheckBlock(exit, onCheck)
                }
            }
        },
        confirmButton = {
            if (conn != null) {
                TextButton(onClick = onOpenSettings) {
                    Text("Открыть настройки VPN", color = JBCyan, fontWeight = FontWeight.Medium)
                }
            } else {
                TextButton(onClick = onRefresh) {
                    Text("Обновить", color = JBCyan, fontWeight = FontWeight.Medium)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Закрыть", color = JBTextSecondary)
            }
        }
    )
}

@Composable
private fun ExitCheckBlock(exit: L2tpExitState, onCheck: () -> Unit) {
    val checking = exit.status == L2tpExitStatus.IDLE || exit.status == L2tpExitStatus.CHECKING
    val text: String
    val color: Color
    when (exit.status) {
        L2tpExitStatus.IDLE, L2tpExitStatus.CHECKING -> {
            text = "Проверяю фактический выход…"
            color = JBTextSecondary
        }
        L2tpExitStatus.OK -> {
            text = "Выход совпадает с узлом — трафик идёт через него"
            color = JBGreen
        }
        L2tpExitStatus.MISMATCH -> {
            text = "Узел обещает другой адрес, а фактический выход отличается — " +
                "профиль подключён не к нашему серверу"
            color = JBAmber
        }
        L2tpExitStatus.NO_VPN -> {
            text = "Профиль L2TP ещё не включён: трафик идёт без туннеля. " +
                "Добавьте профиль в настройках и проверьте снова."
            color = JBAmber
        }
        L2tpExitStatus.UNKNOWN -> {
            text = "Не удалось проверить выход — попробуйте ещё раз"
            color = JBTextSecondary
        }
    }
    Text(text, color = color, fontSize = 12.sp)
    TextButton(onClick = onCheck, enabled = !checking) {
        Text(
            if (checking) "Проверяю…" else "Проверить выход",
            color = if (checking) JBTextSecondary else JBCyan,
            fontSize = 13.sp
        )
    }
}

@Composable
private fun L2tpRow(context: Context, label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { copyToClipboard(context, label, value) }
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = JBTextSecondary, fontSize = 12.sp)
        Spacer(Modifier.width(16.dp))
        Text(
            value,
            color = JBTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}
