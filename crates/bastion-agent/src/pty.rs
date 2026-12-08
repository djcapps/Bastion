use crate::telemetry::detect_shells;
use anyhow::{anyhow, Result};
use base64::Engine;
use bastion_proto::ServerMsg;
use portable_pty::{native_pty_system, CommandBuilder, MasterPty, PtySize};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::sync::{Arc, Mutex};
use tokio::sync::mpsc;

pub struct PtyHandle {
    master: Box<dyn MasterPty + Send>,
    writer: Box<dyn Write + Send>,
}

pub struct PtyManager {
    sessions: Arc<Mutex<HashMap<String, PtyHandle>>>,
}

impl Default for PtyManager {
    fn default() -> Self {
        Self {
            sessions: Arc::new(Mutex::new(HashMap::new())),
        }
    }
}

impl PtyManager {
    pub fn open_shell(
        &self,
        session_id: String,
        shell_id: String,
        cwd: Option<String>,
        command: Option<String>,
        cols: u16,
        rows: u16,
        out_tx: mpsc::UnboundedSender<ServerMsg>,
    ) -> Result<(String, String)> {
        let pty_system = native_pty_system();
        let pair = pty_system.openpty(PtySize {
            rows: rows.max(6),
            cols: cols.max(20),
            pixel_width: 0,
            pixel_height: 0,
        })?;

        let shells = detect_shells();
        let resolved_cwd = cwd
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| {
                dirs::home_dir()
                    .map(|p| p.to_string_lossy().into_owned())
                    .unwrap_or_else(|| ".".into())
            });

        let (mut cmd, shell_label) = if let Some(custom_cmd) = command.filter(|s| !s.is_empty()) {
            // Launch a detected CLI harness (codex, claude, opencode, hermes, etc.) inside an interactive host shell
            #[cfg(windows)]
            {
                let mut cb = CommandBuilder::new("powershell.exe");
                cb.args(["-NoLogo", "-NoExit", "-Command", &custom_cmd]);
                (cb, custom_cmd)
            }
            #[cfg(not(windows))]
            {
                let sh = std::env::var("SHELL").unwrap_or_else(|_| "/bin/bash".into());
                let mut cb = CommandBuilder::new(sh);
                cb.args(["-ilc", &custom_cmd]);
                (cb, custom_cmd)
            }
        } else if let Some(s) = shells.iter().find(|s| s.id.eq_ignore_ascii_case(&shell_id)) {
            let mut cb = CommandBuilder::new(&s.path);
            if s.id == "powershell" || s.id == "pwsh" {
                cb.arg("-NoLogo");
            }
            (cb, s.label.clone())
        } else if let Some(first) = shells.first() {
            let mut cb = CommandBuilder::new(&first.path);
            if first.id == "powershell" || first.id == "pwsh" {
                cb.arg("-NoLogo");
            }
            (cb, first.label.clone())
        } else {
            return Err(anyhow!("No available shell found on host"));
        };

        cmd.cwd(&resolved_cwd);
        cmd.env("TERM", "xterm-256color");
        cmd.env("COLORTERM", "truecolor");
        cmd.env("BASTION_SESSION", "1");

        let mut child = pair.slave.spawn_command(cmd)?;
        drop(pair.slave);

        let mut reader = pair.master.try_clone_reader()?;
        let writer = pair.master.take_writer()?;

        self.sessions.lock().unwrap().insert(
            session_id.clone(),
            PtyHandle {
                master: pair.master,
                writer,
            },
        );

        let sessions_ref = self.sessions.clone();
        let sid = session_id.clone();
        std::thread::spawn(move || {
            let mut buf = [0u8; 8192];
            loop {
                match reader.read(&mut buf) {
                    Ok(0) => break,
                    Ok(n) => {
                        let data_b64 = base64::engine::general_purpose::STANDARD.encode(&buf[..n]);
                        if out_tx
                            .send(ServerMsg::PtyOutput {
                                session_id: sid.clone(),
                                data_b64,
                            })
                            .is_err()
                        {
                            break;
                        }
                    }
                    Err(_) => break,
                }
            }
            let exit_code = child.wait().ok().map(|st| st.exit_code() as i32);
            sessions_ref.lock().unwrap().remove(&sid);
            let _ = out_tx.send(ServerMsg::ShellClosed {
                session_id: sid,
                exit_code,
            });
        });

        Ok((shell_label, resolved_cwd))
    }

    pub fn write_input(&self, session_id: &str, data: &[u8]) -> Result<()> {
        let mut map = self.sessions.lock().unwrap();
        let Some(handle) = map.get_mut(session_id) else {
            return Err(anyhow!("Unknown PTY session {}", session_id));
        };
        handle.writer.write_all(data)?;
        handle.writer.flush()?;
        Ok(())
    }

    pub fn resize(&self, session_id: &str, cols: u16, rows: u16) -> Result<()> {
        let map = self.sessions.lock().unwrap();
        let Some(handle) = map.get(session_id) else {
            return Ok(());
        };
        handle.master.resize(PtySize {
            rows: rows.max(6),
            cols: cols.max(20),
            pixel_width: 0,
            pixel_height: 0,
        })?;
        Ok(())
    }

    pub fn close(&self, session_id: &str) {
        self.sessions.lock().unwrap().remove(session_id);
    }
}
