package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.ui.screens.AppsScreen
import com.example.ui.screens.ButtonsScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.theme.SignalCyan
import com.example.vpn.VpnRuntimeHub

private enum class AppDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    DASHBOARD("dashboard", R.string.tab_dashboard, Icons.Rounded.Speed, Icons.Outlined.Speed, "nav_dashboard"),
    BUTTONS("buttons", R.string.tab_buttons, Icons.Rounded.Tune, Icons.Outlined.Tune, "nav_buttons"),
    APPS("apps", R.string.tab_apps, Icons.Rounded.Settings, Icons.Outlined.Settings, "nav_apps")
}

@Composable
fun DesyncApp(vm: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    var didAutoRequestVpn by rememberSaveable { mutableStateOf(false) }
    var pendingAutoStartVpn by rememberSaveable { mutableStateOf(false) }

    val vpnPrepareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingAutoStartVpn) {
            vm.startVpnService()
        }
        pendingAutoStartVpn = false
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        val prepareIntent = VpnService.prepare(context)
        if (prepareIntent != null) {
            vpnPrepareLauncher.launch(prepareIntent)
        } else if (pendingAutoStartVpn) {
            vm.startVpnService()
            pendingAutoStartVpn = false
        }
    }

    // Auto-refresh overlay state whenever returning to the app
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.syncOverlayService()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // One-shot automatic request for Notifications + VPN consent on startup
    LaunchedEffect(Unit) {
        if (!didAutoRequestVpn) {
            didAutoRequestVpn = true
            pendingAutoStartVpn = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    vpnPrepareLauncher.launch(prepareIntent)
                }
            }
        }
    }

    val onToggleVpn: () -> Unit = {
        if (uiState.telemetry.isTransitioning) {
            // Ignore duplicate rapid taps while VPN service is transitioning
        } else if (uiState.telemetry.isRunning) {
            vm.stopVpnService()
        } else {
            pendingAutoStartVpn = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                val prepareIntent = VpnService.prepare(context)
                if (prepareIntent != null) {
                    vpnPrepareLauncher.launch(prepareIntent)
                } else {
                    vm.startVpnService()
                    pendingAutoStartVpn = false
                }
            }
        }
    }

    LaunchedEffect(uiState.snackMessage) {
        val msg = uiState.snackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.consumeSnack()
    }

    val navigateToTab: (AppDestination) -> Unit = { dest ->
        navController.navigate(dest.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val pendingEditButtonId by VpnRuntimeHub.pendingEditButtonId.collectAsStateWithLifecycle()
    LaunchedEffect(pendingEditButtonId) {
        if (pendingEditButtonId != null) {
            navigateToTab(AppDestination.BUTTONS)
        }
    }

    val openOverlayPermission: () -> Unit = {
        runCatching {
            val intent = android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:${context.packageName}")
            )
            context.startActivity(intent)
        }
        android.widget.Toast.makeText(
            context,
            "Bật quyền 'Hiển thị trên ứng dụng khác' để dùng nút nổi",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        tonalElevation = 0.dp
                    ) {
                        AppDestination.entries.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                            val activeColor = SignalCyan
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(dest) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = activeColor,
                                    selectedTextColor = activeColor,
                                    indicatorColor = activeColor.copy(alpha = 0.14f)
                                ),
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        AppDestination.entries.forEach { dest ->
                            val selected = currentDestination?.hierarchy?.any { it.route == dest.route } == true
                            val activeColor = SignalCyan
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(dest) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = activeColor,
                                    selectedTextColor = activeColor,
                                    indicatorColor = activeColor.copy(alpha = 0.14f)
                                ),
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = AppDestination.DASHBOARD.route
                    ) {
                        composable(AppDestination.DASHBOARD.route) {
                            DashboardScreen(
                                uiState = uiState,
                                onToggleVpn = onToggleVpn,
                                onTriggerBurst = vm::triggerManualBurst,
                                onCancelBurst = vm::cancelManualBurst,
                                onForceFlushQueue = vm::forceFlushQueue,
                                onSelectBurstDuration = vm::setManualBurstMs,
                                onApplyQuickLag = vm::applyQuickLag,
                                onApplyUdpRx50to250 = vm::applyUdpRx50to250Preset,
                                onMeasurePing = vm::measurePing,
                                onToggleButton = vm::toggleButton,
                                onDisableAllButtons = vm::disableAllButtons,
                                onToggleStackEffects = vm::toggleStackEffects,
                                onToggleAnti999 = vm::toggleAnti999,
                                onClearCache = vm::clearCacheNow,
                                onOpenButtonsTab = { navigateToTab(AppDestination.BUTTONS) },
                                onClearLogs = vm::clearLogs
                            )
                        }
                        composable(AppDestination.BUTTONS.route) {
                            ButtonsScreen(
                                uiState = uiState,
                                newButtonFactory = vm::newEmptyButton,
                                onToggleButton = vm::toggleButton,
                                onToggleButtonFloating = { id ->
                                    if (!vm.toggleButtonFloating(id)) openOverlayPermission()
                                },
                                onToggleAllFloating = {
                                    if (!vm.toggleAllFloating()) openOverlayPermission()
                                },
                                onDisableAllButtons = vm::disableAllButtons,
                                onToggleStackEffects = vm::toggleStackEffects,
                                onApplyUdpRx50to250 = vm::applyUdpRx50to250Preset,
                                onForceFlushQueue = vm::forceFlushQueue,
                                onSaveButton = { btn ->
                                    val needsOverlay = btn.showFloating && !android.provider.Settings.canDrawOverlays(context)
                                    vm.saveButton(if (needsOverlay) btn.copy(showFloating = false) else btn)
                                    if (needsOverlay) openOverlayPermission()
                                    else vm.syncOverlayService()
                                },
                                onDuplicateButton = vm::duplicateButton,
                                onDeleteButton = { id ->
                                    vm.deleteButton(id)
                                    vm.syncOverlayService()
                                },
                                onResetDefaultButtons = vm::resetDefaultButtons
                            )
                        }
                        composable(AppDestination.APPS.route) {
                            AppsScreen(
                                uiState = uiState,
                                onUpdateConfig = vm::updateGlobalConfig,
                                onToggleApp = vm::toggleAppSelection,
                                onClearSelected = vm::clearSelectedApps,
                                onRefreshApps = vm::loadLaunchableApps,
                                onClearCache = vm::clearCacheNow,
                                onToggleAutoClearCache = vm::toggleAutoClearCache,
                                onToggleAutoClearOnToggle = vm::toggleAutoClearOnToggle,
                                onSelectAutoClearIntervalSec = vm::setAutoClearCacheIntervalSec
                            )
                        }
                    }
                }
            }
        }
    }
}
