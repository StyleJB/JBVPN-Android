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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jbvpn.app.ui.SplitViewModel
import com.jbvpn.app.ui.components.AppIcon
import com.jbvpn.app.ui.theme.JBBgCard
import com.jbvpn.app.ui.theme.JBBorder
import com.jbvpn.app.ui.theme.JBPink
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBViolet

@Composable
fun SplitTunnelScreen(vm: SplitViewModel = viewModel()) {
    val apps by vm.filtered.collectAsState()
    val selected by vm.selected.collectAsState()
    val query by vm.query.collectAsState()
    val loading by vm.loading.collectAsState()
    val showSystem by vm.showSystem.collectAsState()
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            "Раздельное туннелирование",
            color = JBTextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Выбранные приложения будут ходить через VPN. Остальные — напрямую.",
            color = JBTextSecondary,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Показывать системные приложения", color = JBTextPrimary, fontSize = 13.sp)
                Text(
                    "Службы и компоненты без иконки в меню — для продвинутого выбора",
                    color = JBTextSecondary,
                    fontSize = 11.sp
                )
            }
            Switch(
                checked = showSystem,
                onCheckedChange = vm::setShowSystem,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                    checkedTrackColor = JBViolet,
                    uncheckedThumbColor = JBTextSecondary,
                    uncheckedTrackColor = JBBgCard
                )
            )
        }
        Text(
            "Список приложений читается заново при включении. После изменения выбора переподключите VPN.",
            color = JBTextSecondary,
            fontSize = 11.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
        )

        OutlinedTextField(
            value = query,
            onValueChange = vm::setQuery,
            placeholder = { Text("Поиск приложения", color = JBTextSecondary) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = JBTextSecondary) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    Icon(
                        Icons.Filled.Clear,
                        contentDescription = "Очистить",
                        tint = JBTextSecondary,
                        modifier = Modifier
                            .size(20.dp)
                            .clickable { vm.setQuery("") }
                    )
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = JBViolet,
                unfocusedBorderColor = JBBorder,
                focusedTextColor = JBTextPrimary,
                unfocusedTextColor = JBTextPrimary,
                cursorColor = JBPink
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Выбрано: ${selected.size}",
                color = JBTextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(start = 8.dp)
            )
            Row {
                TextButton(onClick = { vm.selectAll() }) {
                    Text("Выбрать все", color = JBViolet, fontSize = 13.sp)
                }
                TextButton(onClick = { vm.deselectAll() }) {
                    Text("Снять все", color = JBTextSecondary, fontSize = 13.sp)
                }
            }
        }

        if (loading) {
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
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(apps, key = { it.packageName }) { app ->
                val checked = app.packageName in selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(JBBgCard.copy(alpha = if (checked) 1f else 0.5f))
                        .clickable { vm.toggle(app.packageName, !checked) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppIcon(app.icon)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(app.label, color = JBTextPrimary, fontSize = 14.sp)
                        Text(
                            text = when {
                                app.isRu -> "российский сервис"
                                app.isSystem -> "системное · ${app.packageName}"
                                else -> app.packageName
                            },
                            color = JBTextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                    if (app.isRu) {
                        Text(
                            "RU",
                            color = JBPink,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(JBBgCard)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { vm.toggle(app.packageName, it) },
                        colors = CheckboxDefaults.colors(
                            checkedColor = JBViolet,
                            uncheckedColor = JBTextSecondary,
                            checkmarkColor = androidx.compose.ui.graphics.Color.White
                        )
                    )
                }
            }
            if (apps.isEmpty()) {
                item {
                    Text(
                        "Приложения не найдены",
                        color = JBTextSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}
