use anyhow::{anyhow, bail, Result};
use russh::client::{self, Config, Handle, Handler};
use russh::ChannelMsg;
use russh_keys::{decode_secret_key, PublicKey};
use std::sync::Arc;
use tokio::sync::mpsc;

struct BastionSshHandler {
    expected_host_key: Option<String>,
}

#[async_trait::async_trait]
impl Handler for BastionSshHandler {
    type Error = russh::Error;

    async fn check_server_key(
        &mut self,
        server_public_key: &PublicKey,
    ) -> std::result::Result<bool, Self::Error> {
        if let Some(ref expected) = self.expected_host_key {
            let fp = server_public_key.fingerprint(russh_keys::HashAlg::Sha256).to_string();
            return Ok(fp.eq_ignore_ascii_case(expected));
        }
        // TOFU accepted on explicit user add when no pinned key provided yet
        Ok(true)
    }
}

pub enum SshAuth {
    Password(String),
    PrivateKeyPem { pem: String, passphrase: Option<String> },
}

pub struct SshConnectSpec {
    pub host: String,
    pub port: u16,
    pub username: String,
    pub auth: SshAuth,
    pub expected_host_key: Option<String>,
    pub cols: u32,
    pub rows: u32,
}

#[derive(Debug)]
pub enum SshControl {
    Input(Vec<u8>),
    Resize(u32, u32),
    Close,
}

pub struct SshSession {
    tx: mpsc::UnboundedSender<SshControl>,
}

impl SshSession {
    pub async fn connect(
        spec: SshConnectSpec,
        out_tx: mpsc::UnboundedSender<Vec<u8>>,
        closed_tx: mpsc::UnboundedSender<String>,
    ) -> Result<Self> {
        let cfg = Arc::new(Config {
            inactivity_timeout: Some(std::time::Duration::from_secs(3600)),
            keepalive_interval: Some(std::time::Duration::from_secs(20)),
            ..Default::default()
        });
        let handler = BastionSshHandler {
            expected_host_key: spec.expected_host_key,
        };
        let mut handle: Handle<BastionSshHandler> =
            client::connect(cfg, (spec.host.as_str(), spec.port), handler)
                .await
                .map_err(|e| anyhow!("SSH connect failed: {}", e))?;

        let auth_ok = match spec.auth {
            SshAuth::Password(pw) => handle
                .authenticate_password(&spec.username, pw)
                .await
                .map_err(|e| anyhow!("SSH password auth failed: {}", e))?,
            SshAuth::PrivateKeyPem { pem, passphrase } => {
                let key = decode_secret_key(&pem, passphrase.as_deref())
                    .map_err(|e| anyhow!("Invalid SSH private key: {}", e))?;
                handle
                    .authenticate_publickey(
                        &spec.username,
                        russh_keys::key::PrivateKeyWithHashAlg::new(Arc::new(key), None)?,
                    )
                    .await
                    .map_err(|e| anyhow!("SSH key auth failed: {}", e))?
            }
        };

        if !auth_ok {
            bail!("SSH authentication rejected for {}@{}", spec.username, spec.host);
        }

        let mut channel = handle
            .channel_open_session()
            .await
            .map_err(|e| anyhow!("SSH session channel failed: {}", e))?;
        channel
            .request_pty(false, "xterm-256color", spec.cols, spec.rows, 0, 0, &[])
            .await
            .map_err(|e| anyhow!("SSH PTY request failed: {}", e))?;
        channel
            .request_shell(false)
            .await
            .map_err(|e| anyhow!("SSH shell request failed: {}", e))?;

        let (tx, mut rx) = mpsc::unbounded_channel::<SshControl>();

        tokio::spawn(async move {
            let reason = loop {
                tokio::select! {
                    Some(ctrl) = rx.recv() => {
                        match ctrl {
                            SshControl::Input(bytes) => {
                                if channel.data(bytes.as_slice()).await.is_err() {
                                    break "SSH write closed".to_string();
                                }
                            }
                            SshControl::Resize(c, r) => {
                                let _ = channel.window_change(c, r, 0, 0).await;
                            }
                            SshControl::Close => {
                                let _ = channel.eof().await;
                                break "Closed by user".to_string();
                            }
                        }
                    }
                    msg = channel.wait() => {
                        match msg {
                            Some(ChannelMsg::Data { data }) => {
                                let _ = out_tx.send(data.to_vec());
                            }
                            Some(ChannelMsg::ExtendedData { data, .. }) => {
                                let _ = out_tx.send(data.to_vec());
                            }
                            Some(ChannelMsg::ExitStatus { exit_status }) => {
                                break format!("Exited ({})", exit_status);
                            }
                            Some(ChannelMsg::Eof) | Some(ChannelMsg::Close) | None => {
                                break "SSH session ended".to_string();
                            }
                            _ => {}
                        }
                    }
                }
            };
            let _ = handle.disconnect(russh::Disconnect::ByApplication, "", "en").await;
            let _ = closed_tx.send(reason);
        });

        Ok(Self { tx })
    }

    pub fn send_input(&self, data: Vec<u8>) -> Result<()> {
        self.tx.send(SshControl::Input(data))?;
        Ok(())
    }

    pub fn resize(&self, cols: u32, rows: u32) -> Result<()> {
        self.tx.send(SshControl::Resize(cols, rows))?;
        Ok(())
    }

    pub fn close(&self) {
        let _ = self.tx.send(SshControl::Close);
    }
}
