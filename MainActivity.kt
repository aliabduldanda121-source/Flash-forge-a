package com.example

import android.content.Intent
import android.os.Bundle
import com.example.engine.UsbHostPermissionHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.engine.UsbFastbootEngine
import com.example.ui.components.StatusBadge
import com.example.ui.components.SupportedDevicesDialog
import com.example.ui.screens.FirmwareDownloadScreen
import com.example.ui.screens.FlasherScreen
import com.example.ui.screens.PackageInspectorScreen
import com.example.ui.screens.RunbooksScreen
import com.example.ui.screens.TargetDeviceScreen
import com.example.ui.theme.FlashForgeTheme
import com.example.ui.theme.SignalCyan
import com.example.ui.theme.SignalEmerald
import com.example.viewmodel.FlashForgeViewModel

object FlashForgeRoutes {
    const val TARGET = "target"
    const val FIRMWARE = "firmware"
    const val INSPECTOR = "inspector"
    const val FLASHER = "flasher"
    const val RUNBOOKS = "runbooks"
}

private data class NavDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val NAV_DESTINATIONS = listOf(
    NavDestination(
        route = FlashForgeRoutes.TARGET,
        labelRes = R.string.nav_device,
        selectedIcon = Icons.Rounded.PhoneAndroid,
        unselectedIcon = Icons.Outlined.PhoneAndroid,
        testTag = "nav_target"
    ),
    NavDestination(
        route = FlashForgeRoutes.FIRMWARE,
        labelRes = R.string.nav_firmware,
        selectedIcon = Icons.Rounded.CloudDownload,
        unselectedIcon = Icons.Outlined.CloudDownload,
        testTag = "nav_firmware"
    ),
    NavDestination(
        route = FlashForgeRoutes.INSPECTOR,
        labelRes = R.string.nav_inspector,
        selectedIcon = Icons.Rounded.VerifiedUser,
        unselectedIcon = Icons.Outlined.VerifiedUser,
        testTag = "nav_inspector"
    ),
    NavDestination(
        route = FlashForgeRoutes.FLASHER,
        labelRes = R.string.nav_flasher,
        selectedIcon = Icons.Rounded.Bolt,
        unselectedIcon = Icons.Outlined.Bolt,
        testTag = "nav_flasher"
    ),
    NavDestination(
        route = FlashForgeRoutes.RUNBOOKS,
        labelRes = R.string.nav_guide,
        selectedIcon = Icons.Rounded.MenuBook,
        unselectedIcon = Icons.Outlined.MenuBook,
        testTag = "nav_runbooks"
    )
)

class MainActivity : ComponentActivity() {

    private val viewModel: FlashForgeViewModel by viewModels()
    private lateinit var usbPermissionHandler: com.example.engine.UsbHostPermissionHandler

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        usbPermissionHandler = com.example.engine.UsbHostPermissionHandler(
            context = this,
            onDevicesChanged = { viewModel.scanUsbDevices() },
            onPermissionResolved = { device, granted ->
                viewModel.onUsbPermissionResult(device.deviceId, granted)
            },
            onAndroidDeviceAttached = { device ->
                viewModel.onUsbDeviceAttached(device, usbPermissionHandler)
            }
        )
        usbPermissionHandler.register()
        usbPermissionHandler.handleIntent(intent)

        setContent {
            FlashForgeTheme(darkTheme = true) {
                FlashForgeApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        usbPermissionHandler.handleIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        usbPermissionHandler.unregister()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FlashForgeApp(viewModel: FlashForgeViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val supportedDevices by viewModel.supportedDevices.collectAsStateWithLifecycle()
    val nandroidBackups by viewModel.nandroidBackups.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: FlashForgeRoutes.TARGET

    val snackbarHostState = remember { SnackbarHostState() }
    var showSupportedDbDialog by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.statusBannerMessage) {
        val msg = uiState.statusBannerMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissBanner()
    }

    if (showSupportedDbDialog) {
        SupportedDevicesDialog(
            devices = supportedDevices,
            searchQuery = uiState.deviceSearchQuery,
            onSearchQueryChange = viewModel::updateDeviceSearchQuery,
            localDevice = uiState.localDevice,
            onRegisterCustomDevice = viewModel::registerCurrentDeviceInDatabase,
            onDismiss = { showSupportedDbDialog = false }
        )
    }

    val navigateToTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = stringResource(id = R.string.app_name),
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    actions = {
                        val activeBadge = uiState.activeUsbDevice?.let { "USB: ${it.resolvedCodename}" }
                            ?: uiState.localDevice?.deviceCodename?.let { "LOCAL: $it" }
                        if (activeBadge != null) {
                            StatusBadge(
                                label = activeBadge,
                                accentColor = if (uiState.activeUsbDevice != null) SignalEmerald else SignalCyan,
                                modifier = Modifier.padding(end = 12.dp)
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                    ) {
                        NAV_DESTINATIONS.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(id = dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(id = dest.labelRes)) },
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
                    NavigationRail {
                        NAV_DESTINATIONS.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(dest.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = stringResource(id = dest.labelRes)
                                    )
                                },
                                label = { Text(stringResource(id = dest.labelRes)) },
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = FlashForgeRoutes.TARGET
                    ) {
                        composable(FlashForgeRoutes.TARGET) {
                            TargetDeviceScreen(
                                uiState = uiState,
                                onSelectMode = viewModel::setTargetMode,
                                onScanUsb = viewModel::scanUsbDevices,
                                onRequestUsbPermission = viewModel::requestUsbPermission,
                                onQueryFastbootVars = { id -> viewModel.queryUsbFastbootVars(id) },
                                onUsbAndroidVersionChange = viewModel::updateUsbAndroidVersionOverride,
                                onRefreshLocalTelemetry = viewModel::refreshLocalTelemetry,
                                onOpenSupportedDb = { showSupportedDbDialog = true },
                                onNavigateToInspector = { navigateToTab(FlashForgeRoutes.INSPECTOR) }
                            )
                        }
                        composable(FlashForgeRoutes.FIRMWARE) {
                            FirmwareDownloadScreen(
                                uiState = uiState,
                                onUrlChange = viewModel::updateFirmwareUrlInput,
                                onExpectedShaChange = viewModel::updateFirmwareExpectedShaInput,
                                onStartDownload = viewModel::startFirmwareDownload,
                                onCancelDownload = viewModel::cancelFirmwareDownload,
                                onLoadDownloadedForUpgrade = viewModel::loadDownloadedFirmwareForUpgrade,
                                onDeleteDownloaded = viewModel::deleteDownloadedFirmware,
                                onImportExternalFirmwareUri = { uri ->
                                    viewModel.inspectRomPackage(uri)
                                    navigateToTab(FlashForgeRoutes.INSPECTOR)
                                },
                                onNavigateToFlasher = { navigateToTab(FlashForgeRoutes.FLASHER) }
                            )
                        }
                        composable(FlashForgeRoutes.INSPECTOR) {
                            PackageInspectorScreen(
                                uiState = uiState,
                                onInspectUri = viewModel::inspectRomPackage,
                                onImportExtractedFolder = viewModel::importExtractedFastbootFolder,
                                onExtractTgzArchive = viewModel::extractSelectedTgzArchive,
                                onExpectedChecksumChange = viewModel::updateExpectedChecksum,
                                onImportOemKeyUri = viewModel::importOemCertificate,
                                onClearPinnedOemKey = viewModel::clearPinnedOemKey,
                                onPinnedKeyFingerprintChange = viewModel::updatePinnedKeyFingerprint,
                                onNavigateToFlasher = { navigateToTab(FlashForgeRoutes.FLASHER) }
                            )
                        }
                        composable(FlashForgeRoutes.FLASHER) {
                            FlasherScreen(
                                uiState = uiState,
                                backups = nandroidBackups,
                                onSelectPartition = viewModel::selectPartition,
                                onAutoBackupChange = viewModel::setAutoBackupBeforeFlash,
                                onToggleBackupPartition = viewModel::toggleBackupPartition,
                                onRequireVerifiedSignatureChange = viewModel::setRequireVerifiedSignature,
                                onCreateManualNandroidBackup = viewModel::createManualNandroidBackup,
                                onQueueTwrpAutoBackup = viewModel::queueTwrpAutoBackupAndFlash,
                                onInitiateFlash = viewModel::initiatePartitionFlash,
                                onVerifyBackup = viewModel::verifyBackup,
                                onRestoreBackup = viewModel::restoreNandroidBackup,
                                onDeleteBackup = viewModel::deleteBackup,
                                onFastbootCommand = viewModel::runUsbFastbootControlCommand,
                                onClearLogs = viewModel::clearLogs,
                                onDismissFlashSession = viewModel::dismissFlashSession,
                                onRunSafetyCheck = viewModel::runFlashingSafetyCheck,
                                onExtractTgzArchive = viewModel::extractSelectedTgzArchive,
                                onOpenSupportedDb = { showSupportedDbDialog = true },
                                onNavigateToInspector = { navigateToTab(FlashForgeRoutes.INSPECTOR) }
                            )
                        }
                        composable(FlashForgeRoutes.RUNBOOKS) {
                            RunbooksScreen(
                                uiState = uiState,
                                runbooks = viewModel.allRunbooks,
                                onSelectRunbook = viewModel::selectRunbook,
                                onOemSearchQueryChange = viewModel::updateOemSearchQuery
                            )
                        }
                    }
                }
            }
        }
    }
}
