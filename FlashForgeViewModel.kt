package com.example.viewmodel

import android.app.Application
import android.hardware.usb.UsbDevice
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.FlashForgeDatabase
import com.example.data.local.NandroidBackupEntity
import com.example.data.local.SupportedDeviceEntity
import com.example.data.repository.NandroidBackupRepository
import com.example.data.repository.SupportedDeviceRepository
import com.example.domain.CompatibilityEvaluator
import com.example.domain.EligibilityStatus
import com.example.domain.FlashingEligibilityGate
import com.example.domain.FlashingEligibilityResult
import com.example.domain.FlashingSafetyChecker
import com.example.domain.FlashingSafetyReport
import com.example.domain.PackageCompatibilityReport
import com.example.domain.SafetyCheckInput
import com.example.domain.TargetDeviceProbe
import com.example.engine.FastbootTgzEngine
import com.example.engine.KnownOemKey
import com.example.engine.LocalDeviceInspector
import com.example.engine.OemLibraryCatalog
import com.example.engine.OemLibraryProfile
import com.example.engine.OemPublicKeyRegistry
import com.example.engine.OemRunbookCatalog
import com.example.engine.PackageSignatureVerifier
import com.example.engine.RomPackageInspector
import com.example.engine.RootFlashEngine
import com.example.engine.UsbFastbootEngine
import com.example.model.ConsoleLogEntry
import com.example.model.FastbootBundlePlan
import com.example.model.FastbootErrorClassifier
import com.example.model.FastbootErrorInfo
import com.example.model.FastbootPlanStep
import com.example.model.FlashSessionProgress
import com.example.model.FlashStage
import com.example.model.LocalDeviceTelemetry
import com.example.model.LogLevel
import com.example.model.OemRunbook
import com.example.model.PackageFormat
import com.example.model.PartitionFlashTask
import com.example.model.PartitionTaskStatus
import com.example.model.RomPackageAnalysis
import com.example.model.TargetMode
import com.example.model.UsbFastbootDeviceInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FlashForgeUiState(
    val targetMode: TargetMode = TargetMode.USB_OTG_FASTBOOT,
    val localDevice: LocalDeviceTelemetry? = null,
    val usbDevices: List<UsbFastbootDeviceInfo> = emptyList(),
    val selectedUsbDeviceId: Int? = null,
    val usbPermissionDeniedIds: Set<Int> = emptySet(),
    val usbAndroidVersionOverride: String = "",
    val eligibilityResult: FlashingEligibilityResult? = null,
    val selectedPackage: RomPackageAnalysis? = null,
    val packageCompatibility: PackageCompatibilityReport? = null,
    val expectedChecksumInput: String = "",
    val pinnedKeyFingerprintInput: String = "",
    val pinnedOemKey: com.example.engine.ParsedPublicKeyInfo? = null,
    val requireVerifiedSignature: Boolean = true,
    val isInspectingPackage: Boolean = false,
    val inspectionProgress: Float = 0f,
    val isExtractingTgz: Boolean = false,
    val tgzExtractionProgress: Float = 0f,
    val tgzExtractionLabel: String = "",
    val selectedPartition: String = "boot",
    val autoBackupBeforeFlash: Boolean = true,
    val backupPartitionsSelection: Set<String> = setOf("boot", "init_boot", "dtbo", "vendor_boot", "vbmeta"),
    val isOperationRunning: Boolean = false,
    val operationLabel: String = "",
    val operationProgress: Float = 0f,
    val operationThroughput: String = "",
    val flashSession: FlashSessionProgress? = null,
    val safetyReport: FlashingSafetyReport? = null,
    val oemSearchQuery: String = "",
    val oemLibraryProfiles: List<OemLibraryProfile> = OemLibraryCatalog.profiles,
    val builtInOemKeys: List<KnownOemKey> = OemPublicKeyRegistry.builtInKeys,
    val selectedRunbookId: String = "google_pixel",
    val deviceSearchQuery: String = "",
    val firmwareUrlInput: String = "",
    val firmwareExpectedShaInput: String = "",
    val isDownloadingFirmware: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadStatusText: String = "",
    val downloadedFirmwareFiles: List<com.example.engine.DownloadedFirmwareFile> = emptyList(),
    val consoleLogs: List<ConsoleLogEntry> = emptyList(),
    val statusBannerMessage: String? = null
) {
    val activeUsbDevice: UsbFastbootDeviceInfo?
        get() = usbDevices.firstOrNull { it.deviceId == selectedUsbDeviceId }
            ?: usbDevices.firstOrNull { it.isFastbootInterface }
            ?: usbDevices.firstOrNull()

    val isSignatureGateSatisfied: Boolean
        get() {
            val sig = selectedPackage?.signatureReport ?: return false
            return when (sig.status) {
                com.example.engine.SignatureVerificationStatus.VERIFIED_OEM_OR_PINNED_KEY -> true
                com.example.engine.SignatureVerificationStatus.VERIFIED_EMBEDDED_KEY -> {
                    pinnedOemKey == null && pinnedKeyFingerprintInput.isBlank()
                }
                com.example.engine.SignatureVerificationStatus.UNSIGNED -> !requireVerifiedSignature
                com.example.engine.SignatureVerificationStatus.HASH_MISMATCH,
                com.example.engine.SignatureVerificationStatus.INVALID_SIGNATURE,
                com.example.engine.SignatureVerificationStatus.KEY_MISMATCH -> false
            }
        }
}

class FlashForgeViewModel(application: Application) : AndroidViewModel(application) {

    private val db = FlashForgeDatabase.getInstance(application)
    private val supportedDeviceRepository = SupportedDeviceRepository(db.supportedDeviceDao())
    private val nandroidBackupRepository = NandroidBackupRepository(db.nandroidBackupDao())
    private val eligibilityGate = FlashingEligibilityGate(supportedDeviceRepository)

    private val rawUsbDeviceMap = mutableMapOf<Int, UsbDevice>()
    private var downloadJob: kotlinx.coroutines.Job? = null
    private var logCounter = 0L
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _uiState = MutableStateFlow(FlashForgeUiState())
    val uiState: StateFlow<FlashForgeUiState> = _uiState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val supportedDevices: StateFlow<List<SupportedDeviceEntity>> = _searchQuery
        .flatMapLatest { q -> supportedDeviceRepository.searchDevices(q) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val nandroidBackups: StateFlow<List<NandroidBackupEntity>> = nandroidBackupRepository.allBackups
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allRunbooks: List<OemRunbook> = OemRunbookCatalog.runbooks

    init {
        appendLog(LogLevel.INFO, "INIT", "FlashForge engine initialized. Supported Devices DB ready.")
        viewModelScope.launch {
            supportedDeviceRepository.ensureSeeded()
            refreshLocalTelemetry()
            scanUsbDevices()
            refreshDownloadedFirmware()
        }
    }

    fun refreshLocalTelemetry() {
        viewModelScope.launch {
            val telemetry = LocalDeviceInspector.inspect(getApplication())
            val matchedRunbook = OemRunbookCatalog.matchForManufacturer(telemetry.manufacturer)
            _uiState.update {
                it.copy(
                    localDevice = telemetry,
                    selectedRunbookId = matchedRunbook.id
                )
            }
            appendLog(
                LogLevel.INFO,
                "DEVICE",
                "Local: ${telemetry.manufacturer} ${telemetry.modelNumber} (${telemetry.deviceCodename}) Android ${telemetry.androidRelease} API ${telemetry.sdkInt} | Root=${telemetry.isRootAvailable}"
            )
            reEvaluateEligibility()
        }
    }

    fun scanUsbDevices() {
        val found = UsbFastbootEngine.scanConnectedDevices(getApplication())
        rawUsbDeviceMap.clear()
        found.forEach { (raw, info) -> rawUsbDeviceMap[info.deviceId] = raw }
        val infos = found.map { it.second }
        val activeIds = infos.map { it.deviceId }.toSet()
        _uiState.update { state ->
            val currentSel = state.selectedUsbDeviceId
            val nextSel = if (infos.any { it.deviceId == currentSel }) currentSel
            else infos.firstOrNull { it.isFastbootInterface }?.deviceId ?: infos.firstOrNull()?.deviceId
            val nextUsb = infos.firstOrNull { it.deviceId == nextSel }
            val matchedOem = nextUsb?.let { OemLibraryCatalog.matchByVendorId(it.vendorId) }
            state.copy(
                usbDevices = infos,
                selectedUsbDeviceId = nextSel,
                usbPermissionDeniedIds = state.usbPermissionDeniedIds.intersect(activeIds),
                selectedRunbookId = matchedOem?.runbookId ?: state.selectedRunbookId
            )
        }
        if (infos.isEmpty()) {
            appendLog(LogLevel.INFO, "USB", "No USB OTG devices attached.")
        } else {
            infos.forEach { d ->
                val oemName = OemLibraryCatalog.matchByVendorId(d.vendorId)?.oemName ?: "Generic Android"
                appendLog(
                    LogLevel.INFO,
                    "USB",
                    "Detected ${d.productName ?: d.deviceName} [$oemName] (${String.format("%04X:%04X", d.vendorId, d.productId)}) [${d.interfaceSummary}] perm=${d.hasPermission}"
                )
            }
        }
        reEvaluateEligibility()
    }

    fun onUsbDeviceAttached(device: UsbDevice, permissionHandler: com.example.engine.UsbHostPermissionHandler) {
        scanUsbDevices()
        val classification = com.example.engine.UsbHostPermissionHandler.classifyDevice(device)
        if (classification.isAndroidDevice) {
            if (permissionHandler.hasPermission(device)) {
                appendLog(LogLevel.SUCCESS, "USB", "OTG Android device already authorized: ${device.productName ?: device.deviceName}")
                if (classification.isFastboot) {
                    queryUsbFastbootVars(device.deviceId)
                }
            } else {
                appendLog(LogLevel.INFO, "USB", "Android OTG device attached (${classification.summary}). Requesting USB host permission...")
                permissionHandler.requestPermission(device)
            }
        } else {
            appendLog(LogLevel.INFO, "USB", "USB peripheral attached: ${device.deviceName} (${classification.summary})")
        }
    }

    fun setTargetMode(mode: TargetMode) {
        _uiState.update { it.copy(targetMode = mode) }
        appendLog(LogLevel.INFO, "MODE", "Switched active target mode to ${mode.name}")
        reEvaluateEligibility()
    }

    fun selectUsbDevice(deviceId: Int) {
        _uiState.update { it.copy(selectedUsbDeviceId = deviceId) }
        reEvaluateEligibility()
    }

    fun updateUsbAndroidVersionOverride(version: String) {
        _uiState.update { it.copy(usbAndroidVersionOverride = version) }
        reEvaluateEligibility()
    }

    fun requestUsbPermission(deviceId: Int) {
        val raw = rawUsbDeviceMap[deviceId] ?: return
        _uiState.update { it.copy(usbPermissionDeniedIds = it.usbPermissionDeniedIds - deviceId) }
        appendLog(LogLevel.INFO, "USB", "Requesting USB host permission for ${raw.productName ?: raw.deviceName}...")
        UsbFastbootEngine.requestPermission(getApplication(), raw)
    }

    fun onUsbPermissionResult(deviceId: Int, granted: Boolean) {
        _uiState.update { state ->
            val updatedDenied = if (granted) {
                state.usbPermissionDeniedIds - deviceId
            } else {
                state.usbPermissionDeniedIds + deviceId
            }
            state.copy(
                usbPermissionDeniedIds = updatedDenied,
                statusBannerMessage = if (granted) {
                    "USB OTG device authorized."
                } else {
                    "USB host permission denied. Tap 'Authorize USB OTG' to retry."
                }
            )
        }
        appendLog(
            if (granted) LogLevel.SUCCESS else LogLevel.WARN,
            "USB",
            "USB host permission ${if (granted) "GRANTED" else "DENIED"} for device #$deviceId"
        )
        scanUsbDevices()
        if (granted) {
            val info = _uiState.value.usbDevices.firstOrNull { it.deviceId == deviceId }
            if (info?.isFastbootInterface == true) {
                queryUsbFastbootVars(deviceId)
            }
        }
    }

    fun queryUsbFastbootVars(deviceId: Int? = _uiState.value.activeUsbDevice?.deviceId) {
        val id = deviceId ?: return
        val raw = rawUsbDeviceMap[id] ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isOperationRunning = true, operationLabel = "Querying Fastboot variables...") }
            val vars = UsbFastbootEngine.queryAllVariables(getApplication(), raw) { line ->
                appendLog(LogLevel.PROTOCOL, "FASTBOOT", line)
            }
            _uiState.update { state ->
                val updatedList = state.usbDevices.map { dev ->
                    if (dev.deviceId == id) dev.copy(fastbootVars = vars) else dev
                }
                state.copy(
                    usbDevices = updatedList,
                    isOperationRunning = false,
                    operationLabel = ""
                )
            }
            reEvaluateEligibility()
        }
    }

    fun reEvaluateEligibility() {
        viewModelScope.launch {
            val state = _uiState.value
            val local = state.localDevice ?: return@launch

            val probe = when (state.targetMode) {
                TargetMode.LOCAL_DEVICE -> TargetDeviceProbe(
                    mode = TargetMode.LOCAL_DEVICE,
                    modelNumber = local.modelNumber,
                    codename = local.deviceCodename,
                    androidVersion = local.androidRelease,
                    sdkInt = local.sdkInt,
                    bootloaderUnlocked = local.bootloaderLocked?.let { !it }
                )
                TargetMode.USB_OTG_FASTBOOT -> {
                    val usb = state.activeUsbDevice
                    if (usb == null) {
                        _uiState.update { it.copy(eligibilityResult = null) }
                        reEvaluatePackageCompatibility()
                        return@launch
                    }
                    val reportedOs = usb.fastbootVars["version-os"]
                        ?: state.usbAndroidVersionOverride.takeIf { it.isNotBlank() }
                    TargetDeviceProbe(
                        mode = TargetMode.USB_OTG_FASTBOOT,
                        modelNumber = usb.resolvedModelNumber,
                        codename = usb.resolvedCodename,
                        androidVersion = reportedOs,
                        sdkInt = FlashingEligibilityGate.parseAndroidVersionToSdk(reportedOs),
                        bootloaderUnlocked = usb.resolvedBootloaderUnlocked
                    )
                }
            }

            val result = eligibilityGate.evaluate(probe)
            _uiState.update { it.copy(eligibilityResult = result) }
            reEvaluatePackageCompatibility()
        }
    }

    fun inspectRomPackage(uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isInspectingPackage = true,
                    inspectionProgress = 0.05f,
                    statusBannerMessage = null
                )
            }
            appendLog(LogLevel.INFO, "INSPECT", "Inspecting selected package: $uri")
            runCatching {
                val base = RomPackageInspector.inspectUri(getApplication(), uri) { progress ->
                    _uiState.update { it.copy(inspectionProgress = progress * 0.85f) }
                }
                val stateSnap = _uiState.value
                val sigReport = com.example.engine.PackageSignatureVerifier.verifyUri(
                    context = getApplication(),
                    uri = uri,
                    fileName = base.fileName,
                    computedSha256 = base.sha256,
                    expectedPackageHash = stateSnap.expectedChecksumInput,
                    pinnedKeyInfo = stateSnap.pinnedOemKey,
                    pinnedKeyFingerprintHex = stateSnap.pinnedKeyFingerprintInput
                )
                base.copy(signatureReport = sigReport)
            }.onSuccess { analysis ->
                val defaultPartition = analysis.suggestedPartitions.firstOrNull()
                    ?.takeIf { !it.contains(' ') }
                    ?: _uiState.value.selectedPartition
                _uiState.update {
                    it.copy(
                        selectedPackage = analysis,
                        selectedPartition = defaultPartition,
                        isInspectingPackage = false,
                        inspectionProgress = 1f
                    )
                }
                val sigStatus = analysis.signatureReport?.status?.name ?: "UNKNOWN"
                appendLog(
                    if (analysis.signatureReport?.isCryptographicallyValid == true) LogLevel.SUCCESS else LogLevel.WARN,
                    "VERIFY",
                    "Parsed ${analysis.fileName} (${analysis.format.label}) | SHA-256=${analysis.sha256.take(16)}... | Sig=$sigStatus"
                )
                reEvaluatePackageCompatibility()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isInspectingPackage = false,
                        inspectionProgress = 0f,
                        statusBannerMessage = "Failed to inspect file: ${err.message}"
                    )
                }
                appendLog(LogLevel.ERROR, "INSPECT", "Error inspecting package: ${err.message}")
            }
        }
    }

    private fun reVerifySelectedPackageSignature() {
        val pkg = _uiState.value.selectedPackage ?: return
        viewModelScope.launch {
            val stateSnap = _uiState.value
            runCatching {
                val tgzPlan = pkg.fastbootBundlePlan
                if (tgzPlan != null && tgzPlan.isExtractedOnDisk) {
                    PackageSignatureVerifier.verifyExtractedFastbootPlan(
                        plan = tgzPlan,
                        pinnedKeyInfo = stateSnap.pinnedOemKey,
                        pinnedKeyFingerprintHex = stateSnap.pinnedKeyFingerprintInput
                    )
                } else {
                    PackageSignatureVerifier.verifyUri(
                        context = getApplication(),
                        uri = Uri.parse(pkg.uriString),
                        fileName = pkg.fileName,
                        computedSha256 = pkg.sha256,
                        expectedPackageHash = stateSnap.expectedChecksumInput,
                        pinnedKeyInfo = stateSnap.pinnedOemKey,
                        pinnedKeyFingerprintHex = stateSnap.pinnedKeyFingerprintInput
                    )
                }
            }.onSuccess { report ->
                _uiState.update { s ->
                    s.copy(selectedPackage = s.selectedPackage?.copy(signatureReport = report))
                }
                appendLog(
                    if (report.isCryptographicallyValid) LogLevel.SUCCESS else LogLevel.WARN,
                    "SIG",
                    "Signature re-check: ${report.status.name} (${report.details})"
                )
                reEvaluateSafetyChecks()
            }
        }
    }

    fun extractSelectedTgzArchive() {
        val pkg = _uiState.value.selectedPackage ?: return
        if (pkg.format != PackageFormat.FASTBOOT_TGZ_ARCHIVE) return
        if (_uiState.value.isExtractingTgz || _uiState.value.isOperationRunning) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExtractingTgz = true,
                    tgzExtractionProgress = 0.05f,
                    tgzExtractionLabel = "Extracting ${pkg.fileName}..."
                )
            }
            appendLog(LogLevel.INFO, "TGZ", "Extracting Fastboot archive ${pkg.fileName}...")
            runCatching {
                val plan = FastbootTgzEngine.extractArchiveUri(
                    context = getApplication(),
                    uri = Uri.parse(pkg.uriString),
                    fileName = pkg.fileName,
                    onProgress = { p, lbl ->
                        _uiState.update { it.copy(tgzExtractionProgress = p, tgzExtractionLabel = lbl) }
                    }
                )
                val sigReport = PackageSignatureVerifier.verifyExtractedFastbootPlan(
                    plan = plan,
                    pinnedKeyInfo = _uiState.value.pinnedOemKey,
                    pinnedKeyFingerprintHex = _uiState.value.pinnedKeyFingerprintInput
                )
                pkg.copy(
                    fastbootBundlePlan = plan,
                    suggestedPartitions = plan.steps.map { it.partitionName },
                    detectedTargetDevices = (pkg.detectedTargetDevices + listOfNotNull(plan.targetCodename)).distinct(),
                    signatureReport = sigReport
                )
            }.onSuccess { updatedPkg ->
                val plan = updatedPkg.fastbootBundlePlan
                _uiState.update {
                    it.copy(
                        isExtractingTgz = false,
                        tgzExtractionProgress = 1f,
                        tgzExtractionLabel = "Ready",
                        selectedPackage = updatedPkg,
                        selectedPartition = plan?.steps?.firstOrNull()?.partitionName ?: it.selectedPartition,
                        statusBannerMessage = "Extracted ${plan?.steps?.size ?: 0} Fastboot partition image(s) from ${pkg.fileName}."
                    )
                }
                appendLog(
                    LogLevel.SUCCESS,
                    "TGZ",
                    "Extracted ${pkg.fileName}: ${plan?.steps?.size ?: 0} partition step(s), script=${plan?.scriptName ?: "auto"}"
                )
                reEvaluatePackageCompatibility()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isExtractingTgz = false,
                        tgzExtractionProgress = 0f,
                        tgzExtractionLabel = "",
                        statusBannerMessage = "TGZ extraction failed: ${err.message}"
                    )
                }
                appendLog(LogLevel.ERROR, "TGZ", "Failed extracting ${pkg.fileName}: ${err.message}")
            }
        }
    }

    fun importExtractedFastbootFolder(treeUri: Uri) {
        if (_uiState.value.isExtractingTgz || _uiState.value.isOperationRunning) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExtractingTgz = true,
                    tgzExtractionProgress = 0.05f,
                    tgzExtractionLabel = "Staging extracted firmware folder..."
                )
            }
            appendLog(LogLevel.INFO, "TGZ", "Staging extracted Fastboot firmware folder: $treeUri")
            runCatching {
                val (_, plan) = FastbootTgzEngine.stageExtractedTreeUri(
                    context = getApplication(),
                    treeUri = treeUri,
                    onProgress = { p, lbl ->
                        _uiState.update { it.copy(tgzExtractionProgress = p, tgzExtractionLabel = lbl) }
                    }
                )
                val analysis = RomPackageInspector.inspectExtractedFastbootPlan(plan)
                val sigReport = PackageSignatureVerifier.verifyExtractedFastbootPlan(
                    plan = plan,
                    pinnedKeyInfo = _uiState.value.pinnedOemKey,
                    pinnedKeyFingerprintHex = _uiState.value.pinnedKeyFingerprintInput
                )
                analysis.copy(signatureReport = sigReport)
            }.onSuccess { analysis ->
                val plan = analysis.fastbootBundlePlan
                _uiState.update {
                    it.copy(
                        isExtractingTgz = false,
                        tgzExtractionProgress = 1f,
                        tgzExtractionLabel = "Extracted folder ready",
                        selectedPackage = analysis,
                        selectedPartition = plan?.steps?.firstOrNull()?.partitionName ?: it.selectedPartition,
                        statusBannerMessage = "Loaded extracted Fastboot firmware '${analysis.fileName}' (${plan?.steps?.size ?: 0} steps)."
                    )
                }
                appendLog(
                    LogLevel.SUCCESS,
                    "TGZ",
                    "Staged extracted folder '${analysis.fileName}': ${plan?.steps?.size ?: 0} partition step(s), codename=${plan?.targetCodename ?: "generic"}"
                )
                reEvaluatePackageCompatibility()
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isExtractingTgz = false,
                        tgzExtractionProgress = 0f,
                        tgzExtractionLabel = "",
                        statusBannerMessage = "Failed loading extracted folder: ${err.message}"
                    )
                }
                appendLog(LogLevel.ERROR, "TGZ", "Error staging extracted folder: ${err.message}")
            }
        }
    }

    fun importOemCertificate(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                com.example.engine.OemPublicKeyRegistry.loadCertificateFromUri(getApplication(), uri)
            }.onSuccess { keyInfo ->
                _uiState.update {
                    it.copy(
                        pinnedOemKey = keyInfo,
                        pinnedKeyFingerprintInput = keyInfo.sha256Fingerprint,
                        statusBannerMessage = "Loaded OEM public key (${keyInfo.sha256Fingerprint.take(16)}...)."
                    )
                }
                appendLog(LogLevel.SUCCESS, "KEY", "Imported OEM X.509 key: ${keyInfo.subjectDn ?: keyInfo.label}")
                reVerifySelectedPackageSignature()
            }.onFailure { err ->
                _uiState.update { it.copy(statusBannerMessage = "Invalid certificate: ${err.message}") }
                appendLog(LogLevel.ERROR, "KEY", "Failed loading OEM certificate: ${err.message}")
            }
        }
    }

    fun clearPinnedOemKey() {
        _uiState.update { it.copy(pinnedOemKey = null, pinnedKeyFingerprintInput = "") }
        reVerifySelectedPackageSignature()
    }

    fun updatePinnedKeyFingerprint(value: String) {
        _uiState.update { it.copy(pinnedKeyFingerprintInput = value) }
        reVerifySelectedPackageSignature()
    }

    fun setRequireVerifiedSignature(enabled: Boolean) {
        _uiState.update { it.copy(requireVerifiedSignature = enabled) }
        reEvaluateSafetyChecks()
    }

    private fun reEvaluatePackageCompatibility() {
        val state = _uiState.value
        val pkg = state.selectedPackage
        val local = state.localDevice
        if (pkg == null || local == null) {
            _uiState.update { it.copy(packageCompatibility = null) }
            reEvaluateSafetyChecks()
            return
        }
        val report = CompatibilityEvaluator.evaluatePackageAgainstTarget(
            romPackage = pkg,
            mode = state.targetMode,
            localDevice = local,
            usbDevice = state.activeUsbDevice,
            matchedSupportedDevice = state.eligibilityResult?.matchedDevice
        )
        _uiState.update { it.copy(packageCompatibility = report) }
        reEvaluateSafetyChecks()
    }

    fun reEvaluateSafetyChecks() {
        val s = _uiState.value
        val report = FlashingSafetyChecker.evaluate(
            SafetyCheckInput(
                mode = s.targetMode,
                localDevice = s.localDevice,
                usbDevice = s.activeUsbDevice,
                eligibility = s.eligibilityResult,
                selectedPackage = s.selectedPackage,
                packageCompatibility = s.packageCompatibility,
                selectedPartition = s.selectedPartition,
                requireVerifiedSignature = s.requireVerifiedSignature,
                isSignatureGateSatisfied = s.isSignatureGateSatisfied,
                autoBackupBeforeFlash = s.autoBackupBeforeFlash
            )
        )
        _uiState.update { it.copy(safetyReport = report) }
    }

    fun runFlashingSafetyCheck() {
        appendLog(LogLevel.INFO, "SAFETY", "Running pre-flash hardware, power, bootloader, and package safety check...")
        refreshLocalTelemetry()
    }

    fun updateOemSearchQuery(query: String) {
        _uiState.update {
            it.copy(
                oemSearchQuery = query,
                oemLibraryProfiles = OemLibraryCatalog.search(query)
            )
        }
    }

    fun updateExpectedChecksum(value: String) {
        _uiState.update { it.copy(expectedChecksumInput = value) }
        reVerifySelectedPackageSignature()
    }

    fun selectPartition(partition: String) {
        _uiState.update { it.copy(selectedPartition = partition.trim()) }
        reEvaluateSafetyChecks()
    }

    fun setAutoBackupBeforeFlash(enabled: Boolean) {
        _uiState.update { it.copy(autoBackupBeforeFlash = enabled) }
        reEvaluateSafetyChecks()
    }

    fun toggleBackupPartition(partition: String) {
        _uiState.update { state ->
            val current = state.backupPartitionsSelection.toMutableSet()
            if (current.contains(partition)) {
                if (current.size > 1) current.remove(partition)
            } else {
                current.add(partition)
            }
            state.copy(backupPartitionsSelection = current)
        }
    }

    fun updateDeviceSearchQuery(query: String) {
        _uiState.update { it.copy(deviceSearchQuery = query) }
        _searchQuery.value = query
    }

    fun selectRunbook(id: String) {
        _uiState.update { it.copy(selectedRunbookId = id) }
    }

    fun registerCurrentDeviceInDatabase(
        marketingName: String,
        modelNumber: String,
        codename: String,
        minSdk: Int,
        maxSdk: Int,
        flashProtocol: String
    ) {
        viewModelScope.launch {
            val entity = SupportedDeviceEntity(
                manufacturer = _uiState.value.localDevice?.manufacturer ?: "Custom",
                marketingName = marketingName.ifBlank { modelNumber },
                modelNumber = modelNumber.trim(),
                codename = codename.trim(),
                minAndroidSdk = minSdk,
                maxAndroidSdk = maxSdk,
                minAndroidVersion = sdkToVersionLabel(minSdk),
                maxAndroidVersion = sdkToVersionLabel(maxSdk),
                supportedAbis = _uiState.value.localDevice?.supportedAbis?.joinToString(",") ?: "arm64-v8a",
                supportsAbUpdates = _uiState.value.localDevice?.isAbUpdateSupported ?: true,
                supportsDynamicPartitions = _uiState.value.localDevice?.isDynamicPartitions ?: true,
                flashProtocol = flashProtocol,
                unlockPolicy = "User Verified Profile",
                notes = "Registered locally by user."
            )
            supportedDeviceRepository.registerDeviceProfile(entity)
            appendLog(LogLevel.SUCCESS, "DB", "Registered supported profile: ${entity.marketingName} (${entity.modelNumber})")
            reEvaluateEligibility()
        }
    }

    /**
     * Initiates partition flashing ONLY after enforcing:
     * 1. FlashingEligibilityGate (model number + Android version + protocol + bootloader)
     * 2. Automatic Pre-Flash Nandroid Backup (if enabled and in local root/recovery mode)
     */
    fun initiatePartitionFlash() {
        val state = _uiState.value
        val eligibility = state.eligibilityResult
        if (eligibility == null || eligibility.status != EligibilityStatus.ELIGIBLE || !eligibility.canInitiateFlash) {
            val reason = eligibility?.summaryMessage ?: "Device eligibility not verified against supported devices database."
            appendLog(LogLevel.ERROR, "GATE", "FLASH DENIED: $reason")
            _uiState.update { it.copy(statusBannerMessage = reason) }
            return
        }

        val pkg = state.selectedPackage ?: run {
            appendLog(LogLevel.ERROR, "FLASH", "No ROM package or partition image selected.")
            return
        }

        // Enforce cryptographic ZIP/IMG signature and hash integrity gate before flashing
        if (!state.isSignatureGateSatisfied) {
            val sigMsg = pkg.signatureReport?.details
                ?: "ROM/IMG signature and hash verification has not passed."
            appendLog(LogLevel.ERROR, "SIG_GATE", "FLASH DENIED: $sigMsg")
            _uiState.update { it.copy(statusBannerMessage = "Signature Gate blocked flash: $sigMsg") }
            return
        }

        // Enforce pre-flash safety check (battery, storage, bootloader/root policy, partition format)
        reEvaluateSafetyChecks()
        val safety = _uiState.value.safetyReport
        if (safety != null && !safety.canProceed) {
            val blocker = safety.checks.firstOrNull { it.state == com.example.domain.CheckState.FAIL }?.detail
                ?: safety.headline
            appendLog(LogLevel.ERROR, "SAFETY", "FLASH DENIED: $blocker")
            _uiState.update { it.copy(statusBannerMessage = "Safety Check blocked flash: $blocker") }
            return
        }

        val partition = state.selectedPartition.ifBlank { "boot" }
        val tgzPlan = pkg.fastbootBundlePlan

        if (pkg.format == PackageFormat.FASTBOOT_TGZ_ARCHIVE &&
            tgzPlan != null &&
            tgzPlan.isExtractedOnDisk &&
            state.targetMode == TargetMode.USB_OTG_FASTBOOT
        ) {
            flashTgzBundleOverUsbFastboot(tgzPlan)
            return
        }

        when (state.targetMode) {
            TargetMode.USB_OTG_FASTBOOT -> flashViaUsbFastboot(pkg, partition)
            TargetMode.LOCAL_DEVICE -> flashViaLocalRoot(pkg, partition)
        }
    }

    fun flashSingleTgzStep(step: FastbootPlanStep) {
        val state = _uiState.value
        val eligibility = state.eligibilityResult
        if (eligibility == null || eligibility.status != EligibilityStatus.ELIGIBLE || !eligibility.canInitiateFlash) {
            val reason = eligibility?.summaryMessage ?: "Device eligibility not verified against supported devices database."
            appendLog(LogLevel.ERROR, "GATE", "FLASH DENIED: $reason")
            _uiState.update { it.copy(statusBannerMessage = reason) }
            return
        }
        reEvaluateSafetyChecks()
        val safety = _uiState.value.safetyReport
        if (safety != null && !safety.canProceed) {
            val blocker = safety.checks.firstOrNull { it.state == com.example.domain.CheckState.FAIL }?.detail ?: safety.headline
            appendLog(LogLevel.ERROR, "SAFETY", "FLASH DENIED: $blocker")
            _uiState.update { it.copy(statusBannerMessage = "Safety Check blocked flash: $blocker") }
            return
        }
        val path = step.resolvedLocalPath ?: run {
            _uiState.update { it.copy(statusBannerMessage = "Extract the .tgz archive first.") }
            return
        }
        val singlePlan = FastbootBundlePlan(
            sourceLabel = step.imageFileName,
            extractedRootDir = File(path).parent ?: "",
            scriptName = "single-step:${step.partitionName}",
            targetCodename = state.selectedPackage?.fastbootBundlePlan?.targetCodename,
            steps = listOf(step),
            isExtractedOnDisk = true
        )
        flashTgzBundleOverUsbFastboot(singlePlan)
    }

    private fun flashTgzBundleOverUsbFastboot(plan: FastbootBundlePlan) {
        val usbInfo = _uiState.value.activeUsbDevice ?: run {
            appendLog(LogLevel.ERROR, "USB", "No USB Fastboot device selected.")
            return
        }
        val rawUsb = rawUsbDeviceMap[usbInfo.deviceId] ?: return
        if (!usbInfo.hasPermission) {
            requestUsbPermission(usbInfo.deviceId)
            return
        }

        val steps = plan.steps
        if (steps.isEmpty()) {
            appendLog(LogLevel.ERROR, "TGZ", "No flashable partitions found in extracted bundle.")
            return
        }

        viewModelScope.launch {
            val initialTasks = steps.mapIndexed { idx, step ->
                PartitionFlashTask(
                    id = "tgz_${idx}_${step.partitionName}",
                    partitionName = step.partitionName,
                    sourceFileName = step.imageFileName,
                    totalBytes = step.sizeBytes.coerceAtLeast(1L),
                    currentStage = FlashStage.PRE_FLIGHT_GATE,
                    status = PartitionTaskStatus.PENDING
                )
            }
            _uiState.update {
                it.copy(
                    isOperationRunning = true,
                    operationLabel = "Flashing Fastboot .tgz bundle (${steps.size} partitions)...",
                    operationProgress = 0f,
                    flashSession = FlashSessionProgress(
                        sessionTitle = "Fastboot Bundle: ${plan.sourceLabel}",
                        transportLabel = "USB OTG FASTBOOT (.tgz)",
                        tasks = initialTasks
                    )
                )
            }
            if (plan.skippedUnsafeCommands.isNotEmpty()) {
                appendLog(
                    LogLevel.WARN,
                    "TGZ",
                    "Safety skipped ${plan.skippedUnsafeCommands.size} bootloader-lock command(s) in ${plan.scriptName ?: "script"}."
                )
            }

            for ((index, step) in steps.withIndex()) {
                val taskId = initialTasks[index].id
                val imgPath = step.resolvedLocalPath
                val imgFile = if (imgPath != null) File(imgPath) else null
                if (imgFile == null || !imgFile.exists()) {
                    val errInfo = FastbootErrorClassifier.classify(
                        "Missing extracted image file: ${step.imageRelativePath}",
                        FlashStage.PRE_FLIGHT_GATE
                    )
                    updateTaskInSession(taskId) {
                        it.copy(
                            status = PartitionTaskStatus.FAILED,
                            fastbootWireCode = "IO_MISSING",
                            errorInfo = errInfo,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    }
                    _uiState.update {
                        it.copy(
                            isOperationRunning = false,
                            operationLabel = "",
                            flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = false),
                            statusBannerMessage = "Missing image for '${step.partitionName}': ${step.imageFileName}"
                        )
                    }
                    return@launch
                }

                updateTaskInSession(taskId) {
                    it.copy(
                        status = PartitionTaskStatus.ACTIVE,
                        currentStage = FlashStage.USB_HANDSHAKE,
                        progressFraction = 0.05f,
                        throughputLabel = "Step ${index + 1}/${steps.size}",
                        fastbootWireCode = "USB_CLAIM"
                    )
                }

                val res = UsbFastbootEngine.flashFileToPartition(
                    context = getApplication(),
                    device = rawUsb,
                    file = imgFile,
                    partitionName = step.partitionName,
                    onStageUpdate = { update ->
                        val overall = (index + update.fraction) / steps.size.toFloat()
                        updateTaskInSession(taskId) { task ->
                            task.copy(
                                currentStage = update.stage,
                                transferredBytes = update.transferredBytes,
                                totalBytes = update.totalBytes,
                                progressFraction = update.fraction,
                                throughputLabel = update.throughputLabel,
                                fastbootWireCode = update.wireCode ?: task.fastbootWireCode,
                                status = PartitionTaskStatus.ACTIVE
                            )
                        }
                        _uiState.update {
                            it.copy(
                                operationProgress = overall,
                                operationThroughput = update.throughputLabel,
                                operationLabel = "TGZ ${update.stage.shortLabel}: ${step.partitionName} (${index + 1}/${steps.size})"
                            )
                        }
                    },
                    onLog = { line -> appendLog(LogLevel.PROTOCOL, "TGZ_FB", line) }
                )

                if (!res.success) {
                    val lastStage = _uiState.value.flashSession?.tasks?.firstOrNull { it.id == taskId }?.currentStage
                        ?: FlashStage.PARTITION_WRITE
                    val errInfo = res.errorInfo ?: FastbootErrorClassifier.classify(res.message, lastStage)
                    updateTaskInSession(taskId) {
                        it.copy(
                            status = PartitionTaskStatus.FAILED,
                            fastbootWireCode = res.wireCode ?: "FAIL",
                            errorInfo = errInfo,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    }
                    _uiState.update {
                        it.copy(
                            isOperationRunning = false,
                            operationLabel = "",
                            flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = false),
                            statusBannerMessage = "Fastboot failed on '${step.partitionName}' [${errInfo.code}]: ${res.message}"
                        )
                    }
                    appendLog(
                        LogLevel.ERROR,
                        "TGZ_FB",
                        "Failed flashing ${step.partitionName} [${errInfo.code}]: ${res.message} | ${errInfo.remediation}"
                    )
                    return@launch
                } else {
                    updateTaskInSession(taskId) {
                        it.copy(
                            currentStage = FlashStage.VERIFIED_COMPLETE,
                            transferredBytes = it.totalBytes,
                            progressFraction = 1f,
                            throughputLabel = "OKAY",
                            fastbootWireCode = res.wireCode ?: "OKAY",
                            status = PartitionTaskStatus.SUCCEEDED,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    }
                }
            }

            _uiState.update {
                it.copy(
                    isOperationRunning = false,
                    operationLabel = "",
                    operationProgress = 1f,
                    operationThroughput = "",
                    flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = true),
                    statusBannerMessage = "Flashed all ${steps.size} Fastboot partition(s) from '${plan.sourceLabel}' successfully."
                )
            }
            appendLog(LogLevel.SUCCESS, "TGZ_FB", "Completed ${steps.size} Fastboot flash steps from ${plan.sourceLabel}.")
        }
    }

    private fun flashViaUsbFastboot(pkg: RomPackageAnalysis, partition: String) {
        val usbInfo = _uiState.value.activeUsbDevice ?: run {
            appendLog(LogLevel.ERROR, "USB", "No USB Fastboot device selected.")
            return
        }
        val rawUsb = rawUsbDeviceMap[usbInfo.deviceId] ?: return
        if (!usbInfo.hasPermission) {
            requestUsbPermission(usbInfo.deviceId)
            return
        }

        viewModelScope.launch {
            val taskId = "flash_${partition}_${System.currentTimeMillis()}"
            val initialTask = PartitionFlashTask(
                id = taskId,
                partitionName = partition,
                sourceFileName = pkg.fileName,
                totalBytes = pkg.fileSizeBytes,
                progressFraction = 0.04f,
                throughputLabel = "Gate & Signature OK",
                currentStage = FlashStage.PRE_FLIGHT_GATE,
                status = PartitionTaskStatus.ACTIVE,
                fastbootWireCode = "GATE_OK"
            )
            _uiState.update {
                it.copy(
                    isOperationRunning = true,
                    operationLabel = "Flashing $partition via USB Fastboot...",
                    operationProgress = 0.04f,
                    operationThroughput = "USB OTG",
                    flashSession = FlashSessionProgress(
                        sessionTitle = "Partition Flash: $partition",
                        transportLabel = "USB OTG FASTBOOT",
                        tasks = listOf(initialTask)
                    )
                )
            }
            val result = UsbFastbootEngine.flashUriToPartition(
                context = getApplication(),
                device = rawUsb,
                uri = Uri.parse(pkg.uriString),
                totalBytes = pkg.fileSizeBytes,
                partitionName = partition,
                onStageUpdate = { update ->
                    updateTaskInSession(taskId) { task ->
                        task.copy(
                            currentStage = update.stage,
                            transferredBytes = update.transferredBytes,
                            totalBytes = update.totalBytes,
                            progressFraction = update.fraction,
                            throughputLabel = update.throughputLabel,
                            fastbootWireCode = update.wireCode ?: task.fastbootWireCode,
                            status = PartitionTaskStatus.ACTIVE
                        )
                    }
                    _uiState.update {
                        it.copy(
                            operationLabel = "${update.stage.shortLabel}: $partition",
                            operationProgress = update.fraction,
                            operationThroughput = update.throughputLabel
                        )
                    }
                },
                onLog = { line -> appendLog(LogLevel.PROTOCOL, "FASTBOOT", line) }
            )

            val lastStage = _uiState.value.flashSession?.tasks?.firstOrNull { it.id == taskId }?.currentStage
                ?: FlashStage.PARTITION_WRITE
            val resolvedError: FastbootErrorInfo? = if (result.success) null else {
                result.errorInfo ?: FastbootErrorClassifier.classify(result.message, lastStage)
            }

            updateTaskInSession(taskId) { task ->
                if (result.success) {
                    task.copy(
                        currentStage = FlashStage.VERIFIED_COMPLETE,
                        transferredBytes = task.totalBytes,
                        progressFraction = 1f,
                        throughputLabel = "OKAY",
                        fastbootWireCode = result.wireCode ?: "OKAY",
                        status = PartitionTaskStatus.SUCCEEDED,
                        finishedAtMillis = System.currentTimeMillis()
                    )
                } else {
                    task.copy(
                        fastbootWireCode = result.wireCode ?: "FAIL",
                        errorInfo = resolvedError,
                        status = PartitionTaskStatus.FAILED,
                        finishedAtMillis = System.currentTimeMillis()
                    )
                }
            }

            _uiState.update {
                it.copy(
                    isOperationRunning = false,
                    operationLabel = "",
                    operationThroughput = "",
                    flashSession = it.flashSession?.copy(
                        isFinished = true,
                        sessionSucceeded = result.success
                    ),
                    statusBannerMessage = if (result.success) {
                        "Flashed ${pkg.fileName} to '$partition' successfully."
                    } else {
                        "Fastboot [${resolvedError?.code ?: "FB_ERR"}]: ${result.message}"
                    }
                )
            }
            appendLog(
                if (result.success) LogLevel.SUCCESS else LogLevel.ERROR,
                "FASTBOOT",
                if (result.success) {
                    "Flash OKAY on $partition"
                } else {
                    "Flash FAILED [${resolvedError?.code}]: ${result.message} | ${resolvedError?.remediation}"
                }
            )
        }
    }

    private fun flashViaLocalRoot(pkg: RomPackageAnalysis, partition: String) {
        val local = _uiState.value.localDevice ?: return
        val suPath = local.rootBinaryPath
        if (suPath == null) {
            val msg = "Local device is not rooted (no su binary). Use USB OTG Fastboot mode from another device or follow the OEM Runbook."
            appendLog(LogLevel.WARN, "ROOT", msg)
            _uiState.update { it.copy(statusBannerMessage = msg) }
            return
        }

        viewModelScope.launch {
            val state = _uiState.value
            val taskId = "local_${partition}_${System.currentTimeMillis()}"
            val initialTask = PartitionFlashTask(
                id = taskId,
                partitionName = partition,
                sourceFileName = pkg.fileName,
                totalBytes = pkg.fileSizeBytes,
                progressFraction = 0.05f,
                throughputLabel = "Gate OK",
                currentStage = FlashStage.PRE_FLIGHT_GATE,
                status = PartitionTaskStatus.ACTIVE,
                fastbootWireCode = "GATE_OK"
            )
            _uiState.update {
                it.copy(
                    isOperationRunning = true,
                    operationLabel = if (state.autoBackupBeforeFlash) "Creating automatic pre-flash Nandroid backup..." else "Staging $partition...",
                    operationProgress = 0.05f,
                    flashSession = FlashSessionProgress(
                        sessionTitle = "Local Root Flash: $partition",
                        transportLabel = "LOCAL ROOT (su + dd)",
                        tasks = listOf(initialTask)
                    )
                )
            }

            // Step 1: Automatic Pre-Flash Nandroid Backup when enabled
            if (state.autoBackupBeforeFlash) {
                updateTaskInSession(taskId) {
                    it.copy(
                        currentStage = FlashStage.NANDROID_BACKUP,
                        progressFraction = 0.1f,
                        throughputLabel = "Dumping partitions",
                        fastbootWireCode = "NANDROID"
                    )
                }
                appendLog(LogLevel.INFO, "NANDROID", "Starting automatic pre-flash Nandroid partition backup...")
                val backupRes = RootFlashEngine.createPreFlashNandroidBackup(
                    context = getApplication(),
                    telemetry = local,
                    partitionsToBackup = state.backupPartitionsSelection.toList(),
                    onProgress = { p, lbl ->
                        val scaled = 0.1f + (p * 0.35f)
                        updateTaskInSession(taskId) {
                            it.copy(
                                currentStage = FlashStage.NANDROID_BACKUP,
                                progressFraction = scaled,
                                throughputLabel = lbl
                            )
                        }
                        _uiState.update { it.copy(operationProgress = scaled, operationLabel = lbl) }
                    },
                    onLog = { line -> appendLog(LogLevel.INFO, "NANDROID", line) }
                )
                if (!backupRes.success || backupRes.entity == null) {
                    val err = backupRes.errorMessage ?: "Pre-flash Nandroid backup failed."
                    val errInfo = FastbootErrorClassifier.classify(err, FlashStage.NANDROID_BACKUP)
                    updateTaskInSession(taskId) {
                        it.copy(
                            status = PartitionTaskStatus.FAILED,
                            fastbootWireCode = "BACKUP_FAIL",
                            errorInfo = errInfo,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    }
                    appendLog(LogLevel.ERROR, "NANDROID", "Aborting flash because pre-flash backup failed [${errInfo.code}]: $err")
                    _uiState.update {
                        it.copy(
                            isOperationRunning = false,
                            operationLabel = "",
                            flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = false),
                            statusBannerMessage = "Flash aborted: pre-flash backup failed ($err)"
                        )
                    }
                    return@launch
                }
                nandroidBackupRepository.saveBackup(backupRes.entity)
                appendLog(
                    LogLevel.SUCCESS,
                    "NANDROID",
                    "Pre-flash backup saved & verified: ${backupRes.entity.backupName}"
                )
            }

            // Step 2: Flash partition via su + dd
            updateTaskInSession(taskId) {
                it.copy(
                    currentStage = FlashStage.STREAM_TRANSFER,
                    progressFraction = 0.55f,
                    throughputLabel = "Staging binary",
                    fastbootWireCode = "STAGE_IMG"
                )
            }
            _uiState.update {
                it.copy(
                    isOperationRunning = true,
                    operationLabel = "Flashing $partition via root shell...",
                    operationProgress = 0.7f
                )
            }
            updateTaskInSession(taskId) {
                it.copy(
                    currentStage = FlashStage.PARTITION_WRITE,
                    progressFraction = 0.75f,
                    throughputLabel = "dd -> $partition",
                    fastbootWireCode = "DD_SYNC"
                )
            }
            val flashRes = RootFlashEngine.flashUriToLocalPartition(
                context = getApplication(),
                suPath = suPath,
                uri = Uri.parse(pkg.uriString),
                partitionName = partition,
                onLog = { line -> appendLog(LogLevel.INFO, "ROOT", line) }
            )
            val errInfo = if (flashRes.success) null else {
                FastbootErrorClassifier.classify(flashRes.output.ifBlank { "Root dd write failed." }, FlashStage.PARTITION_WRITE)
            }
            updateTaskInSession(taskId) {
                if (flashRes.success) {
                    it.copy(
                        currentStage = FlashStage.VERIFIED_COMPLETE,
                        transferredBytes = it.totalBytes,
                        progressFraction = 1f,
                        throughputLabel = "SYNC OK",
                        fastbootWireCode = "SYNC_OK",
                        status = PartitionTaskStatus.SUCCEEDED,
                        finishedAtMillis = System.currentTimeMillis()
                    )
                } else {
                    it.copy(
                        status = PartitionTaskStatus.FAILED,
                        fastbootWireCode = "DD_FAIL",
                        errorInfo = errInfo,
                        finishedAtMillis = System.currentTimeMillis()
                    )
                }
            }
            _uiState.update {
                it.copy(
                    isOperationRunning = false,
                    operationLabel = "",
                    operationProgress = if (flashRes.success) 1f else 0f,
                    flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = flashRes.success),
                    statusBannerMessage = if (flashRes.success) {
                        "Flashed ${pkg.fileName} to $partition. Nandroid backup ready if boot fails."
                    } else {
                        "Local root flash failed: ${flashRes.output}"
                    }
                )
            }
            appendLog(
                if (flashRes.success) LogLevel.SUCCESS else LogLevel.ERROR,
                "ROOT",
                flashRes.output.ifBlank { if (flashRes.success) "Partition flash succeeded." else "Partition flash failed." }
            )
        }
    }

    fun createManualNandroidBackup() {
        val local = _uiState.value.localDevice ?: return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isOperationRunning = true,
                    operationLabel = "Creating Nandroid partition backup...",
                    operationProgress = 0f
                )
            }
            val res = RootFlashEngine.createPreFlashNandroidBackup(
                context = getApplication(),
                telemetry = local,
                partitionsToBackup = _uiState.value.backupPartitionsSelection.toList(),
                onProgress = { p, lbl ->
                    _uiState.update { it.copy(operationProgress = p, operationLabel = lbl) }
                },
                onLog = { line -> appendLog(LogLevel.INFO, "NANDROID", line) }
            )
            if (res.success && res.entity != null) {
                nandroidBackupRepository.saveBackup(res.entity)
                appendLog(LogLevel.SUCCESS, "NANDROID", "Saved Nandroid backup: ${res.entity.backupName}")
                _uiState.update {
                    it.copy(
                        isOperationRunning = false,
                        operationLabel = "",
                        statusBannerMessage = "Nandroid backup '${res.entity.backupName}' created and SHA-256 verified."
                    )
                }
            } else {
                val msg = res.errorMessage ?: "Nandroid backup failed."
                appendLog(LogLevel.ERROR, "NANDROID", msg)
                _uiState.update {
                    it.copy(
                        isOperationRunning = false,
                        operationLabel = "",
                        statusBannerMessage = msg
                    )
                }
            }
        }
    }

    fun queueTwrpAutoBackupAndFlash(romPathOnDevice: String?) {
        val local = _uiState.value.localDevice ?: return
        val suPath = local.rootBinaryPath ?: run {
            appendLog(LogLevel.ERROR, "RECOVERY", "Root access required to write /cache/recovery/openrecoveryscript.")
            return
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val backupName = "nandroid_${local.deviceCodename}_$stamp"

        viewModelScope.launch {
            val res = RootFlashEngine.writeTwrpAutoBackupAndFlashScript(
                suPath = suPath,
                backupName = backupName,
                romZipPathOnDevice = romPathOnDevice
            )
            if (res.success) {
                val entity = NandroidBackupEntity(
                    backupName = backupName,
                    createdAtMillis = System.currentTimeMillis(),
                    deviceModel = local.modelNumber,
                    deviceCodename = local.deviceCodename,
                    androidVersion = local.androidRelease,
                    activeSlot = local.activeSlot,
                    backupMode = "RECOVERY_TWRP_ORS",
                    storagePath = "/cache/recovery/openrecoveryscript",
                    partitionsCsv = "system,data,boot,vendor",
                    totalSizeBytes = 0L,
                    sha256Manifest = "",
                    isVerified = true
                )
                nandroidBackupRepository.saveBackup(entity)
                appendLog(LogLevel.SUCCESS, "RECOVERY", "Queued TWRP OpenRecoveryScript: backup SDBO $backupName")
                _uiState.update {
                    it.copy(statusBannerMessage = "OpenRecoveryScript queued. Reboot to Recovery to run Nandroid backup & flash.")
                }
            } else {
                appendLog(LogLevel.ERROR, "RECOVERY", "Failed writing OpenRecoveryScript: ${res.output}")
                _uiState.update { it.copy(statusBannerMessage = "Recovery script failed: ${res.output}") }
            }
        }
    }

    fun verifyBackup(backup: NandroidBackupEntity) {
        viewModelScope.launch {
            val res = RootFlashEngine.verifyBackupIntegrity(backup)
            val level = if (res.valid) LogLevel.SUCCESS else LogLevel.ERROR
            appendLog(level, "VERIFY", "${backup.backupName}: ${res.verifiedCount}/${res.totalExpectedCount} verified")
            res.details.forEach { d -> appendLog(LogLevel.INFO, "VERIFY", d) }
            _uiState.update {
                it.copy(
                    statusBannerMessage = if (res.valid) {
                        "Nandroid '${backup.backupName}' passed SHA-256 verification (${res.verifiedCount}/${res.totalExpectedCount})."
                    } else {
                        "Verification failed for '${backup.backupName}'."
                    }
                )
            }
        }
    }

    /**
     * Boot-failure rescue restoration!
     * - In USB_OTG_FASTBOOT mode: restores every backed-up .img partition to a connected bootlooping phone via Fastboot!
     * - In LOCAL_DEVICE mode: restores via su + dd (or queues TWRP restore script).
     */
    fun restoreNandroidBackup(backup: NandroidBackupEntity) {
        val state = _uiState.value
        val eligibility = state.eligibilityResult
        if (eligibility == null || !eligibility.canInitiateFlash) {
            val msg = eligibility?.summaryMessage ?: "Target device failed Supported Devices DB check."
            appendLog(LogLevel.ERROR, "RESTORE", "Restore blocked: $msg")
            _uiState.update { it.copy(statusBannerMessage = msg) }
            return
        }

        if (backup.backupMode == "RECOVERY_TWRP_ORS") {
            val suPath = state.localDevice?.rootBinaryPath ?: return
            viewModelScope.launch {
                val res = RootFlashEngine.writeTwrpRestoreScript(suPath, backup.backupName)
                appendLog(
                    if (res.success) LogLevel.SUCCESS else LogLevel.ERROR,
                    "RESTORE",
                    if (res.success) "Queued TWRP restore for ${backup.backupName}" else res.output
                )
                _uiState.update {
                    it.copy(statusBannerMessage = if (res.success) "TWRP restore queued. Reboot to Recovery." else res.output)
                }
            }
            return
        }

        when (state.targetMode) {
            TargetMode.USB_OTG_FASTBOOT -> restoreBackupOverUsbFastboot(backup)
            TargetMode.LOCAL_DEVICE -> restoreBackupLocally(backup)
        }
    }

    private fun restoreBackupOverUsbFastboot(backup: NandroidBackupEntity) {
        val usb = _uiState.value.activeUsbDevice ?: run {
            appendLog(LogLevel.ERROR, "RESCUE", "Connect the bootlooping phone in Fastboot mode via USB OTG first.")
            return
        }
        val raw = rawUsbDeviceMap[usb.deviceId] ?: return
        if (!usb.hasPermission) {
            requestUsbPermission(usb.deviceId)
            return
        }

        viewModelScope.launch {
            val dir = File(backup.storagePath)
            val parts = backup.partitionList
            val initialTasks = parts.mapIndexed { idx, part ->
                val imgFile = File(dir, "$part.img")
                PartitionFlashTask(
                    id = "rescue_${idx}_$part",
                    partitionName = part,
                    sourceFileName = imgFile.name,
                    totalBytes = imgFile.length().coerceAtLeast(1L),
                    currentStage = FlashStage.PRE_FLIGHT_GATE,
                    status = PartitionTaskStatus.PENDING
                )
            }
            _uiState.update {
                it.copy(
                    isOperationRunning = true,
                    operationLabel = "Verifying backup integrity before USB rescue...",
                    operationProgress = 0f,
                    flashSession = FlashSessionProgress(
                        sessionTitle = "Boot-Failure USB Rescue: ${backup.backupName}",
                        transportLabel = "USB OTG FASTBOOT",
                        tasks = initialTasks
                    )
                )
            }
            val verify = RootFlashEngine.verifyBackupIntegrity(backup)
            if (!verify.valid) {
                val errInfo = FastbootErrorClassifier.classify(
                    "Backup SHA-256 verification failed before rescue.",
                    FlashStage.PRE_FLIGHT_GATE
                )
                initialTasks.firstOrNull()?.let { first ->
                    updateTaskInSession(first.id) {
                        it.copy(
                            status = PartitionTaskStatus.FAILED,
                            fastbootWireCode = "SHA_FAIL",
                            errorInfo = errInfo,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    }
                }
                _uiState.update {
                    it.copy(
                        isOperationRunning = false,
                        operationLabel = "",
                        flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = false),
                        statusBannerMessage = "Rescue aborted: backup integrity check failed."
                    )
                }
                appendLog(LogLevel.ERROR, "RESCUE", "Integrity check failed for ${backup.backupName}")
                return@launch
            }

            for ((index, part) in parts.withIndex()) {
                val imgFile = File(dir, "$part.img")
                val taskId = initialTasks[index].id
                updateTaskInSession(taskId) {
                    it.copy(
                        status = PartitionTaskStatus.ACTIVE,
                        currentStage = FlashStage.USB_HANDSHAKE,
                        progressFraction = 0.05f,
                        throughputLabel = "Queued (${index + 1}/${parts.size})",
                        fastbootWireCode = "USB_CLAIM"
                    )
                }
                _uiState.update {
                    it.copy(
                        operationLabel = "Rescue flashing $part (${index + 1}/${parts.size})...",
                        operationProgress = index.toFloat() / parts.size.coerceAtLeast(1).toFloat()
                    )
                }
                val res = UsbFastbootEngine.flashFileToPartition(
                    context = getApplication(),
                    device = raw,
                    file = imgFile,
                    partitionName = part,
                    onStageUpdate = { update ->
                        val overall = (index + update.fraction) / parts.size.coerceAtLeast(1).toFloat()
                        updateTaskInSession(taskId) { task ->
                            task.copy(
                                currentStage = update.stage,
                                transferredBytes = update.transferredBytes,
                                totalBytes = update.totalBytes,
                                progressFraction = update.fraction,
                                throughputLabel = update.throughputLabel,
                                fastbootWireCode = update.wireCode ?: task.fastbootWireCode,
                                status = PartitionTaskStatus.ACTIVE
                            )
                        }
                        _uiState.update {
                            it.copy(
                                operationProgress = overall,
                                operationThroughput = update.throughputLabel,
                                operationLabel = "Rescue ${update.stage.shortLabel}: $part (${index + 1}/${parts.size})"
                            )
                        }
                    },
                    onLog = { line -> appendLog(LogLevel.PROTOCOL, "RESCUE", line) }
                )
                if (!res.success) {
                    val lastStage = _uiState.value.flashSession?.tasks?.firstOrNull { it.id == taskId }?.currentStage
                        ?: FlashStage.PARTITION_WRITE
                    val errInfo = res.errorInfo ?: FastbootErrorClassifier.classify(res.message, lastStage)
                    updateTaskInSession(taskId) {
                        it.copy(
                            status = PartitionTaskStatus.FAILED,
                            fastbootWireCode = res.wireCode ?: "FAIL",
                            errorInfo = errInfo,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    }
                    _uiState.update {
                        it.copy(
                            isOperationRunning = false,
                            operationLabel = "",
                            flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = false),
                            statusBannerMessage = "USB Rescue failed on '$part' [${errInfo.code}]: ${res.message}"
                        )
                    }
                    appendLog(
                        LogLevel.ERROR,
                        "RESCUE",
                        "Failed restoring $part [${errInfo.code}]: ${res.message} | ${errInfo.remediation}"
                    )
                    return@launch
                } else {
                    updateTaskInSession(taskId) {
                        it.copy(
                            currentStage = FlashStage.VERIFIED_COMPLETE,
                            transferredBytes = it.totalBytes,
                            progressFraction = 1f,
                            throughputLabel = "OKAY",
                            fastbootWireCode = res.wireCode ?: "OKAY",
                            status = PartitionTaskStatus.SUCCEEDED,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    }
                }
            }

            _uiState.update {
                it.copy(
                    isOperationRunning = false,
                    operationLabel = "",
                    operationProgress = 1f,
                    operationThroughput = "",
                    flashSession = it.flashSession?.copy(isFinished = true, sessionSucceeded = true),
                    statusBannerMessage = "Boot-failure rescue complete! Restored ${parts.size} partition(s) from ${backup.backupName}."
                )
            }
            appendLog(LogLevel.SUCCESS, "RESCUE", "USB OTG Rescue restored ${parts.size} partition(s). Safe to reboot.")
        }
    }

    private fun restoreBackupLocally(backup: NandroidBackupEntity) {
        val local = _uiState.value.localDevice ?: return
        viewModelScope.launch {
            val dir = File(backup.storagePath)
            val parts = backup.partitionList
            val initialTasks = parts.mapIndexed { idx, part ->
                val imgFile = File(dir, "$part.img")
                PartitionFlashTask(
                    id = "local_rescue_${idx}_$part",
                    partitionName = part,
                    sourceFileName = imgFile.name,
                    totalBytes = imgFile.length().coerceAtLeast(1L),
                    currentStage = FlashStage.PRE_FLIGHT_GATE,
                    status = PartitionTaskStatus.PENDING
                )
            }
            _uiState.update {
                it.copy(
                    isOperationRunning = true,
                    operationLabel = "Restoring Nandroid backup...",
                    operationProgress = 0f,
                    flashSession = FlashSessionProgress(
                        sessionTitle = "Local Nandroid Rescue: ${backup.backupName}",
                        transportLabel = "LOCAL ROOT (su + dd)",
                        tasks = initialTasks
                    )
                )
            }
            val res = RootFlashEngine.restoreNandroidBackupLocal(
                telemetry = local,
                backup = backup,
                onProgress = { p, lbl ->
                    _uiState.update { state ->
                        val activePart = lbl.removePrefix("Restoring ").removeSuffix("...").trim()
                        val updatedTasks = state.flashSession?.tasks?.map { task ->
                            when {
                                p >= 1f -> task.copy(
                                    currentStage = FlashStage.VERIFIED_COMPLETE,
                                    transferredBytes = task.totalBytes,
                                    progressFraction = 1f,
                                    throughputLabel = "SYNC OK",
                                    fastbootWireCode = "SYNC_OK",
                                    status = PartitionTaskStatus.SUCCEEDED
                                )
                                task.partitionName == activePart -> task.copy(
                                    currentStage = FlashStage.PARTITION_WRITE,
                                    progressFraction = 0.65f,
                                    throughputLabel = "dd -> ${task.partitionName}",
                                    fastbootWireCode = "DD_SYNC",
                                    status = PartitionTaskStatus.ACTIVE
                                )
                                task.status == PartitionTaskStatus.ACTIVE -> task.copy(
                                    currentStage = FlashStage.VERIFIED_COMPLETE,
                                    transferredBytes = task.totalBytes,
                                    progressFraction = 1f,
                                    throughputLabel = "SYNC OK",
                                    fastbootWireCode = "SYNC_OK",
                                    status = PartitionTaskStatus.SUCCEEDED
                                )
                                else -> task
                            }
                        }
                        state.copy(
                            operationProgress = p,
                            operationLabel = lbl,
                            flashSession = if (updatedTasks != null) state.flashSession?.copy(tasks = updatedTasks) else state.flashSession
                        )
                    }
                },
                onLog = { line -> appendLog(LogLevel.INFO, "RESTORE", line) }
            )
            _uiState.update { state ->
                val updatedTasks = state.flashSession?.tasks?.map { task ->
                    if (res.success) {
                        task.copy(
                            currentStage = FlashStage.VERIFIED_COMPLETE,
                            transferredBytes = task.totalBytes,
                            progressFraction = 1f,
                            throughputLabel = "SYNC OK",
                            fastbootWireCode = "SYNC_OK",
                            status = PartitionTaskStatus.SUCCEEDED,
                            finishedAtMillis = task.finishedAtMillis ?: System.currentTimeMillis()
                        )
                    } else if (task.status == PartitionTaskStatus.ACTIVE || task.status == PartitionTaskStatus.PENDING) {
                        val errInfo = FastbootErrorClassifier.classify(res.output, FlashStage.PARTITION_WRITE)
                        task.copy(
                            status = PartitionTaskStatus.FAILED,
                            fastbootWireCode = "DD_FAIL",
                            errorInfo = if (task.status == PartitionTaskStatus.ACTIVE) errInfo else task.errorInfo,
                            finishedAtMillis = System.currentTimeMillis()
                        )
                    } else {
                        task
                    }
                }
                state.copy(
                    isOperationRunning = false,
                    operationLabel = "",
                    flashSession = state.flashSession?.copy(
                        tasks = updatedTasks ?: state.flashSession.tasks,
                        isFinished = true,
                        sessionSucceeded = res.success
                    ),
                    statusBannerMessage = res.output
                )
            }
            appendLog(if (res.success) LogLevel.SUCCESS else LogLevel.ERROR, "RESTORE", res.output)
        }
    }

    fun deleteBackup(id: Int) {
        viewModelScope.launch {
            val backup = nandroidBackupRepository.getById(id)
            if (backup != null && backup.backupMode == "LOCAL_ROOT_DD") {
                runCatching { File(backup.storagePath).deleteRecursively() }
            }
            nandroidBackupRepository.deleteBackup(id)
            appendLog(LogLevel.INFO, "NANDROID", "Removed backup record #$id")
        }
    }

    fun runUsbFastbootControlCommand(command: String) {
        val usb = _uiState.value.activeUsbDevice ?: return
        val raw = rawUsbDeviceMap[usb.deviceId] ?: return
        if (!usb.hasPermission) {
            requestUsbPermission(usb.deviceId)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isOperationRunning = true, operationLabel = "Executing $command...") }
            val res = UsbFastbootEngine.executeSimpleCommand(getApplication(), raw, command) { line ->
                appendLog(LogLevel.PROTOCOL, "FASTBOOT", line)
            }
            _uiState.update {
                it.copy(
                    isOperationRunning = false,
                    operationLabel = "",
                    statusBannerMessage = if (res.success) "$command: OKAY ${res.message}" else "$command FAILED: ${res.message}"
                )
            }
        }
    }

    fun updateFirmwareUrlInput(url: String) {
        _uiState.update { it.copy(firmwareUrlInput = url) }
    }

    fun updateFirmwareExpectedShaInput(sha: String) {
        _uiState.update { it.copy(firmwareExpectedShaInput = sha) }
    }

    fun refreshDownloadedFirmware() {
        val list = com.example.engine.FirmwareDownloader.listDownloadedFiles(getApplication())
        _uiState.update { it.copy(downloadedFirmwareFiles = list) }
    }

    fun startFirmwareDownload() {
        val state = _uiState.value
        val url = state.firmwareUrlInput.trim()
        if (url.isBlank()) {
            _uiState.update { it.copy(statusBannerMessage = "Enter a firmware .zip or .img download URL first.") }
            return
        }
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingFirmware = true,
                    downloadProgress = 0f,
                    downloadStatusText = "Connecting..."
                )
            }
            appendLog(LogLevel.INFO, "DOWNLOAD", "Downloading firmware from $url")
            val result = com.example.engine.FirmwareDownloader.downloadFirmware(
                context = getApplication(),
                rawUrl = url,
                expectedSha256 = state.firmwareExpectedShaInput,
                onProgress = { prog, label ->
                    _uiState.update { it.copy(downloadProgress = prog, downloadStatusText = label) }
                }
            )
            refreshDownloadedFirmware()
            if (result.success && result.file != null) {
                appendLog(
                    LogLevel.SUCCESS,
                    "DOWNLOAD",
                    "Downloaded ${result.file.name} (${result.file.length()} B) SHA-256=${result.sha256?.take(16)}..."
                )
                _uiState.update {
                    it.copy(
                        isDownloadingFirmware = false,
                        downloadProgress = 1f,
                        downloadStatusText = "Verified & ready",
                        expectedChecksumInput = state.firmwareExpectedShaInput.ifBlank { result.sha256.orEmpty() },
                        statusBannerMessage = "Downloaded '${result.file.name}'. Inspecting & verifying signature..."
                    )
                }
                inspectRomPackage(Uri.fromFile(result.file))
            } else {
                val msg = result.errorMessage ?: "Download failed."
                appendLog(LogLevel.ERROR, "DOWNLOAD", msg)
                _uiState.update {
                    it.copy(
                        isDownloadingFirmware = false,
                        downloadProgress = 0f,
                        downloadStatusText = "",
                        statusBannerMessage = msg
                    )
                }
            }
        }
    }

    fun cancelFirmwareDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _uiState.update {
            it.copy(
                isDownloadingFirmware = false,
                downloadProgress = 0f,
                downloadStatusText = "Cancelled"
            )
        }
        appendLog(LogLevel.WARN, "DOWNLOAD", "Firmware download cancelled by user.")
    }

    fun loadDownloadedFirmwareForUpgrade(item: com.example.engine.DownloadedFirmwareFile) {
        inspectRomPackage(item.contentUri)
    }

    fun deleteDownloadedFirmware(item: com.example.engine.DownloadedFirmwareFile) {
        runCatching { item.file.delete() }
        refreshDownloadedFirmware()
        appendLog(LogLevel.INFO, "DOWNLOAD", "Deleted local firmware file: ${item.fileName}")
    }

    fun clearLogs() {
        _uiState.update { it.copy(consoleLogs = emptyList()) }
    }

    fun dismissFlashSession() {
        val current = _uiState.value.flashSession ?: return
        if (current.isFinished) {
            _uiState.update { it.copy(flashSession = null) }
        }
    }

    private fun updateTaskInSession(
        taskId: String,
        transform: (PartitionFlashTask) -> PartitionFlashTask
    ) {
        _uiState.update { state ->
            val session = state.flashSession ?: return@update state
            val updated = session.tasks.map { if (it.id == taskId) transform(it) else it }
            state.copy(flashSession = session.copy(tasks = updated))
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    private fun appendLog(level: LogLevel, tag: String, message: String) {
        val entry = ConsoleLogEntry(
            id = ++logCounter,
            timestamp = timeFormat.format(Date()),
            level = level,
            tag = tag,
            message = message
        )
        _uiState.update { state ->
            val updated = (state.consoleLogs + entry).takeLast(250)
            state.copy(consoleLogs = updated)
        }
    }

    private fun sdkToVersionLabel(sdk: Int): String = when (sdk) {
        29 -> "10"
        30 -> "11"
        31, 32 -> "12"
        33 -> "13"
        34 -> "14"
        35 -> "15"
        36 -> "16"
        else -> sdk.toString()
    }
}
