package com.example.engine

import com.example.model.OemRunbook

object OemRunbookCatalog {

    val runbooks: List<OemRunbook> = listOf(
        OemRunbook(
            id = "google_pixel",
            oemName = "Google Pixel / AOSP",
            protocolName = "Standard Fastboot & fastbootd",
            bootloaderKeyCombo = "Power + Volume Down (from powered-off state)",
            recoveryKeyCombo = "Bootloader Menu -> Volume Keys to Recovery Mode -> Power",
            unlockSteps = listOf(
                "Enable Developer Options -> toggle OEM Unlocking & USB Debugging.",
                "Boot into Bootloader mode (Power + Volume Down).",
                "Connect via USB-C OTG to another FlashForge phone or PC.",
                "Run: fastboot flashing unlock (wipes userdata)."
            ),
            flashSteps = listOf(
                "Verify SHA-256 of ROM ZIP or boot/init_boot.img in Inspector.",
                "For .img files: flash directly via FlashForge USB OTG Fastboot mode.",
                "For A/B OTA ROM ZIPs: boot recovery -> Apply update -> Apply from ADB (adb sideload <rom.zip>)."
            ),
            criticalWarnings = listOf(
                "Pixel 7/8/9 use init_boot for root ramdisk; do NOT flash Magisk-patched init_boot into boot.",
                "Do not relock bootloader while running custom unsigned images."
            )
        ),
        OemRunbook(
            id = "xiaomi_poco",
            oemName = "Xiaomi / POCO / Redmi",
            protocolName = "Mi Fastboot + Recovery Sideload",
            bootloaderKeyCombo = "Power + Volume Down (until FASTBOOT logo appears)",
            recoveryKeyCombo = "Power + Volume Up",
            unlockSteps = listOf(
                "Bind Mi Account in Settings -> Developer Options -> Mi Unlock status.",
                "Complete Xiaomi / HyperOS unlock authorization wait period.",
                "Unlock via official Mi Unlock tool before attempting partition writes."
            ),
            flashSteps = listOf(
                "Verify matching HyperOS/MIUI firmware vendor version required by the custom ROM.",
                "Flash custom recovery (.img) to recovery or boot/vendor_boot per device maintainer instructions.",
                "Boot into Recovery -> Format Data -> Sideload ROM ZIP."
            ),
            criticalWarnings = listOf(
                "Flashing across mismatched Android firmware baselines can cause modem/sensor loss.",
                "Never flash 'lock' scripts with custom ROMs on Xiaomi devices."
            )
        ),
        OemRunbook(
            id = "oneplus_oppo",
            oemName = "OnePlus / OPPO / Realme",
            protocolName = "Fastboot & fastbootd (Dynamic Super)",
            bootloaderKeyCombo = "Power + Volume Up + Volume Down (or adb reboot bootloader)",
            recoveryKeyCombo = "Power + Volume Down",
            unlockSteps = listOf(
                "Enable OEM Unlocking in Developer Options.",
                "Boot to Fastboot -> fastboot flashing unlock -> confirm with Volume + Power."
            ),
            flashSteps = listOf(
                "Flash boot / init_boot / dtbo / vendor_boot in bootloader mode.",
                "Reboot to recovery or fastbootd (fastboot reboot fastboot) for logical super partitions.",
                "Sideload A/B OTA ZIP and reboot."
            ),
            criticalWarnings = listOf(
                "Verify exact regional model (EU/IN/GL/CN) before flashing super or modem images.",
                "Carrier-locked T-Mobile OnePlus variants require an unlock token bin."
            )
        ),
        OemRunbook(
            id = "nothing",
            oemName = "Nothing Phone (1 / 2 / 2a)",
            protocolName = "Clean AOSP Fastboot",
            bootloaderKeyCombo = "Power + Volume Down",
            recoveryKeyCombo = "Bootloader Menu -> Recovery Mode",
            unlockSteps = listOf(
                "Enable Developer Options -> OEM Unlocking.",
                "Boot to Bootloader -> fastboot flashing unlock."
            ),
            flashSteps = listOf(
                "Verify package checksum and codename (Spacewar / Pong / Pacman).",
                "Flash boot / vendor_boot via USB OTG Fastboot, then sideload ROM ZIP in recovery."
            ),
            criticalWarnings = listOf(
                "If flashing vbmeta manually, verify whether --disable-verity --disable-verification is needed."
            )
        ),
        OemRunbook(
            id = "samsung",
            oemName = "Samsung Galaxy (Download Mode)",
            protocolName = "Odin / Heimdall (NOT Fastboot)",
            bootloaderKeyCombo = "Hold Vol Up + Vol Down while plugging USB cable (powered off)",
            recoveryKeyCombo = "Hold Power + Vol Up while USB connected",
            unlockSteps = listOf(
                "Global/Exynos models: Developer Options -> OEM Unlocking -> Long-press Vol Up in Download Mode.",
                "US/Canada Snapdragon models generally have non-unlockable bootloaders."
            ),
            flashSteps = listOf(
                "Samsung smartphones do NOT support Android Fastboot protocol.",
                "Use Odin (Windows) or Heimdall (Linux/macOS) with .tar.md5 AP/BL/CP/CSC packages or TWRP .tar."
            ),
            criticalWarnings = listOf(
                "Unlocking bootloader permanently trips Knox e-fuse (0x1), disabling Samsung Pay/Pass.",
                "FlashForge automatically blocks Fastboot transfers to Samsung models for safety."
            )
        ),
        OemRunbook(
            id = "motorola",
            oemName = "Motorola",
            protocolName = "Fastboot + OEM Unlock Token",
            bootloaderKeyCombo = "Power + Volume Down",
            recoveryKeyCombo = "Bootloader Menu -> Volume Down to Recovery -> Power",
            unlockSteps = listOf(
                "Run: fastboot oem get_unlock_data and paste data string to Motorola Developer Portal.",
                "Run: fastboot oem unlock <20_CHAR_TOKEN> twice to confirm."
            ),
            flashSteps = listOf(
                "Verify XT-model variant matches ROM pre-device metadata.",
                "Flash boot/recovery via USB OTG Fastboot and sideload ROM ZIP."
            ),
            criticalWarnings = listOf(
                "Amazon Prime / carrier-branded Moto models are often ineligible for unlock codes."
            )
        )
    )

    fun matchForManufacturer(manufacturer: String): OemRunbook {
        val m = manufacturer.lowercase()
        return when {
            "samsung" in m -> runbooks.first { it.id == "samsung" }
            "xiaomi" in m || "poco" in m || "redmi" in m -> runbooks.first { it.id == "xiaomi_poco" }
            "oneplus" in m || "oppo" in m || "realme" in m -> runbooks.first { it.id == "oneplus_oppo" }
            "nothing" in m -> runbooks.first { it.id == "nothing" }
            "motorola" in m -> runbooks.first { it.id == "motorola" }
            else -> runbooks.first { it.id == "google_pixel" }
        }
    }
}
