use serde::{Deserialize, Serialize};

/// Pairing payload encoded into the QR code printed by `bastion-agent pair` and the desktop portal.
/// Compact `bastion://pair?...` URI carrying pinned TLS identity, LAN+Tailscale endpoints, WOL MAC,
/// plus auto-detected hardware (CPU, RAM, GPUs), shells, local AI servers, CLI harnesses, and runtimes.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PairUriPayload {
    pub version: u8,
    pub host_name: String,
    pub lan_ip: Option<String>,
    pub tailscale_ip: Option<String>,
    pub port: u16,
    /// Optional operator-supplied hint. Never a grant or a credential.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rdp_port: Option<u16>,
    /// SHA-256 hex fingerprint of the agent's self-signed TLS certificate.
    pub cert_sha256: String,
    /// One-time pairing secret (32 hex chars). Invalidated immediately after first pair.
    pub pair_token: String,
    /// Primary network adapter MACs for Wake-on-LAN.
    pub macs: Vec<String>,
    /// Platform tag: "windows" | "linux" | "macos"
    pub os: String,
    /// Compact CPU summary, e.g. "Ryzen 9 9950X 32T"
    #[serde(default)]
    pub cpu_summary: Option<String>,
    /// Total system RAM rounded to nearest GB
    #[serde(default)]
    pub ram_gb: Option<u16>,
    /// Compact GPU names, e.g. ["RTX 5090", "RTX 4090"]
    #[serde(default)]
    pub gpus: Vec<String>,
    /// Detected shell IDs, e.g. ["powershell", "cmd", "wsl"]
    #[serde(default)]
    pub shells: Vec<String>,
    /// Detected local AI servers & CLI coding harnesses, e.g. ["codex", "claude", "ollama"]
    #[serde(default)]
    pub harnesses: Vec<String>,
    /// Detected local infra/container runtimes, e.g. ["docker", "ups"]
    #[serde(default)]
    pub runtimes: Vec<String>,
}

impl PairUriPayload {
    pub fn to_uri(&self) -> String {
        self.encode(true)
    }

    /// Keep camera targets small. The authenticated snapshot supplies the full inventory.
    pub fn invitation(&self) -> String {
        self.encode(false)
    }

    fn encode(&self, include_inventory: bool) -> String {
        let mut params = vec![
            format!("v={}", self.version),
            format!("name={}", url_encode(&self.host_name)),
            format!("port={}", self.port),
            format!("fp={}", self.cert_sha256),
            format!("tok={}", self.pair_token),
            format!("os={}", url_encode(&self.os)),
        ];
        if let Some(port) = self.rdp_port.filter(|p| *p != 0) {
            params.push(format!("rdp={port}"));
        }
        if let Some(ref lan) = self.lan_ip {
            params.push(format!("lan={}", url_encode(lan)));
        }
        if let Some(ref ts) = self.tailscale_ip {
            params.push(format!("ts={}", url_encode(ts)));
        }
        if !include_inventory {
            return format!("bastion://pair?{}", params.join("&"));
        }
        if !self.macs.is_empty() {
            params.push(format!("mac={}", url_encode(&self.macs.join(","))));
        }
        if let Some(ref cpu) = self.cpu_summary {
            if !cpu.is_empty() {
                params.push(format!("cpu={}", url_encode(cpu)));
            }
        }
        if let Some(ram) = self.ram_gb {
            if ram > 0 {
                params.push(format!("ram={}", ram));
            }
        }
        if !self.gpus.is_empty() {
            params.push(format!("gpu={}", url_encode(&self.gpus.join(","))));
        }
        if !self.shells.is_empty() {
            params.push(format!("sh={}", url_encode(&self.shells.join(","))));
        }
        if !self.harnesses.is_empty() {
            params.push(format!("ai={}", url_encode(&self.harnesses.join(","))));
        }
        if !self.runtimes.is_empty() {
            params.push(format!("rt={}", url_encode(&self.runtimes.join(","))));
        }
        format!("bastion://pair?{}", params.join("&"))
    }

    pub fn from_uri(uri: &str) -> Result<Self, String> {
        let rest = uri
            .trim()
            .strip_prefix("bastion://pair?")
            .ok_or_else(|| "URI must start with bastion://pair?".to_string())?;

        let mut version = 1u8;
        let mut host_name = String::new();
        let mut lan_ip = None;
        let mut tailscale_ip = None;
        let mut port = 9842u16;
        let mut rdp_port = None;
        let mut cert_sha256 = String::new();
        let mut pair_token = String::new();
        let mut macs = Vec::new();
        let mut os = "unknown".to_string();
        let mut cpu_summary = None;
        let mut ram_gb = None;
        let mut gpus = Vec::new();
        let mut shells = Vec::new();
        let mut harnesses = Vec::new();
        let mut runtimes = Vec::new();

        let split_csv = |val: &str| -> Vec<String> {
            val.split(',')
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .collect()
        };

        for part in rest.split('&') {
            if let Some((k, v)) = part.split_once('=') {
                let val = url_decode(v);
                match k {
                    "v" => version = val.parse().unwrap_or(1),
                    "name" => host_name = val,
                    "lan" if !val.is_empty() => lan_ip = Some(val),
                    "ts" if !val.is_empty() => tailscale_ip = Some(val),
                    "port" => port = val.parse().unwrap_or(9842),
                    "rdp" => rdp_port = val.parse().ok().filter(|p| *p != 0),
                    "fp" => cert_sha256 = val,
                    "tok" => pair_token = val,
                    "os" => os = val,
                    "mac" if !val.is_empty() => macs = split_csv(&val),
                    "cpu" if !val.is_empty() => cpu_summary = Some(val),
                    "ram" if !val.is_empty() => ram_gb = val.parse().ok(),
                    "gpu" if !val.is_empty() => gpus = split_csv(&val),
                    "sh" if !val.is_empty() => shells = split_csv(&val),
                    "ai" if !val.is_empty() => harnesses = split_csv(&val),
                    "rt" if !val.is_empty() => runtimes = split_csv(&val),
                    _ => {}
                }
            }
        }

        if host_name.is_empty() || cert_sha256.is_empty() {
            return Err("Missing required host name or cert fingerprint in pairing URI".into());
        }

        Ok(Self {
            version,
            host_name,
            lan_ip,
            tailscale_ip,
            port,
            rdp_port,
            cert_sha256,
            pair_token,
            macs,
            os,
            cpu_summary,
            ram_gb,
            gpus,
            shells,
            harnesses,
            runtimes,
        })
    }
}

fn url_encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char);
            }
            _ => out.push_str(&format!("%{:02X}", b)),
        }
    }
    out
}

fn url_decode(s: &str) -> String {
    let bytes = s.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                out.push((hi << 4) | lo);
                i += 3;
                continue;
            }
        } else if bytes[i] == b'+' {
            out.push(b' ');
            i += 1;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

/// GPU telemetry entry reported by `bastion-agent`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GpuInfo {
    pub name: String,
    pub util_pct: u8,
    #[serde(default)]
    pub load_unavailable: bool,
    pub temp_c: i32,
    pub vram_used_mb: u32,
    #[serde(default)]
    pub vram_used_unavailable: bool,
    pub vram_total_mb: u32,
    pub power_w: f32,
}

/// Disk volume entry reported by `bastion-agent`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DiskInfo {
    pub mount: String,
    pub used_gb: u64,
    pub total_gb: u64,
    pub pct: u8,
}

/// UPS telemetry if local NUT daemon is reachable.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UpsInfo {
    pub status: String,
    pub charge_pct: u8,
    pub watts: u32,
    pub runtime_min: u32,
    pub on_battery: bool,
}

/// Available shell on a host machine.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ShellInfo {
    pub id: String,    // "powershell", "pwsh", "cmd", "wsl", "bash", "zsh"
    pub label: String, // "PowerShell", "CMD", "WSL2", "Bash"
    pub path: String,
}

/// Detected AI / coding harness on the host machine.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HarnessInfo {
    pub id: String,          // "codex", "claude", "opencode", "hermes", "agy", "ollama", etc.
    pub label: String,       // "Codex", "Claude", "OpenCode", "Hermes", "Ollama"
    pub kind: HarnessKind,   // Cli or HttpApi
    pub command: String,     // CLI binary or HTTP endpoint URL
    pub models: Vec<String>, // Populated for Ollama / OpenAI-compatible HTTP endpoints
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HarnessKind {
    Cli,
    HttpApi,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProxmoxCluster {
    pub name: String,
    pub status: ProxmoxStatus,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub message: Option<String>,
    pub nodes: Vec<ProxmoxNode>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ProxmoxStatus {
    Loading,
    Ready,
    Unavailable,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProxmoxNode {
    pub name: String,
    pub status: String,
    pub guests: Vec<ProxmoxGuest>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ProxmoxGuest {
    pub vmid: u32,
    pub name: String,
    pub kind: String,
    pub status: String,
    pub template: bool,
}

/// Live telemetry + capability snapshot streamed periodically by `bastion-agent`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HostSnapshot {
    /// SHA-256 of the RDP listener's leaf certificate, never included in QR invitations.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rdp_fingerprint: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub rdp_port: Option<u16>,
    pub host_name: String,
    pub os_name: String,
    /// Linux os-release ID or a platform ID such as "windows" or "macos".
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub os_id: Option<String>,
    pub cpu_model: String,
    pub cpu_threads: u16,
    pub cpu_pct: f32,
    pub ram_used_gb: f32,
    pub ram_total_gb: f32,
    pub uptime_secs: u64,
    pub lan_ip: Option<String>,
    pub tailscale_ip: Option<String>,
    pub macs: Vec<String>,
    pub gpus: Vec<GpuInfo>,
    pub disks: Vec<DiskInfo>,
    pub ups: Option<UpsInfo>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub proxmox: Option<ProxmoxCluster>,
    pub shells: Vec<ShellInfo>,
    pub harnesses: Vec<HarnessInfo>,
    #[serde(default)]
    pub runtimes: Vec<String>,
    pub default_cwd: String,
}

/// One tab-completion suggestion for the mobile 3-layer completion bar.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CompletionItem {
    pub insert_text: String,
    pub display_text: String,
    pub kind: String, // "cmd", "flag", "path", "arg", "macro", "history"
    pub detail: Option<String>,
}

/// Messages sent from Bastion mobile client -> `bastion-agent`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ClientMsg {
    /// Pair a brand-new phone using the one-time QR token.
    PairRequest {
        device_name: String,
        client_pubkey_hex: String,
        pair_token: String,
        /// Ed25519 signature over the server's challenge nonce.
        signature_hex: String,
    },
    /// Authenticate an already-paired phone by signing the challenge nonce.
    AuthResponse {
        client_pubkey_hex: String,
        signature_hex: String,
    },
    /// Open an interactive PTY session (shell or detected CLI harness).
    OpenShell {
        session_id: String,
        #[serde(default)]
        resumable: bool,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        retention_hours: Option<u16>,
        shell_id: String,
        cwd: Option<String>,
        command: Option<String>,
        cols: u16,
        rows: u16,
    },
    /// Rebind an existing device-owned PTY and replay output starting at byte offset.
    AttachShell {
        session_id: String,
        after: u64,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        retention_hours: Option<u16>,
    },
    /// Raw UTF-8/ANSI input bytes (base64-encoded) into an active PTY.
    PtyInput {
        session_id: String,
        data_b64: String,
    },
    /// Resize an active PTY cleanly.
    PtyResize {
        session_id: String,
        cols: u16,
        rows: u16,
    },
    /// Close an active PTY session.
    CloseShell {
        session_id: String,
    },
    /// Query live remote shell tab-completion (PowerShell TabExpansion2, CMD paths, bash compgen).
    CompleteRequest {
        request_id: String,
        shell_id: String,
        line: String,
        cursor: usize,
        cwd: Option<String>,
    },
    /// Thin streaming prompt passthrough to an HTTP AI endpoint hosted on the machine (e.g. Ollama).
    HttpPromptRequest {
        request_id: String,
        harness_id: String,
        model: String,
        prompt: String,
    },
    /// Request an immediate fresh telemetry snapshot.
    RequestSnapshot,
    Ping {
        ts_ms: u64,
    },
}

/// Messages sent from `bastion-agent` -> Bastion mobile client.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum ServerMsg {
    /// Initial handshake challenge sent immediately after TLS WebSocket upgrade.
    AuthChallenge {
        nonce_hex: String,
        host_name: String,
        agent_version: String,
    },
    /// Authentication or pairing succeeded.
    AuthOk {
        host_name: String,
        snapshot: HostSnapshot,
        /// Random per-agent-process identity. Older agents omit this capability.
        #[serde(default)]
        session_epoch: Option<String>,
    },
    /// Authentication or pairing failed.
    AuthError {
        message: String,
    },
    /// Periodic or requested telemetry & harness refresh.
    Snapshot {
        snapshot: HostSnapshot,
    },
    /// Confirmation that a PTY session is live.
    ShellOpened {
        session_id: String,
        shell_label: String,
        cwd: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        retention_hours: Option<u16>,
    },
    ShellUnavailable { session_id: String, message: String },
    /// Raw PTY output stream (base64-encoded).
    PtyOutput {
        session_id: String,
        data_b64: String,
        #[serde(default)]
        offset: Option<u64>,
        #[serde(default)]
        replay: bool,
    },
    /// PTY process exited.
    ShellClosed {
        session_id: String,
        exit_code: Option<i32>,
    },
    /// Tab-completion suggestions for the floating mobile bar.
    CompleteResponse {
        request_id: String,
        replace_start: usize,
        items: Vec<CompletionItem>,
    },
    /// Streaming text chunk from a host-side Ollama / HTTP endpoint.
    HttpPromptChunk {
        request_id: String,
        delta: String,
        done: bool,
        error: Option<String>,
    },
    Error {
        message: String,
    },
    Pong {
        ts_ms: u64,
    },
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn snapshot_from_older_agent_retains_its_os_name() {
        let snapshot: HostSnapshot = serde_json::from_value(serde_json::json!({
            "host_name": "desk", "os_name": "Arch Linux", "cpu_model": "", "cpu_threads": 2,
            "cpu_pct": 0, "ram_used_gb": 1, "ram_total_gb": 2, "uptime_secs": 1,
            "macs": [], "gpus": [], "disks": [], "shells": [], "harnesses": [], "default_cwd": "/"
        })).unwrap();
        assert_eq!(snapshot.os_name, "Arch Linux");
        assert_eq!(snapshot.os_id, None);
        assert!(snapshot.proxmox.is_none());
        assert!(serde_json::to_value(&snapshot).unwrap().get("proxmox").is_none());
    }

    #[test]
    fn legacy_output_and_open_default_to_transport_scoped_sessions() {
        let msg: ClientMsg = serde_json::from_str(r#"{"type":"open_shell","session_id":"1","shell_id":"sh","cols":80,"rows":24}"#).unwrap();
        assert!(matches!(msg, ClientMsg::OpenShell { resumable: false, retention_hours: None, .. }));
        let msg: ClientMsg = serde_json::from_str(r#"{"type":"attach_shell","session_id":"1","after":0}"#).unwrap();
        assert!(matches!(msg, ClientMsg::AttachShell { retention_hours: None, .. }));
        let msg: ServerMsg = serde_json::from_str(r#"{"type":"shell_opened","session_id":"1","shell_label":"sh","cwd":"/"}"#).unwrap();
        assert!(matches!(msg, ServerMsg::ShellOpened { retention_hours: None, .. }));
        let msg: ServerMsg = serde_json::from_str(r#"{"type":"pty_output","session_id":"1","data_b64":"YQ=="}"#).unwrap();
        assert!(matches!(msg, ServerMsg::PtyOutput { offset: None, replay: false, .. }));
    }

    #[test]
    fn pair_uri_roundtrip() {
        let p = PairUriPayload {
            version: 2,
            host_name: "DJ-WKS2".into(),
            lan_ip: Some("192.168.0.36".into()),
            tailscale_ip: Some("100.99.120.97".into()),
            port: 9842,
            rdp_port: Some(3391),
            cert_sha256: "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789".into(),
            pair_token: "deadbeefdeadbeefdeadbeefdeadbeef".into(),
            macs: vec!["B0:82:E2:AD:7E:39".into()],
            os: "windows".into(),
            cpu_summary: Some("Ryzen 9 9950X 32T".into()),
            ram_gb: Some(62),
            gpus: vec!["RTX 5090".into(), "RTX 4090".into()],
            shells: vec!["powershell".into(), "cmd".into(), "wsl".into()],
            harnesses: vec!["codex".into(), "claude".into(), "ollama".into()],
            runtimes: vec!["docker".into()],
        };
        let uri = p.to_uri();
        assert!(uri.len() < 460, "QR URI stayed compact: {} bytes", uri.len());
        let compact = p.invitation();
        assert!(compact.len() < uri.len());
        let short = PairUriPayload::from_uri(&compact).unwrap();
        assert_eq!(short.cert_sha256, p.cert_sha256);
        assert_eq!(short.pair_token, p.pair_token);
        assert_eq!(short.lan_ip, p.lan_ip);
        assert_eq!(short.tailscale_ip, p.tailscale_ip);
        assert_eq!(short.rdp_port, p.rdp_port);
        assert!(short.gpus.is_empty() && short.macs.is_empty());
        let parsed = PairUriPayload::from_uri(&uri).unwrap();
        assert_eq!(parsed.version, 2);
        assert_eq!(parsed.host_name, "DJ-WKS2");
        assert_eq!(parsed.rdp_port, Some(3391));
        for replacement in ["", "&rdp=0", "&rdp=65536", "&rdp=invalid"] {
            let old = PairUriPayload::from_uri(&uri.replace("&rdp=3391", replacement)).unwrap();
            assert_eq!(old.rdp_port, None);
            assert!(!old.to_uri().contains("&rdp="));
        }
        assert_eq!(parsed.lan_ip.as_deref(), Some("192.168.0.36"));
        assert_eq!(parsed.tailscale_ip.as_deref(), Some("100.99.120.97"));
        assert_eq!(parsed.macs, vec!["B0:82:E2:AD:7E:39"]);
        assert_eq!(parsed.cpu_summary.as_deref(), Some("Ryzen 9 9950X 32T"));
        assert_eq!(parsed.ram_gb, Some(62));
        assert_eq!(parsed.gpus, vec!["RTX 5090", "RTX 4090"]);
        assert_eq!(parsed.shells, vec!["powershell", "cmd", "wsl"]);
        assert_eq!(parsed.harnesses, vec!["codex", "claude", "ollama"]);
        assert_eq!(parsed.runtimes, vec!["docker"]);
        assert_eq!(parsed.port, 9842);
    }
}
