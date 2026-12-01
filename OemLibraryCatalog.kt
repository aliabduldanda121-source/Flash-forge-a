package com.example.engine

data class OemLibraryProfile(
    val id: String,
    val oemName: String,
    val runbookId: String,
    val usbVendorIds: List<Int>,
    val primaryProtocol: String,
    val supportsStandardFastboot: Boolean,
    val supportsStockOtaSideloadOnLocked: Boolean,
    val bootloaderUnlockPolicy: String,
    val officialFirmwarePortal: String,
    val signingKeyNotes: String,
    val partitionArchitectureNotes: String
) {
    val formattedVendorIds: String
        get() = usbVendorIds.joinToString(", ") { "0x%04X".format(it) }
}

object OemLibraryCatalog {

    val profiles: List<OemLibraryProfile> = listOf(
        OemLibraryProfile(
            id = "google_pixel",
            oemName = "Google Pixel / AOSP",
            runbookId = "google_pixel",
            usbVendorIds = listOf(0x18D1),
            primaryProtocol = "FASTBOOT / FASTBOOTD",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = true,
            bootloaderUnlockPolicy = "OEM Unlocking + 'fastboot flashing unlock' (wipes userdata).",
            officialFirmwarePortal = "https://developers.google.com/android/images",
            signingKeyNotes = "Verified Boot (AVB 2.0) keys + Google OTA release certs; official full OTAs work on locked bootloaders via stock Recovery.",
            partitionArchitectureNotes = "A/B seamless slots (_a/_b); Pixel 7+ splits GKI ramdisk into init_boot."
        ),
        OemLibraryProfile(
            id = "samsung",
            oemName = "Samsung Galaxy",
            runbookId = "samsung",
            usbVendorIds = listOf(0x04E8),
            primaryProtocol = "ODIN / HEIMDALL",
            supportsStandardFastboot = false,
            supportsStockOtaSideloadOnLocked = false,
            bootloaderUnlockPolicy = "Exynos/Global Download Mode unlock trips Knox e-fuse 0x1 permanently; US/CA Snapdragon typically locked.",
            officialFirmwarePortal = "https://doc.samsungmobile.com",
            signingKeyNotes = "Samsung AP/BL/CP/CSC tar.md5 containers verified by S-Boot; Fastboot protocol is NOT implemented in stock bootloader.",
            partitionArchitectureNotes = "Download Mode + dynamic super.img; stock firmware flashed via Odin/Heimdall."
        ),
        OemLibraryProfile(
            id = "xiaomi_poco",
            oemName = "Xiaomi / POCO / Redmi",
            runbookId = "xiaomi_poco",
            usbVendorIds = listOf(0x2717, 0x18D1),
            primaryProtocol = "MI FASTBOOT / FASTBOOTD",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = true,
            bootloaderUnlockPolicy = "Mi Account binding + HyperOS/MIUI unlock authorization & Mi Unlock wait period.",
            officialFirmwarePortal = "https://c.mi.com/global",
            signingKeyNotes = "HyperOS / MIUI signed Fastboot & Recovery packages; anti-rollback index enforced on newer chipsets.",
            partitionArchitectureNotes = "Modern Snapdragon/Dimensity models use A/B + fastbootd dynamic super."
        ),
        OemLibraryProfile(
            id = "oneplus_oppo",
            oemName = "OnePlus / OPPO / Realme",
            runbookId = "oneplus_oppo",
            usbVendorIds = listOf(0x2A70, 0x22D9, 0x18D1),
            primaryProtocol = "FASTBOOT / FASTBOOTD",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = true,
            bootloaderUnlockPolicy = "Global OnePlus uses 'fastboot flashing unlock'; OPPO/Realme/carrier units may require official unlock APK/token.",
            officialFirmwarePortal = "https://service.oneplus.com",
            signingKeyNotes = "ColorOS/OxygenOS OTA payloads verified via embedded payload_properties + releasekey X.509 cert.",
            partitionArchitectureNotes = "Virtual A/B + dynamic super; fastbootd required to resize logical partitions."
        ),
        OemLibraryProfile(
            id = "nothing",
            oemName = "Nothing",
            runbookId = "nothing",
            usbVendorIds = listOf(0x2B0E, 0x18D1),
            primaryProtocol = "AOSP FASTBOOT / FASTBOOTD",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = true,
            bootloaderUnlockPolicy = "Clean AOSP 'fastboot flashing unlock' after toggling Developer Options -> OEM Unlocking.",
            officialFirmwarePortal = "https://nothing.tech/pages/support",
            signingKeyNotes = "Standard AVB 2.0 vbmeta + AOSP release-key signed incremental/full OTA packages.",
            partitionArchitectureNotes = "Dual-slot A/B + vendor_boot / init_boot on Nothing OS 2/3."
        ),
        OemLibraryProfile(
            id = "motorola",
            oemName = "Motorola",
            runbookId = "motorola",
            usbVendorIds = listOf(0x22B8, 0x18D1),
            primaryProtocol = "MOTOROLA FASTBOOT",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = true,
            bootloaderUnlockPolicy = "Motorola Bootloader Unlock Portal token ('fastboot oem get_unlock_data' -> 'fastboot oem unlock <TOKEN>').",
            officialFirmwarePortal = "https://en-us.support.motorola.com/app/standalone/bootloader/unlock-your-device-a",
            signingKeyNotes = "GPT/partition-table signed XML images + standard AVB boot verification.",
            partitionArchitectureNotes = "A/B slots with Motorola-specific fastboot sparsechunk images."
        ),
        OemLibraryProfile(
            id = "sony_xperia",
            oemName = "Sony Xperia",
            runbookId = "google_pixel",
            usbVendorIds = listOf(0x0FCE),
            primaryProtocol = "FASTBOOT / SONY FLASHMODE",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = false,
            bootloaderUnlockPolicy = "Sony Open Devices unlock code via IMEI ('fastboot oem unlock 0x<CODE>'); carrier/JP models often non-unlockable.",
            officialFirmwarePortal = "https://developer.sony.com/open-source/aosp-on-xperia-open-devices",
            signingKeyNotes = "SIN/TA-verified stock firmware requires Sony Companion/Emma or Flashtool; Open Devices uses standard Fastboot.",
            partitionArchitectureNotes = "A/B seamless partitions; DRM/TA keys handled separately on stock firmware."
        ),
        OemLibraryProfile(
            id = "fairphone",
            oemName = "Fairphone",
            runbookId = "google_pixel",
            usbVendorIds = listOf(0x2AE5, 0x18D1),
            primaryProtocol = "FASTBOOT / FASTBOOTD",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = true,
            bootloaderUnlockPolicy = "Developer Options -> OEM Unlocking + Fairphone portal unlock code -> 'fastboot flashing unlock'.",
            officialFirmwarePortal = "https://support.fairphone.com",
            signingKeyNotes = "Official factory images and CalyxOS/Graphene-style AVB custom public key support (avb_custom_key).",
            partitionArchitectureNotes = "Clean A/B partition layout with user-replaceable hardware support."
        ),
        OemLibraryProfile(
            id = "asus",
            oemName = "ASUS (ROG / Zenfone)",
            runbookId = "google_pixel",
            usbVendorIds = listOf(0x0B05),
            primaryProtocol = "FASTBOOT / RAW",
            supportsStandardFastboot = true,
            supportsStockOtaSideloadOnLocked = true,
            bootloaderUnlockPolicy = "Official ASUS Bootloader Unlock utility when available for model/region.",
            officialFirmwarePortal = "https://www.asus.com/support",
            signingKeyNotes = "Full UL-ASUS firmware ZIPs placed in internal storage are verified by stock updater on locked bootloaders.",
            partitionArchitectureNotes = "A/B slots with dual USB-C ports on ROG Phone models (use side port for host connection)."
        )
    )

    fun matchByVendorId(vendorId: Int): OemLibraryProfile? =
        profiles.firstOrNull { vendorId in it.usbVendorIds && vendorId != 0x18D1 }
            ?: profiles.firstOrNull { vendorId in it.usbVendorIds }

    fun matchByManufacturer(manufacturer: String): OemLibraryProfile {
        val m = manufacturer.lowercase()
        return when {
            "samsung" in m -> profiles.first { it.id == "samsung" }
            "xiaomi" in m || "poco" in m || "redmi" in m -> profiles.first { it.id == "xiaomi_poco" }
            "oneplus" in m || "oppo" in m || "realme" in m -> profiles.first { it.id == "oneplus_oppo" }
            "nothing" in m -> profiles.first { it.id == "nothing" }
            "motorola" in m -> profiles.first { it.id == "motorola" }
            "sony" in m -> profiles.first { it.id == "sony_xperia" }
            "fairphone" in m -> profiles.first { it.id == "fairphone" }
            "asus" in m -> profiles.first { it.id == "asus" }
            else -> profiles.first { it.id == "google_pixel" }
        }
    }

    fun search(query: String): List<OemLibraryProfile> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return profiles
        return profiles.filter {
            it.oemName.lowercase().contains(q) ||
                it.primaryProtocol.lowercase().contains(q) ||
                it.bootloaderUnlockPolicy.lowercase().contains(q) ||
                it.formattedVendorIds.lowercase().contains(q)
        }
    }
}
