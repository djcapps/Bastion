use std::sync::OnceLock;

pub(crate) struct HostOs {
    pub id: String,
    pub name: String,
}

pub(crate) fn current() -> &'static HostOs {
    static OS: OnceLock<HostOs> = OnceLock::new();
    OS.get_or_init(detect)
}

#[cfg(target_os = "linux")]
fn detect() -> HostOs {
    // The local file takes precedence over the vendor file. Do not merge the two.
    let release = std::fs::read_to_string("/etc/os-release").or_else(|error| {
        if error.kind() == std::io::ErrorKind::NotFound {
            std::fs::read_to_string("/usr/lib/os-release")
        } else {
            Err(error)
        }
    });
    from_os_release(&release.unwrap_or_default())
}

#[cfg(not(target_os = "linux"))]
fn detect() -> HostOs {
    let id = std::env::consts::OS.to_owned();
    let name = sysinfo::System::long_os_version()
        .filter(|label| !label.trim().is_empty())
        .or_else(sysinfo::System::name)
        .unwrap_or_else(|| id.clone());
    HostOs { id, name }
}

#[cfg(any(target_os = "linux", test))]
fn from_os_release(release: &str) -> HostOs {
    let mut id = String::new();
    let mut pretty_name = String::new();
    let mut name = String::new();
    let mut version = String::new();
    for line in release.lines() {
        let Some((key, raw)) = line.trim().split_once('=') else {
            continue;
        };
        let field = match key {
            "ID" => &mut id,
            "PRETTY_NAME" => &mut pretty_name,
            "NAME" => &mut name,
            "VERSION_ID" => &mut version,
            _ => continue,
        };
        // os-release uses shell quoting. Parse the literal value without executing it.
        if let Ok(parts) = shell_words::split(raw) {
            if let [value] = parts.as_slice() {
                *field = value.trim().to_owned();
            }
        }
    }
    if id.is_empty()
        || !id
            .bytes()
            .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || b"._-".contains(&c))
    {
        id = "linux".to_owned();
    }
    let name = if !pretty_name.is_empty() {
        pretty_name
    } else if !name.is_empty() && !version.is_empty() {
        format!("{name} {version}")
    } else if !name.is_empty() {
        name
    } else if id == "linux" {
        "Linux".to_owned()
    } else {
        id.clone()
    };
    HostOs { id, name }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn distro_uses_exact_id_and_pretty_name() {
        let os = from_os_release(
            "NAME=Fedora\nID=\"fedora\"\nPRETTY_NAME=\"Fedora Linux 43 (Workstation Edition)\"",
        );
        assert_eq!(os.id, "fedora");
        assert_eq!(os.name, "Fedora Linux 43 (Workstation Edition)");
        let os = from_os_release("ID_LIKE=arch\nNAME='EndeavourOS'\nID=endeavouros");
        assert_eq!(os.id, "endeavouros");
        assert_eq!(os.name, "EndeavourOS");
    }

    #[test]
    fn missing_pretty_name_uses_available_version_or_rolling_name() {
        let os = from_os_release("NAME='Debian GNU/Linux'\nID=debian\nVERSION_ID=\"13\"");
        assert_eq!(os.name, "Debian GNU/Linux 13");
        let os = from_os_release("NAME='Arch Linux'\nID=arch");
        assert_eq!(os.id, "arch");
        assert_eq!(os.name, "Arch Linux");
    }

    #[test]
    fn missing_or_malformed_release_has_a_generic_identity() {
        for data in ["", "ID='Bad ID'\nPRETTY_NAME=\"broken", "ID_LIKE=fedora"] {
            let os = from_os_release(data);
            assert_eq!(os.id, "linux");
            assert_eq!(os.name, "Linux");
        }
    }
}
