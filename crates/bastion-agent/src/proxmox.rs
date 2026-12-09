use bastion_proto::{ProxmoxCluster, ProxmoxGuest, ProxmoxNode, ProxmoxStatus};
use reqwest::header::{HeaderValue, AUTHORIZATION};
use serde::Deserialize;
use std::collections::{BTreeMap, HashSet};
use std::io::ErrorKind;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};
use tokio::fs;
use tokio::sync::Mutex;

const REFRESH_INTERVAL: Duration = Duration::from_secs(20);
const INVALID_INVENTORY: &str = "Proxmox returned an invalid cluster inventory.";

#[derive(Deserialize)]
struct Connector {
    name: String,
    url: String,
    token_id: String,
    token_secret_file: PathBuf,
    ca_file: Option<PathBuf>,
}

struct Cache {
    checked: Option<Instant>,
    fetching: bool,
    value: Option<ProxmoxCluster>,
}

static CACHE: Mutex<Cache> = Mutex::const_new(Cache {
    checked: None,
    fetching: false,
    value: None,
});

// All authenticated phone connections share this refresh. A slow PVE request never
// blocks the terminal handshake or host telemetry. Read config anew on each poll.
pub async fn snapshot() -> Option<ProxmoxCluster> {
    let mut cache = CACHE.lock().await;
    if cache.fetching
        || cache
            .checked
            .is_some_and(|t| t.elapsed() < REFRESH_INTERVAL)
    {
        return cache.value.clone();
    }
    let dir = crate::config::data_dir();
    let path = dir.join("proxmox.json");
    match fs::read(&path).await {
        Err(err) if err.kind() == ErrorKind::NotFound => cache.value = None,
        Err(_) => {
            cache.value = Some(unavailable(
                "Proxmox",
                "Cannot read the agent's proxmox.json.",
            ))
        }
        Ok(bytes) => match serde_json::from_slice::<Connector>(&bytes) {
            Ok(config) if !config.name.trim().is_empty() => {
                if cache
                    .value
                    .as_ref()
                    .is_none_or(|value| value.name != config.name)
                {
                    cache.value = Some(ProxmoxCluster {
                        name: config.name.clone(),
                        status: ProxmoxStatus::Loading,
                        nodes: vec![],
                        message: None,
                    });
                }
                cache.fetching = true;
                tokio::spawn(async move {
                    let value = match fetch(&config, &dir).await {
                        Ok(nodes) => ProxmoxCluster {
                            name: config.name,
                            status: ProxmoxStatus::Ready,
                            message: None,
                            nodes,
                        },
                        Err(message) => unavailable(&config.name, message),
                    };
                    let mut cache = CACHE.lock().await;
                    cache.value = Some(value);
                    cache.fetching = false;
                });
            }
            _ => {
                cache.value = Some(unavailable(
                    "Proxmox",
                    "Check the agent's proxmox.json configuration.",
                ))
            }
        },
    }
    cache.checked = Some(Instant::now());
    cache.value.clone()
}

fn unavailable(name: &str, message: &str) -> ProxmoxCluster {
    ProxmoxCluster {
        name: name.to_owned(),
        status: ProxmoxStatus::Unavailable,
        message: Some(message.to_owned()),
        nodes: vec![],
    }
}

fn resources_url(origin: &str) -> Result<reqwest::Url, &'static str> {
    let error = "Set url to the HTTPS origin of a Proxmox node.";
    let mut url = reqwest::Url::parse(origin).map_err(|_| error)?;
    if url.scheme() != "https"
        || url.host().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.path() != "/"
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return Err(error);
    }
    url.set_path("/api2/json/cluster/resources");
    Ok(url)
}

async fn fetch(config: &Connector, dir: &Path) -> Result<Vec<ProxmoxNode>, &'static str> {
    let url = resources_url(&config.url)?;
    let secret = fs::read_to_string(dir.join(&config.token_secret_file))
        .await
        .map_err(|_| "Cannot read the Proxmox token secret file.")?;
    let secret = secret.trim_end_matches(['\r', '\n']);
    if secret.is_empty()
        || !config.token_id.contains('!')
        || !config.token_id.contains('@')
        || config.token_id.contains('=')
        || !config
            .token_id
            .bytes()
            .chain(secret.bytes())
            .all(|b| b.is_ascii_graphic())
    {
        return Err("Check the Proxmox token ID and secret file.");
    }
    let mut authorization =
        HeaderValue::from_str(&format!("PVEAPIToken={}={}", config.token_id, secret))
            .map_err(|_| "Invalid Proxmox API token.")?;
    authorization.set_sensitive(true);
    let mut client = reqwest::Client::builder()
        .https_only(true)
        .redirect(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(2))
        .timeout(Duration::from_secs(5));
    if let Some(path) = &config.ca_file {
        let pem = fs::read(dir.join(path))
            .await
            .map_err(|_| "Cannot read the Proxmox CA file.")?;
        let error = "The Proxmox CA file must contain a PEM certificate.";
        let roots = reqwest::Certificate::from_pem_bundle(&pem).map_err(|_| error)?;
        if roots.is_empty() {
            return Err(error);
        }
        for root in roots {
            client = client.add_root_certificate(root);
        }
    }
    let mut response = client
        .build()
        .map_err(|_| "Cannot configure the Proxmox TLS connection.")?
        .get(url)
        .header(AUTHORIZATION, authorization)
        .send()
        .await
        .map_err(|_| "Cannot reach Proxmox. Check the network, node name and TLS certificate.")?;
    match response.status() {
        reqwest::StatusCode::OK => {}
        reqwest::StatusCode::UNAUTHORIZED | reqwest::StatusCode::FORBIDDEN => {
            return Err("Proxmox denied access. Check the API token and its audit permissions.")
        }
        _ => return Err("The Proxmox cluster resources endpoint is unavailable."),
    }
    let mut bytes = Vec::new();
    while let Some(part) = response.chunk().await.map_err(|_| INVALID_INVENTORY)? {
        if bytes.len() + part.len() > 4 * 1024 * 1024 {
            return Err("Proxmox inventory exceeds 4 MiB.");
        }
        bytes.extend_from_slice(&part);
    }
    inventory(&bytes)
}

#[derive(Deserialize)]
struct Resources {
    data: Vec<Resource>,
}

#[derive(Deserialize)]
struct Resource {
    #[serde(rename = "type")]
    kind: String,
    node: Option<String>,
    status: Option<String>,
    name: Option<String>,
    vmid: Option<u32>,
    template: Option<serde_json::Value>,
}

fn inventory(bytes: &[u8]) -> Result<Vec<ProxmoxNode>, &'static str> {
    let resources = serde_json::from_slice::<Resources>(bytes).map_err(|_| INVALID_INVENTORY)?;
    let mut nodes = BTreeMap::new();
    let mut guest_ids = HashSet::new();
    for row in resources.data {
        if !matches!(row.kind.as_str(), "node" | "qemu" | "lxc") {
            continue;
        }
        let node = row
            .node
            .filter(|n| !n.is_empty())
            .ok_or(INVALID_INVENTORY)?;
        let group = nodes.entry(node.clone()).or_insert_with(|| ProxmoxNode {
            name: node,
            status: "unknown".to_owned(),
            guests: Vec::new(),
        });
        let status = row.status.unwrap_or_else(|| "unknown".to_owned());
        if row.kind == "node" {
            group.status = status;
        } else {
            let vmid = row.vmid.ok_or(INVALID_INVENTORY)?;
            if !guest_ids.insert(vmid) {
                return Err(INVALID_INVENTORY);
            }
            let template = match row.template {
                None => false,
                Some(serde_json::Value::Bool(b)) => b,
                Some(v) if v.as_u64() == Some(1) => true,
                Some(v) if v.as_u64() == Some(0) => false,
                _ => return Err(INVALID_INVENTORY),
            };
            group.guests.push(ProxmoxGuest {
                vmid,
                name: row
                    .name
                    .filter(|n| !n.is_empty())
                    .unwrap_or_else(|| vmid.to_string()),
                kind: row.kind,
                status,
                template,
            });
        }
    }
    if nodes.is_empty() {
        return Err("No Proxmox nodes are visible. Check the token's audit permissions.");
    }
    for node in nodes.values_mut() {
        node.guests.sort_unstable_by_key(|g| g.vmid);
    }
    Ok(nodes.into_values().collect())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn groups_resources_by_current_owner_and_keeps_empty_nodes() {
        let mut sample = json!({"data":[
            {"type":"qemu","node":"east","vmid":103,"name":"dns","status":"running"},
            {"type":"lxc","node":"east","vmid":102,"name":"build","status":"stopped","template":1},
            {"type":"node","node":"west","status":"offline"},
            {"type":"storage","node":"east","status":"available"},
            {"type":"node","node":"east","status":"online"}
        ]});
        let original = inventory(&serde_json::to_vec(&sample).unwrap()).unwrap();
        assert_eq!(original.len(), 2);
        assert_eq!(
            (original[0].name.as_str(), original[0].status.as_str()),
            ("east", "online")
        );
        assert_eq!(
            original[0]
                .guests
                .iter()
                .map(|g| g.vmid)
                .collect::<Vec<_>>(),
            [102, 103]
        );
        assert!(original[0].guests[0].template);
        assert_eq!(original[0].guests[0].kind, "lxc");
        assert!(original[1].guests.is_empty());
        sample["data"][0]["node"] = json!("west");
        let moved = inventory(&serde_json::to_vec(&sample).unwrap()).unwrap();
        assert_eq!(moved[0].guests.len(), 1);
        assert_eq!(moved[1].guests[0].vmid, 103);
    }

    #[test]
    fn distinguishes_empty_nodes_from_an_invisible_or_broken_cluster() {
        for bad in [
            json!({"message":"denied"}),
            json!({"data":[]}),
            json!({"data":[{"type":"qemu","node":"a","name":"missing ID"}]}),
        ] {
            assert!(inventory(&serde_json::to_vec(&bad).unwrap()).is_err());
        }
        let empty =
            inventory(br#"{"data":[{"type":"node","node":"a","status":"online"}]}"#).unwrap();
        assert_eq!(empty.len(), 1);
        assert!(empty[0].guests.is_empty());
    }

    #[test]
    fn only_accepts_https_node_origins() {
        for bad in [
            "http://pve:8006",
            "https://user@pve:8006",
            "https://pve/?token=test",
            "https://pve/api2/json",
            "https://pve/#fragment",
        ] {
            assert!(resources_url(bad).is_err());
        }
        assert_eq!(
            resources_url("https://pve:8006").unwrap().as_str(),
            "https://pve:8006/api2/json/cluster/resources"
        );
    }

    #[tokio::test]
    async fn verified_tls_token_request_handles_denial_and_redirect_without_exposing_response() {
        use rustls::pki_types::PrivatePkcs8KeyDer;
        use std::sync::Arc;
        use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
        use tokio::net::TcpListener;
        use tokio_rustls::TlsAcceptor;

        let dir = tempfile::tempdir().unwrap();
        let identity = rcgen::generate_simple_self_signed(vec!["127.0.0.1".into()]).unwrap();
        let key = PrivatePkcs8KeyDer::from(identity.key_pair.serialize_der()).into();
        #[allow(deprecated)] // The agent uses rustls' ring provider.
        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let tls = rustls::ServerConfig::builder_with_provider(provider)
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(vec![identity.cert.der().clone()], key)
            .unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("https://{}", listener.local_addr().unwrap());
        let mut cfg = Connector {
            name: "Fixture".into(),
            url: url.clone(),
            token_id: "fixture@pve!phone".into(),
            token_secret_file: "token".into(),
            ca_file: None,
        };
        fs::write(dir.path().join("token"), "fixture-only\n")
            .await
            .unwrap();
        fs::write(dir.path().join("ca.pem"), identity.cert.pem())
            .await
            .unwrap();
        let server = tokio::spawn(async move {
            let acceptor = TlsAcceptor::from(Arc::new(tls));
            let (socket, _) = listener.accept().await.unwrap();
            assert!(acceptor.accept(socket).await.is_err()); // Untrusted certificate
            for status in ["200 OK", "403 Forbidden", "302 Found"] {
                let (socket, _) = listener.accept().await.unwrap();
                let mut conn = BufReader::new(acceptor.accept(socket).await.unwrap());
                let mut line = String::new();
                conn.read_line(&mut line).await.unwrap();
                assert_eq!(line, "GET /api2/json/cluster/resources HTTP/1.1\r\n");
                let mut has_token = false;
                loop {
                    line.clear();
                    assert!(conn.read_line(&mut line).await.unwrap() > 0);
                    if line == "\r\n" {
                        break;
                    }
                    if let Some((key, value)) = line.split_once(':') {
                        if key.eq_ignore_ascii_case("authorization") {
                            has_token =
                                value.trim() == "PVEAPIToken=fixture@pve!phone=fixture-only";
                        }
                    }
                }
                assert!(has_token);
                let body = if status.starts_with("200") {
                    r#"{"data":[{"type":"node","node":"lab","status":"online"}]}"#
                } else {
                    "private server detail"
                };
                let response = format!("HTTP/1.1 {status}\r\nContent-Length: {}\r\nLocation: {url}/other\r\nConnection: close\r\n\r\n{body}",body.len());
                conn.get_mut().write_all(response.as_bytes()).await.unwrap();
                conn.get_mut().shutdown().await.unwrap();
            }
        });
        let untrusted = fetch(&cfg, dir.path()).await.unwrap_err();
        assert!(untrusted.contains("TLS"));
        cfg.ca_file = Some("ca.pem".into());
        assert_eq!(fetch(&cfg, dir.path()).await.unwrap()[0].name, "lab");
        let denied = fetch(&cfg, dir.path()).await.unwrap_err();
        assert!(denied.contains("denied access"));
        let redirected = fetch(&cfg, dir.path()).await.unwrap_err();
        assert!(redirected.contains("endpoint is unavailable"));
        server.await.unwrap();
    }
}
