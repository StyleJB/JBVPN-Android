package com.jbvpn.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbvpn.app.ui.theme.JBBgCard
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBPink
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet

@Composable
fun NeonCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(JBBgCard)
            .border(BorderStroke(1.dp, JBBorder), RoundedCornerShape(20.dp))
            .padding(16.dp),
        content = content
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        color = JBTextSecondary,
        fontSize = 11.sp,
        letterSpacing = 2.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier.padding(start = 4.dp, bottom = 8.dp)
    )
}

@Composable
fun StatTile(
    icon: ImageVector,
    label: String,
    value: String,
    valueColor: Color = JBTextPrimary,
    /**
     * Когда true — надпись горит неоном (галочка + значение светятся).
     * Когда false — плитка «тухнет»: приглушённый цвет без свечения.
     * Используется для синхронного с щитом индикатора «зашифровано».
     */
    neon: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(JBBgCard)
            .border(
                BorderStroke(
                    1.dp,
                    if (neon) valueColor.copy(alpha = 0.45f) else JBBorder
                ),
                RoundedCornerShape(16.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (neon) valueColor else JBPink,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(label, color = JBTextSecondary, fontSize = 11.sp, letterSpacing = 1.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            value,
            color = valueColor,
            fontSize = 17.sp,
            fontWeight = if (neon) FontWeight.SemiBold else FontWeight.Medium,
            style = TextStyle(
                shadow = if (neon) {
                    Shadow(color = valueColor.copy(alpha = 0.85f), blurRadius = 14f)
                } else {
                    null
                }
            )
        )
    }
}

@Composable
fun SettingSwitch(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = if (enabled) JBTextPrimary else JBTextSecondary, fontSize = 15.sp)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, color = JBTextSecondary, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = JBViolet,
                uncheckedThumbColor = JBTextSecondary,
                uncheckedTrackColor = JBBgCard,
                uncheckedBorderColor = JBBorder
            )
        )
    }
}

@Composable
fun GradientPill(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Brush.linearGradient(listOf(JBViolet, JBPink)))
            .padding(horizontal = 12.dp, vertical = 5.dp)
    )
}

/* ------------------------- Форматтеры ------------------------- */

fun formatSpeed(bytesPerSec: Long): String {
    val b = bytesPerSec.coerceAtLeast(0)
    return when {
        b < 1024 -> "$b Б/с"
        b < 1024 * 1024 -> String.format("%.1f КБ/с", b / 1024.0)
        else -> String.format("%.1f МБ/с", b / (1024.0 * 1024.0))
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes Б"
    bytes < 1024L * 1024 -> String.format("%.1f КБ", bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> String.format("%.1f МБ", bytes / (1024.0 * 1024.0))
    else -> String.format("%.2f ГБ", bytes / (1024.0 * 1024.0 * 1024.0))
}

fun formatDuration(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
}

fun pingColor(ping: Int): Color = when {
    ping <= 0 -> JBTextSecondary
    ping < 60 -> Color(0xFF22E39A)
    ping < 140 -> Color(0xFFFFB020)
    else -> Color(0xFFFF4D6D)
}
