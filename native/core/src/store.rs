//! SQLite persistence. Holds public identities, preferences and history only;
//! private keys live with the operating system (see `node::load_identity`).

use crate::wire::DeviceInfo;
use crate::Result;
use rusqlite::{params, Connection, OptionalExtension};
use serde::Serialize;
use std::path::Path;
use std::sync::Mutex;

#[derive(Debug, Clone, Serialize)]
pub struct TrustedDevice {
    #[serde(flatten)]
    pub info: DeviceInfo,
    /// Local nickname, if the user renamed it.
    pub alias: Option<String>,
    pub paired_at: i64,
    pub last_seen: i64,
    pub auto_accept: bool,
    /// Last address that worked, "ip:port".
    #[serde(skip)]
    pub endpoint: Option<String>,
}

pub struct Store(Mutex<Connection>);

pub fn now() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

const COLS: &str = "id,name,kind,os,alias,paired_at,last_seen,auto_accept,endpoint";

fn row(r: &rusqlite::Row) -> rusqlite::Result<TrustedDevice> {
    Ok(TrustedDevice {
        info: DeviceInfo { id: r.get(0)?, name: r.get(1)?, kind: r.get(2)?, os: r.get(3)? },
        alias: r.get(4)?,
        paired_at: r.get(5)?,
        last_seen: r.get(6)?,
        auto_accept: r.get(7)?,
        endpoint: r.get(8)?,
    })
}

impl Store {
    pub fn open(path: &Path) -> Result<Self> {
        let c = Connection::open(path)?;
        c.execute_batch(
            "PRAGMA journal_mode=WAL;
             PRAGMA synchronous=NORMAL;
             CREATE TABLE IF NOT EXISTS devices(
               id TEXT PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL, os TEXT NOT NULL,
               alias TEXT, paired_at INTEGER NOT NULL, last_seen INTEGER NOT NULL,
               auto_accept INTEGER NOT NULL DEFAULT 0, endpoint TEXT);
             CREATE TABLE IF NOT EXISTS transfers(
               id TEXT PRIMARY KEY, created INTEGER NOT NULL, data TEXT NOT NULL);
             CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY, value TEXT NOT NULL);
             PRAGMA user_version=1;",
        )?;
        Ok(Self(Mutex::new(c)))
    }

    fn db(&self) -> std::sync::MutexGuard<'_, Connection> {
        self.0.lock().unwrap()
    }

    /// History is written without waiting for the disk: a full sync would also
    /// flush the file being received and freeze the transfer at 100%. A power cut
    /// may lose the last entries, so changes to trust go through here instead.
    fn durable(&self, sql: &str, args: impl rusqlite::Params) -> Result<()> {
        let db = self.db();
        db.execute_batch("PRAGMA synchronous=FULL")?;
        let r = db.execute(sql, args);
        db.execute_batch("PRAGMA synchronous=NORMAL")?;
        r?;
        Ok(())
    }

    pub fn trust(&self, d: &DeviceInfo) -> Result<()> {
        self.durable(
            "INSERT INTO devices(id,name,kind,os,paired_at,last_seen) VALUES(?1,?2,?3,?4,?5,?5)
             ON CONFLICT(id) DO UPDATE SET name=?2,kind=?3,os=?4,paired_at=?5,last_seen=?5",
            params![d.id, d.name, d.kind, d.os, now()],
        )
    }

    pub fn device(&self, id: &str) -> Result<Option<TrustedDevice>> {
        Ok(self.db()
            .query_row(&format!("SELECT {COLS} FROM devices WHERE id=?1"), [id], row)
            .optional()?)
    }

    pub fn devices(&self) -> Result<Vec<TrustedDevice>> {
        let db = self.db();
        let mut st = db.prepare(&format!("SELECT {COLS} FROM devices ORDER BY last_seen DESC"))?;
        let v = st.query_map([], row)?.collect::<rusqlite::Result<_>>()?;
        Ok(v)
    }

    pub fn forget(&self, id: &str) -> Result<()> {
        self.durable("DELETE FROM devices WHERE id=?1", [id])
    }

    pub fn seen(&self, d: &DeviceInfo, endpoint: Option<&str>) -> Result<()> {
        self.db().execute(
            "UPDATE devices SET name=?2, os=?3, last_seen=?4, endpoint=COALESCE(?5,endpoint) WHERE id=?1",
            params![d.id, d.name, d.os, now(), endpoint],
        )?;
        Ok(())
    }

    pub fn set_alias(&self, id: &str, alias: Option<&str>) -> Result<()> {
        self.db().execute("UPDATE devices SET alias=?2 WHERE id=?1", params![id, alias])?;
        Ok(())
    }

    pub fn set_auto_accept(&self, id: &str, on: bool) -> Result<()> {
        self.durable("UPDATE devices SET auto_accept=?2 WHERE id=?1", params![id, on])
    }

    pub fn save_transfer(&self, id: &str, created: i64, data: &str) -> Result<()> {
        self.db().execute(
            "INSERT INTO transfers VALUES(?1,?2,?3) ON CONFLICT(id) DO UPDATE SET data=?3",
            params![id, created, data],
        )?;
        Ok(())
    }

    /// Newest first.
    pub fn transfers(&self, limit: u32) -> Result<Vec<String>> {
        let db = self.db();
        let mut st = db.prepare("SELECT data FROM transfers ORDER BY created DESC LIMIT ?1")?;
        let v = st.query_map([limit], |r| r.get(0))?.collect::<rusqlite::Result<_>>()?;
        Ok(v)
    }

    pub fn delete_transfer(&self, id: &str) -> Result<()> {
        self.db().execute("DELETE FROM transfers WHERE id=?1", [id])?;
        Ok(())
    }

    pub fn setting(&self, key: &str) -> Result<Option<String>> {
        Ok(self.db()
            .query_row("SELECT value FROM settings WHERE key=?1", [key], |r| r.get(0))
            .optional()?)
    }

    pub fn set_setting(&self, key: &str, value: &str) -> Result<()> {
        self.db().execute(
            "INSERT INTO settings VALUES(?1,?2) ON CONFLICT(key) DO UPDATE SET value=?2",
            [key, value],
        )?;
        Ok(())
    }
}
