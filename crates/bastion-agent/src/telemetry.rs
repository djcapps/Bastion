use bastion_proto::{DiskInfo, HarnessInfo, HarnessKind, HostSnapshot, ShellInfo, UpsInfo};
use std::net::IpAddr;
use std::path::PathBuf;
use std::time::{Duration, Instant};
use sysinfo::{Disks, MemoryRefreshKind, Networks, System, MINIMUM_CPU_UPDATE_INTERVAL};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::sync::{oneshot, Mutex, Semaphore};

// Coalesce phones that connect or poll together. Only ordinary local inventory
// goes here. Read listener details and authenticated data separately every time.
static INVENTORY: Mutex<Option<(Instant, HostSnapshot)>> = Mutex::const_new(None);

pub async fn collect_snapshot() -> HostSnapshot {
    let mut cached = INVENTORY.lock().await;
    let mut host = if let Some((_, host)) = cached
        .as_ref()
        .filter(|(at, _)| at.elapsed() < Duration::from_millis(500))
    {
        host.clone()
    } else {
        static GPU: Semaphore = Semaphore::const_new(1);
        static DISKS: Semaphore = Semaphore::const_new(1);
        static TOOLS: Semaphore = Semaphore::const_new(1);
        let (mut host, gpu, disks, tools, ups, http) = tokio::join!(
            local_host(),
            optional_sample(&GPU, crate::gpu::sample),
            optional_sample(&DISKS, detect_disks),
            optional_sample(&TOOLS, || (
                detect_shells(),
                detect_cli_harnesses(),
                detect_runtimes()
            )),
            detect_nut_ups(3493),
            detect_http_harnesses(),
        );
        host.gpus = gpu;
        host.disks = disks;
        (host.shells, host.harnesses, host.runtimes) = tools;
        host.harnesses.extend(http);
        host.ups = ups;
        if host.ups.is_some() {
            host.runtimes.push("ups".into());
        }
        *cached = Some((Instant::now(), host.clone()));
        host
    };
    host.rdp_port = crate::desktop::port();
    host
}

// Vendor commands and disconnected drives can block indefinitely. Keep at
// most one worker per probe, even after a timeout or a cancelled connection.
// Detached workers also cannot hold up the CLI's Tokio runtime on shutdown.
async fn optional_sample<T: Default + Send + 'static>(
    gate: &'static Semaphore,
    sample: impl FnOnce() -> T + Send + 'static,
) -> T {
    let Ok(permit) = gate.try_acquire() else {
        return T::default();
    };
    let (send, receive) = oneshot::channel();
    let _ = std::thread::Builder::new().spawn(move || {
        let _permit = permit;
        let _ = send.send(sample());
    });
    tokio::time::timeout(Duration::from_millis(650), receive)
        .await
        .ok()
        .and_then(Result::ok)
        .unwrap_or_default()
}

pub async fn authenticated_snapshot() -> HostSnapshot {
    let (mut host, cluster) = tokio::join!(collect_snapshot(), crate::proxmox::snapshot());
    host.proxmox = cluster;
    host.rdp_fingerprint = crate::desktop::fingerprint(host.rdp_port);
    host
}

async fn local_host() -> HostSnapshot {
    let mut host = tokio::task::spawn_blocking(collect_sync)
        .await
        .unwrap_or_else(|_| base_snapshot());

    if host.tailscale_ip.is_none() && !crate::config::loopback_only() {
        let mut cmd = tokio::process::Command::new("tailscale");
        cmd.args(["ip", "-4"]).kill_on_drop(true);
        #[cfg(windows)]
        cmd.creation_flags(0x08000000); // CREATE_NO_WINDOW
        if let Ok(Ok(out)) = tokio::time::timeout(Duration::from_millis(400), cmd.output()).await {
            if out.status.success() {
                host.tailscale_ip = String::from_utf8_lossy(&out.stdout)
                    .lines()
                    .next()
                    .and_then(|s| s.trim().parse::<std::net::Ipv4Addr>().ok())
                    .filter(|ip| matches!(ip.octets(), [100, 64..=127, ..]))
                    .map(|ip| ip.to_string());
            }
        }
    }
    host
}

fn base_snapshot() -> HostSnapshot {
    let os = crate::host_os::current();
    let (lan_ip, tailscale_ip, macs) = detect_network();
    HostSnapshot {
        host_name: crate::config::hostname_str(),
        rdp_port: None,
        rdp_fingerprint: None,
        os_name: os.name.clone(),
        os_id: Some(os.id.clone()),
        cpu_model: String::new(),
        cpu_threads: 1,
        cpu_pct: 0.0,
        ram_used_gb: 0.0,
        ram_total_gb: 0.0,
        uptime_secs: System::uptime(),
        lan_ip,
        tailscale_ip,
        macs,
        gpus: Vec::new(),
        disks: Vec::new(),
        ups: None,
        proxmox: None,
        shells: Vec::new(),
        harnesses: Vec::new(),
        runtimes: Vec::new(),
        default_cwd: dirs::home_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .to_string_lossy()
            .into_owned(),
    }
}

fn collect_sync() -> HostSnapshot {
    // Reuse CPU counters between polls. Only a first reading or a long idle
    // interval needs a fresh baseline. Process and swap data are never read.
    static SYSTEM: std::sync::Mutex<Option<(System, Instant)>> = std::sync::Mutex::new(None);
    let mut host = base_snapshot();
    let mut state = SYSTEM.lock().unwrap_or_else(|e| e.into_inner());
    let (sys, last) = state.get_or_insert_with(|| (System::new(), Instant::now()));
    if sys.cpus().is_empty() || last.elapsed() > Duration::from_secs(12) {
        sys.refresh_cpu_usage();
        std::thread::sleep(MINIMUM_CPU_UPDATE_INTERVAL);
    }
    if last.elapsed() >= MINIMUM_CPU_UPDATE_INTERVAL {
        sys.refresh_cpu_usage();
        *last = Instant::now();
    }
    sys.refresh_memory_specifics(MemoryRefreshKind::nothing().with_ram());
    host.cpu_model = sys
        .cpus()
        .first()
        .map(|c| c.brand().trim().to_owned())
        .unwrap_or_default();
    host.cpu_threads = sys.cpus().len().max(1) as u16;
    host.cpu_pct = sys.global_cpu_usage();
    host.ram_used_gb = sys.used_memory() as f32 / (1u64 << 30) as f32;
    host.ram_total_gb = sys.total_memory() as f32 / (1u64 << 30) as f32;
    host
}

/// Produce a short human-readable CPU label for compact QR encoding (e.g. "Ryzen 9 9950X 32T").
pub fn compact_cpu_label(raw: &str, threads: u16) -> String {
    let cleaned = raw
        .replace("AMD ", "")
        .replace("Intel(R) ", "")
        .replace("Core(TM) ", "Core ")
        .replace("16-Core Processor", "")
        .replace("12-Core Processor", "")
        .replace("8-Core Processor", "")
        .replace("24-Core Processor", "")
        .replace("Processor", "")
        .replace("CPU", "");
    let compact: String = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    let trimmed = compact[..compact.floor_char_boundary(24)].trim();
    if trimmed.is_empty() {
        format!("{}T", threads)
    } else {
        format!("{} {}T", trimmed, threads)
    }
}

fn detect_runtimes() -> Vec<String> {
    let mut rt = Vec::new();
    #[cfg(windows)]
    let checks: &[(&str, &[&str])] = &[
        ("docker", &["docker.exe"]),
        ("podman", &["podman.exe"]),
        ("kubectl", &["kubectl.exe"]),
        ("tailscale", &["tailscale.exe"]),
    ];
    #[cfg(not(windows))]
    let checks: &[(&str, &[&str])] = &[
        ("docker", &["docker"]),
        ("podman", &["podman"]),
        ("kubectl", &["kubectl"]),
        ("proxmox", &["pvesh"]),
        ("tailscale", &["tailscale"]),
    ];
    for &(tag, bins) in checks {
        if find_in_path(bins).is_some() {
            rt.push(tag.to_string());
        }
    }
    rt
}

pub fn detect_network() -> (Option<String>, Option<String>, Vec<String>) {
    if crate::config::loopback_only() {
        return (Some("127.0.0.1".into()), None, vec![]);
    }
    let networks = Networks::new_with_refreshed_list();
    let mut lan_ip: Option<String> = None;
    let mut ts_ip: Option<String> = None;
    let mut macs: Vec<String> = Vec::new();

    for (if_name, data) in &networks {
        let lower = if_name.to_lowercase();
        let is_virtual = lower.contains("vethernet")
            || lower.contains("wsl")
            || lower.contains("docker")
            || lower.contains("loopback")
            || lower.contains("virtual")
            || lower.contains("tailscale");

        for ip_net in data.ip_networks() {
            if let IpAddr::V4(v4) = ip_net.addr {
                let octs = v4.octets();
                if v4.is_loopback() || (octs[0] == 169 && octs[1] == 254) {
                    continue;
                }
                // Tailscale CGNAT range 100.64.0.0/10
                if octs[0] == 100 && (64..=127).contains(&octs[1]) {
                    if ts_ip.is_none() {
                        ts_ip = Some(v4.to_string());
                    }
                } else if !is_virtual
                    && (octs[0] == 192 && octs[1] == 168
                        || octs[0] == 10
                        || (octs[0] == 172 && (16..=31).contains(&octs[1])))
                {
                    if lan_ip.is_none() {
                        lan_ip = Some(v4.to_string());
                    }
                    let mac = data.mac_address().to_string().to_uppercase();
                    if mac != "00:00:00:00:00:00" && !mac.is_empty() && !macs.contains(&mac) {
                        macs.push(mac);
                    }
                }
            }
        }
    }

    (lan_ip, ts_ip, macs)
}

fn detect_disks() -> Vec<DiskInfo> {
    #[cfg(target_os = "linux")]
    let wsl = std::fs::read_to_string("/proc/sys/kernel/osrelease")
        .unwrap_or_default().to_ascii_lowercase().contains("microsoft");
    let disks = Disks::new_with_refreshed_list();
    let mut out = Vec::new();
    for d in &disks {
        #[cfg(target_os = "linux")]
        if wsl && is_wsl_system_mount(d.mount_point()) { continue; }
        let total = d.total_space();
        if total < 2 * 1024 * 1024 * 1024 {
            continue;
        }
        let avail = d.available_space();
        let used = total.saturating_sub(avail);
        let pct = ((used as f64 / total as f64) * 100.0).round() as u8;
        let mount = d.mount_point().to_string_lossy().trim_end_matches('\\').to_string();
        if !out.iter().any(|x: &DiskInfo| x.mount == mount) {
            out.push(DiskInfo {
                mount,
                used_gb: used / (1024 * 1024 * 1024),
                total_gb: total / (1024 * 1024 * 1024),
                pct,
            });
        }
    }
    out.sort_by(|a, b| a.mount.cmp(&b.mount));
    out.truncate(32);
    out
}

#[cfg(any(target_os = "linux", test))]
fn is_wsl_system_mount(path: &std::path::Path) -> bool {
    ["/usr/lib/wsl", "/mnt/wslg", "/mnt/wsl", "/usr/lib/modules", "/lib/modules",
        "/usr/src/linux-headers", "/run/WSL", "/init"].iter().any(|prefix| path.starts_with(prefix))
        || path.to_str().is_some_and(|p| p.starts_with("/usr/src/linux-headers-"))
}

async fn detect_nut_ups(port: u16) -> Option<UpsInfo> {
    // Bound the entire conversation, including a peer that never finishes a line.
    tokio::time::timeout(Duration::from_millis(250), read_ups(port))
        .await
        .ok()?
}

async fn read_ups(port: u16) -> Option<UpsInfo> {
    let mut stream = tokio::net::TcpStream::connect(("127.0.0.1", port))
        .await
        .ok()?;
    stream.write_all(b"LIST VAR apc\n").await.ok()?;
    let mut lines = BufReader::new(stream.take(64 * 1024)).lines();
    let mut status = String::new();
    let mut charge = 0u8;
    let mut watts = 0u32;
    let mut runtime = 0u32;
    let mut nom_power = 0f32;
    let mut load_pct = 0f32;
    loop {
        let line = lines.next_line().await.ok()??;
        if line.starts_with("ERR") {
            return None;
        }
        if line.starts_with("END LIST") {
            break;
        }
        if let Some(rest) = line.strip_prefix("VAR apc ") {
            if let Some((k, v)) = rest.split_once(' ') {
                let val = v.trim_matches('"');
                match k {
                    "ups.status" => status = val.to_string(),
                    "battery.charge" => charge = val.parse::<f32>().unwrap_or(0.0).round() as u8,
                    "ups.realpower" => watts = val.parse::<f32>().unwrap_or(0.0).round() as u32,
                    "ups.realpower.nominal" => nom_power = val.parse::<f32>().unwrap_or(0.0),
                    "ups.load" => load_pct = val.parse::<f32>().unwrap_or(0.0),
                    "battery.runtime" => {
                        runtime = (val.parse::<f32>().unwrap_or(0.0) / 60.0).round() as u32
                    }
                    _ => {}
                }
            }
        }
    }
    if status.is_empty() {
        return None;
    }
    if watts == 0 && nom_power > 0.0 && load_pct > 0.0 {
        watts = (nom_power * load_pct / 100.0).round() as u32;
    }
    let on_battery = status.contains("OB");
    Some(UpsInfo {
        status,
        charge_pct: charge,
        watts,
        runtime_min: runtime,
        on_battery,
    })
}

fn find_in_path(bins: &[&str]) -> Option<String> {
    let path_var = std::env::var_os("PATH").unwrap_or_default();
    let mut dirs_to_check: Vec<PathBuf> = std::env::split_paths(&path_var).collect();

    if let Some(home) = dirs::home_dir() {
        dirs_to_check.push(home.join(".local").join("bin"));
        dirs_to_check.push(home.join(".cargo").join("bin"));
        #[cfg(target_os = "macos")]
        {
            dirs_to_check.push(PathBuf::from("/opt/homebrew/bin"));
            dirs_to_check.push(PathBuf::from("/usr/local/bin"));
        }
        #[cfg(windows)]
        {
            if let Ok(appdata) = std::env::var("APPDATA") {
                dirs_to_check.push(PathBuf::from(appdata).join("npm"));
            }
            if let Ok(local) = std::env::var("LOCALAPPDATA") {
                dirs_to_check.push(PathBuf::from(&local).join("Programs"));
                dirs_to_check.push(PathBuf::from(&local).join("Programs").join("Ollama"));
                dirs_to_check.push(PathBuf::from(&local).join("Microsoft").join("WinGet").join("Links"));
            }
        }
    }

    for dir in dirs_to_check {
        for &bin in bins {
            let p = dir.join(bin);
            if p.is_file() {
                return Some(p.to_string_lossy().into_owned());
            }
        }
    }
    None
}

pub fn detect_shells() -> Vec<ShellInfo> {
    let mut shells = Vec::new();
    #[cfg(windows)]
    {
        if let Some(p) = find_in_path(&["pwsh.exe"]) {
            shells.push(ShellInfo { id: "pwsh".into(), label: "PowerShell 7".into(), path: p });
        }
        if let Some(p) = find_in_path(&["powershell.exe"]) {
            shells.push(ShellInfo { id: "powershell".into(), label: "PowerShell".into(), path: p });
        }
        if let Some(p) = find_in_path(&["cmd.exe"]) {
            shells.push(ShellInfo { id: "cmd".into(), label: "CMD".into(), path: p });
        }
        if let Some(p) = find_in_path(&["wsl.exe"]) {
            shells.push(ShellInfo { id: "wsl".into(), label: "WSL2".into(), path: p });
        }
    }
    #[cfg(not(windows))]
    {
        for (id, label, bin) in [("zsh", "Zsh", "zsh"), ("bash", "Bash", "bash"), ("sh", "Sh", "sh")] {
            if let Some(p) = find_in_path(&[bin]) {
                shells.push(ShellInfo { id: id.into(), label: label.into(), path: p });
            }
        }
    }
    shells
}

fn detect_cli_harnesses() -> Vec<HarnessInfo> {
    #[cfg(windows)]
    let candidates: &[(&str, &str, &[&str])] = &[
        ("codex", "Codex", &["codex.exe", "codex.cmd", "codex.ps1"]),
        ("claude", "Claude", &["claude.exe", "claude.cmd", "claude.ps1"]),
        ("opencode", "OpenCode", &["opencode.exe", "opencode.cmd"]),
        ("hermes", "Hermes", &["hermes.exe", "hermes.cmd", "hermes.ps1"]),
        ("agy", "Antigravity", &["agy.exe", "agy.cmd"]),
        ("gemini", "Gemini", &["gemini.exe", "gemini.cmd"]),
        ("aider", "Aider", &["aider.exe", "aider.cmd"]),
        ("goose", "Goose", &["goose.exe"]),
    ];
    #[cfg(not(windows))]
    let candidates: &[(&str, &str, &[&str])] = &[
        ("codex", "Codex", &["codex"]),
        ("claude", "Claude", &["claude"]),
        ("opencode", "OpenCode", &["opencode"]),
        ("hermes", "Hermes", &["hermes"]),
        ("agy", "Antigravity", &["agy"]),
        ("gemini", "Gemini", &["gemini"]),
        ("aider", "Aider", &["aider"]),
        ("goose", "Goose", &["goose"]),
    ];

    let mut found = Vec::new();
    for &(id, label, bins) in candidates {
        if let Some(path) = find_in_path(bins) {
            found.push(HarnessInfo {
                id: id.into(),
                label: label.into(),
                kind: HarnessKind::Cli,
                command: path,
                models: Vec::new(),
            });
        }
    }
    found
}

async fn detect_http_harnesses() -> Vec<HarnessInfo> {
    let client = match reqwest::Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_millis(220))
        .build()
    {
        Ok(c) => c,
        Err(_) => return Vec::new(),
    };

    // Probe all common local AI servers concurrently so detection stays < 250ms total
    let ollama_fut = async {
        let resp = client.get("http://127.0.0.1:11434/api/tags").send().await.ok()?;
        if !resp.status().is_success() {
            return None;
        }
        let models: Vec<String> = resp
            .json::<serde_json::Value>()
            .await
            .ok()
            .and_then(|v| {
                v["models"].as_array().map(|arr| {
                    arr.iter()
                        .filter_map(|m| m["name"].as_str().map(Into::into))
                        .collect()
                })
            })
            .unwrap_or_default();
        Some(HarnessInfo {
            id: "ollama".into(),
            label: "Ollama".into(),
            kind: HarnessKind::HttpApi,
            command: "http://127.0.0.1:11434".into(),
            models,
        })
    };

    let probe_openai = |id: &'static str, label: &'static str, base: &'static str| {
        let c = client.clone();
        async move {
            let url = format!("{}/v1/models", base);
            let resp = c.get(&url).send().await.ok()?;
            if !resp.status().is_success() {
                return None;
            }
            let models: Vec<String> = resp
                .json::<serde_json::Value>()
                .await
                .ok()
                .and_then(|v| {
                    v["data"].as_array().map(|arr| {
                        arr.iter()
                            .filter_map(|m| m["id"].as_str().map(Into::into))
                            .collect()
                    })
                })
                .unwrap_or_default();
            Some(HarnessInfo {
                id: id.into(),
                label: label.into(),
                kind: HarnessKind::HttpApi,
                command: base.into(),
                models,
            })
        }
    };

    let comfy_fut = async {
        let resp = client.get("http://127.0.0.1:8188/system_stats").send().await.ok()?;
        if !resp.status().is_success() {
            return None;
        }
        Some(HarnessInfo {
            id: "comfyui".into(),
            label: "ComfyUI".into(),
            kind: HarnessKind::HttpApi,
            command: "http://127.0.0.1:8188".into(),
            models: Vec::new(),
        })
    };

    let openwebui_fut = async {
        let resp = client.get("http://127.0.0.1:3000/api/config").send().await.ok()?;
        if !resp.status().is_success() {
            return None;
        }
        let body = resp.text().await.ok()?;
        if !body.to_lowercase().contains("webui") {
            return None;
        }
        Some(HarnessInfo {
            id: "openwebui".into(),
            label: "Open WebUI".into(),
            kind: HarnessKind::HttpApi,
            command: "http://127.0.0.1:3000".into(),
            models: Vec::new(),
        })
    };

    let (ollama, lmstudio, vllm, llamacpp, comfy, owui) = tokio::join!(
        ollama_fut,
        probe_openai("lmstudio", "LM Studio", "http://127.0.0.1:1234"),
        probe_openai("vllm", "vLLM", "http://127.0.0.1:8000"),
        probe_openai("llamacpp", "llama.cpp", "http://127.0.0.1:8080"),
        comfy_fut,
        openwebui_fut,
    );

    [ollama, lmstudio, vllm, llamacpp, comfy, owui]
        .into_iter()
        .flatten()
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cpu_labels_keep_whole_characters_and_thread_counts() {
        let prefix = "abcdefghijklmnopqrstuvw";
        assert_eq!(
            compact_cpu_label(&format!("{prefix}é CPU"), 8),
            format!("{prefix} 8T")
        );
        assert_eq!(
            compact_cpu_label("AMD Ryzen 9 9950X 16-Core Processor", 32),
            "Ryzen 9 9950X 32T"
        );
        assert_eq!(compact_cpu_label("CPU", 4), "4T");
    }

    #[tokio::test]
    async fn a_stuck_probe_cannot_queue_more_workers() {
        static GATE: Semaphore = Semaphore::const_new(1);
        let (release, blocked) = std::sync::mpsc::channel();
        let probe = optional_sample(&GATE, move || {
            let _ = blocked.recv();
            1
        });
        assert_eq!(
            tokio::time::timeout(Duration::from_secs(3), probe)
                .await
                .unwrap(),
            0
        );
        assert_eq!(optional_sample(&GATE, || 2).await, 0);
        release.send(()).unwrap();
        drop(
            tokio::time::timeout(Duration::from_secs(3), GATE.acquire())
                .await
                .unwrap()
                .unwrap(),
        );
        assert_eq!(optional_sample(&GATE, || 3).await, 3);
    }

    #[tokio::test]
    async fn a_partial_ups_response_expires_and_the_next_query_works() {
        let server = tokio::net::TcpListener::bind(("127.0.0.1", 0))
            .await
            .unwrap();
        let port = server.local_addr().unwrap().port();
        let responder = tokio::spawn(async move {
            for complete in [false, true] {
                let (mut client, _) = server.accept().await.unwrap();
                let mut request = [0; 13];
                client.read_exact(&mut request).await.unwrap();
                assert_eq!(&request, b"LIST VAR apc\n");
                client
                    .write_all(b"VAR apc ups.status \"OL\"\nVAR apc battery.charge \"86\"\n")
                    .await
                    .unwrap();
                if complete {
                    client.write_all(b"END LIST VAR apc\n").await.unwrap();
                } else {
                    let _ = client.read_u8().await;
                }
            }
        });
        assert!(
            tokio::time::timeout(Duration::from_secs(3), detect_nut_ups(port))
                .await
                .unwrap()
                .is_none()
        );
        let ups = detect_nut_ups(port).await.unwrap();
        assert_eq!(ups.charge_pct, 86);
        assert!(!ups.on_battery);
        responder.await.unwrap();
    }

    #[test]
    fn wsl_plumbing_excluded_but_user_volumes_retained() {
        for path in [
            "/usr/lib/wsl/drivers",
            "/mnt/wslg/distro",
            "/usr/lib/modules/kernel",
            "/usr/src/linux-headers-6.1",
        ] {
            assert!(is_wsl_system_mount(path.as_ref()));
        }
        for path in ["/", "/mnt/c", "/mnt/e", "/mnt/wsl-data"] {
            assert!(!is_wsl_system_mount(path.as_ref()));
        }
    }
}
