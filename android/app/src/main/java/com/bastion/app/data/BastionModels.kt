package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

private val validAddress = Regex("[A-Za-z0-9._:%-]{1,253}")
internal fun String?.asEndpoint() = this?.trim()?.takeIf {
    !it.equals("null", true) && validAddress.matches(it)
}
private fun JSONObject.strings(key: String): List<String> {
    val arr = optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.takeIf(String::isNotBlank) }
}

enum class HostStatus { ONLINE, WARN, CRIT, OFFLINE }

enum class RenderStyle { BRAILLE, HYBRID }

data class ReportedOs(val id: String?, val name: String?) {
    companion object {
        fun fromJson(o: JSONObject): ReportedOs? {
            fun field(key: String) = (o.opt(key) as? String)?.trim()?.takeIf {
                it.isNotEmpty() && !it.equals("unknown", true) && !it.equals("null", true)
            }
            val id = field("os_id")
            val name = field("os_name")
            return if (id != null || name != null) ReportedOs(id, name) else null
        }
    }
}

data class SavedHost(
    val id: String,
    val name: String,
    val lanIp: String? = null,
    val tailscaleIp: String? = null,
    val port: Int = 9842,
    val certSha256: String = "",
    val macs: List<String> = emptyList(),
    val os: String = "unknown",
    // Inventory comes from the last authenticated snapshot, or a legacy QR before the first one.
    val cpuSummary: String? = null,
    val ramGb: Int? = null,
    val knownGpus: List<String> = emptyList(),
    val knownShells: List<String> = emptyList(),
    val knownHarnesses: List<String> = emptyList(),
    val knownRuntimes: List<String> = emptyList(),
    val reportedOs: ReportedOs? = null,
    val clusterName: String? = null,
    val rdpPort: Int? = null,
    val lastAddress: String? = null,
    val rdpFingerprint: String? = null,
    val alias: String? = null,
) {
    val label: String get() = alias ?: name

    // Only a display hint for machines with the same name. Trust always uses the full fingerprint.
    fun displayTag(hosts: List<SavedHost>): String? {
        val duplicates = hosts.filter { it.id != id && it.label.equals(label, ignoreCase = true) }
        if (duplicates.isEmpty()) return null
        val prefix = certSha256.take(6)
        return if (duplicates.none { it.certSha256.startsWith(prefix, ignoreCase = true) }) prefix.uppercase()
            else id.takeLast(6).uppercase()
    }
    fun displayLabel(hosts: List<SavedHost>) = displayTag(hosts)?.let { "$it · $label" } ?: label

    fun endpoints(): List<String> = listOf(lastAddress, tailscaleIp, lanIp).mapNotNull { it.asEndpoint() }.distinct()

    fun primaryEndpoint(): String = endpoints().firstOrNull() ?: "-"

    // DNS is only an address hint. Native TLS still checks the entire pairing fingerprint.
    fun agentAddresses(): List<String> {
        val known = endpoints()
        if (known.isEmpty() || !certSha256.matches(Regex("[a-fA-F0-9]{64}"))) return known
        return (known + "bastion-${certSha256.take(16).lowercase()}.local").distinct()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("lan_ip", lanIp ?: "")
        put("tailscale_ip", tailscaleIp ?: "")
        put("port", port)
        put("cert_sha256", certSha256)
        put("macs", JSONArray(macs))
        put("os", os)
        put("os_id", reportedOs?.id)
        put("os_name", reportedOs?.name)
        put("cluster_name", clusterName)
        put("rdp_port", rdpPort)
        put("last_address", lastAddress)
        put("rdp_fingerprint", rdpFingerprint)
        put("alias", alias)
        put("cpu_summary", cpuSummary ?: "")
        if (ramGb != null) put("ram_gb", ramGb)
        put("known_gpus", JSONArray(knownGpus))
        put("known_shells", JSONArray(knownShells))
        put("known_harnesses", JSONArray(knownHarnesses))
        put("known_runtimes", JSONArray(knownRuntimes))
    }

    companion object {
        fun fromJson(o: JSONObject): SavedHost {
            return SavedHost(
                id = o.getString("id").also { require(it.isNotBlank()) },
                name = o.getString("name").also { require(it.isNotBlank()) },
                lanIp = o.optString("lan_ip").asEndpoint(),
                alias = o.optString("alias").takeIf { it.isNotBlank() },
                lastAddress = o.optString("last_address").asEndpoint(),
                rdpFingerprint = o.optString("rdp_fingerprint").takeIf { it.matches(Regex("[A-F0-9]{64}")) },
                tailscaleIp = o.optString("tailscale_ip").asEndpoint(),
                port = o.optInt("port", 9842),
                rdpPort = o.optInt("rdp_port").takeIf { it in 1..65535 },
                certSha256 = o.getString("cert_sha256").also { require(it.matches(Regex("[0-9a-fA-F]{64}"))) },
                macs = o.strings("macs"),
                os = o.optString("os", "unknown"),
                reportedOs = ReportedOs.fromJson(o),
                clusterName = (o.opt("cluster_name") as? String)?.takeIf { it.isNotBlank() },
                cpuSummary = o.optString("cpu_summary").takeIf { it.isNotBlank() && it != "null" },
                ramGb = if (o.has("ram_gb") && !o.isNull("ram_gb")) o.optInt("ram_gb").takeIf { it > 0 } else null,
                knownGpus = o.strings("known_gpus"),
                knownShells = o.strings("known_shells"),
                knownHarnesses = o.strings("known_harnesses"),
                knownRuntimes = o.strings("known_runtimes"),
            )
        }
    }
}

data class GpuTelemetry(
    val name: String,
    val utilPct: Int,
    val tempC: Int,
    val vramUsedMb: Int,
    val vramTotalMb: Int,
    val powerW: Float
)

data class DiskTelemetry(
    val mount: String,
    val usedGb: Long,
    val totalGb: Long,
    val pct: Int
)

data class UpsTelemetry(
    val status: String,
    val chargePct: Int,
    val watts: Int,
    val runtimeMin: Int,
    val onBattery: Boolean
)

data class ShellOption(
    val id: String,
    val label: String,
    val path: String
)

data class HarnessOption(
    val id: String,
    val label: String,
    val kind: String, // "cli" or "http_api"
    val command: String,
    val models: List<String>
)

data class HostSnapshotData(
    val hostName: String,
    val reportedOs: ReportedOs?,
    val cpuModel: String,
    val cpuThreads: Int,
    val cpuPct: Float,
    val ramUsedGb: Float,
    val ramTotalGb: Float,
    val uptimeSecs: Long,
    val lanIp: String?,
    val tailscaleIp: String?,
    val macs: List<String>,
    val gpus: List<GpuTelemetry>,
    val disks: List<DiskTelemetry>,
    val ups: UpsTelemetry?,
    val shells: List<ShellOption>,
    val harnesses: List<HarnessOption>,
    val defaultCwd: String,
    val proxmox: ProxmoxInventory? = null,
    val rdpPort: Int? = null,
    val rdpFingerprint: String? = null,
    val runtimes: List<String> = emptyList()
) {
    // Keep volatile readings out of the encrypted file. Missing data during a host refresh
    // must not erase a usable address or the inventory shown when the machine sleeps.
    fun updateSavedDetails(host: SavedHost, connectedVia: String? = null): SavedHost {
        val nextPort = rdpPort ?: host.rdpPort
        return host.copy(
            reportedOs = reportedOs ?: host.reportedOs,
            clusterName = proxmox?.name,
            lastAddress = connectedVia.asEndpoint() ?: host.lastAddress,
            lanIp = lanIp.asEndpoint() ?: host.lanIp,
            tailscaleIp = tailscaleIp.asEndpoint() ?: host.tailscaleIp,
            macs = macs.distinct().sorted().ifEmpty { host.macs },
            cpuSummary = cpuModel.trim().takeIf { it.isNotEmpty() } ?: host.cpuSummary,
            ramGb = ramTotalGb.takeIf { it.isFinite() && it > 0 }?.roundToInt()?.coerceAtLeast(1) ?: host.ramGb,
            knownGpus = gpus.map { it.name }.filter(String::isNotBlank).ifEmpty { host.knownGpus },
            knownShells = shells.map { it.label }.filter(String::isNotBlank).ifEmpty { host.knownShells },
            knownHarnesses = harnesses.map { it.label }.filter(String::isNotBlank).ifEmpty { host.knownHarnesses },
            knownRuntimes = runtimes.ifEmpty { host.knownRuntimes },
            rdpPort = nextPort,
            rdpFingerprint = rdpFingerprint ?: host.rdpFingerprint?.takeIf { nextPort == host.rdpPort }
        )
    }

    fun computedStatus(): HostStatus {
        val hotGpu = gpus.any { it.tempC >= 85 }
        val warnGpu = gpus.any { it.tempC >= 75 }
        val highRam = ramTotalGb > 0f && (ramUsedGb / ramTotalGb) >= 0.90f
        val fullDisk = disks.any { it.pct >= 90 }
        val warnDisk = disks.any { it.pct >= 80 }
        return when {
            hotGpu || highRam || fullDisk || ups?.onBattery == true -> HostStatus.CRIT
            warnGpu || warnDisk -> HostStatus.WARN
            else -> HostStatus.ONLINE
        }
    }

    companion object {
        fun fromJson(o: JSONObject): HostSnapshotData {
            val gpusArr = o.optJSONArray("gpus") ?: JSONArray()
            val gpus = (0 until gpusArr.length()).map {
                val g = gpusArr.getJSONObject(it)
                GpuTelemetry(
                    name = g.optString("name"),
                    utilPct = if (g.optBoolean("load_unavailable")) -1 else g.optInt("util_pct", -1),
                    tempC = g.optInt("temp_c"),
                    vramUsedMb = if (g.optBoolean("vram_used_unavailable")) -1 else g.optInt("vram_used_mb", -1),
                    vramTotalMb = g.optInt("vram_total_mb"),
                    powerW = g.optDouble("power_w", 0.0).toFloat()
                )
            }
            val disksArr = o.optJSONArray("disks") ?: JSONArray()
            val disks = (0 until disksArr.length()).map {
                val d = disksArr.getJSONObject(it)
                DiskTelemetry(
                    mount = d.optString("mount"),
                    usedGb = d.optLong("used_gb"),
                    totalGb = d.optLong("total_gb"),
                    pct = d.optInt("pct")
                )
            }
            val upsObj = o.optJSONObject("ups")
            val ups = upsObj?.let {
                UpsTelemetry(
                    status = it.optString("status"),
                    chargePct = it.optInt("charge_pct"),
                    watts = it.optInt("watts"),
                    runtimeMin = it.optInt("runtime_min"),
                    onBattery = it.optBoolean("on_battery")
                )
            }
            val shellsArr = o.optJSONArray("shells") ?: JSONArray()
            val shells = (0 until shellsArr.length()).map {
                val s = shellsArr.getJSONObject(it)
                ShellOption(s.optString("id"), s.optString("label"), s.optString("path"))
            }
            val harnessesArr = o.optJSONArray("harnesses") ?: JSONArray()
            val harnesses = (0 until harnessesArr.length()).map {
                val h = harnessesArr.getJSONObject(it)
                val mArr = h.optJSONArray("models") ?: JSONArray()
                val models = (0 until mArr.length()).map { idx -> mArr.optString(idx) }
                HarnessOption(
                    id = h.optString("id"),
                    label = h.optString("label"),
                    kind = h.optString("kind"),
                    command = h.optString("command"),
                    models = models
                )
            }
            val macsArr = o.optJSONArray("macs") ?: JSONArray()
            val macs = (0 until macsArr.length()).map { macsArr.optString(it) }

            return HostSnapshotData(
                hostName = o.optString("host_name"),
                reportedOs = ReportedOs.fromJson(o),
                cpuModel = o.optString("cpu_model"),
                cpuThreads = o.optInt("cpu_threads"),
                cpuPct = o.optDouble("cpu_pct", 0.0).toFloat(),
                ramUsedGb = o.optDouble("ram_used_gb", 0.0).toFloat(),
                ramTotalGb = o.optDouble("ram_total_gb", 0.0).toFloat(),
                uptimeSecs = o.optLong("uptime_secs"),
                lanIp = o.optString("lan_ip").takeIf { it.isNotBlank() && it != "null" },
                tailscaleIp = o.optString("tailscale_ip").takeIf { it.isNotBlank() && it != "null" },
                macs = macs,
                gpus = gpus,
                disks = disks,
                ups = ups,
                shells = shells,
                harnesses = harnesses,
                defaultCwd = o.optString("default_cwd", ""),
                rdpPort = o.optInt("rdp_port").takeIf { it in 1..65535 },
                rdpFingerprint = o.optString("rdp_fingerprint").uppercase().takeIf { it.matches(Regex("[A-F0-9]{64}")) },
                runtimes = o.strings("runtimes"),
                proxmox = o.optJSONObject("proxmox")?.let(ProxmoxInventory::fromJson)
            )
        }
    }
}

data class CompletionSuggestion(
    val insertText: String,
    val displayText: String,
    val kind: String,
    val detail: String? = null
)

data class ScriptMacro(
    val name: String,
    val command: String
)

enum class SessionKind { LOCAL, AGENT }
enum class SessionState { OPENING, ATTACHED, DETACHED, ENDED }

data class TerminalTab(
    val state: SessionState = SessionState.ATTACHED,
    val statusText: String = "",
    val epoch: String = "",
    val closePending: Boolean = false,
    val termId: Long,
    val title: String,
    val kind: SessionKind,
    val hostId: String? = null,
    val connId: Long = -1L,
    val shellId: String = "local",
    val cwd: String = "",
    val nickname: String = "",
    val marker: TabMarker = TabMarker.Default,
    val holdHours: Int = 0,
    val confirmedHours: Int? = null,
    val memoryDays: Int = 0,
    val picker: String? = null,
    val isHarness: Boolean = false
)
