// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from Nearside (SecureLink and DirectChannel in core/). See NOTICE.

//! This computer's identity and the TLS 1.3 link to the phone app, with the phone's key pinned.
//!
//! Nearside's computer uses its adb RSA key; the phone pins whatever key the computer's certificate
//! carries (SHA-256 of its SubjectPublicKeyInfo), so Niro keeps its own P-256 key instead.

use std::io::Write;
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use anyhow::{Context, Result};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{WebPkiSupportedAlgorithms, verify_tls13_signature};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::{CertificateError, DigitallySignedStruct, SignatureScheme};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tokio::net::TcpStream;
use tokio_rustls::TlsConnector;
use tokio_rustls::client::TlsStream;

/// `~/.config/niro-control/phone`: this computer's key and the paired phones.
pub fn dir() -> PathBuf {
    dirs::config_dir().unwrap_or_else(|| PathBuf::from(".")).join("niro-control/phone")
}

/// A paired phone, as `phone-<id>.json` (`phone.json` from when there could only be one).
#[derive(Serialize, Deserialize, Debug, Clone, PartialEq)]
pub struct Paired {
    /// SHA-256 of the phone's SubjectPublicKeyInfo, in hex.
    pub key: String,
    pub model: String,
    /// What the phone calls itself ("Redmi 12"); empty until it said.
    #[serde(default)]
    pub name: String,
    /// Addresses to try when mDNS doesn't find the phone (its Tailscale IP, say): "ip" or "ip:port".
    #[serde(default)]
    pub hosts: Vec<String>,
    /// Where the phone was last reached.
    #[serde(default)]
    pub last: Option<String>,
    /// The owner's phone: it gets this computer's own data (relay, screen, servers, clipboard).
    #[serde(default)]
    pub owner: bool,
}

/// The phone app's fixed port (DirectServer.PORT), for an address given without one.
pub const PORT: u16 = 47821;

/// "ip" or "ip:port" (IPv4), as an address and port; None if it isn't one.
pub fn parse_host(host: &str) -> Option<(String, u16)> {
    let (ip, port) = match host.rsplit_once(':') {
        Some((ip, port)) => (ip, port.parse().ok()?),
        None => (host, PORT),
    };
    ip.parse::<std::net::Ipv4Addr>().ok().map(|ip| (ip.to_string(), port))
}

impl Paired {
    /// The key's start: what the phone announces itself by, and what the commands take.
    pub fn id(&self) -> &str {
        self.key.get(..16).unwrap_or(&self.key)
    }

    /// Every paired phone. Each has a file of its own: their links save where each was last, at any time.
    pub fn all(dir: &Path) -> Vec<Paired> {
        let mut files: Vec<PathBuf> = std::fs::read_dir(dir).into_iter().flatten().flatten().map(|f| f.path()).collect();
        files.retain(|f| f.extension().is_some_and(|e| e == "json") && f.file_name().is_some_and(|n| n.to_string_lossy().starts_with("phone")));
        // "phone-…" sorts before "phone.json": a phone in both is read from its own file.
        files.sort();
        let mut all: Vec<Paired> = files.iter().filter_map(|f| serde_json::from_slice(&std::fs::read(f).ok()?).ok()).collect();
        all.sort_by(|a, b| a.key.cmp(&b.key));
        all.dedup_by(|b, a| a.key == b.key);
        all
    }

    pub fn find(dir: &Path, id: &str) -> Option<Paired> {
        Paired::all(dir).into_iter().find(|p| p.id() == id)
    }

    /// Changes what is kept of a phone, read afresh; one forgotten meanwhile stays forgotten.
    pub fn update(dir: &Path, id: &str, change: impl FnOnce(&mut Paired)) -> Result<()> {
        let Some(before) = Paired::find(dir, id) else { return Ok(()) };
        let mut after = before.clone();
        change(&mut after);
        if after != before { after.save(dir) } else { Ok(()) }
    }

    pub fn save(&self, dir: &Path) -> Result<()> {
        write_private(&dir.join(format!("phone-{}.json", self.id())), &serde_json::to_vec_pretty(self)?)?;
        self.remove_old(dir)
    }

    pub fn forget(&self, dir: &Path) -> Result<()> {
        // The old file first: were it to stay behind, the phone would be back.
        self.remove_old(dir)?;
        match std::fs::remove_file(dir.join(format!("phone-{}.json", self.id()))) {
            Err(e) if e.kind() != std::io::ErrorKind::NotFound => Err(e.into()),
            _ => Ok(()),
        }
    }

    /// Takes `phone.json` away if it is this phone's.
    fn remove_old(&self, dir: &Path) -> Result<()> {
        let old = dir.join("phone.json");
        let same = std::fs::read(&old).ok().and_then(|b| serde_json::from_slice::<Paired>(&b).ok()).is_some_and(|p| p.key == self.key);
        if same {
            std::fs::remove_file(old)?;
        }
        Ok(())
    }
}

/// Written readable by this user only, replaced in one step.
pub(crate) fn write_private(path: &Path, bytes: &[u8]) -> Result<()> {
    let dir = path.parent().context("no folder")?;
    std::fs::create_dir_all(dir)?;
    let tmp = path.with_extension("tmp");
    let mut f = std::fs::OpenOptions::new().write(true).create(true).truncate(true).mode(0o600).open(&tmp)?;
    f.write_all(bytes)?;
    f.sync_all()?;
    std::fs::rename(&tmp, path)?;
    Ok(())
}

pub struct Identity {
    cert: CertificateDer<'static>,
    key: Vec<u8>,
    /// SHA-256 of this computer's SubjectPublicKeyInfo: what the phone pins.
    pub fingerprint: [u8; 32],
}

impl Identity {
    /// The key in `dir/key.pem`, made on first use. The certificate around it is made fresh each time.
    pub fn load_or_create(dir: &Path) -> Result<Identity> {
        let path = dir.join("key.pem");
        let key = match std::fs::read_to_string(&path) {
            Ok(pem) => rcgen::KeyPair::from_pem(&pem).context("key.pem is unreadable")?,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                let key = rcgen::KeyPair::generate()?;
                write_private(&path, key.serialize_pem().as_bytes())?;
                key
            }
            Err(e) => return Err(e.into()),
        };
        let mut params = rcgen::CertificateParams::new(Vec::<String>::new())?;
        params.distinguished_name.push(rcgen::DnType::CommonName, "Niro Control");
        let cert = params.self_signed(&key)?.der().clone();
        let fingerprint = spki_sha256(&cert).context("our own certificate")?;
        Ok(Identity { cert, key: key.serialize_der(), fingerprint })
    }
}

/// SHA-256 of a certificate's SubjectPublicKeyInfo (DER), as Java's `publicKey.encoded` hashes it.
pub fn spki_sha256(cert: &CertificateDer) -> Option<[u8; 32]> {
    let cert = webpki::EndEntityCert::try_from(cert).ok()?;
    Some(Sha256::digest(cert.subject_public_key_info().as_ref()).into())
}

/// Accepts the phone's certificate if its key is the pinned one (any key while pairing, where the
/// HMAC proofs do the checking), and records it. Its TLS signature is always checked.
#[derive(Debug)]
struct Pin {
    expected: Option<[u8; 32]>,
    seen: Mutex<Option<[u8; 32]>>,
    algs: WebPkiSupportedAlgorithms,
}

impl ServerCertVerifier for Pin {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _name: &ServerName<'_>,
        _ocsp: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        let key = spki_sha256(end_entity).ok_or(rustls::Error::InvalidCertificate(CertificateError::BadEncoding))?;
        if self.expected.is_some_and(|want| want != key) {
            return Err(rustls::Error::InvalidCertificate(CertificateError::ApplicationVerificationFailure));
        }
        *self.seen.lock().unwrap() = Some(key);
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        _: &[u8],
        _: &CertificateDer<'_>,
        _: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        Err(rustls::Error::General("TLS 1.3 only".into()))
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(message, cert, dss, &self.algs)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.algs.supported_schemes()
    }
}

/// TLS 1.3 to the phone app at `addr:port`, showing our certificate. With `expected`, any other phone
/// key is refused before a byte of data. Returns the link and the phone's key.
pub async fn connect(addr: &str, port: u16, id: &Identity, expected: Option<[u8; 32]>) -> Result<(TlsStream<TcpStream>, [u8; 32])> {
    let ip: std::net::IpAddr = addr.parse().context("not an IP address")?;
    let tcp = tokio::time::timeout(std::time::Duration::from_secs(5), TcpStream::connect((ip, port))).await??;
    over(tcp, ServerName::IpAddress(ip.into()), id, expected).await
}

/// The same TLS over a connection already made (through the relay: the name is not checked).
pub async fn over(tcp: TcpStream, name: ServerName<'static>, id: &Identity, expected: Option<[u8; 32]>) -> Result<(TlsStream<TcpStream>, [u8; 32])> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let pin = Arc::new(Pin { expected, seen: Mutex::new(None), algs: provider.signature_verification_algorithms });
    let config = rustls::ClientConfig::builder_with_provider(provider)
        .with_protocol_versions(&[&rustls::version::TLS13])?
        .dangerous()
        .with_custom_certificate_verifier(pin.clone())
        .with_client_auth_cert(vec![id.cert.clone()], PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(id.key.clone())))?;
    let tls = tokio::time::timeout(std::time::Duration::from_secs(5), TlsConnector::from(Arc::new(config)).connect(name, tcp)).await??;
    let phone = pin.seen.lock().unwrap().context("no phone key")?;
    Ok((tls, phone))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hosts() {
        assert_eq!(parse_host("100.1.2.3"), Some(("100.1.2.3".into(), PORT)));
        assert_eq!(parse_host("10.0.0.2:9"), Some(("10.0.0.2".into(), 9)));
        assert_eq!(parse_host("phone.local"), None);
        assert_eq!(parse_host("1.2.3.4:x"), None);
        // An older phone.json, without hosts, still loads.
        let old: Paired = serde_json::from_str(r#"{"key":"ab","model":"P"}"#).unwrap();
        assert!(old.hosts.is_empty() && old.last.is_none());
    }

    #[test]
    fn identity_is_stable_and_private() {
        let dir = std::env::temp_dir().join(format!("niro-phone-test-{}", std::process::id()));
        let a = Identity::load_or_create(&dir).unwrap();
        let b = Identity::load_or_create(&dir).unwrap();
        assert_eq!(a.fingerprint, b.fingerprint, "a fresh certificate keeps the key's fingerprint");
        use std::os::unix::fs::PermissionsExt;
        assert_eq!(std::fs::metadata(dir.join("key.pem")).unwrap().permissions().mode() & 0o777, 0o600);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn keeps_several_phones() {
        let dir = std::env::temp_dir().join(format!("niro-phone-several-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let (a, b) = ("a".repeat(64), "b".repeat(64));
        // The one phone an older Niro paired, then a second.
        std::fs::write(dir.join("phone.json"), format!(r#"{{"key":"{a}","model":"Old"}}"#)).unwrap();
        Paired { key: b.clone(), model: "New".into(), name: String::new(), hosts: vec![], last: None, owner: false }.save(&dir).unwrap();
        assert_eq!(Paired::all(&dir).iter().map(|p| p.model.as_str()).collect::<Vec<_>>(), ["Old", "New"]);

        // Saved again, the old one moves to a file of its own; the other is left alone.
        Paired::update(&dir, &a[..16], |p| p.name = "Redmi 12".into()).unwrap();
        assert!(!dir.join("phone.json").exists());
        assert_eq!(Paired::find(&dir, &a[..16]).unwrap().name, "Redmi 12");
        assert_eq!(Paired::all(&dir).len(), 2);

        Paired::find(&dir, &a[..16]).unwrap().forget(&dir).unwrap();
        Paired::update(&dir, &a[..16], |p| p.name = "back?".into()).unwrap();
        assert_eq!(Paired::all(&dir).iter().map(|p| p.model.as_str()).collect::<Vec<_>>(), ["New"]);
        std::fs::remove_dir_all(dir).unwrap();
    }

    /// A stand-in phone: TLS 1.3 with its own key. The pinned key passes, any other is refused.
    #[tokio::test]
    async fn pins_the_phone_key() {
        let phone = rcgen::KeyPair::generate().unwrap();
        let cert = rcgen::CertificateParams::new(Vec::<String>::new()).unwrap().self_signed(&phone).unwrap().der().clone();
        let phone_key = spki_sha256(&cert).unwrap();
        let config = rustls::ServerConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .with_protocol_versions(&[&rustls::version::TLS13])
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(vec![cert], PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(phone.serialize_der())))
            .unwrap();
        let acceptor = tokio_rustls::TlsAcceptor::from(Arc::new(config));
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            loop {
                let (tcp, _) = listener.accept().await.unwrap();
                let _ = acceptor.accept(tcp).await;
            }
        });
        let dir = std::env::temp_dir().join(format!("niro-phone-pin-{}", std::process::id()));
        let id = Identity::load_or_create(&dir).unwrap();
        let (_, seen) = connect("127.0.0.1", port, &id, None).await.unwrap();
        assert_eq!(seen, phone_key);
        assert!(connect("127.0.0.1", port, &id, Some(phone_key)).await.is_ok());
        assert!(connect("127.0.0.1", port, &id, Some([7; 32])).await.is_err());
        std::fs::remove_dir_all(dir).unwrap();
    }
}
