use anyhow::{anyhow, Context, Result};
use serde::Serialize;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

#[derive(Debug, Clone, Serialize)]
pub struct ServiceStatus {
    pub installed: bool,
    pub binary_path: String,
    pub auto_start: bool,
    pub platform: &'static str,
    pub firewall_note: String,
}

pub fn install_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Ok(local) = std::env::var("LOCALAPPDATA") {
            return PathBuf::from(local).join("Programs").join("Bastion");
        }
        dirs::home_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join(".bastion")
            .join("bin")
    }
    #[cfg(not(target_os = "windows"))]
    {
        dirs::home_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join(".local")
            .join("bin")
    }
}

pub fn installed_binary_path() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        install_dir().join("bastion-agent.exe")
    }
    #[cfg(not(target_os = "windows"))]
    {
        install_dir().join("bastion-agent")
    }
}

pub fn query_service_status() -> ServiceStatus {
    let bin = installed_binary_path();
    let installed = bin.is_file();
    let auto_start = is_autostart_enabled();

    #[cfg(target_os = "windows")]
    let firewall_note = "Windows Firewall: TCP 9842 (Private/Tailscale)".to_string();
    #[cfg(target_os = "macos")]
    let firewall_note = "macOS LaunchAgent: ~/Library/LaunchAgents/com.bastion.agent.plist".to_string();
    #[cfg(target_os = "linux")]
    let firewall_note = "systemd --user: ~/.config/systemd/user/bastion-agent.service".to_string();

    ServiceStatus {
        installed,
        binary_path: bin.to_string_lossy().to_string(),
        auto_start,
        platform: std::env::consts::OS,
        firewall_note,
    }
}

fn is_autostart_enabled() -> bool {
    #[cfg(target_os = "windows")]
    {
        Command::new("schtasks")
            .args(["/Query", "/TN", "BastionHostAgent"])
            .output()
            .map(|o| o.status.success())
            .unwrap_or(false)
    }
    #[cfg(target_os = "macos")]
    {
        dirs::home_dir()
            .map(|h| h.join("Library/LaunchAgents/com.bastion.agent.plist").is_file())
            .unwrap_or(false)
    }
    #[cfg(target_os = "linux")]
    {
        dirs::home_dir()
            .map(|h| h.join(".config/systemd/user/bastion-agent.service").is_file())
            .unwrap_or(false)
    }
}

fn copy_self_to_install_dir() -> Result<PathBuf> {
    let current = std::env::current_exe().context("Could not locate running bastion-agent executable")?;
    let dst = installed_binary_path();
    if let Some(parent) = dst.parent() {
        fs::create_dir_all(parent)?;
    }

    let same_file = fs::canonicalize(&current).ok() == fs::canonicalize(&dst).ok();
    if !same_file {
        // On Windows a running binary at dst cannot be overwritten directly; rename it aside first
        let backup = dst.with_extension("old");
        if dst.exists() {
            let _ = fs::remove_file(&backup);
            let _ = fs::rename(&dst, &backup);
        }
        fs::copy(&current, &dst)
            .with_context(|| format!("Failed to copy {} -> {}", current.display(), dst.display()))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = fs::set_permissions(&dst, fs::Permissions::from_mode(0o755));
        }
        let _ = fs::remove_file(&backup);
    }
    Ok(dst)
}

/// Install bastion-agent into user bin dir and register auto-start background service.
pub fn install_service(port: u16, portal_port: u16) -> Result<ServiceStatus> {
    let dst = copy_self_to_install_dir()?;

    #[cfg(target_os = "windows")]
    install_windows(&dst, port, portal_port)?;

    #[cfg(target_os = "macos")]
    install_macos(&dst, port, portal_port)?;

    #[cfg(target_os = "linux")]
    install_linux(&dst, port, portal_port)?;

    Ok(query_service_status())
}

/// Remove background auto-start service registration (leaves pairing keys intact).
pub fn uninstall_service() -> Result<ServiceStatus> {
    #[cfg(target_os = "windows")]
    {
        let _ = Command::new("schtasks")
            .args(["/Delete", "/TN", "BastionHostAgent", "/F"])
            .output();
    }
    #[cfg(target_os = "macos")]
    {
        if let Some(home) = dirs::home_dir() {
            let plist = home.join("Library/LaunchAgents/com.bastion.agent.plist");
            if plist.is_file() {
                let _ = Command::new("launchctl").args(["unload", "-w"]).arg(&plist).output();
                let _ = fs::remove_file(&plist);
            }
        }
    }
    #[cfg(target_os = "linux")]
    {
        if let Some(home) = dirs::home_dir() {
            let _ = Command::new("systemctl")
                .args(["--user", "disable", "--now", "bastion-agent.service"])
                .output();
            let unit = home.join(".config/systemd/user/bastion-agent.service");
            let _ = fs::remove_file(&unit);
            let _ = Command::new("systemctl").args(["--user", "daemon-reload"]).output();
        }
    }
    Ok(query_service_status())
}

#[cfg(target_os = "windows")]
fn install_windows(dst: &Path, port: u16, portal_port: u16) -> Result<()> {
    use std::io::Write;

    let dst_dir = dst.parent().ok_or_else(|| anyhow!("Missing parent dir"))?;
    let runner = dst_dir.join("run-agent.js");
    let script: &[u8] = include_bytes!("run-agent.js");
    if fs::read(&runner).ok().as_deref() != Some(script) {
        let mut staged = tempfile::NamedTempFile::new_in(dst_dir)
            .with_context(|| format!("Cannot stage the background launcher in {}", dst_dir.display()))?;
        staged.write_all(script).context("Cannot write the background launcher")?;
        staged.persist(&runner)
            .with_context(|| format!("Cannot install the background launcher at {}", runner.display()))?;
    }
    let dst_str = dst.to_string_lossy().replace('\'', "''");
    let dir_str = dst_dir.to_string_lossy().replace('\'', "''");

    // 1. Ensure %LOCALAPPDATA%\Programs\Bastion is in User PATH
    // 2. Register clean hidden logon Scheduled Task (no UAC needed, runs under current user)
    // 3. Create Start Menu shortcut ("Bastion Pairing QR") so user can open the QR page anytime!
    let ps = format!(
        r#"
$ErrorActionPreference = 'Stop'
$dstDir = '{dir_str}'
$dstExe = '{dst_str}'
$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
if ([string]::IsNullOrEmpty($userPath)) {{
    [Environment]::SetEnvironmentVariable('Path', $dstDir, 'User')
}} elseif ($userPath -notlike "*$dstDir*") {{
    [Environment]::SetEnvironmentVariable('Path', "$userPath;$dstDir", 'User')
}}

$scriptHost = Join-Path ([Environment]::SystemDirectory) 'wscript.exe'
if (-not (Test-Path -LiteralPath $scriptHost -PathType Leaf)) {{ throw "Windows Script Host is missing: $scriptHost" }}
$runnerPath = Join-Path $dstDir 'run-agent.js'
$arguments = '//B //NoLogo //E:JScript "' + $runnerPath + '" {port} {portal_port}'
$action = New-ScheduledTaskAction -Execute $scriptHost -Argument $arguments -WorkingDirectory $dstDir
$account = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$principal = New-ScheduledTaskPrincipal -UserId $account -LogonType Interactive -RunLevel Limited
$logon = New-ScheduledTaskTrigger -AtLogOn -User $account
# Task Scheduler's failure retries do not cover clean exits. Keep an indefinite recovery trigger.
$recovery = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) -RepetitionInterval (New-TimeSpan -Minutes 1)
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew -StartWhenAvailable
Register-ScheduledTask -TaskName 'BastionHostAgent' -Action $action -Trigger @($logon, $recovery) -Settings $settings -Principal $principal -Force | Out-Null
Start-ScheduledTask -TaskName 'BastionHostAgent'

# Start Menu shortcut to pop open the pairing QR page anytime
$startMenu = Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs\Bastion'
New-Item -ItemType Directory -Force -Path $startMenu | Out-Null
$wsh = New-Object -ComObject WScript.Shell
$sc = $wsh.CreateShortcut((Join-Path $startMenu 'Bastion Pairing QR.lnk'))
$sc.TargetPath = $dstExe
$sc.Arguments = 'pair --open-portal'
$sc.WorkingDirectory = $dstDir
$sc.Description = 'Open Bastion QR pairing dashboard'
$sc.Save()

# Best-effort firewall rule if elevated
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if ($isAdmin) {{
    if (-not (Get-NetFirewallRule -DisplayName 'Bastion Host Agent' -ErrorAction SilentlyContinue)) {{
        New-NetFirewallRule -DisplayName 'Bastion Host Agent' -Direction Inbound -Action Allow -Protocol TCP -LocalPort {port} -Profile Private,Domain | Out-Null
    }}
}}
"#
    );

    let out = Command::new("powershell")
        .args(["-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", &ps])
        .output()
        .context("Failed to execute Windows service setup")?;

    if !out.status.success() {
        let stderr = String::from_utf8_lossy(&out.stderr);
        return Err(anyhow!("Windows service setup failed: {}", stderr.trim()));
    }
    Ok(())
}

#[cfg(target_os = "macos")]
fn install_macos(dst: &Path, port: u16, portal_port: u16) -> Result<()> {
    let home = dirs::home_dir().ok_or_else(|| anyhow!("No home directory"))?;
    let agents_dir = home.join("Library/LaunchAgents");
    fs::create_dir_all(&agents_dir)?;
    let plist_path = agents_dir.join("com.bastion.agent.plist");
    let log_dir = home.join(".bastion");
    fs::create_dir_all(&log_dir)?;

    let plist = format!(
        r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>Label</key>
    <string>com.bastion.agent</string>
    <key>ProgramArguments</key>
    <array>
        <string>{exe}</string>
        <string>serve</string>
        <string>--port</string>
        <string>{port}</string>
        <string>--portal-port</string>
        <string>{portal_port}</string>
        <string>--no-browser</string>
    </array>
    <key>RunAtLoad</key>
    <true/>
    <key>KeepAlive</key>
    <true/>
    <key>StandardOutPath</key>
    <string>{log_out}</string>
    <key>StandardErrorPath</key>
    <string>{log_err}</string>
</dict>
</plist>
"#,
        exe = dst.display(),
        port = port,
        portal_port = portal_port,
        log_out = log_dir.join("agent.log").display(),
        log_err = log_dir.join("agent.err").display(),
    );
    fs::write(&plist_path, plist)?;
    let _ = Command::new("launchctl").args(["unload", "-w"]).arg(&plist_path).output();
    let _ = Command::new("launchctl").args(["load", "-w"]).arg(&plist_path).output();
    Ok(())
}

#[cfg(target_os = "linux")]
fn install_linux(dst: &Path, port: u16, portal_port: u16) -> Result<()> {
    let home = dirs::home_dir().ok_or_else(|| anyhow!("No home directory"))?;
    let unit_dir = home.join(".config/systemd/user");
    fs::create_dir_all(&unit_dir)?;
    let unit_path = unit_dir.join("bastion-agent.service");

    let unit = format!(
        r#"[Unit]
Description=Bastion Zero-Config Host Agent
After=network-online.target tailscaled.service

[Service]
Type=simple
ExecStart={exe} serve --port {port} --portal-port {portal_port} --no-browser
Restart=always
RestartSec=3

[Install]
WantedBy=default.target
"#,
        exe = dst.display(),
        port = port,
        portal_port = portal_port,
    );
    fs::write(&unit_path, unit)?;
    let _ = Command::new("systemctl").args(["--user", "daemon-reload"]).output();
    let _ = Command::new("systemctl")
        .args(["--user", "enable", "--now", "bastion-agent.service"])
        .output();
    Ok(())
}
