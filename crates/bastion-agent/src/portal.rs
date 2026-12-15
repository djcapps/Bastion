//! The loopback page contains no credentials. Only the private launch link
//! gives a tab permission to call the API for this agent process.

use crate::{config, service, telemetry};
use bastion_proto::PairUriPayload;
use qrcode::{render::svg, QrCode};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};

struct PortalCtx {
    identity: Arc<config::AgentIdentity>,
    agent_port: u16,
    portal_port: u16,
    csrf_token: String,
    sessions: Arc<crate::pty::PtyManager>,
    inventory: tokio::sync::Mutex<Option<Inventory>>,
}

struct Inventory {
    checked: Instant,
    host: bastion_proto::HostSnapshot,
    service: service::ServiceStatus,
}

// A busy HTTP port can change the page's address. The agent port identifies
// the running process across repeat launches, even when it used a fallback.
fn link_path(dir: &Path, agent_port: u16) -> PathBuf {
    dir.join(format!("portal-{agent_port}.txt"))
}

fn launch_path(dir: &Path, agent_port: u16) -> PathBuf {
    dir.join(format!("portal-{agent_port}-open.html"))
}

pub struct Link {
    pub port: u16,
    url: String,
}

impl Link {
    pub fn read(dir: &Path, agent_port: u16, legacy_port: u16) -> anyhow::Result<Self> {
        let link = match std::fs::read_to_string(link_path(dir, agent_port)) {
            Ok(link) => link,
            // A previously installed agent may still serve its original local page.
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                return Ok(Self {
                    port: legacy_port,
                    url: format!("http://127.0.0.1:{legacy_port}/"),
                })
            }
            Err(e) => return Err(e.into()),
        };
        let invalid = || anyhow::anyhow!("Invalid local portal link. Restart Bastion Agent.");
        let (address, key) = link.trim().split_once("/#").ok_or_else(invalid)?;
        let port = address
            .strip_prefix("http://127.0.0.1:")
            .and_then(|s| s.parse::<u16>().ok())
            .filter(|p| *p > 0)
            .ok_or_else(invalid)?;
        let mut bytes = [0; 32];
        hex::decode_to_slice(key, &mut bytes).map_err(|_| invalid())?;
        // Rebuild the exact loopback address. Never redirect to arbitrary file contents.
        let url = format!("http://127.0.0.1:{port}/#{}", hex::encode(bytes));
        anyhow::ensure!(url == link.trim(), invalid());
        Ok(Self { port, url })
    }

    // The browser launcher and its child processes only see a file path.
    fn write_launcher(&self, dir: &Path, agent_port: u16) -> anyhow::Result<PathBuf> {
        let path = std::path::absolute(launch_path(dir, agent_port))?;
        let html = format!(
            r#"<!doctype html><meta name="referrer" content="no-referrer"><meta http-equiv="refresh" content="0;url={}"><title>Opening Bastion Agent</title>"#,
            self.url
        );
        config::atomic_write(&path, html.as_bytes())?;
        Ok(path)
    }

    pub fn present(&self, dir: &Path, agent_port: u16, open: bool) -> anyhow::Result<()> {
        if !self.url.contains('#') {
            println!("Pairing UI: {}", self.url);
            if open {
                crate::open_target(&self.url)?;
            }
            return Ok(());
        }
        println!(
            "Private pairing link file: {}",
            link_path(dir, agent_port).display()
        );
        if open {
            let path = self.write_launcher(dir, agent_port)?;
            crate::open_target(&path.to_string_lossy())?;
        }
        Ok(())
    }
}

// The persistent agent also cleans up after a short-lived second launcher.
pub fn expire_launcher(dir: &Path, agent_port: u16) {
    let path = launch_path(dir, agent_port);
    if path
        .metadata()
        .and_then(|m| m.modified())
        .ok()
        .and_then(|time| time.elapsed().ok())
        .is_some_and(|age| age >= Duration::from_secs(60))
    {
        let _ = std::fs::remove_file(path);
    }
}

/// Bind loopback-only HTTP pairing dashboard on `127.0.0.1:{preferred_port}` (or fallback ports).
pub async fn start_portal(
    identity: Arc<config::AgentIdentity>,
    agent_port: u16,
    preferred_port: u16,
    sessions: Arc<crate::pty::PtyManager>,
) -> anyhow::Result<Link> {
    let mut bound = None;
    for offset in 0..8u16 {
        let p = preferred_port.saturating_add(offset);
        if let Ok(listener) = TcpListener::bind(("127.0.0.1", p)).await {
            bound = Some((listener.local_addr()?.port(), listener));
            break;
        }
    }
    let (actual_port, listener) = bound.ok_or_else(|| {
        anyhow::anyhow!(
            "Could not bind local pairing portal on 127.0.0.1:{}",
            preferred_port
        )
    })?;

    // Publish only after both listeners are ours. The fragment never goes over HTTP.
    let csrf_token = hex::encode(rand::random::<[u8; 32]>());
    let page = Link {
        port: actual_port,
        url: format!("http://127.0.0.1:{actual_port}/#{csrf_token}"),
    };
    config::atomic_write(
        &link_path(&identity.data_dir, agent_port),
        page.url.as_bytes(),
    )?;
    let ctx = Arc::new(PortalCtx {
        identity,
        agent_port,
        portal_port: actual_port,
        csrf_token,
        sessions,
        inventory: Default::default(),
    });

    tokio::spawn(async move {
        loop {
            let Ok((stream, _peer)) = listener.accept().await else {
                continue;
            };
            let c = ctx.clone();
            tokio::spawn(async move {
                let _ = handle_http(stream, c).await;
            });
        }
    });

    Ok(page)
}

pub fn build_pair_payload_from_snapshot(
    identity: &config::AgentIdentity,
    agent_port: u16,
    token: String,
    snap: &bastion_proto::HostSnapshot,
) -> PairUriPayload {
    let cpu_summary = Some(telemetry::compact_cpu_label(
        &snap.cpu_model,
        snap.cpu_threads,
    ));
    let ram_gb = Some(snap.ram_total_gb.round().max(1.0) as u16);
    let gpus: Vec<String> = snap.gpus.iter().take(4).map(|g| g.name.clone()).collect();
    let shells: Vec<String> = snap.shells.iter().take(6).map(|s| s.id.clone()).collect();
    let harnesses: Vec<String> = snap
        .harnesses
        .iter()
        .take(10)
        .map(|h| h.id.clone())
        .collect();
    let runtimes: Vec<String> = snap.runtimes.iter().take(6).cloned().collect();

    PairUriPayload {
        version: 2,
        host_name: snap.host_name.clone(),
        lan_ip: snap.lan_ip.clone(),
        tailscale_ip: snap.tailscale_ip.clone(),
        port: agent_port,
        // Listener discovery can finish after the first hardware snapshot.
        rdp_port: snap.rdp_port.or_else(crate::desktop::port),
        cert_sha256: identity.cert_sha256.clone(),
        pair_token: token,
        macs: snap.macs.clone(),
        os: std::env::consts::OS.to_string(),
        cpu_summary,
        ram_gb,
        gpus,
        shells,
        harnesses,
        runtimes,
    }
}

fn qr_svg(uri: &str) -> anyhow::Result<String> {
    Ok(QrCode::new(uri.as_bytes())?
        .render::<svg::Color>()
        .min_dimensions(320, 320)
        .quiet_zone(true)
        .dark_color(svg::Color("#000000"))
        .light_color(svg::Color("#FFFFFF"))
        .build())
}

async fn read_http_request(stream: impl AsyncRead + Unpin) -> anyhow::Result<Vec<u8>> {
    const LIMIT: usize = 16 * 1024;
    let mut reader = BufReader::new(stream.take(LIMIT as u64));
    let mut request = Vec::new();
    let mut content_length = None;
    loop {
        let start = request.len();
        let read = reader.read_until(b'\n', &mut request).await?;
        anyhow::ensure!(read != 0, "Incomplete portal request headers");
        let line = &request[start..];
        if line == b"\r\n" {
            break;
        }
        let header = String::from_utf8_lossy(line);
        if let Some((name, value)) = header.split_once(':') {
            anyhow::ensure!(
                !name.eq_ignore_ascii_case("Transfer-Encoding"),
                "Unsupported portal transfer encoding"
            );
            if name.eq_ignore_ascii_case("Content-Length") {
                let length = value.trim().parse::<usize>()?;
                anyhow::ensure!(
                    content_length.is_none_or(|prior| prior == length),
                    "Conflicting portal content lengths"
                );
                content_length = Some(length);
            }
        }
    }
    let body_start = request.len();
    let length = content_length.unwrap_or(0);
    anyhow::ensure!(
        length <= LIMIT - body_start,
        "Portal request exceeds 16 KiB"
    );
    request.resize(body_start + length, 0);
    reader.read_exact(&mut request[body_start..]).await?;
    Ok(request)
}

struct Request<'a> {
    method: &'a str,
    path: &'a str,
    body: &'a str,
    known_qr: Option<&'a str>,
}

fn authorized_request<'a>(raw: &'a str, token: &str) -> Option<Request<'a>> {
    let (headers, body) = raw.split_once("\r\n\r\n")?;
    let mut lines = headers.lines();
    let mut parts = lines.next()?.split_whitespace();
    let method = parts.next()?;
    let path = parts.next()?.split('?').next()?;
    let mut host = None;
    let mut origin = None;
    let mut csrf = None;
    let mut known_qr = None;
    for line in lines {
        let (name, value) = line.split_once(':')?;
        let value = value.trim();
        let slot = match name.to_ascii_lowercase().as_str() {
            "host" => &mut host,
            "origin" => &mut origin,
            "x-bastion-csrf" => &mut csrf,
            "x-bastion-qr" => &mut known_qr,
            _ => continue,
        };
        if slot.replace(value).is_some() {
            return None;
        }
    }
    let host = host?;
    // The user's end of an SSH tunnel may use a different loopback port.
    let (address, port) = host.rsplit_once(':')?;
    if !matches!(address, "127.0.0.1" | "localhost" | "[::1]")
        || port.parse::<u16>().ok()? == 0
        || origin.is_some_and(|url| url.strip_prefix("http://") != Some(host))
    {
        return None;
    }
    if (method == "POST" || path.starts_with("/api/")) && csrf != Some(token) {
        return None;
    }
    Some(Request {
        method,
        path,
        body,
        known_qr,
    })
}

async fn handle_http(mut stream: TcpStream, ctx: Arc<PortalCtx>) -> anyhow::Result<()> {
    let buf =
        tokio::time::timeout(Duration::from_secs(10), read_http_request(&mut stream)).await??;
    let raw = std::str::from_utf8(&buf)?;
    let Some(req) = authorized_request(raw, &ctx.csrf_token) else {
        return send_response(
            &mut stream,
            "403 Forbidden",
            "application/json",
            r#"{"ok":false,"error":"Reopen Bastion Agent to get the current private link."}"#,
        )
        .await;
    };
    let response = match (req.method, req.path) {
        ("GET", "/") | ("GET", "/index.html") => {
            return send_response(
                &mut stream,
                "200 OK",
                "text/html; charset=utf-8",
                PORTAL_HTML,
            )
            .await;
        }
        ("GET", "/api/status") => build_status_json(&ctx, req.known_qr).await,
        ("POST", "/api/regen-qr") => match config::generate_pair_token(config::INVITATION_TTL) {
            Ok(_) => build_status_json(&ctx, None).await,
            Err(e) => Err(e),
        },
        ("POST", "/api/install-service" | "/api/uninstall-service") => {
            let enable = req.path == "/api/install-service";
            let mut inventory = ctx.inventory.lock().await;
            let (port, portal_port) = (ctx.agent_port, ctx.portal_port);
            let result = tokio::task::spawn_blocking(move || {
                if enable {
                    service::install_service(port, portal_port)
                } else {
                    service::uninstall_service()
                }
            })
            .await?;
            match result {
                Ok(status) => {
                    if let Some(cached) = inventory.as_mut() {
                        cached.service = status.clone();
                    }
                    Ok(serde_json::json!({"ok": true, "service": status}))
                }
                Err(error) => {
                    *inventory = None;
                    eprintln!("Bastion startup settings: {error:#}");
                    Ok(
                        serde_json::json!({"ok": false, "error": "Check that your account can change login settings and try again."}),
                    )
                }
            }
        }
        ("POST", "/api/revoke") => {
            let value = serde_json::from_str::<serde_json::Value>(req.body).unwrap_or_default();
            let key = value["pubkey_hex"].as_str().unwrap_or("");
            if hex::decode_to_slice(key, &mut [0; 32]).is_err() {
                return send_response(
                    &mut stream,
                    "400 Bad Request",
                    "application/json",
                    r#"{"ok":false,"error":"Invalid phone ID. Refresh the list and try again."}"#,
                )
                .await;
            }
            let receipt = value
                .get("invitation")
                .map(|id| id.as_str().unwrap_or_default());
            config::revoke_client(&ctx.identity.data_dir, key, receipt).map(|removed| {
                if removed != 0 {
                    ctx.sessions.revoke(&key.to_ascii_lowercase());
                }
                serde_json::json!({"ok": true, "removed": removed})
            })
        }
        _ => return send_response(&mut stream, "404 Not Found", "text/plain", "Not Found").await,
    };
    match response {
        Ok(data) => {
            send_response(&mut stream, "200 OK", "application/json", &data.to_string()).await
        }
        Err(error) => {
            eprintln!("Bastion pairing page: {error:#}");
            send_response(&mut stream, "503 Service Unavailable", "application/json",
                r#"{"ok":false,"error":"Pairing data unavailable. Check the agent log and file permissions."}"#).await
        }
    }
}

async fn build_status_json(
    ctx: &PortalCtx,
    known_qr: Option<&str>,
) -> anyhow::Result<serde_json::Value> {
    let mut cached = ctx.inventory.lock().await;
    if cached
        .as_ref()
        .is_none_or(|entry| entry.checked.elapsed().as_secs() >= 20)
    {
        let (host, service) = tokio::join!(
            telemetry::collect_snapshot(),
            tokio::task::spawn_blocking(service::query_service_status)
        );
        *cached = Some(Inventory {
            checked: Instant::now(),
            host,
            service: service?,
        });
    }
    let Inventory {
        host: snap,
        service,
        ..
    } = cached.as_ref().unwrap();
    let store = config::load_store()?;
    let now = config::now_unix();
    let active = store
        .pending_pair
        .as_ref()
        .filter(|p| p.expires_at_unix > now);
    let uri = active.map(|p| {
        build_pair_payload_from_snapshot(&ctx.identity, ctx.agent_port, p.token.clone(), snap)
            .invitation()
    });
    // The same token may need a new image if its network addresses change.
    // Unchanged polls avoid encoding and transmitting the entire SVG.
    let qr_id = uri.as_deref().map(config::invitation_id);
    let qr = uri
        .as_deref()
        .filter(|_| qr_id.as_deref() != known_qr)
        .map(qr_svg)
        .transpose()?;
    let rdp_port = crate::desktop::port();
    Ok(serde_json::json!({
        "ok": true,
        "host_name": snap.host_name,
        "os_name": snap.os_name,
        "os_id": snap.os_id,
        "cpu_summary": telemetry::compact_cpu_label(&snap.cpu_model, snap.cpu_threads),
        "ram_gb": snap.ram_total_gb.round() as u16,
        "port": ctx.agent_port,
        "lan_ip": snap.lan_ip,
        "tailscale_ip": snap.tailscale_ip,
        "cert_fp": &ctx.identity.cert_sha256[..16.min(ctx.identity.cert_sha256.len())],
        "pair_uri": uri,
        "invitation": active.map(|p| config::invitation_id(&p.token)),
        "qr_id": qr_id,
        "qr_svg": qr,
        "expires_in_secs": active.map_or(0, |p| p.expires_at_unix - now),
        "expires_at_unix": store.pending_pair.as_ref().map(|p| p.expires_at_unix),
        "rdp_port": rdp_port,
        "rdp_fingerprint": crate::desktop::fingerprint(rdp_port),
        "clients": store.clients,
        "shells": snap.shells.iter().map(|s| &s.label).collect::<Vec<_>>(),
        "harnesses": snap.harnesses.iter().map(|h| &h.label).collect::<Vec<_>>(),
        "runtimes": snap.runtimes,
        "gpus": snap.gpus.iter().map(|g| &g.name).collect::<Vec<_>>(),
        "service": service,
    }))
}

async fn send_response(
    stream: &mut TcpStream,
    status: &str,
    content_type: &str,
    body: &str,
) -> anyhow::Result<()> {
    let header = format!(
        "HTTP/1.1 {status}\r\n\
         Content-Type: {content_type}\r\n\
         Content-Length: {}\r\n\
         Cache-Control: no-store\r\n\
         Cross-Origin-Resource-Policy: same-origin\r\n\
         X-Content-Type-Options: nosniff\r\n\
         Referrer-Policy: no-referrer\r\n\
         Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n\
         X-Frame-Options: DENY\r\n\
         Connection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(header.as_bytes()).await?;
    stream.write_all(body.as_bytes()).await?;
    stream.flush().await?;
    Ok(())
}

const PORTAL_HTML: &str = include_str!("portal.html");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_local_page_can_read_or_change_pairing_status() {
        let accepts = |request: &str, host: &str, headers: &str| {
            let raw = format!("{request} HTTP/1.1\r\nHost: {host}\r\n{headers}\r\n");
            authorized_request(&raw, "fixture").is_some()
        };
        let local = "127.0.0.1:9845";
        let token = "x-bastion-csrf: fixture\r\n";
        assert!(accepts("GET /", local, ""));
        for req in [
            "GET /api/status?poll",
            "POST /api/regen-qr",
            "POST /api/revoke",
        ] {
            assert!(!accepts(req, local, ""));
            assert!(!accepts(req, local, "X-Bastion-CSRF: stale\r\n"));
            assert!(!accepts(req, "example.com:9845", token));
            assert!(!accepts(req, "127.0.0.1:0", token));
            assert!(!accepts(
                req,
                local,
                &format!("{token}Origin: http://localhost:9845\r\n")
            ));
            assert!(!accepts(
                req,
                local,
                &format!("{token}Origin: https://example.com\r\n")
            ));
            assert!(!accepts(req, local, &format!("{token}Host: {local}\r\n")));
            assert!(accepts(
                req,
                "localhost:19845",
                &format!("{token}Origin: http://localhost:19845\r\n")
            ));
            assert!(accepts(req, local, token));
            assert!(accepts(req, "localhost:9845", token));
        }
    }

    #[test]
    fn desktop_redirect_is_temporary_but_the_link_survives() {
        let dir = tempfile::tempdir().unwrap();
        let path = link_path(dir.path(), 9842);
        let link = format!("http://127.0.0.1:9845/#{}", "a".repeat(64));
        config::atomic_write(&path, link.as_bytes()).unwrap();
        let saved = Link::read(dir.path(), 9842, 9845).unwrap();
        let launcher = saved.write_launcher(dir.path(), 9842).unwrap();
        expire_launcher(dir.path(), 9842);
        assert!(std::fs::read_to_string(&launcher).unwrap().contains(&link));
        std::fs::File::options()
            .write(true)
            .open(&launcher)
            .unwrap()
            .set_modified(std::time::SystemTime::UNIX_EPOCH)
            .unwrap();
        expire_launcher(dir.path(), 9842);
        assert!(!launcher.exists() && path.exists());
    }

    #[test]
    fn reopens_private_and_legacy_pages_without_trusting_an_arbitrary_url() {
        let dir = tempfile::tempdir().unwrap();
        let path = link_path(dir.path(), 9842);
        let read = || Link::read(dir.path(), 9842, 9845);
        assert_eq!(read().unwrap().url, "http://127.0.0.1:9845/");
        let link = format!("http://127.0.0.1:9846/#{}", "b".repeat(64));
        config::atomic_write(&path, link.as_bytes()).unwrap();
        let saved = read().unwrap();
        assert!(saved.port == 9846 && saved.url == link);
        for invalid in [
            link.replace("127.0.0.1", "example.com"),
            link.replace("9846", "9846@example.com:9846"),
            link.replace("9846", "0"),
            link.replace("9846", "09846"),
            link.replace("9846", "9846/other"),
            format!("{link}\"/>"),
            format!("{link}&bad"),
        ] {
            config::atomic_write(&path, invalid.as_bytes()).unwrap();
            assert!(read().is_err());
        }
    }

    #[tokio::test]
    async fn reads_a_segmented_post_without_waiting_for_the_browser_to_close() {
        let body = r#"{"pubkey_hex":"fixture"}"#;
        let request = format!(
            "POST /api/revoke HTTP/1.1\r\nHost: localhost\r\nContent-Length: {}\r\n\r\n{body}",
            body.len()
        );
        let (mut browser, server) = tokio::io::duplex(7);
        let (written, received) = tokio::time::timeout(std::time::Duration::from_secs(2), async {
            tokio::join!(
                browser.write_all(request.as_bytes()),
                read_http_request(server)
            )
        })
        .await
        .expect("a complete request must not require EOF");
        written.unwrap();
        assert_eq!(received.unwrap(), request.as_bytes());
    }
}
