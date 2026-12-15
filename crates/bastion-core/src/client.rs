use anyhow::{anyhow, bail, Result};
use base64::Engine;
use bastion_proto::{ClientMsg, CompletionItem, HostSnapshot, ServerMsg};
use ed25519_dalek::{Signer, SigningKey};
use futures_util::{SinkExt, StreamExt};
use rand::rngs::OsRng;
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, DigitallySignedStruct, SignatureScheme};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::sync::Arc;
use tokio::sync::{mpsc, oneshot, Mutex};
use tokio::time::{timeout, Duration};
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::{connect_async_tls_with_config, Connector};

/// Generate a fresh Ed25519 client identity keypair, returning `(secret_hex, pubkey_hex)`.
pub fn generate_ed25519_keypair() -> (String, String) {
    let signing = SigningKey::generate(&mut OsRng);
    let secret_hex = hex::encode(signing.to_bytes());
    let pub_hex = hex::encode(signing.verifying_key().to_bytes());
    (secret_hex, pub_hex)
}

pub fn sign_nonce_hex(secret_hex: &str, nonce_hex: &str) -> Result<String> {
    let sk_bytes = hex::decode(secret_hex)?;
    let arr: [u8; 32] = sk_bytes
        .try_into()
        .map_err(|_| anyhow!("Ed25519 secret key must be 32 bytes"))?;
    let signing = SigningKey::from_bytes(&arr);
    let nonce = hex::decode(nonce_hex)?;
    let sig = signing.sign(&nonce);
    Ok(hex::encode(sig.to_bytes()))
}

pub fn pubkey_from_secret_hex(secret_hex: &str) -> Result<String> {
    let sk_bytes = hex::decode(secret_hex)?;
    let arr: [u8; 32] = sk_bytes
        .try_into()
        .map_err(|_| anyhow!("Ed25519 secret key must be 32 bytes"))?;
    let signing = SigningKey::from_bytes(&arr);
    Ok(hex::encode(signing.verifying_key().to_bytes()))
}

/// Pin TLS certificate to the exact SHA-256 fingerprint encoded in the agent's QR code.
#[derive(Debug)]
struct PinnedFingerprintVerifier {
    expected_sha256: String,
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl ServerCertVerifier for PinnedFingerprintVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> std::result::Result<ServerCertVerified, rustls::Error> {
        let mut hasher = Sha256::new();
        hasher.update(end_entity.as_ref());
        let actual = hex::encode(hasher.finalize());
        if actual.eq_ignore_ascii_case(&self.expected_sha256) {
            Ok(ServerCertVerified::assertion())
        } else {
            Err(rustls::Error::General("Pinned TLS fingerprint mismatch".into()))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

/// Connection configuration for a paired `bastion-agent` host.
#[derive(Debug, Clone)]
pub struct AgentConnectSpec {
    pub endpoints: Vec<String>, // Ordered candidate IPs/hosts, e.g. [tailscale_ip, lan_ip]
    pub port: u16,
    pub cert_sha256: String,
    pub client_secret_hex: String,
    pub device_name: String,
    /// Present only on first-time QR pairing; `None` on normal authenticated reconnects.
    pub pair_token: Option<String>,
}

/// Events emitted asynchronously from an active `bastion-agent` connection to the UI layer.
#[derive(Debug, Clone)]
pub enum AgentEvent {
    Snapshot(Box<HostSnapshot>),
    ShellOpened {
        session_id: String,
        shell_label: String,
        cwd: String,
        retention_hours: Option<u16>,
    },
    PtyOutput {
        session_id: String,
        bytes: Vec<u8>,
        offset: Option<u64>,
        replay: bool,
    },
    ShellUnavailable { session_id: String, message: String },
    ShellClosed {
        session_id: String,
        exit_code: Option<i32>,
    },
    HttpPromptChunk {
        request_id: String,
        delta: String,
        done: bool,
        error: Option<String>,
    },
    Disconnected(String),
}

type Completions = Arc<Mutex<HashMap<String, oneshot::Sender<(usize, Vec<CompletionItem>)>>>>;

// Healthy agents publish every four seconds. Probe only after a missed
// update, so a handoff that silently drops TCP does not look live for 40s.
async fn next_frame<S: futures_util::Stream + Unpin>(
    stream: &mut S,
    sender: &mpsc::WeakUnboundedSender<ClientMsg>,
    idle: Duration,
    grace: Duration,
) -> Result<Option<S::Item>, &'static str> {
    if let Ok(frame) = timeout(idle, stream.next()).await {
        return Ok(frame);
    }
    // A weak sender lets dropping the last connection close the writer.
    sender
        .upgrade()
        .ok_or("Connection closed")?
        .send(ClientMsg::Ping { ts_ms: 0 })
        .map_err(|_| "Connection closed")?;
    timeout(grace, stream.next()).await.map_err(|_| "Agent stopped responding")
}

pub struct AgentConnection {
    tx: mpsc::UnboundedSender<ClientMsg>,
    pending_completions: Completions,
    pub session_epoch: Option<String>,
    pub active_endpoint: String,
    pub initial_snapshot: HostSnapshot,
}

impl AgentConnection {
    /// Connect to the first reachable endpoint (automatic LAN <-> Tailscale failover),
    /// verify the pinned TLS fingerprint, and complete Ed25519 pairing or authentication.
    pub async fn connect(
        spec: AgentConnectSpec,
        event_tx: mpsc::UnboundedSender<AgentEvent>,
    ) -> Result<Self> {
        let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
        let verifier = Arc::new(PinnedFingerprintVerifier {
            expected_sha256: spec.cert_sha256.clone(),
            provider: provider.clone(),
        });
        let tls_cfg = ClientConfig::builder_with_provider(provider)
            .with_safe_default_protocol_versions()?
            .dangerous()
            .with_custom_certificate_verifier(verifier)
            .with_no_client_auth();
        let connector = Connector::Rustls(Arc::new(tls_cfg));

        // Prefer known addresses. Resolve the agent's local name only if those
        // haven't already completed a pinned TLS handshake.
        let mut set = tokio::task::JoinSet::new();
        for ep in spec.endpoints.iter().take(4) {
            let trimmed = ep.trim().to_string();
            if trimmed.is_empty() {
                continue;
            }
            let conn_clone = connector.clone();
            let port = spec.port;
            set.spawn(async move {
                if trimmed.ends_with(".local") {
                    tokio::time::sleep(Duration::from_millis(320)).await;
                }
                let authority = if trimmed.parse::<std::net::Ipv6Addr>().is_ok() {
                    format!("[{trimmed}]")
                } else {
                    trimmed.clone()
                };
                let url = format!("wss://{authority}:{port}/ws");
                match timeout(
                    Duration::from_secs(5),
                    connect_async_tls_with_config(&url, None, true, Some(conn_clone)),
                )
                .await
                {
                    Ok(Ok((ws, _))) => Ok((trimmed, ws)),
                    Ok(Err(e)) => Err(anyhow!("{} failed: {}", trimmed, e)),
                    Err(_) => Err(anyhow!("{} timed out", trimmed)),
                }
            });
        }

        let mut unavailable = None;
        let mut connected = None;
        let mut pin_mismatch = false;
        while let Some(res) = set.join_next().await {
            match res {
                Ok(Ok(pair)) => {
                    connected = Some(pair);
                    set.abort_all();
                    break;
                }
                Ok(Err(e)) => {
                    if e.to_string().contains("Pinned TLS fingerprint mismatch") {
                        pin_mismatch = true;
                    } else {
                        unavailable = Some(e);
                    }
                }
                Err(e) => unavailable = Some(anyhow!("connect task failed: {}", e)),
            }
        }

        let Some((active_endpoint, mut ws)) = connected else {
            // A stale DHCP address can belong to a different computer. Never
            // authenticate it, but give an offline VPN or local name time to return.
            return Err(match (pin_mismatch, unavailable) {
                (true, Some(_)) => anyhow!("Mismatched endpoint blocked. Other addresses unavailable"),
                (true, None) => anyhow!("Pinned TLS fingerprint mismatch"),
                (_, Some(e)) => e,
                (_, None) => anyhow!("No endpoints provided"),
            });
        };

        // 1. Read AuthChallenge
        let challenge_raw = timeout(Duration::from_secs(5), ws.next())
            .await?
            .ok_or_else(|| anyhow!("Agent closed before auth challenge"))??;
        let challenge: ServerMsg = serde_json::from_str(challenge_raw.to_text()?)?;
        let nonce_hex = match challenge {
            ServerMsg::AuthChallenge { nonce_hex, .. } => nonce_hex,
            _ => bail!("Missing authentication challenge"),
        };

        // 2. Sign nonce with Ed25519 key & send PairRequest or AuthResponse
        let pubkey_hex = pubkey_from_secret_hex(&spec.client_secret_hex)?;
        let signature_hex = sign_nonce_hex(&spec.client_secret_hex, &nonce_hex)?;
        let auth_msg = if let Some(tok) = spec.pair_token {
            ClientMsg::PairRequest {
                device_name: spec.device_name,
                client_pubkey_hex: pubkey_hex,
                pair_token: tok,
                signature_hex,
            }
        } else {
            ClientMsg::AuthResponse {
                client_pubkey_hex: pubkey_hex,
                signature_hex,
            }
        };
        ws.send(Message::Text(serde_json::to_string(&auth_msg)?.into()))
            .await?;

        // 3. Await AuthOk
        let reply_raw = timeout(Duration::from_secs(6), ws.next())
            .await?
            .ok_or_else(|| anyhow!("Agent closed during auth"))??;
        let reply: ServerMsg = serde_json::from_str(reply_raw.to_text()?)?;
        let (initial_snapshot, session_epoch) = match reply {
            ServerMsg::AuthOk { snapshot, session_epoch, .. } => (snapshot, session_epoch),
            ServerMsg::AuthError { message } => bail!("Authentication rejected: {}", message),
            _ => bail!("Unexpected authentication response"),
        };

        // 4. Spawn duplex pump
        let (mut sink, mut stream) = ws.split();
        let (tx, mut rx) = mpsc::unbounded_channel::<ClientMsg>();
        let pending_completions = Completions::default();
        let comp_rx = pending_completions.clone();

        let probe = tx.downgrade();
        tokio::spawn(async move {
            // Own both halves together. If either fails, discard its sibling
            // and any queued input before the UI starts a new connection.
            let writer = async move {
                while let Some(msg) = rx.recv().await {
                    let Ok(txt) = serde_json::to_string(&msg) else { continue };
                    let send = sink.send(Message::Text(txt.into()));
                    if !matches!(timeout(Duration::from_secs(9), send).await, Ok(Ok(()))) {
                        return;
                    }
                }
                let _ = sink.close().await;
            };
            tokio::pin!(writer);
            let reason = loop {
                let incoming = tokio::select! {
                    _ = &mut writer => break "Connection closed".into(),
                    frame = next_frame(&mut stream, &probe, Duration::from_secs(6), Duration::from_secs(3)) => {
                        match frame {
                            Ok(frame) => frame,
                            Err(reason) => break reason.into(),
                        }
                    }
                };
                match incoming {
                    Some(Ok(Message::Text(txt))) => {
                        if let Ok(msg) = serde_json::from_str::<ServerMsg>(&txt) {
                            match msg {
                                ServerMsg::Snapshot { snapshot } => {
                                    let _ = event_tx.send(AgentEvent::Snapshot(Box::new(snapshot)));
                                }
                                ServerMsg::ShellOpened {
                                    session_id,
                                    shell_label,
                                    cwd,
                                    retention_hours,
                                } => {
                                    let _ = event_tx.send(AgentEvent::ShellOpened {
                                        session_id,
                                        shell_label,
                                        cwd,
                                        retention_hours,
                                    });
                                }
                                ServerMsg::PtyOutput {
                                    session_id,
                                    data_b64, offset, replay,
                                } => {
                                    if let Ok(bytes) =
                                        base64::engine::general_purpose::STANDARD.decode(&data_b64)
                                    {
                                        let _ = event_tx
                                            .send(AgentEvent::PtyOutput { session_id, bytes, offset, replay });
                                    }
                                }
                                ServerMsg::ShellUnavailable { session_id, message } => {
                                    let _ = event_tx.send(AgentEvent::ShellUnavailable { session_id, message });
                                }
                                ServerMsg::AuthError { message } => break message,
                                ServerMsg::ShellClosed {
                                    session_id,
                                    exit_code,
                                } => {
                                    let _ = event_tx.send(AgentEvent::ShellClosed {
                                        session_id,
                                        exit_code,
                                    });
                                }
                                ServerMsg::CompleteResponse {
                                    request_id,
                                    replace_start,
                                    items,
                                } => {
                                    if let Some(waiter) = comp_rx.lock().await.remove(&request_id) {
                                        let _ = waiter.send((replace_start, items));
                                    }
                                }
                                ServerMsg::HttpPromptChunk {
                                    request_id,
                                    delta,
                                    done,
                                    error,
                                } => {
                                    let _ = event_tx.send(AgentEvent::HttpPromptChunk {
                                        request_id,
                                        delta,
                                        done,
                                        error,
                                    });
                                }
                                _ => {}
                            }
                        }
                    }
                    Some(Ok(Message::Close(_))) | None => break "Connection closed".to_string(),
                    Some(Err(e)) => break format!("Transport error: {}", e),
                    _ => {}
                }
            };
            let _ = event_tx.send(AgentEvent::Disconnected(reason));
        });

        Ok(Self {
            tx,
            pending_completions,
            active_endpoint,
            initial_snapshot,
            session_epoch,
        })
    }

    pub fn open_shell(
        &self,
        session_id: String,
        shell_id: String,
        cwd: Option<String>,
        command: Option<String>,
        grid: (u16, u16),
        retention_hours: Option<u16>,
    ) -> Result<()> {
        let (cols, rows) = grid;
        self.tx.send(ClientMsg::OpenShell {
            retention_hours,
            resumable: self.session_epoch.is_some(),
            session_id,
            shell_id,
            cwd,
            command,
            cols,
            rows,
        })?;
        Ok(())
    }

    pub fn attach_shell(&self, session_id: String, after: u64, retention_hours: Option<u16>) -> Result<()> {
        self.tx.send(ClientMsg::AttachShell { session_id, after, retention_hours })?;
        Ok(())
    }

    pub fn send_pty_input(&self, session_id: String, data: &[u8]) -> Result<()> {
        let data_b64 = base64::engine::general_purpose::STANDARD.encode(data);
        self.tx.send(ClientMsg::PtyInput {
            session_id,
            data_b64,
        })?;
        Ok(())
    }

    pub fn resize_pty(&self, session_id: String, cols: u16, rows: u16) -> Result<()> {
        self.tx.send(ClientMsg::PtyResize {
            session_id,
            cols,
            rows,
        })?;
        Ok(())
    }

    pub fn close_shell(&self, session_id: String) -> Result<()> {
        self.tx.send(ClientMsg::CloseShell { session_id })?;
        Ok(())
    }

    pub fn request_snapshot(&self) -> Result<()> {
        self.tx.send(ClientMsg::RequestSnapshot)?;
        Ok(())
    }

    pub fn send_http_prompt(
        &self,
        request_id: String,
        harness_id: String,
        model: String,
        prompt: String,
    ) -> Result<()> {
        self.tx.send(ClientMsg::HttpPromptRequest {
            request_id,
            harness_id,
            model,
            prompt,
        })?;
        Ok(())
    }

    pub async fn request_complete(
        &self,
        shell_id: String,
        line: String,
        cursor: usize,
        cwd: Option<String>,
    ) -> Result<(usize, Vec<CompletionItem>)> {
        let request_id = uuid::Uuid::new_v4().to_string();
        let (tx, rx) = oneshot::channel();
        self.pending_completions
            .lock()
            .await
            .insert(request_id.clone(), tx);
        self.tx.send(ClientMsg::CompleteRequest {
            request_id: request_id.clone(),
            shell_id,
            line,
            cursor,
            cwd,
        })?;
        match timeout(Duration::from_millis(1200), rx).await {
            Ok(Ok(res)) => Ok(res),
            _ => {
                self.pending_completions.lock().await.remove(&request_id);
                Ok((cursor, Vec::new()))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn traffic_and_clean_close_do_not_probe() {
        let (tx, mut sent) = mpsc::unbounded_channel();
        let mut frames = futures_util::stream::iter([1, 2]);
        for expected in [Some(1), Some(2), None] {
            let result = next_frame(&mut frames, &tx.downgrade(), Duration::ZERO, Duration::ZERO).await;
            assert_eq!(result, Ok(expected));
        }
        assert!(sent.try_recv().is_err());
    }

    #[tokio::test]
    async fn quiet_connections_get_one_chance_to_recover() {
        let (tx, mut sent) = mpsc::unbounded_channel();
        let probe = tx.downgrade();
        let mut responsive = futures_util::stream::poll_fn(|cx| sent.poll_recv(cx));
        let reply = next_frame(&mut responsive, &probe, Duration::ZERO, Duration::from_secs(1)).await;
        assert!(matches!(reply, Ok(Some(ClientMsg::Ping { .. }))));

        let mut silent = futures_util::stream::pending::<u8>();
        assert_eq!(
            next_frame(&mut silent, &probe, Duration::ZERO, Duration::ZERO).await,
            Err("Agent stopped responding")
        );
        assert!(matches!(sent.try_recv(), Ok(ClientMsg::Ping { .. })));
        assert!(sent.try_recv().is_err());
        drop(tx);
        assert_eq!(
            next_frame(&mut silent, &probe, Duration::ZERO, Duration::ZERO).await,
            Err("Connection closed")
        );
    }
}
