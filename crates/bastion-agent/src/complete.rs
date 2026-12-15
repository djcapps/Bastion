use bastion_proto::CompletionItem;
use std::path::{Path, PathBuf};

/// Query live host shell completions (PowerShell TabExpansion2, CMD/filesystem paths, bash).
pub async fn complete_line(
    shell_id: String,
    line: String,
    cursor: usize,
    cwd: Option<String>,
) -> (usize, Vec<CompletionItem>) {
    tokio::task::spawn_blocking(move || complete_sync(&shell_id, &line, cursor, cwd.as_deref()))
        .await
        .unwrap_or((cursor, Vec::new()))
}

fn complete_sync(
    shell_id: &str,
    line: &str,
    cursor: usize,
    cwd: Option<&str>,
) -> (usize, Vec<CompletionItem>) {
    let cur = cursor.min(line.len());

    #[cfg(not(windows))]
    let _ = shell_id;
    #[cfg(windows)]
    if shell_id == "powershell" || shell_id == "pwsh" {
        if let Some(res) = powershell_tab_expansion(shell_id, line, cur, cwd) {
            if !res.1.is_empty() {
                return res;
            }
        }
    }

    // Fast native path + common command fallback (works for CMD, bash, PowerShell, zero lag)
    filesystem_and_cmd_complete(line, cur, cwd)
}

#[cfg(windows)]
fn powershell_tab_expansion(
    shell_id: &str,
    line: &str,
    cursor: usize,
    cwd: Option<&str>,
) -> Option<(usize, Vec<CompletionItem>)> {
    let exe = if shell_id == "pwsh" {
        "pwsh.exe"
    } else {
        "powershell.exe"
    };
    let escaped = line.replace('\'', "''");
    let cwd_cmd = cwd
        .map(|c| format!("Set-Location -LiteralPath '{}' -ErrorAction SilentlyContinue; ", c.replace('\'', "''")))
        .unwrap_or_default();
    let script = format!(
        "{}$r = TabExpansion2 -inputScript '{}' -cursorColumn {}; \
         $items = @($r.CompletionMatches | Select-Object -First 20 | ForEach-Object {{ \
             @{{ insert_text = $_.CompletionText; display_text = $_.ListItemText; kind = $_.ResultType.ToString(); detail = $_.ToolTip }} \
         }}); \
         @{{ replace_start = $r.ReplacementIndex; items = $items }} | ConvertTo-Json -Compress -Depth 3",
        cwd_cmd, escaped, cursor
    );

    let out = std::process::Command::new(exe)
        .args(["-NoProfile", "-NonInteractive", "-Command", &script])
        .output()
        .ok()?;
    if !out.status.success() {
        return None;
    }
    let text = String::from_utf8_lossy(&out.stdout);
    let val: serde_json::Value = serde_json::from_str(text.trim()).ok()?;
    let replace_start = val["replace_start"].as_u64().unwrap_or(cursor as u64) as usize;
    let items_val = &val["items"];
    let mut items = Vec::new();
    let push_obj = |obj: &serde_json::Value, out: &mut Vec<CompletionItem>| {
        if let Some(ins) = obj["insert_text"].as_str() {
            out.push(CompletionItem {
                insert_text: ins.to_string(),
                display_text: obj["display_text"].as_str().unwrap_or(ins).to_string(),
                kind: obj["kind"].as_str().unwrap_or("cmd").to_lowercase(),
                detail: obj["detail"].as_str().map(Into::into),
            });
        }
    };
    if let Some(arr) = items_val.as_array() {
        for o in arr {
            push_obj(o, &mut items);
        }
    } else if items_val.is_object() {
        push_obj(items_val, &mut items);
    }
    Some((replace_start, items))
}

fn filesystem_and_cmd_complete(
    line: &str,
    cursor: usize,
    cwd: Option<&str>,
) -> (usize, Vec<CompletionItem>) {
    let prefix_slice = &line[..cursor];
    let token_start = prefix_slice
        .rfind(|c: char| c.is_whitespace())
        .map(|i| i + 1)
        .unwrap_or(0);
    let token = &prefix_slice[token_start..];
    let base_dir = cwd
        .map(PathBuf::from)
        .or_else(dirs::home_dir)
        .unwrap_or_else(|| PathBuf::from("."));

    let (dir_to_scan, file_prefix, dir_prefix) = if let Some(sep_idx) = token.rfind(['/', '\\']) {
        let dp = &token[..=sep_idx];
        let fp = &token[sep_idx + 1..];
        let p = Path::new(dp);
        let target = if p.is_absolute() {
            p.to_path_buf()
        } else {
            base_dir.join(p)
        };
        (target, fp.to_lowercase(), dp.to_string())
    } else {
        (base_dir, token.to_lowercase(), String::new())
    };

    let mut items = Vec::new();
    if let Ok(rd) = std::fs::read_dir(&dir_to_scan) {
        for entry in rd.flatten() {
            let name = entry.file_name().to_string_lossy().into_owned();
            if name.to_lowercase().starts_with(&file_prefix) {
                let is_dir = entry.file_type().map(|t| t.is_dir()).unwrap_or(false);
                let suffix = if is_dir {
                    std::path::MAIN_SEPARATOR_STR
                } else {
                    ""
                };
                items.push(CompletionItem {
                    insert_text: format!("{}{}{}", dir_prefix, name, suffix),
                    display_text: format!("{}{}", name, suffix),
                    kind: if is_dir { "dir".into() } else { "path".into() },
                    detail: None,
                });
                if items.len() >= 18 {
                    break;
                }
            }
        }
    }
    items.sort_by(|a, b| a.display_text.cmp(&b.display_text));
    (token_start, items)
}
