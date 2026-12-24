//! Device identity and TLS. Each device has one self-signed P-256 certificate;
//! its SHA-256 *is* the device id. There is no CA: certificates are accepted at
//! the TLS layer only if the peer proves possession of the key, and the caller
//! then compares the fingerprint with the paired devices.

use crate::{Error, Result};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{ring, verify_tls13_signature, WebPkiSupportedAlgorithms};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{DigitallySignedStruct, DistinguishedName, SignatureScheme};
use sha2::{Digest, Sha256};
use std::sync::Arc;

pub fn fingerprint(cert_der: &[u8]) -> String {
    hex::encode(Sha256::digest(cert_der))
}

#[derive(Clone)]
pub struct Identity {
    pub id: String,
    cert: Vec<u8>,
    key: Vec<u8>,
    pub(crate) server: Arc<rustls::ServerConfig>,
    pub(crate) client: Arc<rustls::ClientConfig>,
}

impl Identity {
    pub fn generate() -> Result<Self> {
        let bad = |e: rcgen::Error| Error::Other(format!("cannot create identity: {e}"));
        let key = rcgen::KeyPair::generate().map_err(bad)?;
        let mut params = rcgen::CertificateParams::new(vec!["mdlink".into()]).map_err(bad)?;
        params.distinguished_name = rcgen::DistinguishedName::new();
        params.distinguished_name.push(rcgen::DnType::CommonName, "mdlink");
        let cert = params.self_signed(&key).map_err(bad)?;
        Self::from_der(cert.der().to_vec(), key.serialize_der())
    }

    // Upstream marks the ring provider deprecated only for lacking post-quantum key
    // exchange. aws-lc-rs would need CMake and NASM on every build machine.
    #[allow(deprecated)]
    pub fn from_der(cert: Vec<u8>, key: Vec<u8>) -> Result<Self> {
        let provider = Arc::new(ring::default_provider());
        let verifier = Arc::new(AnyKeyHolder(provider.signature_verification_algorithms));
        let chain = vec![CertificateDer::from(cert.clone())];
        let pk = || PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(key.clone()));
        let v13 = &[&rustls::version::TLS13];
        let mut server = rustls::ServerConfig::builder_with_provider(provider.clone())
            .with_protocol_versions(v13)?
            .with_client_cert_verifier(verifier.clone())
            .with_single_cert(chain.clone(), pk())?;
        // No resumption: every connection re-proves possession of the key, so
        // revoking a device takes effect immediately.
        server.send_tls13_tickets = 0;
        let mut client = rustls::ClientConfig::builder_with_provider(provider)
            .with_protocol_versions(v13)?
            .dangerous()
            .with_custom_certificate_verifier(verifier)
            .with_client_auth_cert(chain, pk())?;
        client.resumption = rustls::client::Resumption::disabled();
        client.enable_sni = false;
        Ok(Self {
            id: fingerprint(&cert),
            cert,
            key,
            server: Arc::new(server),
            client: Arc::new(client),
        })
    }

    pub fn cert_der(&self) -> &[u8] {
        &self.cert
    }
    pub fn key_der(&self) -> &[u8] {
        &self.key
    }
}

/// Accepts any certificate whose holder signs the handshake. Trust decisions
/// happen one layer up in `channel::Conn::{dial, accept}` and `node`.
#[derive(Debug)]
struct AnyKeyHolder(WebPkiSupportedAlgorithms);

impl AnyKeyHolder {
    fn tls12() -> rustls::Error {
        rustls::Error::General("TLS 1.2 is disabled".into())
    }
}

impl ServerCertVerifier for AnyKeyHolder {
    fn verify_server_cert(
        &self, _: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: &ServerName<'_>, _: &[u8], _: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }
    fn verify_tls12_signature(
        &self, _: &[u8], _: &CertificateDer<'_>, _: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        Err(Self::tls12())
    }
    fn verify_tls13_signature(
        &self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(m, c, d, &self.0)
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.supported_schemes()
    }
}

impl ClientCertVerifier for AnyKeyHolder {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }
    fn verify_client_cert(
        &self, _: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: UnixTime,
    ) -> Result<ClientCertVerified, rustls::Error> {
        Ok(ClientCertVerified::assertion())
    }
    fn verify_tls12_signature(
        &self, _: &[u8], _: &CertificateDer<'_>, _: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        Err(Self::tls12())
    }
    fn verify_tls13_signature(
        &self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(m, c, d, &self.0)
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.supported_schemes()
    }
}
