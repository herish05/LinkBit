//! Engine behind Mobile <-> Desktop. No UI and no Tauri dependency, so the same
//! code is driven by the desktop app, the `mdlink` CLI and the tests.

pub mod adb;
pub mod api;
pub mod channel;
pub mod discovery;
pub mod error;
pub mod identity;
pub mod media;
pub mod names;
pub mod node;
pub mod pairing;
pub mod select;
pub mod share;
pub mod store;
pub mod transfer;
pub mod wire;

pub use error::{Error, Result};
pub use node::{Event, Node, NodeConfig};
