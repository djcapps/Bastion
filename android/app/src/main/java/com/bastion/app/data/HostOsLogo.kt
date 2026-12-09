package com.bastion.app.data

/** Small monospace marks for the operating system reported by the paired workstation. */
internal enum class HostOsLogo(val label: String, art: String, private vararg val ids: String) {
    WINDOWS("Windows", """
        ###### ######
        ###### ######
        ###### ######

        ###### ######
        ###### ######
        ###### ######
    """, "windows"),
    FEDORA("Fedora", """
            .-----.
          .'   ### '.
         /    ## ##  \
        |  ######     |
        | ##  ##     /
        |  ####  _.-'
        '-------'
    """, "fedora"),
    ARCH("Arch Linux", """
              /\
             /##\
            /'###\
           /##''##\
          /##/  \##\
         /#.'    '.#\
        /.'        '.\
    """, "arch"),
    MACOS("macOS", """
                .#'
              .#'
          .-##-.-##.
         /########'
        |########(
         \########'.
          '##'  '##'
    """, "macos", "darwin"),
    DEBIAN("Debian", """
            .-----.
          .'  .--. '.
         /  .' .-.  |
        |   |  '-' .'
         \   '----'
          '-.
            '---.
    """, "debian"),
    UBUNTU("Ubuntu", """
          o  .----.
           .'      '.
          /       .-'
         |        | O
          \       '-.
           '.      .'
          o  '----'
    """, "ubuntu"),
    MINT("Linux Mint", """
        ______
        \_  | |__ __
          | | |  V  |
          | | | | | |
          | |_|_|_| |
          \________/
    """, "linuxmint"),
    ALPINE("Alpine Linux", """
            /\   /\
           /##\ /##\
          /#/\#V#/\#\
         /#/  \#/  \#\
        /_/    V    \_\
    """, "alpine"),
    MANJARO("Manjaro", """
        #######  ###
        #######  ###
        ##       ###
        ##  ###  ###
        ##  ###  ###
        ##  ###  ###
    """, "manjaro"),
    OPENSUSE("openSUSE", """
                ___
          _____/ o \__
         /  __    ___/
        (  / _\  (
         \ '._/  /
          '--' \_\_
    """, "opensuse", "opensuse-leap", "opensuse-tumbleweed", "opensuse-slowroll"),
    LINUX("Linux", """
             .--.
            (o  o)
            / >< \
           /|    |\
          / |    | \
          '-\____/-'
          (__/  \__)
    """, "linux"),
    UNKNOWN("OS unavailable", """
        .-----------.
        |           |
        |  >_       |
        '-----------'
            _|_|_
    """);

    val ascii = art.trimIndent()

    companion object {
        private val byId = entries.flatMap { logo -> logo.ids.map { it to logo } }.toMap()
        private val legacyNames = listOf(
            "microsoft windows" to WINDOWS, "windows" to WINDOWS,
            "mac os x" to MACOS, "macos" to MACOS, "darwin" to MACOS,
            "arch linux" to ARCH, "fedora" to FEDORA, "debian" to DEBIAN, "ubuntu" to UBUNTU,
            "linux mint" to MINT, "alpine linux" to ALPINE, "manjaro" to MANJARO,
            "opensuse" to OPENSUSE
        )
        private val linuxWord = Regex("""\blinux\b""")

        fun forHost(osId: String?, osName: String?, osFamily: String? = null): HostOsLogo {
            val id = osId.orEmpty().trim().lowercase()
            val name = osName.orEmpty().trim().lowercase()
            val family = byId[osFamily.orEmpty().trim().lowercase()]

            // A stable distro ID takes precedence over branding in the display name.
            if (id.isNotEmpty() && id != "null" && id != "unknown" && id != "linux") {
                return byId[id] ?: family ?: if (linuxWord.containsMatchIn(name)) LINUX else UNKNOWN
            }
            if (name.startsWith("windows subsystem for linux")) return LINUX
            val legacy = byId[name] ?: legacyNames.firstOrNull { (prefix, _) ->
                name.startsWith("$prefix ") || name == prefix
            }?.second
            if (id == "linux" || family == LINUX) {
                return when (legacy) {
                    null, WINDOWS, MACOS -> LINUX
                    else -> legacy
                }
            }
            return legacy ?: family ?: if (linuxWord.containsMatchIn(name)) LINUX else UNKNOWN
        }
    }
}
