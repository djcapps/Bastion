//! Read-only listener metadata for an authenticated phone. No socket probes,
//! account lookup, policy changes, or private-key access.
use std::sync::OnceLock;

static LISTENER: OnceLock<(u16, String)> = OnceLock::new();

fn configured_port() -> Option<u16> {
    std::env::var("BASTION_RDP_PORT")
        .ok()?
        .parse()
        .ok()
        .filter(|p| *p != 0)
}

pub fn port() -> Option<u16> {
    configured_port().or_else(|| LISTENER.get().map(|(p, _)| *p))
}

pub fn fingerprint(port: Option<u16>) -> Option<String> {
    let (bound, hash) = LISTENER.get()?;
    (port == Some(*bound)).then(|| hash.clone())
}

fn normalize(value: &str) -> Option<String> {
    let hash = value.trim().replace(':', "");
    (hash.len() == 64 && hash.bytes().all(|b| b.is_ascii_hexdigit()))
        .then(|| hash.to_ascii_uppercase())
}

// Run once per start, off the QR critical path. Older agents and restricted
// accounts use the independent fingerprint comparison on Android.
pub async fn load_listener() {
    if let Some(value) = std::env::var_os("BASTION_RDP_CERT_SHA256") {
        if let Some(hash) = value.to_str().and_then(normalize) {
            let _ = LISTENER.set((configured_port().unwrap_or(3389), hash));
        }
        return;
    }
    #[cfg(any(windows, target_os = "linux"))]
    if !crate::config::loopback_only() {
        if let Some(info) = platform_listener().await {
            let _ = LISTENER.set(info);
        }
    }
}

#[cfg(target_os = "linux")]
async fn platform_listener() -> Option<(u16, String)> {
    // A configured port might belong to a different server such as xrdp.
    if std::env::var_os("BASTION_RDP_PORT").is_some() {
        return None;
    }
    // Use only a local session bus. A systemd user service can inherit just
    // XDG_RUNTIME_DIR, without any graphical desktop environment variables.
    match std::env::var_os("DBUS_SESSION_BUS_ADDRESS") {
        Some(address) => {
            let address = address.to_str()?;
            if !address.starts_with("unix:") || address.contains(';') {
                return None;
            }
        }
        None => {
            let dir = std::path::PathBuf::from(std::env::var_os("XDG_RUNTIME_DIR")?);
            if !dir.is_absolute() || !dir.join("bus").exists() {
                return None;
            }
        }
    }
    let mut command = tokio::process::Command::new("/usr/bin/busctl");
    command
        .args([
            "--user",
            "--no-pager",
            "--auto-start=no",
            "--timeout=2",
            "get-property",
            "org.gnome.RemoteDesktop.User",
            "/org/gnome/RemoteDesktop/Rdp/Server",
            "org.gnome.RemoteDesktop.Rdp.Server",
            "Enabled",
            "Port",
            "TlsFingerprint",
        ])
        .kill_on_drop(true);
    let out = tokio::time::timeout(std::time::Duration::from_secs(3), command.output())
        .await
        .ok()?
        .ok()?;
    if !out.status.success() {
        return None;
    }
    parse_gnome_listener(&out.stdout)
}

#[cfg(any(target_os = "linux", test))]
fn parse_gnome_listener(output: &[u8]) -> Option<(u16, String)> {
    let mut lines = std::str::from_utf8(output).ok()?.lines();
    if lines.next()? != "b true" {
        return None;
    }
    let number = lines.next()?.strip_prefix("i ")?;
    let port = number.parse::<u16>().ok()?;
    let cert = lines.next()?.strip_prefix("s \"")?.strip_suffix('"')?;
    if port == 0
        || number != port.to_string()
        || lines.next().is_some()
        || cert.len() != 95
        || cert.split(':').any(|octet| octet.len() != 2)
    {
        return None;
    }
    Some((port, normalize(cert)?))
}

#[cfg(windows)]
async fn platform_listener() -> Option<(u16, String)> {
    // Local CIM uses COM and reports the effective binding, including the default
    // self-signed certificate that may have no registry thumbprint. SHA-1 is
    // only a store locator. Hash the public certificate DER for the phone.
    const READ: &str = r#"
$ErrorActionPreference = 'Stop'
$ts = 'HKLM:\SYSTEM\CurrentControlSet\Control\Terminal Server'
if ((Get-ItemPropertyValue -LiteralPath $ts -Name fDenyTSConnections) -ne 0) { exit 1 }
$policy = [Microsoft.Win32.Registry]::GetValue('HKEY_LOCAL_MACHINE\SOFTWARE\Policies\Microsoft\Windows NT\Terminal Services', 'fDenyTSConnections', 0)
if ($null -ne $policy -and $policy -ne 0) { exit 1 }
$tcp = Get-ItemProperty -LiteralPath "$ts\WinStations\RDP-Tcp" -Name PortNumber,fEnableWinStation
if ($tcp.fEnableWinStation -ne 1) { exit 1 }
$port = $tcp.PortNumber
$rdp = Get-CimInstance -Namespace root/cimv2/terminalservices -ClassName Win32_TSGeneralSetting -Filter "TerminalName='RDP-tcp'" -Property SSLCertificateSHA1Hash,SSLCertificateSHA1HashType
$thumb = $rdp.SSLCertificateSHA1Hash
if ($rdp.SSLCertificateSHA1HashType -notin 1,2,3 -or $thumb -notmatch '^[0-9a-f]{40}$') { exit 1 }
foreach ($store in 'Remote Desktop','My') {
    $cert = Get-Item -LiteralPath "Cert:\LocalMachine\$store\$thumb" -ErrorAction SilentlyContinue
    if ($cert -and $cert.Thumbprint -eq $thumb) {
        $hash = [Security.Cryptography.SHA256]::Create().ComputeHash($cert.RawData)
        Write-Output "$port $([BitConverter]::ToString($hash).Replace('-',''))"
        exit 0
    }
}
exit 1"#;
    let shell = std::path::PathBuf::from(std::env::var_os("SystemRoot")?)
        .join(r"System32\WindowsPowerShell\v1.0\powershell.exe");
    let mut command = tokio::process::Command::new(shell);
    command
        .args(["-NoProfile", "-NonInteractive", "-Command", READ])
        .creation_flags(0x08000000)
        .kill_on_drop(true);
    let out = tokio::time::timeout(std::time::Duration::from_secs(5), command.output())
        .await
        .ok()?
        .ok()?;
    if !out.status.success() {
        return None;
    }
    parse_listener(&out.stdout)
}

#[cfg(any(windows, test))]
fn parse_listener(output: &[u8]) -> Option<(u16, String)> {
    let (port, cert) = std::str::from_utf8(output).ok()?.trim().split_once(' ')?;
    Some((
        port.parse::<u16>().ok().filter(|p| *p != 0)?,
        normalize(cert)?,
    ))
}

#[cfg(test)]
mod tests {
    #[test]
    fn gnome_requires_an_enabled_listener_and_exact_typed_properties() {
        let hash = ["aB"; 32].join(":");
        let valid = format!("b true\ni 3389\ns \"{hash}\"\n");
        let read = |s: &str| super::parse_gnome_listener(s.as_bytes());
        for port in [1, 3389, 3390, 65535] {
            let text = valid.replace("3389", &port.to_string());
            assert_eq!(read(&text), Some((port, "AB".repeat(32))));
        }
        for malformed in [
            valid.replace("b true", "b false"),
            valid.replace("b true", "b 1"),
            valid.replace("i 3389", "u 3389"),
            valid.replace("s \"", "s "),
            valid.replace(&hash, &["ab"; 20].join(":")),
            valid.replace(&hash, &"ab".repeat(32)),
            valid.replacen("aB:aB", "a:BaB", 1),
            valid.replacen("aB", "gh", 1),
            format!("{valid}i 3390\n"),
            "b true\ni 3389\n".into(),
        ] {
            assert!(read(&malformed).is_none());
        }
        for port in ["0", "65536", "-1", "+3389", "03389", "3389 ", ""] {
            assert!(read(&valid.replace("3389", port)).is_none());
        }
        assert!(super::parse_gnome_listener(&[0xff]).is_none());
    }

    #[test]
    fn listener_requires_a_single_valid_port_and_public_certificate_digest() {
        let hash = "AB".repeat(32);
        let read = |s: &str| super::parse_listener(s.as_bytes());
        assert_eq!(
            read(&format!("4400 {hash}\r\n")),
            Some((4400, hash.clone()))
        );
        for port in ["", "0", "65536", "error"] {
            assert!(read(&format!("{port} {hash}")).is_none());
        }
        assert!(read(&format!("3389 {hash}\n4400 {hash}")).is_none());
        assert!(read(&format!("3389 {}", "12".repeat(20))).is_none());
    }

    #[test]
    fn only_complete_sha256_digests_are_advertised() {
        assert_eq!(
            super::normalize(&["ab"; 32].join(":")),
            Some("AB".repeat(32))
        );
        for invalid in ["12".repeat(20), "XY".repeat(32), "0".repeat(63)] {
            assert!(super::normalize(&invalid).is_none());
        }
    }
}
