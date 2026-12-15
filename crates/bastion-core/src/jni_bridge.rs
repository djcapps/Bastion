use crate::atlas::Atlas;
use crate::client::{generate_ed25519_keypair, AgentConnectSpec, AgentConnection, AgentEvent};
use crate::local_shell::{HostEntry, LocalShell};
use crate::vt::VtTerminal;
use crate::wol::send_wol;
use bastion_proto::PairUriPayload;
use jni::objects::{JByteArray, JCharArray, JClass, JIntArray, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex, OnceLock};
use tokio::runtime::Runtime;
use tokio::sync::mpsc;

static RUNTIME: OnceLock<Runtime> = OnceLock::new();
static STATE: OnceLock<Mutex<BridgeState>> = OnceLock::new();
// Only command workers acquire this lock. UI completions use the published snapshot.
static LOCAL_COMMAND: Mutex<()> = Mutex::new(());

fn rt() -> &'static Runtime {
    RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(3)
            .enable_all()
            .build()
            .expect("Bastion tokio runtime")
    })
}

fn state() -> &'static Mutex<BridgeState> {
    STATE.get_or_init(|| Mutex::new(BridgeState::default()))
}

#[derive(Default)]
struct BridgeState {
    next_id: i64,
    atlases: HashMap<i64, Atlas>,
    terminals: HashMap<i64, VtTerminal>,
    // Terminal byte cursor and current transport. Reset together with the terminal grid.
    remote_cursors: HashMap<i64, (i64, u64)>,
    local_shell: LocalShell,
    running_local: Option<i64>,
    agents: HashMap<i64, Arc<AgentConnection>>,
    /// Queue of JSON UI events drained smoothly by Compose UI loop.
    events: VecDeque<String>,
}

impl BridgeState {
    fn alloc_id(&mut self) -> i64 {
        self.next_id += 1;
        self.next_id
    }

    fn push_event(&mut self, json: String) {
        if self.events.len() > 2048 {
            self.events.pop_front();
        }
        self.events.push_back(json);
    }
}

fn get_str(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s)
        .map(|js| js.into())
        .unwrap_or_default()
}

fn ret_str(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

// =========================================================================
// 1. ATLAS ENGINE (DKB2 Braille 2x4 + DKH2 Hybrid Shaded Gothic ASCII)
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_atlasLoad(
    env: JNIEnv,
    _class: JClass,
    data: JByteArray,
) -> jlong {
    let Ok(bytes) = env.convert_byte_array(data) else {
        return -1;
    };
    let Ok(atlas) = Atlas::from_bytes(bytes) else {
        return -2;
    };
    let mut st = state().lock().unwrap();
    let id = st.alloc_id();
    st.atlases.insert(id, atlas);
    id
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_atlasDimensions(
    env: JNIEnv,
    _class: JClass,
    atlas_id: jlong,
    out_dims: JIntArray,
) -> jboolean {
    let st = state().lock().unwrap();
    let Some(atlas) = st.atlases.get(&atlas_id) else {
        return JNI_FALSE;
    };
    let dims = [atlas.width as i32, atlas.height as i32];
    if env.set_int_array_region(&out_dims, 0, &dims).is_err() {
        return JNI_FALSE;
    }
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_atlasRender(
    env: JNIEnv,
    _class: JClass,
    atlas_id: jlong,
    angle_deg: jfloat,
    cols: jint,
    rows: jint,
    pulse_enabled: jboolean,
    pulse_time: jfloat,
    out_glyphs: JCharArray,
    out_fg: JIntArray,
    out_bg: JIntArray,
) -> jboolean {
    let mut st = state().lock().unwrap();
    let Some(atlas) = st.atlases.get_mut(&atlas_id) else {
        return JNI_FALSE;
    };
    let pt = if pulse_enabled != 0 {
        Some(pulse_time)
    } else {
        None
    };
    let Ok(frame) = atlas.render_grid(angle_deg, cols as usize, rows as usize, pt) else {
        return JNI_FALSE;
    };
    let fg_i32: Vec<i32> = frame.fg.iter().map(|&c| c as i32).collect();
    let bg_i32: Vec<i32> = frame.bg.iter().map(|&c| c as i32).collect();
    if env.set_char_array_region(&out_glyphs, 0, &frame.glyphs).is_err() {
        return JNI_FALSE;
    }
    if env.set_int_array_region(&out_fg, 0, &fg_i32).is_err() {
        return JNI_FALSE;
    }
    if env.set_int_array_region(&out_bg, 0, &bg_i32).is_err() {
        return JNI_FALSE;
    }
    JNI_TRUE
}

// =========================================================================
// 2. VT100 TERMINAL EMULATOR
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termCreate(
    _env: JNIEnv,
    _class: JClass,
    cols: jint,
    rows: jint,
) -> jlong {
    let mut st = state().lock().unwrap();
    let id = loop {
        let candidate = (rand::random::<u64>() >> 1) as i64;
        if candidate > 0 && !st.terminals.contains_key(&candidate) { break candidate; }
    };
    st.terminals.insert(id, VtTerminal::new(cols as usize, rows as usize));
    id
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termRestore(
    _env: JNIEnv, _class: JClass, term_id: jlong,
) {
    // An Activity recreation can reuse a live grid. A process restart rebuilds
    // from the retained tail on the agent, requesting byte offset zero.
    state().lock().unwrap().terminals.entry(term_id).or_insert_with(|| VtTerminal::new(96, 36));
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termFeed(
    env: JNIEnv,
    _class: JClass,
    term_id: jlong,
    data: JByteArray,
) {
    let Ok(bytes) = env.convert_byte_array(data) else {
        return;
    };
    let mut st = state().lock().unwrap();
    if let Some(vt) = st.terminals.get_mut(&term_id) {
        vt.feed(&bytes);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termResize(
    _env: JNIEnv,
    _class: JClass,
    term_id: jlong,
    cols: jint,
    rows: jint,
) {
    let mut st = state().lock().unwrap();
    if let Some(vt) = st.terminals.get_mut(&term_id) {
        vt.resize(cols as usize, rows as usize);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termSnapshot(
    env: JNIEnv,
    _class: JClass,
    term_id: jlong,
    scroll_offset: jint,
    out_glyphs: JIntArray,
    out_fg: JIntArray,
    out_bg: JIntArray,
    out_meta: JIntArray, // [cols, rows, cursor_col, cursor_row, cursor_visible, scrollback_len]
) -> jboolean {
    // Compose may have measured a new grid before the PTY's debounced resize completed.
    let capacity = env.get_array_length(&out_glyphs).unwrap_or(0)
        .min(env.get_array_length(&out_fg).unwrap_or(0))
        .min(env.get_array_length(&out_bg).unwrap_or(0));
    if env.get_array_length(&out_meta).unwrap_or(0) < 6 {
        return JNI_FALSE;
    }
    let snap = {
        let st = state().lock().unwrap();
        let Some(vt) = st.terminals.get(&term_id) else {
            return JNI_FALSE;
        };
        if vt.cols() * vt.rows() > capacity as usize {
            return JNI_FALSE;
        }
        vt.snapshot(scroll_offset.max(0) as usize)
    };
    let meta = [
        snap.cols as i32,
        snap.rows as i32,
        snap.cursor_col as i32,
        snap.cursor_row as i32,
        if snap.cursor_visible { 1 } else { 0 },
        snap.scrollback_len as i32,
    ];
    if env.set_int_array_region(&out_glyphs, 0, &snap.glyphs).is_err()
        || env.set_int_array_region(&out_fg, 0, &snap.fg).is_err()
        || env.set_int_array_region(&out_bg, 0, &snap.bg).is_err()
        || env.set_int_array_region(&out_meta, 0, &meta).is_err()
    {
        return JNI_FALSE;
    }
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termCurrentLine(
    mut env: JNIEnv,
    _class: JClass,
    term_id: jlong,
) -> jstring {
    let st = state().lock().unwrap();
    let line = st
        .terminals
        .get(&term_id)
        .map(|vt| vt.current_line_text())
        .unwrap_or_default();
    ret_str(&mut env, &line)
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termCopyLines(
    mut env: JNIEnv,
    _class: JClass,
    term_id: jlong,
    scroll_offset: jint,
) -> jstring {
    let st = state().lock().unwrap();
    let Some(vt) = st.terminals.get(&term_id) else { return ret_str(&mut env, "{}"); };
    let (lines, start) = vt.copy_lines(scroll_offset.max(0) as usize);
    ret_str(&mut env, &serde_json::json!({ "lines": lines, "first": start, "rows": vt.rows() }).to_string())
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termBracketedPaste(
    _env: JNIEnv,
    _class: JClass,
    term_id: jlong,
) -> jboolean {
    let st = state().lock().unwrap();
    if st.terminals.get(&term_id).is_some_and(VtTerminal::bracketed_paste) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_termDestroy(
    _env: JNIEnv,
    _class: JClass,
    term_id: jlong,
) {
    let mut st = state().lock().unwrap();
    st.terminals.remove(&term_id);
    st.remote_cursors.remove(&term_id);
    if st.running_local == Some(term_id) {
        st.running_local = None;
    }
}

// =========================================================================
// 3. CRYPTO, QR URI, WOL & LOCAL SHELL
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_generateKeypair(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let (secret_hex, pubkey_hex) = generate_ed25519_keypair();
    let json = serde_json::json!({
        "secret_hex": secret_hex,
        "pubkey_hex": pubkey_hex,
    })
    .to_string();
    ret_str(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_parsePairUri(
    mut env: JNIEnv,
    _class: JClass,
    uri: JString,
) -> jstring {
    let raw = get_str(&mut env, &uri);
    let out = match PairUriPayload::from_uri(&raw) {
        Ok(p) => serde_json::json!({ "ok": true, "payload": p }).to_string(),
        Err(e) => serde_json::json!({ "ok": false, "error": e }).to_string(),
    };
    ret_str(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_sendWol(
    mut env: JNIEnv,
    _class: JClass,
    mac: JString,
) -> jstring {
    let mac_s = get_str(&mut env, &mac);
    let out = match send_wol(&mac_s, None) {
        Ok(()) => serde_json::json!({ "ok": true }).to_string(),
        Err(e) => serde_json::json!({ "ok": false, "error": e.to_string() }).to_string(),
    };
    ret_str(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_localShellSyncHosts(
    mut env: JNIEnv,
    _class: JClass,
    hosts_json: JString,
) {
    let raw = get_str(&mut env, &hosts_json);
    if let Ok(entries) = serde_json::from_str::<Vec<HostEntry>>(&raw) {
        state().lock().unwrap().local_shell.set_hosts(entries);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_localShellExec(
    mut env: JNIEnv,
    _class: JClass,
    term_id: jlong,
    line: JString,
) -> jstring {
    let cmd = get_str(&mut env, &line);
    let _worker = LOCAL_COMMAND.lock().unwrap();
    let mut shell = {
        let mut st = state().lock().unwrap();
        if !st.terminals.contains_key(&term_id) {
            return ret_str(&mut env, "");
        }
        st.running_local = Some(term_id);
        st.local_shell.clone()
    };
    let output = shell.execute(&cmd);
    let prompt = shell.prompt_ansi();
    let mut st = state().lock().unwrap();
    if st.running_local.take() == Some(term_id) {
        st.local_shell.publish(shell);
        if let Some(vt) = st.terminals.get_mut(&term_id) {
            vt.feed(output.as_bytes());
            vt.feed(prompt.as_bytes());
        }
    }
    drop(st);
    ret_str(&mut env, &output)
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_localShellComplete(
    mut env: JNIEnv,
    _class: JClass,
    line: JString,
) -> jstring {
    let raw = get_str(&mut env, &line);
    let shell = state().lock().unwrap().local_shell.clone();
    let (replace_start, items) = shell.complete(&raw);
    let json = serde_json::json!({
        "replace_start": replace_start,
        "items": items,
    })
    .to_string();
    ret_str(&mut env, &json)
}

// =========================================================================
// 4. BASTION-AGENT CONNECTION (TLS-PINNED + ED25519 + PTY + COMPLETION)
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentConnect(
    mut env: JNIEnv,
    _class: JClass,
    spec_json: JString,
) -> jstring {
    let raw = get_str(&mut env, &spec_json);
    let Ok(v) = serde_json::from_str::<serde_json::Value>(&raw) else {
        return ret_str(&mut env, r#"{"ok":false,"error":"Invalid spec JSON"}"#);
    };
    let endpoints: Vec<String> = v["endpoints"]
        .as_array()
        .map(|a| a.iter().filter_map(|x| x.as_str().map(Into::into)).collect())
        .unwrap_or_default();
    let spec = AgentConnectSpec {
        endpoints,
        port: v["port"].as_u64().unwrap_or(9842) as u16,
        cert_sha256: v["cert_sha256"].as_str().unwrap_or("").into(),
        client_secret_hex: v["client_secret_hex"].as_str().unwrap_or("").into(),
        device_name: v["device_name"].as_str().unwrap_or("Bastion Android").into(),
        pair_token: v["pair_token"]
            .as_str()
            .filter(|s| !s.is_empty())
            .map(Into::into),
    };

    let (ev_tx, mut ev_rx) = mpsc::unbounded_channel::<AgentEvent>();
    let res = rt().block_on(AgentConnection::connect(spec, ev_tx));
    match res {
        Ok(conn) => {
            let active_ep = conn.active_endpoint.clone();
            let snap = conn.initial_snapshot.clone();
            let epoch = conn.session_epoch.clone().unwrap_or_default();
            let conn_id = {
                let mut st = state().lock().unwrap();
                let id = st.alloc_id();
                st.agents.insert(id, Arc::new(conn));
                id
            };

            // Pump AgentEvent -> terminal grid & UI event queue
            rt().spawn(async move {
                while let Some(ev) = ev_rx.recv().await {
                    let mut st = state().lock().unwrap();
                    match ev {
                        AgentEvent::Snapshot(s) => {
                            let j = serde_json::json!({
                                "type": "snapshot",
                                "conn_id": conn_id,
                                "snapshot": s,
                            })
                            .to_string();
                            st.push_event(j);
                        }
                        AgentEvent::ShellOpened {
                            session_id,
                            shell_label,
                            cwd,
                            retention_hours,
                        } => {
                            let j = serde_json::json!({
                                "type": "shell_opened",
                                "conn_id": conn_id,
                                "session_id": session_id,
                                "shell_label": shell_label,
                                "retention_hours": retention_hours,
                                "cwd": cwd,
                            })
                            .to_string();
                            st.push_event(j);
                        }
                        AgentEvent::PtyOutput { session_id, bytes, offset, replay } => {
                            let Ok(tid) = session_id.parse::<i64>() else { continue };
                            let Some((bound, next)) = st.remote_cursors.get_mut(&tid) else { continue };
                            if *bound != conn_id { continue; }
                            let start = offset.unwrap_or(*next);
                            let end = start + bytes.len() as u64;
                            if end <= *next { continue; }
                            let gap = start > *next;
                            let skip = next.saturating_sub(start) as usize;
                            *next = end;
                            if let Some(vt) = st.terminals.get_mut(&tid) {
                                if gap {
                                    vt.feed(b"\x1bc[Earlier output exceeded agent history]\r\n");
                                }
                                vt.feed(&bytes[skip..]);
                                let outbound = vt.take_outbound();
                                if !replay && !outbound.is_empty() {
                                    if let Some(agent) = st.agents.get(&conn_id) {
                                        let _ = agent.send_pty_input(session_id, &outbound);
                                    }
                                }
                            }
                            let dirty = format!(r#"{{"type":"pty_dirty","session_id":"{tid}"}}"#);
                            if st.events.back() != Some(&dirty) {
                                st.push_event(dirty);
                            }
                        }
                        AgentEvent::ShellUnavailable { session_id, message } => {
                            st.push_event(serde_json::json!({
                                "type": "shell_unavailable", "conn_id": conn_id, "session_id": session_id,
                                "message": message,
                            }).to_string());
                        }
                        AgentEvent::ShellClosed {
                            session_id,
                            exit_code,
                        } => {
                            let j = serde_json::json!({
                                "type": "shell_closed",
                                "conn_id": conn_id,
                                "session_id": session_id,
                                "exit_code": exit_code,
                            })
                            .to_string();
                            st.push_event(j);
                        }
                        AgentEvent::HttpPromptChunk {
                            request_id,
                            delta,
                            done,
                            error,
                        } => {
                            let j = serde_json::json!({
                                "type": "http_prompt_chunk",
                                "conn_id": conn_id,
                                "request_id": request_id,
                                "delta": delta,
                                "done": done,
                                "error": error,
                            })
                            .to_string();
                            st.push_event(j);
                        }
                        AgentEvent::Disconnected(reason) => {
                            st.agents.remove(&conn_id);
                            let j = serde_json::json!({
                                "type": "disconnected",
                                "conn_id": conn_id,
                                "reason": reason,
                            })
                            .to_string();
                            st.push_event(j);
                            break;
                        }
                    }
                }
            });

            let out = serde_json::json!({
                "ok": true,
                "conn_id": conn_id,
                "active_endpoint": active_ep,
                "session_epoch": epoch,
                "snapshot": snap,
            })
            .to_string();
            ret_str(&mut env, &out)
        }
        Err(e) => {
            let out = serde_json::json!({
                "ok": false,
                "error": e.to_string(),
            })
            .to_string();
            ret_str(&mut env, &out)
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentOpenShell(
    mut env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
    term_id: jlong,
    shell_id: JString,
    cwd: JString,
    command: JString,
    cols: jint,
    rows: jint,
    hours: jint,
) -> jboolean {
    let sid = get_str(&mut env, &shell_id);
    let cwd_s = get_str(&mut env, &cwd);
    let cmd_s = get_str(&mut env, &command);
    let mut st = state().lock().unwrap();
    st.remote_cursors.insert(term_id, (conn_id, 0));
    let Some(agent) = st.agents.get(&conn_id) else {
        return JNI_FALSE;
    };
    let ok = agent
        .open_shell(
            term_id.to_string(),
            sid,
            if cwd_s.is_empty() { None } else { Some(cwd_s) },
            if cmd_s.is_empty() { None } else { Some(cmd_s) },
            (cols.max(20) as u16, rows.max(6) as u16),
            u16::try_from(hours).ok(),
        )
        .is_ok();
    if ok { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentAttachShell(
    _env: JNIEnv, _class: JClass, conn_id: jlong, term_id: jlong, hours: jint,
) -> jboolean {
    let mut st = state().lock().unwrap();
    let cursor = st.remote_cursors.entry(term_id).or_insert((conn_id, 0));
    cursor.0 = conn_id;
    let after = cursor.1;
    match st.agents.get(&conn_id) {
        Some(agent) if agent.attach_shell(term_id.to_string(), after, u16::try_from(hours).ok()).is_ok() => JNI_TRUE,
        _ => JNI_FALSE,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentSendInput(
    env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
    term_id: jlong,
    data: JByteArray,
) -> jboolean {
    let Ok(bytes) = env.convert_byte_array(data) else {
        return JNI_FALSE;
    };
    let st = state().lock().unwrap();
    let Some(agent) = st.agents.get(&conn_id) else {
        return JNI_FALSE;
    };
    if agent.send_pty_input(term_id.to_string(), &bytes).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentResizePty(
    _env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
    term_id: jlong,
    cols: jint,
    rows: jint,
) {
    let mut st = state().lock().unwrap();
    if let Some(vt) = st.terminals.get_mut(&term_id) {
        vt.resize(cols as usize, rows as usize);
    }
    if let Some(agent) = st.agents.get(&conn_id) {
        let _ = agent.resize_pty(term_id.to_string(), cols as u16, rows as u16);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentComplete(
    mut env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
    shell_id: JString,
    line: JString,
    cursor: jint,
    cwd: JString,
) -> jstring {
    let sid = get_str(&mut env, &shell_id);
    let l = get_str(&mut env, &line);
    let c = get_str(&mut env, &cwd);
    let agent = {
        let st = state().lock().unwrap();
        st.agents.get(&conn_id).cloned()
    };
    let Some(agent) = agent else {
        return ret_str(&mut env, r#"{"replace_start":0,"items":[]}"#);
    };
    let (replace_start, items) = rt()
        .block_on(agent.request_complete(
            sid,
            l,
            cursor.max(0) as usize,
            if c.is_empty() { None } else { Some(c) },
        ))
        .unwrap_or((cursor.max(0) as usize, Vec::new()));
    let json = serde_json::json!({
        "replace_start": replace_start,
        "items": items,
    })
    .to_string();
    ret_str(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentHttpPrompt(
    mut env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
    request_id: JString,
    harness_id: JString,
    model: JString,
    prompt: JString,
) -> jboolean {
    let rid = get_str(&mut env, &request_id);
    let hid = get_str(&mut env, &harness_id);
    let m = get_str(&mut env, &model);
    let p = get_str(&mut env, &prompt);
    let st = state().lock().unwrap();
    let Some(agent) = st.agents.get(&conn_id) else {
        return JNI_FALSE;
    };
    if agent.send_http_prompt(rid, hid, m, p).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentCloseShell(
    _env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
    term_id: jlong,
) {
    let st = state().lock().unwrap();
    if let Some(agent) = st.agents.get(&conn_id) {
        let _ = agent.close_shell(term_id.to_string());
    }
}

// The main thread can drain a disconnect while agentConnect is still returning.
#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentIsConnected(
    _env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
) -> jboolean {
    if state().lock().unwrap().agents.contains_key(&conn_id) { JNI_TRUE } else { JNI_FALSE }
}

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_agentDisconnect(
    _env: JNIEnv,
    _class: JClass,
    conn_id: jlong,
) {
    let mut st = state().lock().unwrap();
    st.agents.remove(&conn_id);
}

// =========================================================================
// 5. EVENT QUEUE DRAIN (POLL-FREE BATCHED FOR COMPOSE)
// =========================================================================

#[no_mangle]
pub extern "system" fn Java_com_bastion_app_nativebridge_BastionNative_drainEvents(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let mut st = state().lock().unwrap();
    if st.events.is_empty() {
        return ret_str(&mut env, "[]");
    }
    let mut raw_items = Vec::with_capacity(st.events.len());
    while let Some(ev) = st.events.pop_front() {
        raw_items.push(ev);
    }
    let joined = format!("[{}]", raw_items.join(","));
    ret_str(&mut env, &joined)
}
