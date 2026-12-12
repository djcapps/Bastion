package com.bastion.app.data

import org.json.JSONArray
import org.json.JSONObject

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
    // Auto-detected hardware, shells, local AI, and harnesses decoded straight from QR
    val cpuSummary: String? = null,
    val ramGb: Int? = null,
    val knownGpus: List<String> = emptyList(),
    val knownShells: List<String> = emptyList(),
    val knownHarnesses: List<String> = emptyList(),
    val knownRuntimes: List<String> = emptyList(),
    val reportedOs: ReportedOs? = null,
    val clusterName: String? = null,
) {
    fun endpoints(): List<String> = listOfNotNull(tailscaleIp, lanIp).filter { it.isNotBlank() }

    fun primaryEndpoint(): String = tailscaleIp ?: lanIp ?: "-"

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
        put("cpu_summary", cpuSummary ?: "")
        if (ramGb != null) put("ram_gb", ramGb)
        put("known_gpus", JSONArray(knownGpus))
        put("known_shells", JSONArray(knownShells))
        put("known_harnesses", JSONArray(knownHarnesses))
        put("known_runtimes", JSONArray(knownRuntimes))
    }

    companion object {
        private fun readStrList(o: JSONObject, key: String): List<String> {
            val arr = o.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        }

        fun fromJson(o: JSONObject): SavedHost {
            return SavedHost(
                id = o.getString("id").also { require(it.isNotBlank()) },
                name = o.getString("name").also { require(it.isNotBlank()) },
                lanIp = o.optString("lan_ip").takeIf { it.isNotBlank() },
                tailscaleIp = o.optString("tailscale_ip").takeIf { it.isNotBlank() },
                port = o.optInt("port", 9842),
                certSha256 = o.getString("cert_sha256").also { require(it.matches(Regex("[0-9a-fA-F]{64}"))) },
                macs = readStrList(o, "macs"),
                os = o.optString("os", "unknown"),
                reportedOs = ReportedOs.fromJson(o),
                clusterName = (o.opt("cluster_name") as? String)?.takeIf { it.isNotBlank() },
                cpuSummary = o.optString("cpu_summary").takeIf { it.isNotBlank() && it != "null" },
                ramGb = if (o.has("ram_gb") && !o.isNull("ram_gb")) o.optInt("ram_gb").takeIf { it > 0 } else null,
                knownGpus = readStrList(o, "known_gpus"),
                knownShells = readStrList(o, "known_shells"),
                knownHarnesses = readStrList(o, "known_harnesses"),
                knownRuntimes = readStrList(o, "known_runtimes"),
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
    val proxmox: ProxmoxInventory? = null
) {
    fun updateSavedDetails(host: SavedHost) = host.copy(reportedOs = reportedOs ?: host.reportedOs, clusterName = proxmox?.name)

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
