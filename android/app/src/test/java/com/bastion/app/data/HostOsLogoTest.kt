package com.bastion.app.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostOsLogoTest {
    @Test fun stableDistroIdSelectsLogoIndependentlyOfDisplayName() {
        assertEquals(HostOsLogo.ARCH, HostOsLogo.forHost(" Arch ", "Rolling release", "linux"))
        assertEquals(HostOsLogo.FEDORA, HostOsLogo.forHost("fedora", "Workstation Edition", "linux"))
        assertEquals(HostOsLogo.MINT, HostOsLogo.forHost("linuxmint", "Debian Edition", "linux"))
        assertEquals(HostOsLogo.OPENSUSE, HostOsLogo.forHost("opensuse-tumbleweed", null))
        assertEquals(HostOsLogo.WINDOWS, HostOsLogo.forHost("windows", "Windows 11 Pro"))
        assertEquals(HostOsLogo.MACOS, HostOsLogo.forHost("macos", null))
    }

    @Test fun earlierAgentsCanReportTheOsNameAndFamilyAlone() {
        assertEquals(HostOsLogo.WINDOWS, HostOsLogo.forHost(null, "Microsoft Windows 11 Pro", "windows"))
        assertEquals(HostOsLogo.FEDORA, HostOsLogo.forHost(null, "Fedora Linux 43 (Workstation Edition)", "linux"))
        assertEquals(HostOsLogo.ARCH, HostOsLogo.forHost(null, "Arch Linux", "linux"))
        assertEquals(HostOsLogo.DEBIAN, HostOsLogo.forHost("linux", "Debian GNU/Linux 13", "linux"))
        assertEquals(HostOsLogo.MACOS, HostOsLogo.forHost(null, "Darwin 24.1"))
        assertEquals(HostOsLogo.ALPINE, HostOsLogo.forHost(null, "Alpine Linux v3", "linux"))
        assertEquals(HostOsLogo.UBUNTU, HostOsLogo.forHost(null, "Ubuntu 24.04 LTS", "linux"))
    }

    @Test fun unmatchedDerivativesAndSimilarWordsDontClaimAnotherDistrosMark() {
        assertEquals(HostOsLogo.LINUX, HostOsLogo.forHost("example", "Fedora Linux Remix", "linux"))
        assertEquals(HostOsLogo.LINUX, HostOsLogo.forHost(null, "ArchLabs Linux", "linux"))
        assertEquals(HostOsLogo.LINUX, HostOsLogo.forHost(null, "Custom Linux based on Ubuntu"))
        assertEquals(HostOsLogo.UNKNOWN, HostOsLogo.forHost(null, "Architecture Workstation"))
        assertEquals(HostOsLogo.LINUX, HostOsLogo.forHost(null, "Windows Subsystem for Linux"))
    }

    @Test fun missingTelemetryUsesThePairingPlatformWhenAvailable() {
        assertEquals(HostOsLogo.LINUX, HostOsLogo.forHost(null, null, "linux"))
        assertEquals(HostOsLogo.WINDOWS, HostOsLogo.forHost("", "", "windows"))
        assertEquals(HostOsLogo.MACOS, HostOsLogo.forHost(null, null, "macos"))
        assertEquals(HostOsLogo.UNKNOWN, HostOsLogo.forHost(null, null, "unknown"))
        assertEquals(HostOsLogo.UNKNOWN, HostOsLogo.forHost("unknown", ""))
    }

    @Test fun detectsEveryCataloguedIdAndLegacyName() {
        for (logo in HostOsLogo.entries.filterNot { it == HostOsLogo.UNKNOWN }) {
            assertEquals(logo, HostOsLogo.forHost(logo.slug, null))
            assertEquals(logo, HostOsLogo.forHost(null, "${logo.label} 12.1"))
            for (alias in logo.alternateIds) assertEquals(logo, HostOsLogo.forHost(alias, null))
        }
        assertEquals(HostOsLogo.POP, HostOsLogo.forHost("pop", "Pop!_OS 24.04 LTS", "linux"))
        assertEquals(HostOsLogo.RHEL, HostOsLogo.forHost(null, "Red Hat Enterprise Linux 9.5", "linux"))
        assertEquals(HostOsLogo.MINT, HostOsLogo.forHost(null, "Linux Mint 22.1", "linux"))
    }

    @Test fun compactAndDetailedArtworkShipForEveryLogo() {
        val assets = File("src/main/assets")
        val paths = mutableSetOf<String>()
        val marks = mutableSetOf<String>()
        for (logo in HostOsLogo.entries) {
            for (detail in listOf(false, true)) {
                val path = logo.assetPath(detail)
                assertTrue(path, paths.add(path))
                val asset = assets.resolve(path)
                assertTrue("Missing artwork: $path", asset.isFile)
                val art = asset.readText().trimEnd('\r', '\n')
                assertTrue("Empty or duplicate artwork: $path", art.isNotBlank() && marks.add(art))
                val rows = art.lines()
                val maxRows = if (detail) 28 else 16
                val maxCols = if (detail) 56 else 32
                assertTrue(path, rows.size in 1..maxRows && rows.all { it.length <= maxCols })
                assertTrue(path, rows.all { row -> row.all { it.code in 32..126 } })
            }
        }
        val packaged = assets.resolve("os-logos").listFiles().orEmpty()
            .filter { it.name.endsWith("-compact.txt") || it.name.endsWith("-detail.txt") }
        assertEquals(paths, packaged.map { it.relativeTo(assets).invariantSeparatorsPath }.toSet())
    }
}
