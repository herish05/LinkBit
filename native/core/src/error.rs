use serde::Serialize;

pub type Result<T, E = Error> = std::result::Result<T, E>;

/// Every variant maps to a stable `code()` that the UIs translate into an
/// explanation and a recovery action.
#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("network error: {0}")]
    Io(#[from] std::io::Error),
    #[error("secure connection failed: {0}")]
    Tls(#[from] rustls::Error),
    #[error("database error: {0}")]
    Db(#[from] rusqlite::Error),
    #[error("malformed message: {0}")]
    Json(#[from] serde_json::Error),
    #[error("protocol violation: {0}")]
    Protocol(String),
    #[error("the other device speaks an incompatible protocol version")]
    Version,
    #[error("device identity does not match the one that was paired")]
    Identity,
    #[error("this device is not paired")]
    NotTrusted,
    #[error("pairing failed: {0}")]
    Pairing(String),
    #[error("device is not reachable")]
    Unreachable,
    #[error("the operation timed out")]
    Timeout,
    #[error("not enough free storage: {needed} bytes needed, {available} available")]
    Storage { needed: u64, available: u64 },
    #[error("unsafe or invalid file name: {0}")]
    BadName(String),
    #[error("{0}")]
    NotFound(String),
    #[error("{message}")]
    Remote { code: String, message: String },
    #[error("cancelled")]
    Cancelled,
    #[error("{0}")]
    Other(String),
}

impl Error {
    pub fn code(&self) -> &str {
        match self {
            Error::Io(e) if e.kind() == std::io::ErrorKind::StorageFull => "INSUFFICIENT_STORAGE",
            Error::Io(e) if e.kind() == std::io::ErrorKind::PermissionDenied => "PERMISSION_DENIED",
            Error::Io(e) if e.kind() == std::io::ErrorKind::NotFound => "NOT_FOUND",
            Error::Io(_) => "CONNECTION_LOST",
            Error::Tls(_) | Error::Identity => "AUTH_FAILED",
            Error::Db(_) => "DATABASE",
            Error::Json(_) | Error::Protocol(_) => "PROTOCOL",
            Error::Version => "VERSION",
            Error::NotTrusted => "NOT_TRUSTED",
            Error::Pairing(_) => "PAIRING_FAILED",
            Error::Unreachable => "UNREACHABLE",
            Error::Timeout => "TIMEOUT",
            Error::Storage { .. } => "INSUFFICIENT_STORAGE",
            Error::BadName(_) => "BAD_NAME",
            Error::NotFound(_) => "NOT_FOUND",
            Error::Remote { code, .. } => code,
            Error::Cancelled => "CANCELLED",
            Error::Other(_) => "INTERNAL",
        }
    }
}

impl Serialize for Error {
    fn serialize<S: serde::Serializer>(&self, s: S) -> std::result::Result<S::Ok, S::Error> {
        use serde::ser::SerializeStruct;
        let mut st = s.serialize_struct("Error", 2)?;
        st.serialize_field("code", self.code())?;
        st.serialize_field("message", &self.to_string())?;
        st.end()
    }
}
