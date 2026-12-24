//! File names arrive from another machine, so they are untrusted input.

use crate::{Error, Result};
use std::path::{Path, PathBuf};

/// Validates a relative '/'-separated path. Rejects anything that could leave
/// the download folder, and makes components legal on Windows too.
pub fn sanitize(name: &str) -> Result<PathBuf> {
    let bad = || Error::BadName(name.chars().take(80).collect());
    if name.is_empty() || name.len() > 2048 || name.starts_with('/') || name.contains('\0') {
        return Err(bad());
    }
    let mut out = PathBuf::new();
    for part in name.split('/') {
        if part.is_empty() || part == "." || part == ".." {
            return Err(bad());
        }
        let mut c: String = part
            .chars()
            .map(|ch| if ch.is_control() || r#"\:*?"<>|"#.contains(ch) { '_' } else { ch })
            .collect();
        c.truncate(c.trim_end_matches(['.', ' ']).len());
        if c.is_empty() {
            return Err(bad());
        }
        let stem = c.split('.').next().unwrap_or("").to_ascii_uppercase();
        let reserved = matches!(stem.as_str(), "CON" | "PRN" | "AUX" | "NUL")
            || (stem.len() == 4 && (stem.starts_with("COM") || stem.starts_with("LPT"))
                && stem.as_bytes()[3].is_ascii_digit());
        if reserved {
            c.insert(0, '_');
        }
        while c.len() > 240 {
            c.pop();
        }
        out.push(c);
    }
    Ok(out)
}

/// Moves `from` to `to`, or "name (1).ext", ... Never replaces an existing file.
pub fn place(from: &Path, to: &Path) -> Result<PathBuf> {
    if let Some(p) = to.parent() {
        std::fs::create_dir_all(p)?;
    }
    let stem = to.file_stem().unwrap_or_default().to_string_lossy().into_owned();
    let ext = to.extension().map(|e| format!(".{}", e.to_string_lossy())).unwrap_or_default();
    for n in 0..10_000 {
        let cand = if n == 0 { to.to_path_buf() } else { to.with_file_name(format!("{stem} ({n}){ext}")) };
        // create_new reserves the name atomically; the rename then replaces our own empty file.
        match std::fs::OpenOptions::new().write(true).create_new(true).open(&cand) {
            Ok(_) => {
                std::fs::rename(from, &cand)?;
                return Ok(cand);
            }
            Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => continue,
            Err(e) => return Err(e.into()),
        }
    }
    Err(Error::Other("too many files with the same name".into()))
}

/// Whether a link from another device may be opened: a web address and nothing
/// that a shell, a file manager or another program could act on.
pub fn web_link(url: &str) -> bool {
    let rest = ["https://", "http://"].iter().find_map(|p| url.get(..p.len()).filter(|s| s.eq_ignore_ascii_case(p)).map(|_| &url[p.len()..]));
    url.len() <= 4096
        && rest.is_some_and(|r| r.starts_with(|c: char| c.is_alphanumeric() || c == '['))
        && !url.chars().any(|c| c.is_whitespace() || c.is_control() || "\"<>\\^`{|}".contains(c))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn traversal_is_rejected() {
        for bad in ["", "/etc/passwd", "../x", "a/../../x", "a//b", "./a", "a/\0", "...", "a/ ./b"] {
            assert!(sanitize(bad).is_err(), "{bad:?}");
        }
    }

    #[test]
    fn names_become_portable() {
        assert_eq!(sanitize("Trip/día 1.jpg").unwrap(), Path::new("Trip/día 1.jpg"));
        assert_eq!(sanitize("..\\..\\x").unwrap(), Path::new(".._.._x"));
        assert_eq!(sanitize("C:evil").unwrap(), Path::new("C_evil"));
        assert_eq!(sanitize("nul.txt").unwrap(), Path::new("_nul.txt"));
        assert!(sanitize(&"é".repeat(400)).unwrap().as_os_str().len() <= 240);
    }

    #[test]
    fn duplicates_never_overwrite() {
        let d = tempfile::tempdir().unwrap();
        let dst = d.path().join("sub/a.txt");
        for (i, want) in ["a.txt", "a (1).txt", "a (2).txt"].iter().enumerate() {
            let src = d.path().join("part");
            std::fs::write(&src, i.to_string()).unwrap();
            let got = place(&src, &dst).unwrap();
            assert_eq!(got.file_name().unwrap().to_str().unwrap(), *want);
            assert_eq!(std::fs::read_to_string(got).unwrap(), i.to_string());
        }
    }

    #[test]
    fn only_web_links() {
        for ok in ["https://example.org", "http://a.b/c?d=e&f=%20#g", "HTTPS://Example.org/ü", "https://[::1]:80/"] {
            assert!(web_link(ok), "{ok}");
        }
        for bad in ["", "https://", "https:///etc", "file:///etc/passwd", "javascript:alert(1)", "-x", "https://-x", "https://a b", "https://a\n", "https://a\"b", "intent://x"] {
            assert!(!web_link(bad), "{bad}");
        }
        assert!(!web_link(&format!("https://a/{}", "b".repeat(4096))));
    }
}
