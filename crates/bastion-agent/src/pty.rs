use crate::telemetry::detect_shells;
use anyhow::{anyhow, Result};
use base64::Engine;
use bastion_proto::ServerMsg;
use portable_pty::{native_pty_system, CommandBuilder, MasterPty, PtySize};
use std::collections::{HashMap, VecDeque};
use std::io::{Read, Write};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::{broadcast, mpsc, watch};

// Both the wire backlog and detached history have finite budgets. A slow
// transport must reconnect from its last consumed byte, just like a dropped one.
const HISTORY: usize = 128 * 1024;
const IDLE_LIMIT: Duration = Duration::from_secs(60 * 60);

#[derive(Clone)]
pub struct Transport {
    pub id: u64,
    pub owner: String,
    tx: mpsc::Sender<ServerMsg>,
    stop: watch::Sender<bool>,
}

impl Transport {
    pub fn new(owner: String, tx: mpsc::Sender<ServerMsg>, stop: watch::Sender<bool>) -> Self {
        Self {
            id: rand::random(),
            owner,
            tx,
            stop,
        }
    }

    pub fn send(&self, message: ServerMsg) -> Result<()> {
        if self.tx.try_send(message).is_err() {
            self.stop.send_replace(true);
            return Err(anyhow!("Transport queue full or closed"));
        }
        Ok(())
    }
}

struct PtyHandle {
    #[cfg(windows)]
    _job: std::os::windows::io::OwnedHandle,
    master: Box<dyn MasterPty + Send>,
    writer: Arc<Mutex<Box<dyn Write + Send>>>,
    killer: Box<dyn portable_pty::ChildKiller + Send + Sync>,
}

// ConPTY alone leaves cmd.exe running if the agent is forcibly stopped. The
// kernel closes this non-inheritable handle on process death, including crashes.
#[cfg(windows)]
fn own_process_tree(child: &dyn portable_pty::Child) -> Result<std::os::windows::io::OwnedHandle> {
    use std::os::windows::io::{AsRawHandle, FromRawHandle, OwnedHandle};
    use windows_sys::Win32::System::JobObjects::*;

    let proc = child
        .as_raw_handle()
        .ok_or_else(|| anyhow!("Missing ConPTY child handle"))?;
    // SAFETY: the job is unnamed and has default security. OwnedHandle takes
    // exclusive ownership of the newly returned handle before any fallible work.
    let raw = unsafe { CreateJobObjectW(std::ptr::null(), std::ptr::null()) };
    if raw.is_null() {
        return Err(std::io::Error::last_os_error().into());
    }
    let job = unsafe { OwnedHandle::from_raw_handle(raw) };
    let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
    limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
    // SAFETY: the buffer is a complete JobObjectExtendedLimitInformation POD,
    // and both handles are valid for the duration of these calls.
    let configured = unsafe {
        SetInformationJobObject(
            job.as_raw_handle(),
            JobObjectExtendedLimitInformation,
            (&limits as *const JOBOBJECT_EXTENDED_LIMIT_INFORMATION).cast(),
            std::mem::size_of_val(&limits) as u32,
        ) != 0
            && AssignProcessToJobObject(job.as_raw_handle(), proc) != 0
    };
    if !configured {
        return Err(std::io::Error::last_os_error().into());
    }
    Ok(job)
}

struct Session {
    io: Option<PtyHandle>,
    label: String,
    cwd: String,
    history: VecDeque<u8>,
    end: u64,
    attached: Option<Transport>,
    resumable: bool,
    idle_since: Instant,
    exit: Option<Option<i32>>,
}

impl Session {
    fn record(&mut self, bytes: &[u8]) -> u64 {
        let offset = self.end;
        self.end += bytes.len() as u64;
        self.history.extend(bytes);
        let discard = self.history.len().saturating_sub(HISTORY);
        self.history.drain(..discard);
        offset
    }

    fn stop(&mut self) {
        if let Some(io) = self.io.as_mut() {
            let _ = io.killer.kill();
        }
    }

    fn send(&self, msg: ServerMsg) {
        if let Some(t) = &self.attached {
            let _ = t.send(msg);
        }
    }
}

type SessionMap = HashMap<(String, String), Arc<Mutex<Session>>>;

pub struct PtyManager {
    sessions: Mutex<SessionMap>,
    pub epoch: String,
    pub revoked: broadcast::Sender<String>,
}

impl Default for PtyManager {
    fn default() -> Self {
        Self {
            sessions: Mutex::new(HashMap::new()),
            epoch: hex::encode(rand::random::<[u8; 16]>()),
            revoked: broadcast::channel(64).0,
        }
    }
}

impl PtyManager {
    pub fn open_shell(
        &self,
        transport: &Transport,
        session_id: String,
        resumable: bool,
        shell_id: String,
        cwd: Option<String>,
        command: Option<String>,
        cols: u16,
        rows: u16,
    ) -> Result<()> {
        if session_id.is_empty() || session_id.len() > 128 {
            return Err(anyhow!("Invalid session identifier"));
        }
        let key = (transport.owner.clone(), session_id.clone());
        let mut sessions = self.sessions.lock().unwrap();
        if sessions.contains_key(&key) {
            return Err(anyhow!("Session already exists"));
        }
        if sessions.len() >= 128
            || sessions.keys().filter(|(owner, _)| owner == &key.0).count() >= 16
        {
            return Err(anyhow!("Session limit reached. Close a tab to make room."));
        }
        let pty_system = native_pty_system();
        let pair = pty_system.openpty(PtySize {
            rows: rows.max(6),
            cols: cols.max(20),
            pixel_width: 0,
            pixel_height: 0,
        })?;

        let shells = detect_shells();
        let resolved_cwd = cwd.filter(|s| !s.is_empty()).unwrap_or_else(|| {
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

        let mut reader = pair.master.try_clone_reader()?;
        let writer = pair.master.take_writer()?;
        let mut child = pair.slave.spawn_command(cmd)?;
        drop(pair.slave);
        #[cfg(windows)]
        let job = match own_process_tree(&*child) {
            Ok(job) => job,
            Err(error) => {
                let _ = child.kill();
                let _ = child.wait();
                return Err(error);
            }
        };

        let session = Arc::new(Mutex::new(Session {
            io: Some(PtyHandle {
                #[cfg(windows)]
                _job: job,
                master: pair.master,
                writer: Arc::new(Mutex::new(writer)),
                killer: child.clone_killer(),
            }),
            label: shell_label.clone(),
            cwd: resolved_cwd.clone(),
            resumable,
            history: VecDeque::new(),
            end: 0,
            exit: None,
            attached: Some(transport.clone()),
            idle_since: Instant::now(),
        }));
        sessions.insert(key, session.clone());
        drop(sessions);
        let _ = transport.send(ServerMsg::ShellOpened {
            session_id: session_id.clone(),
            shell_label,
            cwd: resolved_cwd,
        });

        let reader_session = session.clone();
        let sid = session_id.clone();
        let read_thread = std::thread::spawn(move || {
            let mut buf = [0u8; 8192];
            while let Ok(n) = reader.read(&mut buf) {
                if n == 0 {
                    break;
                }
                let mut s = reader_session.lock().unwrap();
                let offset = s.record(&buf[..n]);
                s.send(ServerMsg::PtyOutput {
                    session_id: sid.clone(),
                    offset: Some(offset),
                    replay: false,
                    data_b64: base64::engine::general_purpose::STANDARD.encode(&buf[..n]),
                });
            }
        });
        std::thread::spawn(move || {
            let code = child.wait().ok().map(|status| status.exit_code() as i32);
            // ConPTY must close its master before the output pipe reaches EOF.
            let io = session.lock().unwrap().io.take();
            drop(io);
            let _ = read_thread.join();
            let mut s = session.lock().unwrap();
            s.exit = Some(code);
            s.idle_since = Instant::now();
            s.send(ServerMsg::ShellClosed {
                session_id,
                exit_code: code,
            });
        });
        Ok(())
    }

    fn get(&self, transport: &Transport, id: &str) -> Result<Arc<Mutex<Session>>> {
        self.sessions
            .lock()
            .unwrap()
            .get(&(transport.owner.clone(), id.to_string()))
            .cloned()
            .ok_or_else(|| anyhow!("Session unavailable (closed or expired)"))
    }

    pub fn attach(&self, transport: &Transport, id: &str, after: u64) -> Result<()> {
        let session = self.get(transport, id)?;
        let mut s = session.lock().unwrap();
        if !s.resumable || after > s.end {
            return Err(anyhow!("This session cannot be resumed"));
        }
        if let Some(previous) = s.attached.replace(transport.clone()) {
            if previous.id != transport.id {
                let _ = previous.send(ServerMsg::ShellUnavailable {
                    session_id: id.into(),
                    message: "Session attached to a newer connection".into(),
                });
            }
        }
        transport.send(ServerMsg::ShellOpened {
            session_id: id.into(),
            shell_label: s.label.clone(),
            cwd: s.cwd.clone(),
        })?;
        let oldest = s.end - s.history.len() as u64;
        let offset = after.max(oldest);
        if offset < s.end {
            let bytes: Vec<u8> = s
                .history
                .iter()
                .skip((offset - oldest) as usize)
                .copied()
                .collect();
            transport.send(ServerMsg::PtyOutput {
                session_id: id.into(),
                offset: Some(offset),
                replay: true,
                data_b64: base64::engine::general_purpose::STANDARD.encode(bytes),
            })?;
        }
        if let Some(code) = s.exit {
            transport.send(ServerMsg::ShellClosed {
                session_id: id.into(),
                exit_code: code,
            })?;
        }
        Ok(())
    }

    fn with_attached<F, R>(&self, t: &Transport, id: &str, f: F) -> Result<R>
    where
        F: FnOnce(&mut PtyHandle) -> Result<R>,
    {
        let session = self.get(t, id)?;
        let mut s = session.lock().unwrap();
        if s.attached.as_ref().map(|a| a.id) != Some(t.id) {
            return Err(anyhow!("Session detached"));
        }
        f(s.io.as_mut().ok_or_else(|| anyhow!("Session exited"))?)
    }

    pub fn write_input(&self, t: &Transport, id: &str, data: &[u8]) -> Result<()> {
        // A large paste can block until the shell reads it. Keep the output
        // reader, close handler and transport detach free to proceed meanwhile.
        let writer = self.with_attached(t, id, |io| Ok(io.writer.clone()))?;
        let mut writer = writer.lock().unwrap();
        writer.write_all(data)?;
        writer.flush()?;
        Ok(())
    }

    pub fn resize(&self, t: &Transport, id: &str, cols: u16, rows: u16) -> Result<()> {
        self.with_attached(t, id, |io| {
            io.master.resize(PtySize {
                rows: rows.max(6),
                cols: cols.max(20),
                pixel_width: 0,
                pixel_height: 0,
            })
        })
    }

    pub fn close(&self, t: &Transport, id: &str) {
        let key = (t.owner.clone(), id.to_string());
        let mut sessions = self.sessions.lock().unwrap();
        let Some(session) = sessions.get(&key) else {
            return;
        };
        let mut s = session.lock().unwrap();
        if s.attached.as_ref().map(|a| a.id) != Some(t.id) {
            return;
        }
        s.stop();
        let _ = t.send(ServerMsg::ShellUnavailable {
            session_id: id.into(),
            message: "Shell explicitly closed".into(),
        });
        drop(s);
        sessions.remove(&key);
    }

    pub fn detach(&self, t: &Transport) {
        self.sessions.lock().unwrap().retain(|(owner, _), session| {
            if owner != &t.owner {
                return true;
            }
            let mut s = session.lock().unwrap();
            if s.attached.as_ref().map(|a| a.id) != Some(t.id) {
                return true;
            }
            s.attached = None;
            s.idle_since = Instant::now();
            if !s.resumable {
                s.stop();
            }
            s.resumable
        });
    }

    pub fn revoke(&self, owner: &str) {
        let _ = self.revoked.send(owner.to_ascii_lowercase());
        self.sessions.lock().unwrap().retain(|(key, _), session| {
            if !key.eq_ignore_ascii_case(owner) {
                return true;
            }
            session.lock().unwrap().stop();
            false
        });
    }

    pub fn reap(&self) {
        self.sessions.lock().unwrap().retain(|_, session| {
            let mut s = session.lock().unwrap();
            if (s.attached.is_none() || s.exit.is_some()) && s.idle_since.elapsed() >= IDLE_LIMIT {
                s.stop();
                return false;
            }
            true
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn session() -> Session {
        Session {
            io: None,
            label: "Bash".into(),
            cwd: ".".into(),
            history: VecDeque::new(),
            end: 0,
            attached: None,
            resumable: true,
            idle_since: Instant::now(),
            exit: None,
        }
    }

    #[test]
    fn retained_tail_reports_gap_and_only_replays_unseen_bytes() {
        let manager = PtyManager::default();
        let mut s = session();
        s.record(&vec![b'a'; HISTORY]);
        let end = s.record(b"tail");
        let (queue, mut rx) = mpsc::channel(16);
        let transport = Transport::new("phone".into(), queue, watch::channel(false).0);
        assert_eq!(s.history.len(), HISTORY);
        manager
            .sessions
            .lock()
            .unwrap()
            .insert(("phone".into(), "tab".into()), Arc::new(Mutex::new(s)));
        for (cursor, expected_start, count) in
            [(0, 4, HISTORY), (end, end, 4), (end + 4, end + 4, 0)]
        {
            manager.attach(&transport, "tab", cursor).unwrap();
            assert!(matches!(rx.try_recv(), Ok(ServerMsg::ShellOpened { .. })));
            if count > 0 {
                let ServerMsg::PtyOutput {
                    offset,
                    replay,
                    data_b64,
                    ..
                } = rx.try_recv().unwrap()
                else {
                    panic!("expected replay")
                };
                let bytes = base64::engine::general_purpose::STANDARD
                    .decode(data_b64)
                    .unwrap();
                assert_eq!(offset, Some(expected_start));
                assert!(replay && bytes.ends_with(b"tail"));
                assert_eq!(bytes.len(), count);
            }
            assert!(rx.try_recv().is_err());
        }
        manager.detach(&transport);
        manager
            .get(&transport, "tab")
            .unwrap()
            .lock()
            .unwrap()
            .idle_since -= IDLE_LIMIT;
        manager.reap();
        assert!(manager.get(&transport, "tab").is_err());
    }
}
