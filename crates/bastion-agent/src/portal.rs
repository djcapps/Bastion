//! Loopback-only (`127.0.0.1`) Black Glass Desktop Pairing Portal embedded directly in `bastion-agent`.
//!
//! When a user downloads and double-clicks `bastion-agent`, this lightweight HTTP server opens
//! automatically in their browser with:
//!   - Live high-contrast scannable SVG QR code + copyable `bastion://pair?...` URI
//!   - Live pairing status indicator (automatically flips to `PAIRED` the instant Bastion Android scans)
//!   - 1-click "Install Background Service (Start on Boot)" & device Revoke controls
//!   - Per-session CSRF token protecting all POST actions; strictly bound to `127.0.0.1` only.

use crate::{config, service, telemetry};
use bastion_proto::PairUriPayload;
use qrcode::{render::svg, QrCode};
use rand::RngCore;
use std::sync::Arc;
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};

pub struct PortalCtx {
    pub identity: Arc<config::AgentIdentity>,
    pub agent_port: u16,
    pub portal_port: u16,
    pub csrf_token: String,
    pub sessions: Arc<crate::pty::PtyManager>,
}

/// Bind loopback-only HTTP pairing dashboard on `127.0.0.1:{preferred_port}` (or fallback ports).
pub async fn start_portal(
    identity: Arc<config::AgentIdentity>,
    agent_port: u16,
    preferred_port: u16,
    sessions: Arc<crate::pty::PtyManager>,
) -> anyhow::Result<u16> {
    let mut bound = None;
    for offset in 0..8u16 {
        let p = preferred_port.saturating_add(offset);
        if let Ok(listener) = TcpListener::bind(("127.0.0.1", p)).await {
            bound = Some((listener, p));
            break;
        }
    }
    let (listener, actual_port) = bound.ok_or_else(|| {
        anyhow::anyhow!("Could not bind local pairing portal on 127.0.0.1:{}", preferred_port)
    })?;

    let mut csrf_bytes = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut csrf_bytes);
    let ctx = Arc::new(PortalCtx {
        identity,
        agent_port,
        portal_port: actual_port,
        csrf_token: hex::encode(csrf_bytes),
        sessions,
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

    Ok(actual_port)
}

pub fn build_pair_payload_from_snapshot(
    identity: &config::AgentIdentity,
    agent_port: u16,
    token: String,
    snap: &bastion_proto::HostSnapshot,
) -> PairUriPayload {
    let cpu_summary = Some(telemetry::compact_cpu_label(&snap.cpu_model, snap.cpu_threads));
    let ram_gb = Some(snap.ram_total_gb.round().max(1.0) as u16);
    let gpus: Vec<String> = snap.gpus.iter().take(4).map(|g| g.name.clone()).collect();
    let shells: Vec<String> = snap.shells.iter().take(6).map(|s| s.id.clone()).collect();
    let harnesses: Vec<String> = snap.harnesses.iter().take(10).map(|h| h.id.clone()).collect();
    let runtimes: Vec<String> = snap.runtimes.iter().take(6).cloned().collect();

    PairUriPayload {
        version: 2,
        host_name: snap.host_name.clone(),
        lan_ip: snap.lan_ip.clone(),
        tailscale_ip: snap.tailscale_ip.clone(),
        port: agent_port,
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

pub fn build_pair_payload_and_svg(
    identity: &config::AgentIdentity,
    agent_port: u16,
    snap: &bastion_proto::HostSnapshot,
    pending: config::PendingPairToken,
) -> (PairUriPayload, String, String, u64) {
    let now = config::now_unix();
    let payload = build_pair_payload_from_snapshot(identity, agent_port, pending.token, snap);
    let uri = payload.to_uri();
    let svg_str = QrCode::new(uri.as_bytes())
        .map(|code| {
            code.render::<svg::Color>()
                .min_dimensions(280, 280)
                .quiet_zone(true)
                .dark_color(svg::Color("#000000"))
                .light_color(svg::Color("#FFFFFF"))
                .build()
        })
        .unwrap_or_default();

    let remaining = pending.expires_at_unix.saturating_sub(now);
    (payload, uri, svg_str, remaining)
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
            anyhow::ensure!(!name.eq_ignore_ascii_case("Transfer-Encoding"), "Unsupported portal transfer encoding");
            if name.eq_ignore_ascii_case("Content-Length") {
                let length = value.trim().parse::<usize>()?;
                anyhow::ensure!(content_length.is_none_or(|prior| prior == length), "Conflicting portal content lengths");
                content_length = Some(length);
            }
        }
    }
    let body_start = request.len();
    let length = content_length.unwrap_or(0);
    anyhow::ensure!(length <= LIMIT - body_start, "Portal request exceeds 16 KiB");
    request.resize(body_start + length, 0);
    reader.read_exact(&mut request[body_start..]).await?;
    Ok(request)
}

async fn handle_http(mut stream: TcpStream, ctx: Arc<PortalCtx>) -> anyhow::Result<()> {
    let buf = read_http_request(&mut stream).await?;
    let req = String::from_utf8_lossy(&buf);
    let mut lines = req.lines();
    let first = lines.next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("GET");
    let raw_path = parts.next().unwrap_or("/");
    let path = raw_path.split('?').next().unwrap_or("/");

    let mut req_csrf = String::new();
    for line in &mut lines {
        if line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            if k.eq_ignore_ascii_case("X-Bastion-CSRF") {
                req_csrf = v.trim().to_string();
            }
        }
    }
    let body_str = req.split_once("\r\n\r\n").map(|(_, body)| body.trim()).unwrap_or("");

    if method == "POST" && req_csrf != ctx.csrf_token {
        send_response(&mut stream, "403 Forbidden", "application/json", r#"{"ok":false,"error":"Invalid CSRF token"}"#).await?;
        return Ok(());
    }

    match (method, path) {
        ("GET", "/") | ("GET", "/index.html") => {
            let html = PORTAL_HTML.replace("__BASTION_CSRF__", &ctx.csrf_token);
            send_response(&mut stream, "200 OK", "text/html; charset=utf-8", &html).await?;
        }
        ("GET", "/api/status") | ("POST", "/api/regen-qr") => {
            match build_status_json(&ctx, method == "POST").await {
                Ok(json) => send_response(&mut stream, "200 OK", "application/json", &json).await?,
                Err(error) => {
                    let body = serde_json::json!({"ok": false, "error": format!("Cannot read or update pairing storage: {error:#}")});
                    send_response(&mut stream, "503 Service Unavailable", "application/json", &body.to_string()).await?;
                }
            }
        }
        ("POST", "/api/install-service") => {
            let resp = match service::install_service(ctx.agent_port, ctx.portal_port) {
                Ok(st) => serde_json::json!({ "ok": true, "service": st }).to_string(),
                Err(e) => serde_json::json!({ "ok": false, "error": e.to_string() }).to_string(),
            };
            send_response(&mut stream, "200 OK", "application/json", &resp).await?;
        }
        ("POST", "/api/uninstall-service") => {
            let resp = match service::uninstall_service() {
                Ok(st) => serde_json::json!({ "ok": true, "service": st }).to_string(),
                Err(e) => serde_json::json!({ "ok": false, "error": e.to_string() }).to_string(),
            };
            send_response(&mut stream, "200 OK", "application/json", &resp).await?;
        }
        ("POST", "/api/revoke") => {
            let v = serde_json::from_str::<serde_json::Value>(body_str).unwrap_or_default();
            let pubkey = v["pubkey_hex"].as_str().unwrap_or("");
            let removed = config::revoke_client(pubkey)?;
            ctx.sessions.revoke(&pubkey.to_ascii_lowercase());
            let resp = serde_json::json!({ "ok": true, "removed": removed }).to_string();
            send_response(&mut stream, "200 OK", "application/json", &resp).await?;
        }
        _ => {
            send_response(&mut stream, "404 Not Found", "text/plain", "Not Found").await?;
        }
    }
    Ok(())
}

async fn build_status_json(ctx: &PortalCtx, force_regen: bool) -> anyhow::Result<String> {
    let snap = telemetry::collect_snapshot().await;
    let (payload, uri, qr_svg, expires_in_secs) =
        build_pair_payload_and_svg(&ctx.identity, ctx.agent_port, &snap, config::pair_token(force_regen, 3600)?);
    let store = config::load_store()?;
    let svc = service::query_service_status();

    Ok(serde_json::json!({
        "ok": true,
        "host_name": snap.host_name,
        "os_name": snap.os_name,
        "os_id": snap.os_id,
        "cpu_summary": payload.cpu_summary,
        "ram_gb": payload.ram_gb,
        "port": ctx.agent_port,
        "lan_ip": snap.lan_ip,
        "tailscale_ip": snap.tailscale_ip,
        "cert_fp": &ctx.identity.cert_sha256[..16.min(ctx.identity.cert_sha256.len())],
        "pair_uri": uri,
        "qr_bytes": uri.len(),
        "qr_svg": qr_svg,
        "expires_in_secs": expires_in_secs,
        "clients": store.clients,
        "shells": snap.shells.iter().map(|s| &s.label).collect::<Vec<_>>(),
        "harnesses": snap.harnesses.iter().map(|h| &h.label).collect::<Vec<_>>(),
        "runtimes": snap.runtimes,
        "gpus": snap.gpus.iter().map(|g| &g.name).collect::<Vec<_>>(),
        "service": svc,
    })
    .to_string())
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
         X-Frame-Options: DENY\r\n\
         Connection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(header.as_bytes()).await?;
    stream.write_all(body.as_bytes()).await?;
    stream.flush().await?;
    Ok(())
}

const PORTAL_HTML: &str = r##"<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <title>Bastion | Pair This Machine</title>
  <style>
    :root {
      --void: #000000;
      --glass: #0B0C0E;
      --glass-2: #121417;
      --hairline: #23262B;
      --active: #78808C;
      --bone: #F2F4F8;
      --steel: #9AA2AE;
      --dim: #666E7A;
      --online: #67C587;
      --warn: #E2B86B;
      --crit: #E06C75;
    }
    * { box-sizing: border-box; margin: 0; padding: 0; }
    body {
      background: var(--void);
      color: var(--bone);
      font-family: "Space Grotesk", -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
      min-height: 100vh;
      display: flex;
      justify-content: center;
      padding: 28px 18px 48px;
    }
    .wrap { width: 100%; max-width: 900px; display: flex; flex-direction: column; gap: 16px; }
    header {
      display: flex; align-items: center; justify-content: space-between;
      border-bottom: 1px solid var(--hairline); padding-bottom: 14px;
    }
    .brand { display: flex; align-items: center; gap: 11px; letter-spacing: 0.14em; font-weight: 700; font-size: 16px; }
    .badge {
      display: inline-flex; align-items: center; gap: 7px;
      padding: 5px 11px; border-radius: 999px; font-size: 12px; font-weight: 600;
      background: var(--glass); border: 1px solid var(--hairline); letter-spacing: 0.06em;
    }
    .dot { width: 8px; height: 8px; border-radius: 50%; background: var(--warn); }
    .dot.ok { background: var(--online); box-shadow: 0 0 8px rgba(103,197,135,.55); }
    .grid { display: grid; grid-template-columns: 330px 1fr; gap: 16px; }
    @media (max-width: 760px) { .grid { grid-template-columns: 1fr; } }
    .card {
      background: var(--glass); border: 1px solid var(--hairline); border-radius: 10px;
      padding: 18px; display: flex; flex-direction: column; gap: 12px;
    }
    .overline { font-size: 11px; letter-spacing: 0.12em; color: var(--dim); text-transform: uppercase; font-weight: 600; }
    h2 { font-size: 20px; font-weight: 600; }
    .qr-box {
      background: #FFFFFF; border-radius: 8px; padding: 14px;
      display: flex; align-items: center; justify-content: center; min-height: 292px;
    }
    .qr-box svg { width: 100%; max-width: 264px; height: auto; display: block; }
    .mono { font-family: "JetBrains Mono", "Cascadia Mono", Consolas, monospace; font-size: 12.5px; color: var(--steel); }
    .row { display: flex; justify-content: space-between; gap: 10px; padding: 5px 0; border-bottom: 1px solid #15181C; font-size: 13px; }
    .row:last-child { border-bottom: none; }
    .row span:first-child { color: var(--dim); }
    .row span:last-child { color: var(--bone); text-align: right; word-break: break-all; }
    .btns { display: flex; flex-wrap: wrap; gap: 8px; }
    button {
      background: var(--glass-2); color: var(--bone); border: 1px solid var(--hairline);
      border-radius: 8px; padding: 9px 14px; font-size: 13px; font-weight: 600;
      cursor: pointer; transition: border-color .15s, background .15s; font-family: inherit;
    }
    button:hover { border-color: var(--active); background: #191C21; }
    button.primary { background: var(--bone); color: #000000; border-color: var(--bone); }
    button.primary:hover { background: #DDE2EA; }
    button.danger { border-color: #5C2228; color: var(--crit); }
    button.danger:hover { border-color: var(--crit); }
    .device {
      display: flex; align-items: center; justify-content: space-between;
      background: var(--glass-2); border: 1px solid var(--hairline); border-radius: 8px;
      padding: 10px 12px; gap: 8px;
    }
    .uri-box {
      background: #050607; border: 1px solid var(--hairline); border-radius: 6px;
      padding: 8px 10px; font-family: "JetBrains Mono", Consolas, monospace;
      font-size: 11px; color: var(--steel); overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
    }
    .toast { font-size: 12px; color: var(--online); min-height: 16px; }
  </style>
</head>
<body>
<div class="wrap">
  <header>
    <div class="brand">
      <svg width="24" height="24" viewBox="0 0 64 64" fill="none" aria-hidden="true">
        <path d="M12 10h10v10h6V10h8v10h6V10h10v28L32 56 12 38V10z" fill="#F2F4F8"/>
        <path d="M22 28l8 6-8 6" stroke="#000" stroke-width="4" stroke-linecap="square"/>
        <rect x="34" y="38" width="10" height="4" fill="#78808C"/>
      </svg>
      <span>BASTION AGENT</span>
    </div>
    <div class="badge" id="statusBadge"><span class="dot" id="statusDot"></span><span id="statusText">STARTING...</span></div>
  </header>

  <div class="grid">
    <section class="card">
      <div class="overline">Scan With Bastion Android</div>
      <div class="qr-box" id="qrBox"><span class="mono" style="color:#333">Loading QR...</span></div>
      <div class="mono" id="ttlText" style="text-align:center">Expires in --</div>
      <div class="uri-box" id="uriBox">bastion://pair?...</div>
      <div class="btns">
        <button class="primary" onclick="copyUri()" style="flex:1">Copy URI</button>
        <button onclick="regenQr()" style="flex:1">New QR</button>
      </div>
      <div class="toast" id="qrToast"></div>
    </section>

    <div style="display:flex;flex-direction:column;gap:16px">
      <section class="card">
        <div class="overline">Detected &amp; Encoded in QR (<span id="qrBytes">--</span> B)</div>
        <h2 id="hostName">--</h2>
        <div>
          <div class="row"><span>OS</span><span class="mono" id="osName">--</span></div>
          <div class="row"><span>CPU / RAM</span><span class="mono" id="cpuRam">--</span></div>
          <div class="row"><span>GPUs</span><span class="mono" id="gpus">--</span></div>
          <div class="row"><span>LAN Endpoint</span><span class="mono" id="lanIp">--</span></div>
          <div class="row"><span>Tailscale IP</span><span class="mono" id="tsIp">--</span></div>
          <div class="row"><span>TLS Fingerprint</span><span class="mono" id="certFp">--</span></div>
          <div class="row"><span>Shells</span><span class="mono" id="shells">--</span></div>
          <div class="row"><span>Local AI &amp; Harnesses</span><span class="mono" id="harnesses">--</span></div>
          <div class="row"><span>Runtimes</span><span class="mono" id="runtimes">--</span></div>
        </div>
      </section>

      <section class="card">
        <div class="overline">Background Service</div>
        <div class="mono" id="svcDesc">Checking service registration...</div>
        <div class="btns">
          <button class="primary" id="btnInstallSvc" onclick="installSvc()">Install &amp; Start on Boot</button>
          <button class="danger" id="btnUninstallSvc" onclick="uninstallSvc()" style="display:none">Disable Auto-Start</button>
        </div>
        <div class="toast" id="svcToast"></div>
      </section>

      <section class="card">
        <div class="overline">Paired Phones (<span id="clientCount">0</span>)</div>
        <div id="clientsList" style="display:flex;flex-direction:column;gap:8px">
          <div class="mono">Open Bastion on Android &rarr; <b>Pair workstation</b> &rarr; <b>Scan QR code</b>.</div>
        </div>
      </section>
    </div>
  </div>
</div>

<script>
const CSRF = "__BASTION_CSRF__";
let lastUri = "";
let lastQrUri = "";

function fmtTime(sec) {
  const m = Math.floor(sec / 60), s = sec % 60;
  return `${m}m ${String(s).padStart(2, '0')}s`;
}

async function api(path, method = "GET", body = null) {
  const opts = { method, headers: { "X-Bastion-CSRF": CSRF } };
  if (body) { opts.headers["Content-Type"] = "application/json"; opts.body = JSON.stringify(body); }
  const r = await fetch(path, opts);
  return await r.json();
}

function render(d) {
  if (!d || !d.ok) {
    lastUri = "";
    lastQrUri = "";
    document.getElementById("qrBox").textContent = "Pairing unavailable";
    document.getElementById("uriBox").textContent = "";
    document.getElementById("ttlText").textContent = d?.error || "Host pairing storage is unavailable.";
    return;
  }
  document.getElementById("hostName").textContent = d.host_name;
  document.getElementById("qrBytes").textContent = d.qr_bytes || "--";
  document.getElementById("osName").textContent = d.os_name;
  document.getElementById("cpuRam").textContent = `${d.cpu_summary || "--"} · ${d.ram_gb || "--"} GiB`;
  document.getElementById("gpus").textContent = (d.gpus || []).join(" · ") || "None detected";
  document.getElementById("lanIp").textContent = d.lan_ip ? `${d.lan_ip}:${d.port}` : "None";
  document.getElementById("tsIp").textContent = d.tailscale_ip ? `${d.tailscale_ip}:${d.port}` : "Not detected";
  document.getElementById("certFp").textContent = d.cert_fp + "...";
  document.getElementById("shells").textContent = (d.shells || []).join(" · ") || "None";
  document.getElementById("harnesses").textContent = (d.harnesses || []).join(" · ") || "None";
  document.getElementById("runtimes").textContent = (d.runtimes || []).join(" · ") || "None";

  lastUri = d.pair_uri || "";
  document.getElementById("uriBox").textContent = lastUri;
  document.getElementById("ttlText").textContent = `One-time token · expires in ${fmtTime(d.expires_in_secs || 0)}`;
  if (lastUri !== lastQrUri && d.qr_svg) {
    document.getElementById("qrBox").innerHTML = d.qr_svg;
    lastQrUri = lastUri;
  }

  const clients = d.clients || [];
  document.getElementById("clientCount").textContent = clients.length;
  const dot = document.getElementById("statusDot");
  const stxt = document.getElementById("statusText");
  if (clients.length > 0) {
    dot.classList.add("ok");
    stxt.textContent = `PAIRED · ${clients[clients.length - 1].device_name.toUpperCase()}`;
  } else {
    dot.classList.remove("ok");
    stxt.textContent = "WAITING FOR SCAN";
  }

  const listEl = document.getElementById("clientsList");
  if (clients.length === 0) {
    listEl.innerHTML = `<div class="mono">Open Bastion on Android &rarr; <b>Pair workstation</b> &rarr; <b>Scan QR code</b>.</div>`;
  } else {
    listEl.innerHTML = clients.map(c => `
      <div class="device">
        <div>
          <div style="font-weight:600;font-size:14px">${escapeHtml(c.device_name)}</div>
          <div class="mono">Ed25519 ${escapeHtml(c.pubkey_hex.slice(0, 14))}…</div>
        </div>
        <button class="danger" onclick="revoke('${escapeHtml(c.pubkey_hex)}')">Revoke</button>
      </div>
    `).join("");
  }

  const svc = d.service || {};
  const desc = document.getElementById("svcDesc");
  const btnInst = document.getElementById("btnInstallSvc");
  const btnUn = document.getElementById("btnUninstallSvc");
  if (svc.auto_start) {
    desc.textContent = `Auto-start active · ${svc.binary_path}`;
    btnInst.textContent = "Reinstall Service";
    btnInst.classList.remove("primary");
    btnUn.style.display = "inline-block";
  } else {
    desc.textContent = `Running in portable mode. Click below to install & auto-start on every login.`;
    btnInst.textContent = "Install & Start on Boot";
    btnInst.classList.add("primary");
    btnUn.style.display = "none";
  }
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, m => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m]));
}

async function copyUri() {
  if (!lastUri) return;
  try {
    await navigator.clipboard.writeText(lastUri);
    document.getElementById("qrToast").textContent = "Pairing URI copied to clipboard.";
    setTimeout(() => document.getElementById("qrToast").textContent = "", 2400);
  } catch {}
}

async function regenQr() {
  const d = await api("/api/regen-qr", "POST");
  render(d);
  if (!d.ok) return;
  document.getElementById("qrToast").textContent = "Fresh 60-minute QR code generated.";
  setTimeout(() => document.getElementById("qrToast").textContent = "", 2400);
}

async function installSvc() {
  document.getElementById("svcToast").textContent = "Installing background service...";
  const r = await api("/api/install-service", "POST");
  document.getElementById("svcToast").textContent = r.ok
    ? "Background service installed! Bastion Agent will start automatically on login."
    : ("Error: " + (r.error || "install failed"));
  poll();
}

async function uninstallSvc() {
  const r = await api("/api/uninstall-service", "POST");
  document.getElementById("svcToast").textContent = r.ok ? "Auto-start disabled." : ("Error: " + r.error);
  poll();
}

async function revoke(pk) {
  await api("/api/revoke", "POST", { pubkey_hex: pk });
  poll();
}

async function poll() {
  try { render(await api("/api/status")); } catch {}
}
poll();
setInterval(poll, 1800);
</script>
</body>
</html>
"##;

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn reads_a_segmented_post_without_waiting_for_the_browser_to_close() {
        let body = r#"{"pubkey_hex":"fixture"}"#;
        let request = format!(
            "POST /api/revoke HTTP/1.1\r\nHost: localhost\r\nContent-Length: {}\r\n\r\n{body}",
            body.len()
        );
        let (mut browser, server) = tokio::io::duplex(7);
        let (written, received) = tokio::time::timeout(std::time::Duration::from_secs(2), async {
            tokio::join!(browser.write_all(request.as_bytes()), read_http_request(server))
        })
        .await
        .expect("a complete request must not require EOF");
        written.unwrap();
        assert_eq!(received.unwrap(), request.as_bytes());
    }
}
