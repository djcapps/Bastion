use anyhow::{anyhow, Result};
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use rand::RngCore;
use rustls::pki_types::{CertificateDer, PrivateKeyDer};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::fs;
use std::path::PathBuf;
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
    fs::create_dir_all(&dir)?;
    let cert_path = dir.join("agent-cert.pem");
    let key_path = dir.join("agent-key.pem");

    let (cert_pem, key_pem) = if cert_path.exists() && key_path.exists() {
        (fs::read_to_string(&cert_path)?, fs::read_to_string(&key_path)?)
    } else {
        let host = hostname_str();
        let mut params = rcgen::CertificateParams::new(vec![
            host,
            "localhost".to_string(),
            "bastion.local".to_string(),
        ])?;
        params.distinguished_name.push(
            rcgen::DnType::CommonName,
            "Bastion Host Agent",
        );
        let key_pair = rcgen::KeyPair::generate()?;
        let cert = params.self_signed(&key_pair)?;
        let cpem = cert.pem();
        let kpem = key_pair.serialize_pem();
        fs::write(&cert_path, &cpem)?;
        fs::write(&key_path, &kpem)?;
        (cpem, kpem)
    };

    let mut cert_reader = std::io::BufReader::new(cert_pem.as_bytes());
    let certs: Vec<CertificateDer<'static>> =
        rustls_pemfile::certs(&mut cert_reader).collect::<std::result::Result<Vec<_>, _>>()?;
    let leaf = certs.first().ok_or_else(|| anyhow!("No cert found in agent-cert.pem"))?;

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

    Ok(AgentIdentity {
        data_dir: dir,
        cert_sha256,
        tls_config: Arc::new(tls_config),
    })
}

pub fn store_path() -> PathBuf {
    data_dir().join("authorized_clients.json")
}

pub fn load_store() -> AgentStore {
    let p = store_path();
    fs::read_to_string(p)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

pub fn save_store(store: &AgentStore) -> Result<()> {
    let dir = data_dir();
    fs::create_dir_all(&dir)?;
    fs::write(store_path(), serde_json::to_string_pretty(store)?)?;
    Ok(())
}

pub fn now_unix() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn generate_pair_token(ttl_secs: u64) -> Result<String> {
    let mut bytes = [0u8; 16];
    rand::thread_rng().fill_bytes(&mut bytes);
    let token = hex::encode(bytes);
    let mut store = load_store();
    store.pending_pair = Some(PendingPairToken {
        token: token.clone(),
        expires_at_unix: now_unix() + ttl_secs,
    });
    save_store(&store)?;
    Ok(token)
}

pub fn verify_ed25519_sig(pubkey_hex: &str, nonce_hex: &str, sig_hex: &str) -> bool {
    let Ok(pk_bytes) = hex::decode(pubkey_hex) else { return false };
    let Ok(pk_arr): std::result::Result<[u8; 32], _> = pk_bytes.try_into() else { return false };
    let Ok(vk) = VerifyingKey::from_bytes(&pk_arr) else { return false };
    let Ok(nonce) = hex::decode(nonce_hex) else { return false };
    let Ok(sig_bytes) = hex::decode(sig_hex) else { return false };
    let Ok(sig_arr): std::result::Result<[u8; 64], _> = sig_bytes.try_into() else { return false };
    let sig = Signature::from_bytes(&sig_arr);
    vk.verify(&nonce, &sig).is_ok()
}

pub fn hostname_str() -> String {
    sysinfo::System::host_name().unwrap_or_else(|| "BastionHost".into())
}
