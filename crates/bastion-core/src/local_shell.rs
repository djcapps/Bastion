use crate::wol::send_wol;
use bastion_proto::CompletionItem;
use std::collections::HashMap;
use std::net::{TcpStream, ToSocketAddrs};
use std::time::{Duration, Instant};

#[derive(Debug, Clone)]
pub struct HostEntry {
    pub name: String,
    pub lan_ip: Option<String>,
    pub tailscale_ip: Option<String>,
    pub macs: Vec<String>,
    pub os: String,
    pub online: bool,
}

/// Restricted diagnostic console running on the Android device.
/// Supports pipelines (`|`), env vars, saved script macros, Wake-on-LAN, TCP ping, DNS, and host inspection.
pub struct LocalShell {
    pub env: HashMap<String, String>,
    pub macros: HashMap<String, String>,
    pub history: Vec<String>,
    pub hosts: Vec<HostEntry>,
}

const BUILTINS: &[(&str, &str)] = &[
    ("help", "Show built-in Bastion local shell commands"),
    ("hosts", "List paired Bastion hosts and endpoints"),
    ("wake", "Send Wake-on-LAN magic packet: wake <host|mac>"),
    ("ping", "TCP reachability probe: ping <host[:port]>"),
    ("dns", "Resolve hostname to IP addresses: dns <hostname>"),
    ("grep", "Filter piped lines containing pattern: <cmd> | grep <pat>"),
    ("head", "Show first N lines: <cmd> | head [n]"),
    ("tail", "Show last N lines: <cmd> | tail [n]"),
    ("macro", "Manage saved macros: macro list | add <name> <cmd> | run <name>"),
    ("env", "List or set shell variables: env [KEY=VAL]"),
    ("echo", "Print text with $VAR expansion"),
    ("date", "Show current UTC/Unix timestamp"),
    ("uname", "Show Bastion local shell environment"),
    ("clear", "Clear screen"),
];

impl Default for LocalShell {
    fn default() -> Self {
        let mut env = HashMap::new();
        env.insert("SHELL".into(), "bastion-local".into());
        env.insert("TERM".into(), "xterm-256color".into());
        let mut macros = HashMap::new();
        macros.insert("fleet".into(), "hosts".into());
        Self {
            env,
            macros,
            history: Vec::new(),
            hosts: Vec::new(),
        }
    }
}

impl LocalShell {
    pub fn set_hosts(&mut self, hosts: Vec<HostEntry>) {
        self.hosts = hosts;
    }

    pub fn prompt_ansi(&self) -> String {
        "\x1b[1;38;2;154;150;214mbastion\x1b[0m \x1b[38;2;154;159;165m~\x1b[0m \x1b[1;38;2;103;197;135m>\x1b[0m ".into()
    }

    /// Instant local completions for the 3-layer mobile completion bar.
    pub fn complete(&self, line: &str) -> (usize, Vec<CompletionItem>) {
        let trimmed_start = line.len() - line.trim_start().len();
        let active = &line[trimmed_start..];
        let parts: Vec<&str> = active.split_whitespace().collect();
        let ends_space = line.ends_with(' ');

        if parts.is_empty() || (parts.len() == 1 && !ends_space) {
            let prefix = parts.first().copied().unwrap_or("").to_lowercase();
            let mut items = Vec::new();
            for &(name, desc) in BUILTINS {
                if name.starts_with(&prefix) {
                    items.push(CompletionItem {
                        insert_text: format!("{} ", name),
                        display_text: name.into(),
                        kind: "cmd".into(),
                        detail: Some(desc.into()),
                    });
                }
            }
            for (mname, mcmd) in &self.macros {
                if mname.to_lowercase().starts_with(&prefix) {
                    items.push(CompletionItem {
                        insert_text: format!("macro run {} ", mname),
                        display_text: format!("@{} ", mname).trim().into(),
                        kind: "macro".into(),
                        detail: Some(mcmd.clone()),
                    });
                }
            }
            return (trimmed_start, items);
        }

        // Argument completion for `wake`, `ping`, `macro run`
        let cmd = parts[0].to_lowercase();
        let arg_prefix = if ends_space { "" } else { parts.last().copied().unwrap_or("") };
        let replace_start = if ends_space {
            line.len()
        } else {
            line.rfind(char::is_whitespace).map(|i| i + 1).unwrap_or(0)
        };
        let mut items = Vec::new();
        if cmd == "wake" || cmd == "ping" || cmd == "dns" {
            for h in &self.hosts {
                if h.name.to_lowercase().starts_with(&arg_prefix.to_lowercase()) {
                    items.push(CompletionItem {
                        insert_text: h.name.clone(),
                        display_text: h.name.clone(),
                        kind: "arg".into(),
                        detail: h.tailscale_ip.clone().or_else(|| h.lan_ip.clone()),
                    });
                }
            }
        } else if cmd == "macro" && parts.len() == 1 && ends_space {
            for sub in ["list", "add", "run", "rm"] {
                items.push(CompletionItem {
                    insert_text: format!("{} ", sub),
                    display_text: sub.into(),
                    kind: "arg".into(),
                    detail: None,
                });
            }
        }
        (replace_start, items)
    }

    /// Execute one command line (supporting `|` pipelines) and return ANSI output bytes.
    pub fn execute(&mut self, raw_line: &str) -> String {
        let line = raw_line.trim();
        if line.is_empty() {
            return String::new();
        }
        if self.history.last().map(|s| s.as_str()) != Some(line) {
            self.history.push(line.to_string());
        }

        // Expand macros if first word matches `@name`
        let expanded = if let Some(rest) = line.strip_prefix('@') {
            if let Some(mcmd) = self.macros.get(rest.trim()) {
                mcmd.clone()
            } else {
                return format!("\x1b[38;2;224;108;117mUnknown macro: @{}\x1b[0m\r\n", rest.trim());
            }
        } else {
            self.expand_vars(line)
        };

        let stages: Vec<&str> = expanded.split('|').map(|s| s.trim()).filter(|s| !s.is_empty()).collect();
        let mut piped = String::new();
        for stage in stages {
            piped = self.exec_stage(stage, &piped);
        }
        piped.replace('\n', "\r\n").replace("\r\r\n", "\r\n")
    }

    fn expand_vars(&self, s: &str) -> String {
        let mut out = s.to_string();
        for (k, v) in &self.env {
            out = out.replace(&format!("${}", k), v);
        }
        out
    }

    fn exec_stage(&mut self, stage: &str, stdin: &str) -> String {
        let parts: Vec<&str> = stage.split_whitespace().collect();
        if parts.is_empty() {
            return String::new();
        }
        let cmd = parts[0].to_lowercase();
        let args = &parts[1..];

        match cmd.as_str() {
            "clear" => "\x1b[2J\x1b[H".into(),
            "help" => {
                let mut out = String::from("\x1b[1;38;2;242;241;248mANDROID LOCAL CONSOLE\x1b[0m  \x1b[38;2;154;159;165m(built-in diagnostics)\x1b[0m\n");
                for &(name, desc) in BUILTINS {
                    out.push_str(&format!("  \x1b[38;2;154;150;214m{:<8}\x1b[0m {}\n", name, desc));
                }
                out
            }
            "ssh" => "Open a paired workstation shell and run ssh user@host there. It uses that workstation's OpenSSH client, keys and known hosts.\n".into(),
            "echo" => format!("{}\n", args.join(" ")),
            "uname" => format!("Bastion LocalShell {} (rust-core / android-sandbox)\n", env!("CARGO_PKG_VERSION")),
            "date" => {
                let secs = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_secs())
                    .unwrap_or(0);
                format!("unix={}s\n", secs)
            }
            "env" => {
                if let Some(first) = args.first() {
                    if let Some((k, v)) = first.split_once('=') {
                        self.env.insert(k.into(), v.into());
                        return format!("{}={}\n", k, v);
                    }
                }
                let mut keys: Vec<_> = self.env.keys().cloned().collect();
                keys.sort();
                keys.into_iter()
                    .map(|k| format!("{}={}\n", k, self.env[&k]))
                    .collect()
            }
            "hosts" => {
                if self.hosts.is_empty() {
                    return "No paired hosts yet. Tap 'Pair workstation' to scan a bastion-agent QR code.\n".into();
                }
                let mut out = String::new();
                for h in &self.hosts {
                    let dot = if h.online {
                        "\x1b[38;2;103;197;135m●\x1b[0m"
                    } else {
                        "\x1b[38;2;154;159;165m○\x1b[0m"
                    };
                    let ep = h
                        .tailscale_ip
                        .as_deref()
                        .or(h.lan_ip.as_deref())
                        .unwrap_or("—");
                    out.push_str(&format!("{} {:<14} {:<16} {}\n", dot, h.name, ep, h.os));
                }
                out
            }
            "wake" => {
                let Some(target) = args.first() else {
                    return "Usage: wake <host|MAC>\n".into();
                };
                if let Some(host) = self.hosts.iter().find(|h| h.name.eq_ignore_ascii_case(target)) {
                    if host.macs.is_empty() {
                        return format!("Host {} has no recorded MAC address.\n", host.name);
                    }
                    let mut out = String::new();
                    for mac in &host.macs {
                        match send_wol(mac, None) {
                            Ok(()) => out.push_str(&format!("\x1b[38;2;103;197;135mWOL sent\x1b[0m -> {} ({})\n", host.name, mac)),
                            Err(e) => out.push_str(&format!("\x1b[38;2;224;108;117mWOL error\x1b[0m ({}): {}\n", mac, e)),
                        }
                    }
                    out
                } else {
                    match send_wol(target, None) {
                        Ok(()) => format!("\x1b[38;2;103;197;135mWOL sent\x1b[0m -> {}\n", target),
                        Err(e) => format!("\x1b[38;2;224;108;117mWOL error:\x1b[0m {}\n", e),
                    }
                }
            }
            "dns" => {
                let Some(name) = args.first() else {
                    return "Usage: dns <hostname>\n".into();
                };
                match format!("{}:0", name).to_socket_addrs() {
                    Ok(addrs) => {
                        let mut out = String::new();
                        for a in addrs {
                            out.push_str(&format!("{}\n", a.ip()));
                        }
                        if out.is_empty() { "No addresses returned.\n".into() } else { out }
                    }
                    Err(e) => format!("DNS lookup failed: {}\n", e),
                }
            }
            "ping" => {
                let Some(raw) = args.first() else {
                    return "Usage: ping <host[:port]>\n".into();
                };
                let resolved = if let Some(host) = self.hosts.iter().find(|h| h.name.eq_ignore_ascii_case(raw)) {
                    format!(
                        "{}:9842",
                        host.tailscale_ip.as_deref().or(host.lan_ip.as_deref()).unwrap_or(raw)
                    )
                } else if raw.contains(':') {
                    (*raw).to_string()
                } else {
                    format!("{}:22", raw)
                };
                let t0 = Instant::now();
                match resolved.to_socket_addrs().ok().and_then(|mut it| it.next()) {
                    Some(addr) => match TcpStream::connect_timeout(&addr, Duration::from_secs(2)) {
                        Ok(_) => format!(
                            "\x1b[38;2;103;197;135mONLINE\x1b[0m {}  rtt={:.1}ms\n",
                            addr,
                            t0.elapsed().as_secs_f64() * 1000.0
                        ),
                        Err(e) => format!("\x1b[38;2;224;108;117mUNREACHABLE\x1b[0m {} ({})\n", addr, e),
                    },
                    None => format!("Could not resolve {}\n", resolved),
                }
            }
            "grep" => {
                let Some(pat) = args.first() else {
                    return "Usage: <cmd> | grep <pattern>\n".into();
                };
                let pat_l = pat.to_lowercase();
                stdin
                    .lines()
                    .filter(|l| l.to_lowercase().contains(&pat_l))
                    .map(|l| format!("{}\n", l))
                    .collect()
            }
            "head" => {
                let n: usize = args.first().and_then(|s| s.parse().ok()).unwrap_or(10);
                stdin.lines().take(n).map(|l| format!("{}\n", l)).collect()
            }
            "tail" => {
                let n: usize = args.first().and_then(|s| s.parse().ok()).unwrap_or(10);
                let all: Vec<&str> = stdin.lines().collect();
                let start = all.len().saturating_sub(n);
                all[start..].iter().map(|l| format!("{}\n", l)).collect()
            }
            "macro" => match args.first().copied().unwrap_or("list") {
                "list" => {
                    let mut out = String::new();
                    for (k, v) in &self.macros {
                        out.push_str(&format!("  @{:<12} -> {}\n", k, v));
                    }
                    if out.is_empty() { "No macros saved.\n".into() } else { out }
                }
                "add" if args.len() >= 3 => {
                    let name = args[1].to_string();
                    let body = args[2..].join(" ");
                    self.macros.insert(name.clone(), body.clone());
                    format!("Saved macro @{} -> {}\n", name, body)
                }
                "rm" if args.len() >= 2 => {
                    self.macros.remove(args[1]);
                    format!("Removed macro @{}\n", args[1])
                }
                "run" if args.len() >= 2 => {
                    if let Some(body) = self.macros.get(args[1]).cloned() {
                        self.execute(&body)
                    } else {
                        format!("Unknown macro: {}\n", args[1])
                    }
                }
                _ => "Usage: macro list | add <name> <cmd> | run <name> | rm <name>\n".into(),
            },
            _ => format!("\x1b[38;2;224;108;117mUnknown local command:\x1b[0m {} (type 'help')\n", cmd),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn local_shell_pipeline_and_macros() {
        let mut sh = LocalShell::default();
        let out = sh.execute("help | grep wake");
        assert!(out.contains("wake"));
        assert!(!out.contains("uname"));
        let _ = sh.execute("macro add hi echo hello_bastion");
        assert!(sh.execute("@hi").contains("hello_bastion"));
    }
}
