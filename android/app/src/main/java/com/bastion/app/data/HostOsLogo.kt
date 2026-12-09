package com.bastion.app.data

/** Logo selected from the identity reported by the workstation's agent. */
internal enum class HostOsLogo(val label: String, val slug: String, vararg val alternateIds: String) {
    ALMA("AlmaLinux", "almalinux"),
    ALPINE("Alpine Linux", "alpine"),
    ARCH("Arch Linux", "arch"),
    ARCHCRAFT("Archcraft", "archcraft"),
    ARTIX("Artix Linux", "artix"),
    BAZZITE("Bazzite", "bazzite"),
    CACHY("CachyOS", "cachyos"),
    CENTOS("CentOS", "centos"),
    DEBIAN("Debian", "debian"),
    DEEPIN("deepin", "deepin"),
    DEVUAN("Devuan", "devuan"),
    ELEMENTARY("elementary OS", "elementary"),
    ENDEAVOUR("EndeavourOS", "endeavouros"),
    FEDORA("Fedora", "fedora"),
    GARUDA("Garuda Linux", "garuda"),
    GENTOO("Gentoo", "gentoo"),
    KALI("Kali Linux", "kali"),
    KUBUNTU("Kubuntu", "kubuntu"),
    MINT("Linux Mint", "linuxmint"),
    MAGEIA("Mageia", "mageia"),
    MANJARO("Manjaro", "manjaro"),
    MX("MX Linux", "mx"),
    NEON("KDE neon", "neon"),
    NIXOS("NixOS", "nixos"),
    NOBARA("Nobara", "nobara"),
    OPENSUSE("openSUSE", "opensuse", "opensuse-leap", "opensuse-tumbleweed", "opensuse-slowroll", "opensuse-microos"),
    PARROT("Parrot OS", "parrot"),
    POP("Pop!_OS", "pop"),
    RASPBIAN("Raspberry Pi OS", "raspbian"),
    RHEL("Red Hat Enterprise Linux", "rhel"),
    ROCKY("Rocky Linux", "rocky"),
    SLACKWARE("Slackware", "slackware"),
    SOLUS("Solus", "solus"),
    STEAMOS("SteamOS", "steamos"),
    TAILS("Tails", "tails"),
    UBUNTU("Ubuntu", "ubuntu"),
    VOID("Void Linux", "void"),
    ZORIN("Zorin OS", "zorin"),
    LINUX("Linux", "linux"),
    MACOS("macOS", "macos", "darwin"),
    WINDOWS("Windows", "windows"),
    UNKNOWN("OS unavailable", "unknown");

    fun assetPath(detail: Boolean) =
        "os-logos/" + slug + (if (detail) "-detail.txt" else "-compact.txt")

    companion object {
        private val known = HostOsLogo.entries.filterNot { it == UNKNOWN }
        private val byId = buildMap {
            for (logo in known) {
                put(logo.slug, logo)
                logo.alternateIds.forEach { put(it, logo) }
            }
        }

        // Earlier agents returned a display name, sometimes without a stable distribution ID.
        private val byName = buildMap {
            putAll(byId)
            for (logo in known) put(logo.label.lowercase(), logo)
            put("microsoft windows", WINDOWS)
            put("mac os x", MACOS)
            put("os x", MACOS)
            put("red hat enterprise linux server", RHEL)
            put("pop os", POP)
            put("pop! os", POP)
            put("lmde", MINT)
        }
        private val namePrefixes = byName.keys.sortedByDescending { it.length }
        private val linuxWord = Regex("""\blinux\b""")
        private val genericIds = setOf("", "linux", "unknown", "null")

        fun forHost(osId: String?, osName: String?, osFamily: String? = null): HostOsLogo {
            val id = osId.orEmpty().trim().lowercase()
            val name = osName.orEmpty().trim().lowercase()
            val family = byId[osFamily.orEmpty().trim().lowercase()]
            if (id !in genericIds) {
                return byId[id] ?: family ?: if (linuxWord.containsMatchIn(name)) LINUX else UNKNOWN
            }
            if (name.startsWith("windows subsystem for linux")) return LINUX
            val named = byName[name] ?: namePrefixes.firstOrNull { name.startsWith("$it ") }?.let(byName::get)
            if (id == "linux" || family == LINUX) {
                return when (named) {
                    null, WINDOWS, MACOS -> LINUX
                    else -> named
                }
            }
            return named ?: family ?: if (linuxWord.containsMatchIn(name)) LINUX else UNKNOWN
        }
    }
}
