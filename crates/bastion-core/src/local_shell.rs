use crate::wol::send_wol;
use bastion_proto::CompletionItem;
use serde::Deserialize;
use std::collections::HashMap;
use std::net::{Ipv6Addr, TcpStream, ToSocketAddrs};
use std::sync::Arc;
use std::time::{Duration, Instant};

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(default)]
pub struct HostEntry {
    pub name: String,
    pub alias: Option<String>,
    pub address: Option<String>,
    pub port: Option<u16>,
    pub lan_ip: Option<String>,
    pub tailscale_ip: Option<String>,
    pub macs: Vec<String>,
    pub os: String,
    pub online: bool,
}

impl HostEntry {
    fn label(&self) -> &str {
        self.alias.as_deref().map(str::trim).filter(|s| !s.is_empty()).unwrap_or(&self.name)
    }

    fn matches(&self, target: &str) -> bool {
        self.name.eq_ignore_ascii_case(target) || self.label().eq_ignore_ascii_case(target)
    }

    fn endpoint(&self) -> Option<&str> {
        [&self.address, &self.tailscale_ip, &self.lan_ip].into_iter()
            .filter_map(|value| value.as_deref()).map(str::trim)
            .find(|value| !value.is_empty() && !value.eq_ignore_ascii_case("null"))
    }

    fn agent_port(&self) -> u16 {
        self.port.unwrap_or(9842)
    }

    fn detail(&self) -> Option<String> {
        self.endpoint().map(|ep| {
            let port = self.agent_port();
            if ep.contains(':') { format!("[{ep}]:{port}") } else { format!("{ep}:{port}") }
        })
    }
}

/// Restricted diagnostic console running on the Android device.
/// Supports pipelines (`|`), env vars, saved script macros, Wake-on-LAN, TCP ping, DNS, and host inspection.
#[derive(Clone)]
pub struct LocalShell {
    pub env: Arc<HashMap<String, String>>,
    pub macros: Arc<HashMap<String, String>>,
    pub hosts: Arc<[HostEntry]>,
}

const BUILTINS: &[(&str, &str)] = &[
    ("help", "List local commands"),
    ("hosts", "Show paired workstations"),
    ("wake", "Wake a host by name or MAC"),
    ("ping", "Test TCP to host[:port]"),
    ("dns", "Resolve a hostname"),
    ("grep", "Filter lines by text"),
    ("head", "Show first N lines"),
    ("tail", "Show last N lines"),
    ("macro", "List, add, run or rm a macro"),
    ("env", "List variables or set KEY=VAL"),
    ("echo", "Print text and expand $VAR"),
    ("date", "Show Unix time"),
    ("uname", "Show console version"),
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
            env: Arc::new(env),
            macros: Arc::new(macros),
            hosts: Arc::default(),
        }
    }
}

impl LocalShell {
    pub fn set_hosts(&mut self, hosts: Vec<HostEntry>) {
        self.hosts = hosts.into();
    }

    // A host refresh can arrive while the command snapshot is doing network IO.
    pub fn publish(&mut self, command: Self) {
        self.env = command.env;
        self.macros = command.macros;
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
            for (mname, mcmd) in self.macros.iter() {
                if mname.to_lowercase().starts_with(&prefix) {
                    items.push(CompletionItem {
                        insert_text: format!("macro run {} ", mname),
                        display_text: format!("@{}", mname),
                        kind: "macro".into(),
                        detail: Some(mcmd.clone()),
                    });
                }
            }
            return (trimmed_start, items);
        }

        // A workstation alias can contain spaces. Replace the entire argument.
        let cmd = parts[0].to_lowercase();
        let arg = active[parts[0].len()..].trim_start();
        let replace_start = line.len() - arg.len();
        let mut items = Vec::new();
        if cmd == "wake" || cmd == "ping" || cmd == "dns" {
            let prefix = arg.to_lowercase();
            for h in self.hosts.iter() {
                let candidate = [h.label(), h.name.as_str()].into_iter().find(|s|
                    !s.is_empty() && !s.contains(['|', '$']) && (cmd != "ping" || !s.contains(':'))
                        && s.to_lowercase().starts_with(&prefix));
                if let Some(name) = candidate {
                    items.push(CompletionItem {
                        insert_text: name.into(),
                        display_text: h.label().into(),
                        kind: "arg".into(),
                        detail: h.detail(),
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
        // The Android history already records the submitted line. Never retain expanded bodies.
        self.pipeline(line, &mut 16).replace('\n', "\r\n")
    }

    fn pipeline(&mut self, line: &str, budget: &mut u8) -> String {
        let expanded = self.expand_vars(line);
        let mut piped = String::new();
        for stage in expanded.split('|').map(str::trim).filter(|s| !s.is_empty()) {
            piped = self.exec_stage(stage, &piped, budget);
        }
        piped
    }

    fn run_macro(&mut self, name: &str, budget: &mut u8) -> String {
        let Some(body) = self.macros.get(name) else {
            return format!("Unknown macro: @{name}\n");
        };
        if *budget == 0 {
            return "Macro limit reached. Check for loops.\n".into();
        }
        *budget -= 1;
        self.pipeline(&body.clone(), budget)
    }

    fn expand_vars(&self, s: &str) -> String {
        let mut out = s.to_string();
        for (k, v) in self.env.iter() {
            out = out.replace(&format!("${}", k), v);
        }
        out
    }

    fn host(&self, target: &str) -> Result<Option<&HostEntry>, &'static str> {
        let mut matches = self.hosts.iter().filter(|h| h.matches(target));
        let first = matches.next();
        if matches.next().is_some() {
            return Err("Multiple hosts match. Use a unique alias.");
        }
        if first.is_none() && target.contains(char::is_whitespace) {
            return Err("Specify one host or address.");
        }
        Ok(first)
    }

    fn ping_target<'a>(&'a self, raw: &'a str) -> Result<(&'a str, u16), &'static str> {
        const USAGE: &str = "Usage: ping <host[:port]>";
        // A literal alias like "desk:22" could refer to a different workstation than "desk".
        if raw.contains(':') && self.hosts.iter().any(|h| h.matches(raw)) {
            return Err("Use a name or alias without a colon.");
        }
        let (name, port) = if let Some(ip) = raw.strip_prefix('[') {
            let (ip, tail) = ip.split_once(']').ok_or(USAGE)?;
            ip.parse::<Ipv6Addr>().map_err(|_| USAGE)?;
            (ip, if tail.is_empty() { None } else { Some(tail.strip_prefix(':').ok_or(USAGE)?) })
        } else if raw.parse::<Ipv6Addr>().is_ok() {
            (raw, None)
        } else if let Some((name, port)) = raw.split_once(':') {
            (name, Some(port))
        } else {
            (raw, None)
        };
        if name.is_empty() {
            return Err(USAGE);
        }
        let explicit = port.map(str::parse::<u16>).transpose().map_err(|_| USAGE)?;
        let (address, default_port) = match self.host(name)? {
            Some(host) => (host.endpoint().ok_or("No saved address for this host.")?, host.agent_port()),
            None => (name, 22),
        };
        let port = explicit.unwrap_or(default_port);
        if port == 0 { return Err(USAGE); }
        Ok((address, port))
    }

    fn exec_stage(&mut self, stage: &str, stdin: &str, budget: &mut u8) -> String {
        if let Some(name) = stage.strip_prefix('@') {
            return self.run_macro(name.trim(), budget);
        }
        let parts: Vec<&str> = stage.split_whitespace().collect();
        if parts.is_empty() {
            return String::new();
        }
        let cmd = parts[0].to_lowercase();
        let args = &parts[1..];
        let target = stage[parts[0].len()..].trim();

        match cmd.as_str() {
            "clear" => "\x1b[2J\x1b[H".into(),
            "help" => {
                let mut out = String::from("\x1b[1;38;2;242;241;248mANDROID LOCAL CONSOLE\x1b[0m\n");
                for &(name, desc) in BUILTINS {
                    out.push_str(&format!("  \x1b[38;2;154;150;214m{:<6}\x1b[0m {}\n", name, desc));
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
                        Arc::make_mut(&mut self.env).insert(k.into(), v.into());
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
                for h in self.hosts.iter() {
                    let dot = if h.online {
                        "\x1b[38;2;103;197;135m●\x1b[0m"
                    } else {
                        "\x1b[38;2;154;159;165m○\x1b[0m"
                    };
                    let ep = h.detail().unwrap_or_else(|| "—".into());
                    out.push_str(&format!("{} {}  {}  {}\n", dot, h.label(), ep, h.os));
                }
                out
            }
            "wake" => {
                if target.is_empty() {
                    return "Usage: wake <host|MAC>\n".into();
                }
                let selected = match self.host(target) {
                    Ok(host) => host,
                    Err(error) => return format!("{error}\n"),
                };
                if let Some(host) = selected {
                    if host.macs.is_empty() {
                        return format!("Host {} has no recorded MAC address.\n", host.label());
                    }
                    let mut out = String::new();
                    for mac in &host.macs {
                        match send_wol(mac, None) {
                            Ok(()) => out.push_str(&format!("\x1b[38;2;103;197;135mWOL sent\x1b[0m -> {} ({})\n", host.label(), mac)),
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
                if target.is_empty() {
                    return "Usage: dns <hostname>\n".into();
                }
                let name = match self.host(target) {
                    Ok(host) => host.map_or(target, |h| h.name.as_str()),
                    Err(error) => return format!("{error}\n"),
                };
                match (name, 0).to_socket_addrs() {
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
                let resolved = match self.ping_target(target) {
                    Ok(endpoint) => endpoint,
                    Err(error) => return format!("{error}\n"),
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
                    None => format!("Could not resolve {}\n", resolved.0),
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
                    for (k, v) in self.macros.iter() {
                        out.push_str(&format!("  @{:<12} -> {}\n", k, v));
                    }
                    if out.is_empty() { "No macros saved.\n".into() } else { out }
                }
                "add" if args.len() >= 3 => {
                    let name = args[1].to_string();
                    let body = args[2..].join(" ");
                    Arc::make_mut(&mut self.macros).insert(name.clone(), body.clone());
                    format!("Saved macro @{} -> {}\n", name, body)
                }
                "rm" if args.len() >= 2 => {
                    Arc::make_mut(&mut self.macros).remove(args[1]);
                    format!("Removed macro @{}\n", args[1])
                }
                "run" if args.len() >= 2 => self.run_macro(args[1], budget),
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

    #[test]
    fn phone_help_fits_forty_columns() {
        for (name, description) in BUILTINS {
            assert!(name.len() <= 6 && description.chars().count() + 9 < 40);
        }
    }

    #[test]
    fn macro_loops_stop_and_leave_the_console_usable() {
        let mut sh = LocalShell::default();
        sh.execute("macro add loop macro run loop");
        assert!(sh.execute("@loop").contains("Macro limit"));
        sh.execute("macro add a @b");
        sh.execute("macro add b macro run a");
        assert!(sh.execute("macro run b").contains("Macro limit"));
        assert_eq!(sh.execute("echo ready"), "ready\r\n");
    }

    #[test]
    fn commands_publish_changes_without_reverting_newer_host_snapshots() {
        let mut ui = LocalShell::default();
        let mut worker = ui.clone();
        worker.execute("env TEST=yes");
        worker.execute("macro add check echo ok");
        ui.set_hosts(vec![HostEntry { name: "fresh".into(), ..Default::default() }]);
        assert_eq!(ui.complete("ping fr").1[0].insert_text, "fresh");
        assert!(ui.complete("check").1.is_empty());
        assert!(worker.hosts.is_empty());
        ui.publish(worker);
        assert_eq!(ui.complete("check").1[0].insert_text, "macro run check ");
        assert_eq!(ui.execute("echo $TEST"), "yes\r\n");
        assert_eq!(ui.hosts[0].name, "fresh");
    }

    #[test]
    fn ping_uses_one_verified_endpoint_and_custom_port_for_name_or_alias() {
        let listener = std::net::TcpListener::bind(("127.0.0.1",0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let mut sh = LocalShell::default();
        sh.set_hosts(serde_json::from_value(serde_json::json!([{
            "name":"desk", "alias":"My Office", "address":"127.0.0.1", "port":port,
            "lan_ip":"127.0.0.2", "tailscale_ip":"127.0.0.3"
        }])).unwrap());
        let endpoint = format!("127.0.0.1:{port}");
        assert_eq!(sh.ping_target("DESK"), Ok(("127.0.0.1",port)));
        assert_eq!(sh.ping_target("my office:8080"), Ok(("127.0.0.1",8080)));
        let (start, items) = sh.complete("  ping My O");
        assert_eq!(start,7);
        assert_eq!(items[0].insert_text,"My Office");
        assert_eq!(items[0].detail.as_deref(),Some(endpoint.as_str()));
        assert!(sh.execute("hosts").contains(&endpoint));
        assert!(sh.execute("ping My Office").contains(&format!("ONLINE\x1b[0m {endpoint}")));
    }

    #[test]
    fn legacy_hosts_skip_empty_addresses_and_never_guess_between_duplicates() {
        let mut sh = LocalShell::default();
        sh.set_hosts(serde_json::from_str(r#"[
            {"name":"desk", "alias":"east", "address":"", "lan_ip":"127.0.0.1", "tailscale_ip":" "},
            {"name":"DESK", "alias":"west", "lan_ip":"", "tailscale_ip":"127.0.0.2"},
            {"name":"missing", "lan_ip":"", "tailscale_ip":"null"},
            {"name":"other", "alias":"east:22", "lan_ip":"127.0.0.3"}
        ]"#).unwrap());
        assert_eq!(sh.ping_target("east"), Ok(("127.0.0.1",9842)));
        assert_eq!(sh.ping_target("west"), Ok(("127.0.0.2",9842)));
        assert!(sh.ping_target("missing").is_err());
        for verb in ["ping","wake","dns"] {
            assert!(sh.execute(&format!("{verb} desk")).contains("Multiple hosts"));
            assert!(sh.execute(&format!("{verb} east west")).contains("one host"));
        }
        assert!(sh.ping_target("desk:22").is_err());
        assert!(sh.ping_target("east:22").is_err());
        assert_eq!(sh.complete("ping east").1.len(), 1);
        for bad in ["", ":80", "desk:", "any:0", "any:65536", "any:invalid"] {
            assert!(sh.ping_target(bad).is_err());
        }
        assert_eq!(sh.ping_target("localhost"),Ok(("localhost",22)));
        assert_eq!(sh.ping_target("::1"),Ok(("::1",22)));
        assert_eq!(sh.ping_target("[::1]:443"),Ok(("::1",443)));
    }
}
