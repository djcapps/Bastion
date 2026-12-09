use anyhow::{anyhow, ensure, Context, Result};
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use rand::RngCore;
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
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct PendingPairToken {
    pub token: String,
    pub expires_at_unix: u64,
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

pub fn data_dir() -> PathBuf {
    if let Some(dir) = std::env::var_os("BASTION_DATA_DIR").filter(|dir| !dir.is_empty()) {
        return PathBuf::from(dir);
    }
    let base = dirs::home_dir().unwrap_or_else(|| PathBuf::from("."));
    base.join(".bastion")
}

pub fn load_or_create_identity() -> Result<AgentIdentity> {
    let dir = data_dir();
    open_identity(&dir)
}

fn open_identity(dir: &Path) -> Result<AgentIdentity> {
    fs::create_dir_all(dir)?;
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

    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let tls_config = rustls::ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()?
        .with_no_client_auth()
        .with_single_cert(certs, private_key)?;

    // Older installations may have created their certificate before their first pairing.
    // After migration, a missing authorization file must never become an empty roster.
    if !established {
        let path = dir.join(STORE_FILE);
        if path.try_exists()? {
            read_store(dir)?;
        } else {
            atomic_write(&path, &serde_json::to_vec_pretty(&AgentStore::default())?)?;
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

fn atomic_write(path: &Path, bytes: &[u8]) -> Result<()> {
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
    transact(&data_dir(), |store| {
        let now = now_unix();
        if let Some(pending) = store
            .pending_pair
            .as_ref()
            .filter(|p| !refresh && p.expires_at_unix > now + 60)
        {
            return Ok((pending.clone(), false));
        }
        let mut bytes = [0u8; 16];
        rand::thread_rng().fill_bytes(&mut bytes);
        let pending = PendingPairToken {
            token: hex::encode(bytes),
            expires_at_unix: now + ttl_secs,
        };
        store.pending_pair = Some(pending.clone());
        Ok((pending, true))
    })
}

pub fn authorize_client(pubkey: &str, name: String, token: &str) -> Result<bool> {
    transact(&data_dir(), |store| {
        let now = now_unix();
        let valid = store
            .pending_pair
            .as_ref()
            .is_some_and(|p| p.token == token && p.expires_at_unix >= now);
        let known = store
            .clients
            .iter()
            .any(|c| c.pubkey_hex.eq_ignore_ascii_case(pubkey));
        if !valid && !known {
            return Ok((false, false));
        }
        if valid {
            store.pending_pair = None;
        }
        store
            .clients
            .retain(|c| !c.pubkey_hex.eq_ignore_ascii_case(pubkey));
        store.clients.push(AuthorizedClient {
            pubkey_hex: pubkey.to_ascii_lowercase(),
            device_name: name,
            paired_at_unix: now,
        });
        Ok((true, true))
    })
}

pub fn revoke_client(pubkey: &str) -> Result<usize> {
    transact(&data_dir(), |store| {
        let before = store.clients.len();
        store
            .clients
            .retain(|c| !c.pubkey_hex.eq_ignore_ascii_case(pubkey));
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

    #[test]
    fn concurrent_edits_keep_every_authorized_phone() {
        let dir = tempfile::tempdir().unwrap();
        let fingerprint = open_identity(dir.path()).unwrap().cert_sha256;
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
                        });
                        Ok(((), true))
                    })
                    .unwrap();
                });
            }
        });
        assert_eq!(open_identity(dir.path()).unwrap().cert_sha256, fingerprint);
        assert_eq!(read_store(dir.path()).unwrap().clients.len(), 8);
    }

    #[test]
    fn existing_roster_migrates_and_damage_cannot_silently_clear_it() {
        let dir = tempfile::tempdir().unwrap();
        let original = open_identity(dir.path()).unwrap().cert_sha256;
        let path = dir.path().join(STORE_FILE);
        let legacy = br#"{"clients":[{"device_name":"Fold","pubkey_hex":"abc","paired_at_unix":1}],"pending_pair":null}"#;
        fs::write(&path, legacy).unwrap();
        fs::remove_file(dir.path().join("pairing.lock")).unwrap();
        assert_eq!(open_identity(dir.path()).unwrap().cert_sha256, original);
        assert_eq!(fs::read(&path).unwrap(), legacy);
        fs::write(&path, b"truncated").unwrap();
        assert!(transact(dir.path(), |_| Ok(((), true))).is_err());
        assert!(open_identity(dir.path()).is_err());
        assert_eq!(fs::read(&path).unwrap(), b"truncated");
        fs::remove_file(&path).unwrap();
        assert!(open_identity(dir.path()).is_err());
        assert!(!path.exists());
    }

    #[test]
    fn missing_key_does_not_replace_the_pinned_host_certificate() {
        let dir = tempfile::tempdir().unwrap();
        open_identity(dir.path()).unwrap();
        let cert = dir.path().join("agent-cert.pem");
        let before = fs::read(&cert).unwrap();
        let key = dir.path().join("agent-key.pem");
        fs::remove_file(&key).unwrap();
        assert!(open_identity(dir.path()).is_err());
        assert_eq!(fs::read(&cert).unwrap(), before);
        assert!(!key.exists());
    }
}
