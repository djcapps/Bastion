use anyhow::{anyhow, ensure, Context, Result};
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use rustls::pki_types::{CertificateDer, PrivateKeyDer};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AuthorizedClient {
    pub device_name: String,
    pub pubkey_hex: String,
    pub paired_at_unix: u64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub invitation: Option<String>,
}

pub const INVITATION_TTL: u64 = 10 * 60;

/// Identifies the invitation a phone actually consumed, without retaining the secret.
pub fn invitation_id(token: &str) -> String {
    hex::encode(Sha256::digest(token.as_bytes()))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingPairToken {
    pub token: String,
    pub expires_at_unix: u64,
}

impl PendingPairToken {
    fn new(ttl_secs: u64) -> Self {
        Self {
            token: hex::encode(rand::random::<[u8; 16]>()),
            expires_at_unix: now_unix() + ttl_secs,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct AgentStore {
    pub clients: Vec<AuthorizedClient>,
    pub pending_pair: Option<PendingPairToken>,
}

pub struct AgentIdentity {
    pub data_dir: PathBuf,
    pub cert_sha256: String,
    pub tls_config: Arc<rustls::ServerConfig>,
}

/// Local tunnels and isolated test hosts may opt out of LAN listening and advertisement.
pub fn loopback_only() -> bool {
    std::env::var("BASTION_LOOPBACK_ONLY").as_deref() == Ok("1")
}

pub fn data_dir() -> PathBuf {
    if let Some(dir) = std::env::var_os("BASTION_DATA_DIR").filter(|dir| !dir.is_empty()) {
        return PathBuf::from(dir);
    }
    let base = dirs::home_dir().unwrap_or_else(|| PathBuf::from("."));
    base.join(".bastion")
}

pub fn load_or_create_identity(interactive: bool) -> Result<AgentIdentity> {
    open_identity(&data_dir(), interactive)
}

fn open_identity(dir: &Path, interactive: bool) -> Result<AgentIdentity> {
    let mut directories = fs::DirBuilder::new();
    #[cfg(unix)]
    std::os::unix::fs::DirBuilderExt::mode(&mut directories, 0o700);
    directories.recursive(true).create(dir)?;
    let mut lock = state_lock(dir)?;
    let established = lock.metadata()?.len() != 0;
    let cert_path = dir.join("agent-cert.pem");
    let key_path = dir.join("agent-key.pem");
    let has_cert = cert_path.try_exists()?;
    let has_key = key_path.try_exists()?;
    ensure!(has_cert == has_key && (has_cert || !established),
        "Host identity files are missing from {}. Restore the original certificate and key before reconnecting paired phones.", dir.display());
    if !has_cert && dir.join(STORE_FILE).try_exists()? {
        ensure!(
            read_store(dir)?.clients.is_empty(),
            "Paired phones already exist in {}. Restore the original host certificate and key.",
            dir.display()
        );
    }
    let (cert_pem, key_pem) = if has_cert {
        (
            fs::read_to_string(&cert_path)?,
            fs::read_to_string(&key_path)?,
        )
    } else {
        let host = hostname_str();
        let mut params = rcgen::CertificateParams::new(vec![
            host,
            "localhost".to_string(),
            "bastion.local".to_string(),
        ])?;
        params
            .distinguished_name
            .push(rcgen::DnType::CommonName, "Bastion Host Agent");
        let key_pair = rcgen::KeyPair::generate()?;
        let cert = params.self_signed(&key_pair)?;
        let cpem = cert.pem();
        let kpem = key_pair.serialize_pem();
        atomic_write(&key_path, kpem.as_bytes())?;
        atomic_write(&cert_path, cpem.as_bytes())?;
        (cpem, kpem)
    };

    let mut cert_reader = std::io::BufReader::new(cert_pem.as_bytes());
    let certs: Vec<CertificateDer<'static>> =
        rustls_pemfile::certs(&mut cert_reader).collect::<std::result::Result<Vec<_>, _>>()?;
    let leaf = certs
        .first()
        .ok_or_else(|| anyhow!("No cert found in agent-cert.pem"))?;

    let mut hasher = Sha256::new();
    hasher.update(leaf.as_ref());
    let cert_sha256 = hex::encode(hasher.finalize());

    let mut key_reader = std::io::BufReader::new(key_pem.as_bytes());
    let private_key: PrivateKeyDer<'static> = rustls_pemfile::private_key(&mut key_reader)?
        .ok_or_else(|| anyhow!("No private key found in agent-key.pem"))?;

    // The workspace selects a single provider for both the agent and its HTTP clients.
    let tls_config = rustls::ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(certs, private_key)?;

    // Older installations may have created their certificate before their first pairing.
    // After migration, a missing authorization file must never become an empty roster.
    if !established {
        let path = dir.join(STORE_FILE);
        if path.try_exists()? {
            read_store(dir)?;
        } else {
            // Offer a code once, in the same transaction as first-run setup.
            // Reopening the page after a scan, revoke or expiry never rotates it.
            let store = AgentStore {
                pending_pair: (interactive && !has_cert)
                    .then(|| PendingPairToken::new(INVITATION_TTL)),
                ..AgentStore::default()
            };
            atomic_write(&path, &serde_json::to_vec_pretty(&store)?)?;
        }
        lock.write_all(b"1")?;
        lock.sync_all()?;
    } else {
        read_store(dir)?;
    }
    Ok(AgentIdentity {
        data_dir: dir.to_owned(),
        cert_sha256,
        tls_config: Arc::new(tls_config),
    })
}

const STORE_FILE: &str = "authorized_clients.json";

fn state_lock(dir: &Path) -> Result<fs::File> {
    // Lock a stable inode shared by the running service and separate CLI invocations.
    let lock = fs::OpenOptions::new()
        .create(true)
        .truncate(false)
        .read(true)
        .write(true)
        .open(dir.join("pairing.lock"))?;
    lock.lock()?;
    Ok(lock)
}

/// The staging file is private (0600 on Unix) even if a legacy directory is shared.
pub(crate) fn atomic_write(path: &Path, bytes: &[u8]) -> Result<()> {
    let dir = path.parent().context("Missing state directory")?;
    let mut temp = tempfile::NamedTempFile::new_in(dir)?;
    temp.write_all(bytes)?;
    temp.as_file().sync_all()?;
    temp.persist(path)?;
    #[cfg(unix)]
    fs::File::open(dir)?.sync_all()?;
    Ok(())
}

fn read_store(dir: &Path) -> Result<AgentStore> {
    let path = dir.join(STORE_FILE);
    let bytes = fs::read(&path).with_context(|| format!("Cannot read {}", path.display()))?;
    serde_json::from_slice(&bytes)
        .with_context(|| format!("Invalid pairing data in {}", path.display()))
}

pub fn load_store() -> Result<AgentStore> {
    read_store(&data_dir())
}

// Return whether the successful operation changed the roster, to avoid writing on every status poll.
fn transact<T>(dir: &Path, edit: impl FnOnce(&mut AgentStore) -> Result<(T, bool)>) -> Result<T> {
    let _lock = state_lock(dir)?;
    let mut store = read_store(dir)?;
    let (result, changed) = edit(&mut store)?;
    if changed {
        atomic_write(&dir.join(STORE_FILE), &serde_json::to_vec_pretty(&store)?)?;
    }
    Ok(result)
}

pub fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn generate_pair_token(ttl_secs: u64) -> Result<String> {
    Ok(pair_token(true, ttl_secs)?.token)
}

pub fn pair_token(refresh: bool, ttl_secs: u64) -> Result<PendingPairToken> {
    issue_pair_token(&data_dir(), refresh, ttl_secs)
}

fn issue_pair_token(dir: &Path, refresh: bool, ttl_secs: u64) -> Result<PendingPairToken> {
    transact(dir, |store| {
        if let Some(pending) = store
            .pending_pair
            .as_ref()
            .filter(|p| !refresh && p.expires_at_unix > now_unix() + 60)
        {
            return Ok((pending.clone(), false));
        }
        let pending = PendingPairToken::new(ttl_secs);
        store.pending_pair = Some(pending.clone());
        Ok((pending, true))
    })
}

pub fn authorize_client(pubkey: &str, name: String, token: &str) -> Result<bool> {
    authorize_at(&data_dir(), pubkey, name, token)
}

fn authorize_at(dir: &Path, pubkey: &str, name: String, token: &str) -> Result<bool> {
    transact(dir, |store| {
        let now = now_unix();
        let valid = store
            .pending_pair
            .as_ref()
            .is_some_and(|p| p.token == token && p.expires_at_unix > now);
        let known = store
            .clients
            .iter()
            .any(|c| c.pubkey_hex.eq_ignore_ascii_case(pubkey));
        if !valid {
            // A phone already proved its enrolled key. A stale invitation cannot
            // replace a different pending invitation or rewrite its enrollment time.
            return Ok((known, false));
        }
        store.pending_pair = None;
        store
            .clients
            .retain(|c| !c.pubkey_hex.eq_ignore_ascii_case(pubkey));
        store.clients.push(AuthorizedClient {
            pubkey_hex: pubkey.to_ascii_lowercase(),
            device_name: name,
            paired_at_unix: now,
            invitation: Some(invitation_id(token)),
        });
        Ok((true, true))
    })
}

pub fn revoke_client(dir: &Path, pubkey: &str, receipt: Option<&str>) -> Result<usize> {
    transact(dir, |store| {
        let before = store.clients.len();
        // An older browser tab must not revoke a later enrollment of the same key.
        store.clients.retain(|c| {
            !c.pubkey_hex.eq_ignore_ascii_case(pubkey)
                || receipt.is_some_and(|id| c.invitation.as_deref().unwrap_or_default() != id)
        });
        let removed = before - store.clients.len();
        Ok((removed, removed != 0))
    })
}

pub fn verify_ed25519_sig(pubkey_hex: &str, nonce_hex: &str, sig_hex: &str) -> bool {
    let Ok(pk_bytes) = hex::decode(pubkey_hex) else {
        return false;
    };
    let Ok(pk_arr): std::result::Result<[u8; 32], _> = pk_bytes.try_into() else {
        return false;
    };
    let Ok(vk) = VerifyingKey::from_bytes(&pk_arr) else {
        return false;
    };
    let Ok(nonce) = hex::decode(nonce_hex) else {
        return false;
    };
    let Ok(sig_bytes) = hex::decode(sig_hex) else {
        return false;
    };
    let Ok(sig_arr): std::result::Result<[u8; 64], _> = sig_bytes.try_into() else {
        return false;
    };
    let sig = Signature::from_bytes(&sig_arr);
    vk.verify(&nonce, &sig).is_ok()
}

pub fn hostname_str() -> String {
    sysinfo::System::host_name().unwrap_or_else(|| "BastionHost".into())
}

#[cfg(test)]
mod storage_tests {
    use super::*;

    fn fixture(interactive: bool) -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        open_identity(dir.path(), interactive).unwrap();
        dir
    }

    #[test]
    fn new_pairing_files_are_private() {
        let root = tempfile::tempdir().unwrap();
        let dir = root.path().join("agent");
        open_identity(&dir, true).unwrap();
        let image = dir.join("pair-qr.png");
        assert!(!image.exists());
        crate::write_qr_image(&image, &qrcode::QrCode::new("fixture").unwrap()).unwrap();
        assert!(fs::read(&image).unwrap().starts_with(b"\x89PNG\r\n\x1a\n"));
        #[cfg(unix)]
        for path in [
            &dir,
            &dir.join("agent-key.pem"),
            &dir.join(STORE_FILE),
            &image,
        ] {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(path.metadata().unwrap().permissions().mode() & 0o077, 0);
        }
    }

    #[test]
    fn unattended_starts_and_expired_setup_never_open_a_new_invitation() {
        let dir = fixture(false);
        let path = dir.path();
        for interactive in [false, true] {
            open_identity(path, interactive).unwrap();
            assert!(read_store(path).unwrap().pending_pair.is_none());
        }

        let expired = issue_pair_token(path, true, 0).unwrap();
        open_identity(path, true).unwrap();
        assert!(!authorize_at(path, "a", "Phone".into(), &expired.token).unwrap());
        let saved = read_store(path).unwrap().pending_pair.unwrap();
        assert!(saved.token == expired.token && saved.expires_at_unix == expired.expires_at_unix);
        let explicit = issue_pair_token(path, true, INVITATION_TTL).unwrap();
        assert!(explicit.token != expired.token);
    }

    #[test]
    fn lost_pairing_reply_can_retry_after_restart_without_changing_a_new_offer() {
        let dir = fixture(true);
        let path = dir.path();
        let first = read_store(path).unwrap().pending_pair.unwrap();
        open_identity(path, true).unwrap();
        assert!(authorize_at(path, "AB", "Phone".into(), &first.token).unwrap());
        let second = issue_pair_token(path, true, INVITATION_TTL).unwrap();
        let original = fs::read(path.join(STORE_FILE)).unwrap();
        open_identity(path, false).unwrap();
        assert!(authorize_at(path, "ab", "Retry".into(), &first.token).unwrap());
        assert!(!authorize_at(path, "cd", "Other".into(), &first.token).unwrap());
        assert!(fs::read(path.join(STORE_FILE)).unwrap() == original);

        // A later scan of a fresh code changes only this phone's receipt.
        assert!(authorize_at(path, "ab", "Phone".into(), &second.token).unwrap());
        let old = invitation_id(&first.token);
        assert_eq!(revoke_client(path, "ab", Some(&old)).unwrap(), 0);
        let store = read_store(path).unwrap();
        assert_eq!(store.clients.len(), 1);
        assert!(store.pending_pair.is_none());
        let current = invitation_id(&second.token);
        assert!(store.clients[0].invitation.as_ref() == Some(&current));
        assert_eq!(revoke_client(path, "AB", Some(&current)).unwrap(), 1);
        open_identity(path, true).unwrap();
        assert!(read_store(path).unwrap().pending_pair.is_none());
    }

    #[test]
    fn one_scan_wins_and_a_racing_retry_cannot_undo_revocation() {
        let dir = fixture(true);
        let path = dir.path();
        let offer = read_store(path).unwrap().pending_pair.unwrap();
        let barrier = std::sync::Barrier::new(2);
        let pair = |key| {
            barrier.wait();
            authorize_at(path, key, "Phone".into(), &offer.token).unwrap()
        };
        std::thread::scope(|scope| {
            let first = scope.spawn(|| pair("ab"));
            let second = pair("cd");
            assert_ne!(first.join().unwrap(), second);
        });
        let store = read_store(path).unwrap();
        assert!(store.pending_pair.is_none());
        assert_eq!(store.clients.len(), 1);
        let winner = &store.clients[0];
        assert!(winner.invitation == Some(invitation_id(&offer.token)));
        let next = issue_pair_token(path, true, INVITATION_TTL).unwrap();
        std::thread::scope(|scope| {
            scope.spawn(|| pair(&winner.pubkey_hex));
            barrier.wait();
            assert_eq!(revoke_client(path, &winner.pubkey_hex, None).unwrap(), 1);
        });
        open_identity(path, true).unwrap();
        let store = read_store(path).unwrap();
        assert!(store.clients.is_empty());
        assert!(store.pending_pair.unwrap().token == next.token);
        assert!(!authorize_at(path, &winner.pubkey_hex, "Phone".into(), &offer.token).unwrap());
    }

    #[test]
    fn concurrent_edits_keep_every_authorized_phone() {
        let dir = tempfile::tempdir().unwrap();
        let fingerprint = open_identity(dir.path(), false).unwrap().cert_sha256;
        let barrier = std::sync::Barrier::new(8);
        std::thread::scope(|scope| {
            for i in 0..8 {
                let path = dir.path();
                let start = &barrier;
                scope.spawn(move || {
                    start.wait();
                    transact(path, |store| {
                        store.clients.push(AuthorizedClient {
                            device_name: "Phone".into(),
                            pubkey_hex: format!("{i:064x}"),
                            paired_at_unix: 1,
                            invitation: None,
                        });
                        Ok(((), true))
                    })
                    .unwrap();
                });
            }
        });
        assert_eq!(
            open_identity(dir.path(), false).unwrap().cert_sha256,
            fingerprint
        );
        assert_eq!(read_store(dir.path()).unwrap().clients.len(), 8);
    }

    #[test]
    fn existing_roster_migrates_and_damage_cannot_silently_clear_it() {
        let dir = tempfile::tempdir().unwrap();
        let original = open_identity(dir.path(), false).unwrap().cert_sha256;
        let path = dir.path().join(STORE_FILE);
        let legacy = br#"{"clients":[{"device_name":"Fold","pubkey_hex":"abc","paired_at_unix":1}],"pending_pair":null}"#;
        fs::write(&path, legacy).unwrap();
        fs::remove_file(dir.path().join("pairing.lock")).unwrap();
        assert_eq!(
            open_identity(dir.path(), false).unwrap().cert_sha256,
            original
        );
        assert_eq!(fs::read(&path).unwrap(), legacy);
        fs::write(&path, b"truncated").unwrap();
        assert!(transact(dir.path(), |_| Ok(((), true))).is_err());
        assert!(open_identity(dir.path(), false).is_err());
        assert_eq!(fs::read(&path).unwrap(), b"truncated");
        fs::remove_file(&path).unwrap();
        assert!(open_identity(dir.path(), false).is_err());
        assert!(!path.exists());
    }

    #[test]
    fn missing_key_does_not_replace_the_pinned_host_certificate() {
        let dir = tempfile::tempdir().unwrap();
        open_identity(dir.path(), false).unwrap();
        let cert = dir.path().join("agent-cert.pem");
        let before = fs::read(&cert).unwrap();
        let key = dir.path().join("agent-key.pem");
        fs::remove_file(&key).unwrap();
        assert!(open_identity(dir.path(), false).is_err());
        assert_eq!(fs::read(&cert).unwrap(), before);
        assert!(!key.exists());
    }
}
