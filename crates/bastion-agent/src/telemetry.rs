use bastion_proto::{DiskInfo, HarnessInfo, HarnessKind, HostSnapshot, ShellInfo, UpsInfo};
use std::io::{BufRead, BufReader, Write};
use std::net::{IpAddr, TcpStream};
use std::path::PathBuf;
use std::process::Command;
use std::time::Duration;
use sysinfo::{Disks, Networks, System};

pub async fn collect_snapshot() -> HostSnapshot {
    // Run blocking sysinfo + nvidia-smi + shell/harness scan on blocking pool
    let mut snap = tokio::task::spawn_blocking(collect_sync)
        .await
        .unwrap_or_else(|_| empty_snapshot());

    // Probe local HTTP AI endpoints concurrently with ultra-short timeout (180ms)
    let http_harnesses = detect_http_harnesses().await;
    snap.harnesses.extend(http_harnesses);
    snap
}

pub async fn authenticated_snapshot() -> HostSnapshot {
    let (mut host, cluster) = tokio::join!(collect_snapshot(), crate::proxmox::snapshot());
    host.proxmox = cluster;
    host
}

fn empty_snapshot() -> HostSnapshot {
    let os = crate::host_os::current();
    HostSnapshot {
        host_name: "Unknown".into(),
        os_name: os.name.clone(),
        os_id: Some(os.id.clone()),
        cpu_model: String::new(),
        cpu_threads: 1,
        cpu_pct: 0.0,
        ram_used_gb: 0.0,
        ram_total_gb: 0.0,
        uptime_secs: 0,
        lan_ip: None,
        tailscale_ip: None,
        macs: Vec::new(),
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
    let mut sys = System::new_all();
    sys.refresh_cpu_usage();
    std::thread::sleep(Duration::from_millis(120));
    sys.refresh_cpu_usage();
    sys.refresh_memory();

    let host_name = System::host_name().unwrap_or_else(|| "BastionHost".into());
    let os = crate::host_os::current();

    let cpu_model = sys
        .cpus()
        .first()
        .map(|c| c.brand().trim().to_string())
        .unwrap_or_default();
    let cpu_threads = sys.cpus().len() as u16;
    let cpu_pct = sys.global_cpu_usage();
    let ram_used_gb = sys.used_memory() as f32 / (1024.0 * 1024.0 * 1024.0);
    let ram_total_gb = sys.total_memory() as f32 / (1024.0 * 1024.0 * 1024.0);
    let uptime_secs = System::uptime();

    let (lan_ip, tailscale_ip, macs) = detect_network();
    let gpus = crate::gpu::sample();
    let disks = detect_disks();
    let ups = detect_nut_ups();
    let shells = detect_shells();
    let harnesses = detect_cli_harnesses();
    let runtimes = detect_runtimes(ups.is_some());
    let default_cwd = dirs::home_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .to_string_lossy()
        .into_owned();

    HostSnapshot {
        host_name,
        os_name: os.name.clone(),
        os_id: Some(os.id.clone()),
        cpu_model,
        cpu_threads,
        cpu_pct,
        ram_used_gb,
        ram_total_gb,
        uptime_secs,
        lan_ip,
        tailscale_ip,
        macs,
        gpus,
        disks,
        ups,
        proxmox: None,
        shells,
        harnesses,
        runtimes,
        default_cwd,
    }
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
    let trimmed = if compact.len() > 24 {
        compact[..24].trim().to_string()
    } else {
        compact
    };
    if trimmed.is_empty() {
        format!("{}T", threads)
    } else {
        format!("{} {}T", trimmed, threads)
    }
}

fn detect_runtimes(has_ups: bool) -> Vec<String> {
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
    if has_ups {
        rt.push("ups".to_string());
    }
    rt
}

pub fn detect_network() -> (Option<String>, Option<String>, Vec<String>) {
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

    if ts_ip.is_none() {
        if let Ok(out) = Command::new("tailscale").args(["ip", "-4"]).output() {
            if out.status.success() {
                let ip = String::from_utf8_lossy(&out.stdout)
                    .lines()
                    .next()
                    .unwrap_or("")
                    .trim()
                    .to_string();
                if ip.starts_with("100.") {
                    ts_ip = Some(ip);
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

#[cfg(test)]
mod disk_tests {
    use super::*;
    #[test]
    fn wsl_plumbing_excluded_but_user_volumes_retained() {
        for path in ["/usr/lib/wsl/drivers", "/mnt/wslg/distro", "/usr/lib/modules/kernel", "/usr/src/linux-headers-6.1"] {
            assert!(is_wsl_system_mount(path.as_ref()));
        }
        for path in ["/", "/mnt/c", "/mnt/e", "/mnt/wsl-data"] {
            assert!(!is_wsl_system_mount(path.as_ref()));
        }
    }
}

fn detect_nut_ups() -> Option<UpsInfo> {
    let addr = "127.0.0.1:3493".parse().ok()?;
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(200)).ok()?;
    stream.set_read_timeout(Some(Duration::from_millis(250))).ok()?;
    stream.write_all(b"LIST VAR apc\n").ok()?;
    let reader = BufReader::new(stream);
    let mut status = String::new();
    let mut charge = 0u8;
    let mut watts = 0u32;
    let mut runtime = 0u32;
    let mut nom_power = 0f32;
    let mut load_pct = 0f32;
    for line in reader.lines().map_while(Result::ok) {
        if line.starts_with("END LIST") || line.starts_with("ERR") {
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
                    "battery.runtime" => runtime = (val.parse::<f32>().unwrap_or(0.0) / 60.0).round() as u32,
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
