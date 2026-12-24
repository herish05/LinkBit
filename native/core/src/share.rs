//! The folders this computer lets paired devices browse. Paths on the wire are
//! "<root index>/<relative path>" and are resolved strictly inside a root.

use crate::wire::FsEntry;
use crate::{Error, Result};
use std::path::{Path, PathBuf};

fn modified(m: &std::fs::Metadata) -> i64 {
    m.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map_or(0, |d| d.as_millis() as i64)
}

pub fn resolve(roots: &[PathBuf], path: &str) -> Result<PathBuf> {
    let nf = || Error::NotFound("that file is not shared".into());
    let (idx, rel) = path.split_once('/').unwrap_or((path, ""));
    let root = idx.parse::<usize>().ok().and_then(|i| roots.get(i)).ok_or_else(nf)?;
    let root = root.canonicalize().map_err(|_| nf())?;
    // Canonicalising resolves both ".." and symlinks before the containment check.
    let full = root.join(rel).canonicalize().map_err(|_| nf())?;
    if full.starts_with(&root) { Ok(full) } else { Err(nf()) }
}

pub fn list(roots: &[PathBuf], path: &str) -> Result<Vec<FsEntry>> {
    if path.is_empty() {
        return Ok(roots.iter().enumerate().filter(|(_, r)| r.is_dir()).map(|(i, r)| FsEntry {
            name: r.file_name().unwrap_or(r.as_os_str()).to_string_lossy().into_owned(),
            path: i.to_string(), dir: true, size: 0, modified: 0,
        }).collect());
    }
    let dir = resolve(roots, path)?;
    let mut out: Vec<FsEntry> = std::fs::read_dir(dir)?
        .filter_map(|e| e.ok())
        .filter(|e| !e.file_name().to_string_lossy().starts_with('.'))
        .filter_map(|e| {
            let m = std::fs::metadata(e.path()).ok()?;
            let name = e.file_name().into_string().ok()?;
            Some(FsEntry { path: format!("{path}/{name}"), name, dir: m.is_dir(), size: if m.is_dir() { 0 } else { m.len() }, modified: modified(&m) })
        })
        .take(20_000)
        .collect();
    out.sort_by(|a, b| b.dir.cmp(&a.dir).then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase())));
    Ok(out)
}

/// Expands files and folders into (absolute path, relative wire name, size).
pub fn walk(paths: &[PathBuf]) -> Result<Vec<(PathBuf, String, u64)>> {
    fn go(p: &Path, name: String, out: &mut Vec<(PathBuf, String, u64)>) -> Result<()> {
        if out.len() >= 50_000 {
            return Err(Error::Other("too many files for one transfer (limit 50,000)".into()));
        }
        let m = std::fs::metadata(p)?;
        if m.is_dir() {
            let mut kids: Vec<_> = std::fs::read_dir(p)?.filter_map(|e| e.ok()).collect();
            kids.sort_by_key(|e| e.file_name());
            for k in kids {
                // Links inside folders are skipped: they may loop or lead outside.
                if k.file_type().is_ok_and(|t| !t.is_symlink()) {
                    go(&k.path(), format!("{name}/{}", k.file_name().to_string_lossy()), out)?;
                }
            }
        } else if m.is_file() {
            out.push((p.to_path_buf(), name, m.len()));
        }
        Ok(())
    }
    let mut out = vec![];
    for p in paths {
        let name = p.file_name().ok_or_else(|| Error::BadName(p.display().to_string()))?;
        go(p, name.to_string_lossy().into_owned(), &mut out)?;
    }
    if out.is_empty() {
        return Err(Error::NotFound("there are no files to send".into()));
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cannot_escape_the_shared_folder() {
        let d = tempfile::tempdir().unwrap();
        let root = d.path().join("pub");
        std::fs::create_dir_all(root.join("in")).unwrap();
        std::fs::write(d.path().join("secret"), "x").unwrap();
        std::fs::write(root.join("in/ok.txt"), "ok").unwrap();
        let roots = [root.clone()];
        assert!(resolve(&roots, "0/in/ok.txt").is_ok());
        for bad in ["0/../secret", "0//etc/passwd", "1/x", "x", "0/in/../../secret"] {
            assert!(resolve(&roots, bad).is_err(), "{bad}");
        }
        #[cfg(unix)]
        {
            std::os::unix::fs::symlink(d.path().join("secret"), root.join("link")).unwrap();
            assert!(resolve(&roots, "0/link").is_err());
        }
        assert_eq!(list(&roots, "0").unwrap()[0].path, "0/in");
        assert_eq!(walk(&[root]).unwrap()[0].1, "pub/in/ok.txt");
    }
}
