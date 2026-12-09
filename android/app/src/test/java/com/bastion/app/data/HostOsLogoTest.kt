package com.bastion.app.data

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
        assertEquals(HostOsLogo.LINUX, HostOsLogo.forHost(null, "Archcraft", "linux"))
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

    @Test fun everyMarkFitsTheCompactDeckAndPreservesDistinctPrintableGlyphs() {
        val logos = HostOsLogo.entries
        assertEquals(logos.size, logos.distinctBy { it.ascii }.size)
        for (logo in logos) {
            val lines = logo.ascii.lines()
            assertTrue(logo.name, lines.size in 1..7 && lines.all { it.length <= 15 })
            assertTrue(logo.name, lines.all { line -> line.all { it.code in 32..126 } })
        }
    }
}
