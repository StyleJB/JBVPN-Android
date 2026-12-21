package com.jbvpn.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.jbvpn.app.core.ServiceLocator
import com.jbvpn.app.core.Startup
import com.jbvpn.app.ui.AppViewModel
import com.jbvpn.app.ui.AuthViewModel
import com.jbvpn.app.ui.SecurityViewModel
import com.jbvpn.app.ui.icons.JbIcons
import com.jbvpn.app.ui.screens.HomeScreen
import com.jbvpn.app.ui.screens.DiagnosticsScreen
import com.jbvpn.app.ui.screens.LoginScreen
import com.jbvpn.app.ui.screens.ProfileScreen
import com.jbvpn.app.ui.screens.SecurityScreen
import com.jbvpn.app.ui.screens.ServersScreen
import com.jbvpn.app.ui.screens.SettingsScreen
import com.jbvpn.app.ui.screens.SplitTunnelScreen
import com.jbvpn.app.ui.screens.SpeedTestScreen
import com.jbvpn.app.ui.theme.JBBg
import com.jbvpn.app.ui.theme.JBBgElevated
import com.jbvpn.app.ui.theme.JBTextPrimary
import com.jbvpn.app.ui.theme.JBTextSecondary
import com.jbvpn.app.ui.theme.JBVpnTheme
import com.jbvpn.app.ui.theme.JBViolet

private const val ROUTE_LOGIN = "login"
private const val ROUTE_HOME = "home"
private const val ROUTE_SERVERS = "servers"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_SPLIT = "split"
private const val ROUTE_PROFILE = "profile"
private const val ROUTE_DIAG = "diagnostics"
private const val ROUTE_SPEED = "speedtest"
private const val ROUTE_SECURITY = "security"

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Короткая диагностика при запуске: если инициализация где-то упала,
        // это видно сразу в самом приложении, без adb и файлов.
        runCatching {
            Toast.makeText(
                this,
                "JB VPN ${BuildConfig.VERSION_NAME} • ${Startup.status()}",
                Toast.LENGTH_LONG
            ).show()
        }

        // Android 13+ — разрешение на уведомления (статус соединения в шторке)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }

        // Энергосбережение: Doze и App Standby усыпляют фоновую службу — туннель
        // при этом числится поднятым, а счётчики стоят на 0 Б/с. Просим исключение.
        askBatteryExemptionOnce()

        setContent {
            JBVpnTheme {
                val authVm: AuthViewModel = viewModel()
                val appVm: AppViewModel = viewModel()
                val loggedIn by authVm.loggedIn.collectAsState()

                // Возврат в приложение после сна/смены сети: подписка и каталог
                // узлов могли устареть, а WS-хост — смениться. Без этого экран
                // показывал старые данные, пока человек не нажимал «Обновить».
                LifecycleEventEffect(Lifecycle.Event.ON_START) {
                    appVm.refreshIfStale()
                }

                // 401 на любом авторизованном запросе (сеанс погашен на сервере,
                // истёк или потерян в хранилище) → принудительный выход на вход.
                // Без этого экраны оставались пустыми: «нет серверов», «подписка
                // не активна», и пользователь не понимал, что нужно войти заново.
                LaunchedEffect(Unit) {
                    ServiceLocator.api.onUnauthorized = {
                        appVm.clearAccount()
                        authVm.sessionExpired()
                    }
                }

                val nav = rememberNavController()
                val start = remember { if (authVm.loggedIn.value) ROUTE_HOME else ROUTE_LOGIN }

                val backStack by nav.currentBackStackEntryAsState()
                val route = backStack?.destination?.route

                // Выход из аккаунта с любого экрана — возвращаемся на вход.
                LaunchedEffect(loggedIn) {
                    if (!loggedIn && route != null && route != ROUTE_LOGIN) {
                        nav.navigate(ROUTE_LOGIN) { popUpTo(0) { inclusive = true } }
                    }
                }

                Scaffold(
                    containerColor = JBBg,
                    bottomBar = {
                        if (route in setOf(ROUTE_HOME, ROUTE_SERVERS, ROUTE_SPEED, ROUTE_SETTINGS, ROUTE_PROFILE)) {
                            JbBottomBar(current = route, nav = nav)
                        }
                    }
                ) { inner ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(inner)
                    ) {
                        NavHost(navController = nav, startDestination = start) {
                            composable(ROUTE_LOGIN) {
                                LoginScreen(vm = authVm, onLoggedIn = {
                                    // AppViewModel живёт столько же, сколько активити, и сам
                                    // перечитывает данные только в init. После выхода из-за
                                    // истёкшего сеанса и повторного входа он остался бы с
                                    // прошлым (пустым) состоянием: экран «Серверы» выглядел
                                    // бы пустым до ручного «Обновить». Перечитываем сразу.
                                    appVm.refresh()
                                    nav.navigate(ROUTE_HOME) {
                                        popUpTo(ROUTE_LOGIN) { inclusive = true }
                                    }
                                })
                            }
                            composable(ROUTE_HOME) {
                                HomeScreen(
                                    vm = appVm,
                                    onOpenServers = { nav.navigate(ROUTE_SERVERS) },
                                    onOpenSettings = { nav.navigate(ROUTE_SETTINGS) },
                                    onOpenProfile = { nav.navigate(ROUTE_PROFILE) },
                                    onOpenSpeedTest = { nav.navigate(ROUTE_SPEED) }
                                )
                            }
                            composable(ROUTE_SERVERS) { ServersScreen(vm = appVm) }
                            composable(ROUTE_SETTINGS) {
                                SettingsScreen(
                                    vm = appVm,
                                    onOpenSplitTunnel = { nav.navigate(ROUTE_SPLIT) },
                                    onOpenDiagnostics = { nav.navigate(ROUTE_DIAG) },
                                    onOpenSpeedTest = { nav.navigate(ROUTE_SPEED) },
                                    onLogout = {
                                        authVm.logout()
                                        appVm.clearAccount()
                                        nav.navigate(ROUTE_LOGIN) {
                                            popUpTo(0) { inclusive = true }
                                        }
                                    }
                                )
                            }
                            composable(ROUTE_SPLIT) { SplitTunnelScreen() }
                            composable(ROUTE_DIAG) {
                                DiagnosticsScreen(vm = appVm, onBack = { nav.popBackStack() })
                            }
                            composable(ROUTE_SPEED) {
                                SpeedTestScreen(vm = appVm)
                            }
                            composable(ROUTE_PROFILE) {
                                ProfileScreen(
                                    vm = appVm,
                                    auth = authVm,
                                    onOpenSecurity = { nav.navigate(ROUTE_SECURITY) }
                                )
                            }
                            composable(ROUTE_SECURITY) {
                                val secVm: SecurityViewModel = viewModel()
                                SecurityScreen(
                                    vm = secVm,
                                    onBack = { nav.popBackStack() },
                                    onLoggedOut = {
                                        authVm.logout()
                                        nav.navigate(ROUTE_LOGIN) { popUpTo(0) { inclusive = true } }
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    private var batteryAsked = false

    /**
     * Спрашивает у системы исключение из оптимизации батареи. Без него на многих
     * прошивках (Xiaomi/Huawei/Samsung) фоновый VPN-сервис усыпляют: статус
     * «подключено», а трафик 0 Б/с. Спрашиваем не чаще одного раза за запуск и
     * только если исключения ещё нет — отказ пользователя не «залипает» навсегда.
     */
    private fun askBatteryExemptionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || batteryAsked) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(true)) return
        batteryAsked = true
        // Даём системе сначала показать диалог разрешения на уведомления.
        window.decorView.postDelayed({
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            }.onFailure {
                Toast.makeText(
                    this,
                    "Разрешите работу в фоне: Настройки → Батарея → без ограничений",
                    Toast.LENGTH_LONG
                ).show()
            }
        }, 1200)
    }
}

private data class BottomItem(val route: String, val label: String, val icon: ImageVector)
@Composable
private fun JbBottomBar(current: String?, nav: NavHostController) {
    val items = listOf(
        BottomItem(ROUTE_HOME, "Главная", Icons.Filled.Home),
        BottomItem(ROUTE_SERVERS, "Серверы", JbIcons.Public),
        BottomItem(ROUTE_SPEED, "Тест скорости", JbIcons.Speed),
        BottomItem(ROUTE_SETTINGS, "Настройки", JbIcons.Tune),
        BottomItem(ROUTE_PROFILE, "Кабинет", Icons.Filled.Person)
    )
    Box(modifier = Modifier.background(JBBgElevated)) {
        NavigationBar(containerColor = JBBgElevated, tonalElevation = 0.dp) {
            items.forEach { item ->
                NavigationBarItem(
                    selected = current == item.route,
                    onClick = {
                        if (current != item.route) {
                            // Переключение вкладок: снимаем всё, что накопилось над «Главной»,
                            // и открываем нужный экран. saveState/restoreState здесь НЕ используем:
                            // при возврате на «Главную» они восстанавливали только что выгруженный
                            // экран, из-за чего вкладка не переключалась (или уводила на «Настройки»).
                            nav.navigate(item.route) {
                                popUpTo(ROUTE_HOME) { inclusive = false; saveState = false }
                                launchSingleTop = true
                                restoreState = false
                            }
                        }
                    },
                    icon = { Icon(item.icon, contentDescription = item.label) },
                    label = { Text(item.label, fontSize = 9.sp, maxLines = 1, softWrap = false) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = JBViolet,
                        selectedTextColor = JBTextPrimary,
                        unselectedIconColor = JBTextSecondary,
                        unselectedTextColor = JBTextSecondary,
                        indicatorColor = JBBg
                    )
                )
            }
        }
    }
}
