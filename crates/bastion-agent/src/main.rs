mod complete;
mod gpu;
mod config;
mod host_os;
mod portal;
mod desktop;
mod proxmox;
mod pty;
mod service;
mod telemetry;

use anyhow::Result;
use base64::Engine;
use bastion_proto::{ClientMsg, HarnessKind, ServerMsg};
use clap::{Parser, Subcommand};
use futures_util::{SinkExt, StreamExt};
use qrcode::{render::unicode, QrCode};
use rand::RngCore;
use std::sync::Arc;
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc;
use tokio_rustls::TlsAcceptor;
use tokio_tungstenite::tungstenite::Message;

#[derive(Parser)]
#[command(
    name = "bastion-agent",
    version,
    about = "Connect this computer to the Bastion Android app. Run without arguments to open the pairing page."
)]
struct Cli {
    /// Print bundled software licenses and exit without starting the agent
    #[arg(long, exclusive = true)]
    notices: bool,
    /// Use a separate agent identity and pairing store.
    #[arg(long, global = true)]
    data_dir: Option<std::path::PathBuf>,
    #[command(subcommand)]
    cmd: Option<Cmd>,
}

#[derive(Subcommand)]
enum Cmd {
    /// Start the agent and its local pairing page
    Serve {
        #[arg(long, default_value_t = 9842)]
        port: u16,
        /// Port for the pairing page on 127.0.0.1
        #[arg(long, default_value_t = 9845)]
        portal_port: u16,
        /// Print a pairing QR code valid for 10 minutes
        #[arg(long)]
        pair: bool,
        /// Open the generated QR code in the system image viewer
        #[arg(long)]
        open_qr: bool,
        /// Keep the pairing page available without opening a browser
        #[arg(long)]
        no_browser: bool,
    },
    /// Print a new pairing QR code valid for 10 minutes
    Pair {
        #[arg(long, default_value_t = 9842)]
        port: u16,
        #[arg(long, default_value_t = 9845)]
        portal_port: u16,
        /// Open the QR code in the system image viewer
        #[arg(long)]
        open_qr: bool,
        /// Open the pairing page, starting the agent if needed
        #[arg(long)]
        open_portal: bool,
    },
    /// Install the agent for the current user and start it at login
    Install {
        #[arg(long, default_value_t = 9842)]
        port: u16,
        #[arg(long, default_value_t = 9845)]
        portal_port: u16,
    },
    /// Remove the login service and keep paired devices and keys
    Uninstall,
    /// Show hardware, shells, AI tools, service status, and paired devices
    Status,
}

fn write_qr_image(path: &std::path::Path, code: &QrCode) -> Result<()> {
    let mut png = std::io::Cursor::new(Vec::new());
    code.render::<image::Luma<u8>>()
        .min_dimensions(512, 512)
        .quiet_zone(true)
        .build()
        .write_to(&mut png, image::ImageFormat::Png)?;
    config::atomic_write(path, png.get_ref())
}

async fn print_qr_pairing(identity: &config::AgentIdentity, port: u16, token: &str, open_qr: bool) {
    let snap = telemetry::collect_snapshot().await;
    let payload = portal::build_pair_payload_from_snapshot(identity, port, token.to_string(), &snap);
    let uri = payload.invitation();
    println!("\n=== BASTION PAIR: {} ===", payload.host_name);
    if let Ok(code) = QrCode::new(uri.as_bytes()) {
        let img = code
            .render::<unicode::Dense1x2>()
            .dark_color(unicode::Dense1x2::Light)
            .light_color(unicode::Dense1x2::Dark)
            .quiet_zone(true)
            .build();
        println!("{}", img);

        if open_qr {
            let path = identity.data_dir.join("pair-qr.png");
            if let Err(error) = write_qr_image(&path, &code).and_then(|_| open_target(&path.to_string_lossy())) {
                eprintln!("Cannot open QR image: {error:#}");
            }
        }
    }
    println!(
        "Hardware:    {} | {} GB RAM | GPUs: {}",
        payload.cpu_summary.as_deref().unwrap_or("Unknown"),
        payload.ram_gb.unwrap_or(0),
        if payload.gpus.is_empty() { "None".into() } else { payload.gpus.join(", ") }
    );
    println!(
        "AI/Harness:  {} | Shells: {} | Runtimes: {}",
        if payload.harnesses.is_empty() { "None".into() } else { payload.harnesses.join(", ") },
        if payload.shells.is_empty() { "None".into() } else { payload.shells.join(", ") },
        if payload.runtimes.is_empty() { "None".into() } else { payload.runtimes.join(", ") }
    );
    println!("URI ({}B):   {}", uri.len(), uri);
    println!(
        "Fingerprint: {}  |  Expires in 10 min\n",
        &identity.cert_sha256[..16]
    );
}

fn open_target(target: &str) -> Result<()> {
    #[cfg(target_os = "windows")]
    {
        std::process::Command::new("cmd")
            .args(["/D", "/C", "start", "", target])
            .spawn()?;
    }
    #[cfg(target_os = "macos")]
    {
        std::process::Command::new("open").arg(target).spawn()?;
    }
    #[cfg(target_os = "linux")]
    {
        std::process::Command::new("xdg-open").arg(target).spawn()?;
    }
    Ok(())
}

async fn is_port_listening(port: u16) -> bool {
    tokio::time::timeout(
        std::time::Duration::from_millis(300),
        TcpStream::connect(("127.0.0.1", port)),
    )
    .await
    .map(|r| r.is_ok())
    .unwrap_or(false)
}

async fn run_serve(
    identity: Arc<config::AgentIdentity>,
    port: u16,
    portal_port: u16,
    pair: bool,
    open_qr: bool,
    open_browser: bool,
) -> Result<()> {
    // Claim the agent port before publishing a new portal link. A scheduled
    // start can overlap a manual launch and must leave the live link intact.
    let loopback = config::loopback_only();
    let address = if loopback { "127.0.0.1" } else { "0.0.0.0" };
    let bind_addr = format!("{address}:{port}");
    let show_qr = async || -> Result<()> {
        if pair || open_qr {
            let token = config::pair_token(pair, config::INVITATION_TTL)?.token;
            print_qr_pairing(&identity, port, &token, open_qr).await;
        }
        Ok(())
    };
    if is_port_listening(port).await {
        let link = portal::Link::read(&identity.data_dir, port, portal_port)?;
        anyhow::ensure!(
            is_port_listening(link.port).await,
            "Agent port {port} is in use, but its pairing page is unavailable."
        );
        show_qr().await?;
        println!("bastion-agent is already running on port {port}.");
        return link.present(&identity.data_dir, port, open_browser);
    }
    let listener = TcpListener::bind(&bind_addr).await?;
    show_qr().await?;

    // The pairing page listens only on loopback.
    let sessions = Arc::new(pty::PtyManager::default());
    let sweeper = sessions.clone();
    let dir = identity.data_dir.clone();
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(std::time::Duration::from_secs(60)).await;
            sweeper.reap();
            portal::expire_launcher(&dir, port);
        }
    });
    match portal::start_portal(identity.clone(), port, portal_port, sessions.clone()).await {
        Ok(link) => {
            if let Err(error) = link.present(&identity.data_dir, port, open_browser) {
                eprintln!("Could not open pairing page: {error:#}");
            }
        }
        Err(error) => eprintln!("Local pairing page unavailable: {error:#}"),
    }

    let _mdns = if loopback {
        None
    } else {
        advertise_mdns(&config::hostname_str(), port, &identity.cert_sha256)
    };
    tokio::spawn(desktop::load_listener());

    let acceptor = TlsAcceptor::from(identity.tls_config.clone());
    println!(
        "bastion-agent listening on wss://{} (cert {}...)",
        bind_addr,
        &identity.cert_sha256[..16]
    );

    loop {
        let (tcp, peer) = listener.accept().await?;
        let acc = acceptor.clone();
        let sessions = sessions.clone();
        tokio::spawn(async move {
            if let Err(e) = handle_connection(tcp, acc, sessions).await {
                eprintln!("[{}] session ended: {}", peer, e);
            }
        });
    }
}

#[tokio::main]
async fn main() -> Result<()> {
    let cli = Cli::parse();
    if cli.notices {
        print!("{}", include_str!("../THIRD-PARTY-NOTICES.txt"));
        return Ok(());
    }
    if let Some(dir) = cli.data_dir {
        std::env::set_var("BASTION_DATA_DIR", dir);
    }
    let identity = Arc::new(config::load_or_create_identity(cli.cmd.is_none())?);

    match cli.cmd {
        // Opening the binary directly starts the agent and shows its pairing page.
        None => run_serve(identity, 9842, 9845, false, false, true).await,
        Some(Cmd::Install { port, portal_port }) => {
            let st = service::install_service(port, portal_port)?;
            println!("Installed:   {}", st.binary_path);
            println!("Auto-start:  {}", if st.auto_start { "enabled" } else { "pending" });
            println!("Service:     {}", st.firewall_note);
            Ok(())
        }
        Some(Cmd::Uninstall) => {
            let st = service::uninstall_service()?;
            println!("Auto-start:  {}", if st.auto_start { "still active" } else { "removed" });
            Ok(())
        }
        Some(Cmd::Status) => {
            let snap = telemetry::collect_snapshot().await;
            let store = config::load_store()?;
            let svc = service::query_service_status();
            println!("Host:       {} ({})", snap.host_name, snap.os_name);
            println!("CPU:        {} ({}T)  {:.1}%", snap.cpu_model, snap.cpu_threads, snap.cpu_pct);
            println!("Memory:     {:.1} / {:.1} GiB", snap.ram_used_gb, snap.ram_total_gb);
            println!(
                "Network:    LAN={}  TS={}",
                snap.lan_ip.as_deref().unwrap_or("—"),
                snap.tailscale_ip.as_deref().unwrap_or("—")
            );
            for (i, g) in snap.gpus.iter().enumerate() {
                let load = if g.load_unavailable { "—".to_string() } else { format!("{}%", g.util_pct) };
                let used = if g.vram_used_unavailable { "—".to_string() } else { g.vram_used_mb.to_string() };
                let memory = if g.vram_total_mb > 0 { format!("{used}/{} MiB", g.vram_total_mb) } else { "unavailable".to_string() };
                println!("GPU {}:      {}  load {}  VRAM {}", i + 1, g.name, load, memory);
            }
            let sh_list: Vec<_> = snap.shells.iter().map(|s| s.label.as_str()).collect();
            let hr_list: Vec<_> = snap.harnesses.iter().map(|h| h.label.as_str()).collect();
            println!("Shells:     {}", sh_list.join(" · "));
            println!(
                "Harnesses:  {}",
                if hr_list.is_empty() { "None".into() } else { hr_list.join(" · ") }
            );
            println!("Service:    auto_start={} ({})", svc.auto_start, svc.binary_path);
            println!("Cert FP:    {}", identity.cert_sha256);
            println!("Paired:     {} device(s)", store.clients.len());
            for c in &store.clients {
                println!("  - {} ({}...)", c.device_name, &c.pubkey_hex[..12.min(c.pubkey_hex.len())]);
            }
            Ok(())
        }
        Some(Cmd::Pair { port, portal_port, open_qr, open_portal }) => {
            let token = config::generate_pair_token(config::INVITATION_TTL)?;
            if !open_portal || open_qr {
                print_qr_pairing(&identity, port, &token, open_qr).await;
            }
            if open_portal {
                return run_serve(identity, port, portal_port, false, false, true).await;
            }
            Ok(())
        }
        Some(Cmd::Serve { port, portal_port, pair, open_qr, no_browser }) => {
            let auto_open = !no_browser && (pair || open_qr);
            run_serve(identity, port, portal_port, pair, open_qr, auto_open).await
        }
    }
}

fn advertise_mdns(host_name: &str, port: u16, fp: &str) -> Option<mdns_sd::ServiceDaemon> {
    let mdns = mdns_sd::ServiceDaemon::new().ok()?;
    let service_type = "_bastion._tcp.local.";
    let host_fqdn = format!("bastion-{}.local.", fp.get(..16)?);
    let props = [("fp", &fp[..16.min(fp.len())]), ("os", std::env::consts::OS)];
    let info = mdns_sd::ServiceInfo::new(service_type, host_name, &host_fqdn, "", port, &props[..]).ok()?;
    mdns.register(info.enable_addr_auto()).ok()?;
    Some(mdns)
}

const ACCESS_REVOKED: &str = "Device access revoked. Pair again.";

// A lagged receiver may have missed its own key, so disconnect in that case too.
async fn wait_for_revocation(rx: &mut tokio::sync::broadcast::Receiver<String>, owner: &str) {
    while let Ok(key) = rx.recv().await {
        if key == owner {
            break;
        }
    }
}

async fn handle_connection(tcp: TcpStream, acceptor: TlsAcceptor, pty_mgr: Arc<pty::PtyManager>) -> Result<()> {
    tcp.set_nodelay(true)?;
    let tls_stream = acceptor.accept(tcp).await?;
    let ws = tokio_tungstenite::accept_async(tls_stream).await?;
    let (mut sink, mut stream) = ws.split();

    // 1. Send cryptographic AuthChallenge
    let mut nonce = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut nonce);
    let nonce_hex = hex::encode(nonce);
    let challenge = ServerMsg::AuthChallenge {
        nonce_hex: nonce_hex.clone(),
        host_name: config::hostname_str(),
        agent_version: env!("CARGO_PKG_VERSION").to_string(),
    };
    sink.send(Message::Text(serde_json::to_string(&challenge)?.into()))
        .await?;

    // 2. Verify PairRequest or AuthResponse
    let Some(Ok(Message::Text(auth_raw))) = stream.next().await else {
        return Ok(());
    };
    let auth_msg: ClientMsg = serde_json::from_str(&auth_raw)?;
    let mut revoke_rx = pty_mgr.revoked.subscribe();
    let auth_result: std::result::Result<String, String> = match auth_msg {
        ClientMsg::PairRequest {
            device_name,
            client_pubkey_hex,
            pair_token,
            signature_hex,
        } => {
            if !config::verify_ed25519_sig(&client_pubkey_hex, &nonce_hex, &signature_hex) {
                Err("Invalid Ed25519 signature during pairing.".into())
            } else {
                match config::authorize_client(&client_pubkey_hex, device_name, &pair_token) {
                    Ok(true) => Ok(client_pubkey_hex.to_ascii_lowercase()),
                    Ok(false) => Err("Pairing token invalid or expired. Run `bastion-agent pair`.".into()),
                    Err(error) => {
                        eprintln!("Cannot authorize device: {error:#}");
                        Err("Host pairing storage is unavailable. Check the host agent and retry.".into())
                    }
                }
            }
        }
        ClientMsg::AuthResponse {
            client_pubkey_hex,
            signature_hex,
        } => {
            match config::load_store() {
                Err(_) => Err("Host pairing storage is unavailable. Check the host agent and retry.".into()),
                Ok(store) if !store.clients.iter().any(|c| c.pubkey_hex.eq_ignore_ascii_case(&client_pubkey_hex)) =>
                    Err("Unrecognized client key. Scan a fresh QR code to pair.".into()),
                Ok(_) if !config::verify_ed25519_sig(&client_pubkey_hex, &nonce_hex, &signature_hex) =>
                    Err("Invalid Ed25519 signature.".into()),
                Ok(_) => Ok(client_pubkey_hex.to_ascii_lowercase()),
            }
        }
        _ => Err("Expected PairRequest or AuthResponse".into()),
    };

    let owner = match auth_result {
        Err(reason) => {
            let err = ServerMsg::AuthError { message: reason };
            let _ = sink
                .send(Message::Text(serde_json::to_string(&err)?.into()))
                .await;
            return Ok(());
        }
        Ok(owner) => {
            let snap = tokio::select! {
                biased;
                _ = wait_for_revocation(&mut revoke_rx, &owner) => {
                    let err = ServerMsg::AuthError { message: ACCESS_REVOKED.into() };
                    sink.send(Message::Text(serde_json::to_string(&err)?.into())).await?;
                    return Ok(());
                }
                snap = telemetry::authenticated_snapshot() => snap,
            };
            let ok = ServerMsg::AuthOk {
                host_name: snap.host_name.clone(),
                snapshot: snap,
                session_epoch: Some(pty_mgr.epoch.clone()),
            };
            sink.send(Message::Text(serde_json::to_string(&ok)?.into()))
                .await?;
            owner
        }
    };

    // 3. Multiplexed session loop (PTY, telemetry refresh, tab-completion, host HTTP AI stream)
    let (queue, mut out_rx) = mpsc::channel::<ServerMsg>(128);
    let (stop, mut stopped) = tokio::sync::watch::channel(false);
    let out_tx = pty::Transport::new(owner.clone(), queue, stop.clone());
    let writer_task = tokio::spawn(async move {
        while let Some(msg) = out_rx.recv().await {
            if let Ok(txt) = serde_json::to_string(&msg) {
                if sink.send(Message::Text(txt.into())).await.is_err() {
                    stop.send_replace(true);
                    break;
                }
            }
        }
    });

    // Periodic live telemetry refresh every 4 seconds
    let snap_tx = out_tx.clone();
    let telemetry_task = tokio::spawn(async move {
        let mut interval = tokio::time::interval(std::time::Duration::from_secs(4));
        interval.tick().await;
        loop {
            interval.tick().await;
            let snapshot = telemetry::authenticated_snapshot().await;
            if snap_tx.send(ServerMsg::Snapshot { snapshot }).is_err() {
                break;
            }
        }
    });

    loop {
        let frame = tokio::select! {
            biased;
            _ = stopped.changed() => break,
            _ = wait_for_revocation(&mut revoke_rx, &owner) => {
                let _ = out_tx.send(ServerMsg::AuthError { message: ACCESS_REVOKED.into() });
                break;
            }
            incoming = stream.next() => match incoming {
                Some(Ok(Message::Close(_))) | None | Some(Err(_)) => break,
                Some(Ok(frame)) => frame,
            }
        };
        let Message::Text(txt) = frame else {
            continue;
        };
        let Ok(msg) = serde_json::from_str::<ClientMsg>(&txt) else {
            continue;
        };
        match msg {
            ClientMsg::OpenShell { session_id, resumable, retention_hours, shell_id, cwd, command, cols, rows } => {
                let request = pty::ShellRequest {
                    session_id: session_id.clone(), resumable, retention_hours, shell_id, cwd, command, cols, rows,
                };
                if let Err(e) = pty_mgr.open_shell(&out_tx, request) {
                    let _ = out_tx.send(ServerMsg::ShellUnavailable { session_id, message: e.to_string() });
                }
            }
            ClientMsg::AttachShell { session_id, after, retention_hours } => {
                if let Err(e) = pty_mgr.attach(&out_tx, &session_id, after, retention_hours) {
                    let _ = out_tx.send(ServerMsg::ShellUnavailable { session_id, message: e.to_string() });
                }
            }
            ClientMsg::PtyInput { session_id, data_b64 } => {
                if let Ok(bytes) = base64::engine::general_purpose::STANDARD.decode(&data_b64) {
                    let mgr = pty_mgr.clone();
                    let transport = out_tx.clone();
                    let id = session_id.clone();
                    let result = tokio::task::spawn_blocking(move || mgr.write_input(&transport, &id, &bytes)).await?;
                    if let Err(e) = result {
                        let _ = out_tx.send(ServerMsg::ShellUnavailable { session_id, message: e.to_string() });
                    }
                }
            }
            ClientMsg::PtyResize { session_id, cols, rows } => {
                let _ = pty_mgr.resize(&out_tx, &session_id, cols, rows);
            }
            ClientMsg::CloseShell { session_id } => {
                pty_mgr.close(&out_tx, &session_id);
            }
            ClientMsg::CompleteRequest {
                request_id,
                shell_id,
                line,
                cursor,
                cwd,
            } => {
                let tx = out_tx.clone();
                tokio::spawn(async move {
                    let (replace_start, items) =
                        complete::complete_line(shell_id, line, cursor, cwd).await;
                    let _ = tx.send(ServerMsg::CompleteResponse {
                        request_id,
                        replace_start,
                        items,
                    });
                });
            }
            ClientMsg::HttpPromptRequest {
                request_id,
                harness_id,
                model,
                prompt,
            } => {
                let tx = out_tx.clone();
                tokio::spawn(async move {
                    stream_host_http_prompt(request_id, harness_id, model, prompt, tx).await;
                });
            }
            ClientMsg::RequestSnapshot => {
                let tx = out_tx.clone();
                tokio::spawn(async move {
                    let snapshot = telemetry::authenticated_snapshot().await;
                    let _ = tx.send(ServerMsg::Snapshot { snapshot });
                });
            }
            ClientMsg::Ping { ts_ms } => {
                let _ = out_tx.send(ServerMsg::Pong { ts_ms });
            }
            _ => {}
        }
    }

    pty_mgr.detach(&out_tx);
    telemetry_task.abort();
    drop(out_tx);
    // Flush a revocation message if possible, without waiting on a dead peer.
    let mut writer = writer_task;
    if tokio::time::timeout(std::time::Duration::from_millis(200), &mut writer).await.is_err() {
        writer.abort();
    }
    Ok(())
}

/// Thin streaming passthrough to a locally hosted Ollama / OpenAI-compatible server on the host.
async fn stream_host_http_prompt(
    request_id: String,
    harness_id: String,
    model: String,
    prompt: String,
    tx: pty::Transport,
) {
    let snap = telemetry::collect_snapshot().await;
    let Some(harness) = snap
        .harnesses
        .into_iter()
        .find(|h| h.id == harness_id && h.kind == HarnessKind::HttpApi)
    else {
        let _ = tx.send(ServerMsg::HttpPromptChunk {
            request_id,
            delta: String::new(),
            done: true,
            error: Some(format!("HTTP harness '{}' not running on host", harness_id)),
        });
        return;
    };

    let client = reqwest::Client::new();
    let chosen_model = if model.is_empty() {
        harness.models.first().cloned().unwrap_or_default()
    } else {
        model
    };

    if harness.id == "ollama" {
        let url = format!("{}/api/generate", harness.command);
        let body = serde_json::json!({
            "model": chosen_model,
            "prompt": prompt,
            "stream": true
        });
        match client.post(&url).json(&body).send().await {
            Ok(resp) => {
                let mut stream = resp.bytes_stream();
                let mut buf = String::new();
                while let Some(Ok(chunk)) = stream.next().await {
                    buf.push_str(&String::from_utf8_lossy(&chunk));
                    while let Some(pos) = buf.find('\n') {
                        let line = buf[..pos].trim().to_string();
                        buf = buf[pos + 1..].to_string();
                        if let Ok(v) = serde_json::from_str::<serde_json::Value>(&line) {
                            let delta = v["response"].as_str().unwrap_or("").to_string();
                            let done = v["done"].as_bool().unwrap_or(false);
                            let _ = tx.send(ServerMsg::HttpPromptChunk {
                                request_id: request_id.clone(),
                                delta,
                                done,
                                error: None,
                            });
                        }
                    }
                }
            }
            Err(e) => {
                let _ = tx.send(ServerMsg::HttpPromptChunk {
                    request_id,
                    delta: String::new(),
                    done: true,
                    error: Some(e.to_string()),
                });
            }
        }
    } else {
        let url = format!("{}/v1/chat/completions", harness.command);
        let body = serde_json::json!({
            "model": chosen_model,
            "messages": [{"role": "user", "content": prompt}],
            "stream": false
        });
        match client.post(&url).json(&body).send().await {
            Ok(resp) => {
                let delta = resp
                    .json::<serde_json::Value>()
                    .await
                    .ok()
                    .and_then(|v| v["choices"][0]["message"]["content"].as_str().map(Into::into))
                    .unwrap_or_default();
                let _ = tx.send(ServerMsg::HttpPromptChunk {
                    request_id,
                    delta,
                    done: true,
                    error: None,
                });
            }
            Err(e) => {
                let _ = tx.send(ServerMsg::HttpPromptChunk {
                    request_id,
                    delta: String::new(),
                    done: true,
                    error: Some(e.to_string()),
                });
            }
        }
    }
}
