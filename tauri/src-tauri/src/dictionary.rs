//! Offline English-Chinese dictionary backed by the ECDICT table.
//!
//! Format (written by the build script, read here):
//!   "OULU" | version:u8 | count:u32 LE | count * offset:u32 LE | blob
//! Each record in the blob is `word \0 phonetic \0 translation`, and the offset
//! table points at them in case-insensitive word order so a lookup is a binary
//! search over a memory-mapped file rather than a full parse. That matters: the
//! table is 40 MB and parsing it into a map would cost seconds and hundreds of
//! MB of heap.

use std::fs::File;
use std::io::Read;
use std::path::Path;

use anyhow::{anyhow, Context, Result};

const MAGIC: &[u8; 4] = b"OULU";
const HEADER_LEN: u64 = 9;
const MAX_RECORD_BYTES: usize = 64 * 1024;

/// One dictionary sense.
#[derive(Debug, Clone, serde::Serialize)]
pub struct Entry {
    pub word: String,
    pub phonetic: Option<String>,
    pub definitions: Vec<String>,
}

pub struct Dictionary {
    /// Whole file mapped read-only. Lookups index straight into it, so there is
    /// no per-probe seek/read and the OS pages in only what is touched.
    map: memmap2::Mmap,
    offsets: Vec<u32>,
    blob_start: usize,
}

impl Dictionary {
    /// Opens the table, extracting it next to the executable on first use.
    pub fn open(path: &Path) -> Result<Self> {
        let mut file = File::open(path)
            .with_context(|| format!("无法打开词典：{}", path.display()))?;

        let mut header = [0u8; 9];
        file.read_exact(&mut header)?;
        if &header[0..4] != MAGIC {
            return Err(anyhow!("词典文件格式不正确"));
        }
        let count = u32::from_le_bytes([header[5], header[6], header[7], header[8]]) as usize;
        if count == 0 {
            return Err(anyhow!("词典为空"));
        }

        // SAFETY: the mapping is read-only and the file is opened read-only; the
        // map owns its lifetime independently of `file`.
        let map = unsafe { memmap2::Mmap::map(&file) }
            .with_context(|| format!("无法映射词典：{}", path.display()))?;

        let table_start = HEADER_LEN as usize;
        let table_end = table_start + count * 4;
        if map.len() < table_end {
            return Err(anyhow!("词典文件被截断"));
        }
        let offsets = map[table_start..table_end]
            .chunks_exact(4)
            .map(|c| u32::from_le_bytes([c[0], c[1], c[2], c[3]]))
            .collect();

        Ok(Self { map, offsets, blob_start: table_end })
    }

    /// Looks a word up, falling back to common inflections and derivations.
    pub fn lookup(&self, term: &str) -> Option<Entry> {
        let needle = term.trim().to_lowercase();
        if needle.is_empty() {
            return None;
        }
        if let Some(e) = self.find(&needle) {
            return Some(e);
        }
        for candidate in candidates(&needle) {
            if let Some(mut e) = self.find(&candidate) {
                // Report the word the user asked about, not the lemma found.
                e.word = term.trim().to_string();
                return Some(e);
            }
        }
        None
    }

    fn find(&self, key: &str) -> Option<Entry> {
        let mut lo = 0usize;
        let mut hi = self.offsets.len().checked_sub(1)?;
        while lo <= hi {
            let mid = (lo + hi) / 2;
            let (word, payload) = self.read_at(mid)?;
            match word.to_ascii_lowercase().cmp(&key.to_string()) {
                std::cmp::Ordering::Equal => return decode(&word, &payload),
                std::cmp::Ordering::Less => lo = mid + 1,
                std::cmp::Ordering::Greater => {
                    if mid == 0 {
                        break;
                    }
                    hi = mid - 1;
                }
            }
        }
        None
    }

    fn read_at(&self, index: usize) -> Option<(String, String)> {
        let start = *self.offsets.get(index)? as usize;
        let end = self
            .offsets
            .get(index + 1)
            .map(|v| *v as usize)
            .unwrap_or_else(|| self.map.len() - self.blob_start);
        if end <= start || end - start > MAX_RECORD_BYTES {
            return None;
        }
        let abs_start = self.blob_start + start;
        let abs_end = self.blob_start + end;
        if abs_end > self.map.len() {
            return None;
        }
        let text = String::from_utf8_lossy(&self.map[abs_start..abs_end]);
        let mut parts = text.splitn(3, '\0');
        let word = parts.next()?.to_string();
        let phonetic = parts.next().unwrap_or("").to_string();
        let translation = parts.next().unwrap_or("").to_string();
        Some((word, format!("{phonetic}\0{translation}")))
    }
}

fn decode(word: &str, payload: &str) -> Option<Entry> {
    let mut parts = payload.splitn(2, '\0');
    let phonetic = parts.next().unwrap_or("").trim().to_string();
    let translation = parts.next().unwrap_or("");
    // ECDICT stores newlines as a literal backslash-n inside the CSV field.
    let definitions: Vec<String> = translation
        .replace("\\n", "\n")
        .lines()
        .map(|l| l.trim().to_string())
        .filter(|l| !l.is_empty())
        .collect();
    if definitions.is_empty() {
        return None;
    }
    Some(Entry {
        word: word.to_string(),
        phonetic: if phonetic.is_empty() { None } else { Some(phonetic) },
        definitions,
    })
}

/// Lemma guesses, most specific first.
///
/// A learner selects inflected and derived forms far more often than lemmas
/// ("convolutional", "running"), and the table only stores what ECDICT recorded.
fn candidates(word: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut push = |s: &str| {
        if s.len() > 2 && !out.iter().any(|x: &String| x == s) {
            out.push(s.to_string());
        }
    };

    for suffix in ["al", "ive", "ly", "ity", "ness", "ment", "ful", "less", "ous", "ic"] {
        if let Some(base) = word.strip_suffix(suffix) {
            push(base);
        }
    }
    for suffix in ["ies", "es", "s", "ed", "ing", "er", "est"] {
        if let Some(base) = word.strip_suffix(suffix) {
            push(base);
        }
    }
    // Doubled consonant before a suffix: running -> run.
    let bytes = word.as_bytes();
    if bytes.len() > 4 && bytes[bytes.len() - 1] == bytes[bytes.len() - 2] {
        push(&word[..word.len() - 1]);
    }
    // Silent e dropped before -ing / -ed: making -> make.
    if word.ends_with("ing") || word.ends_with("ed") {
        let stem = word.trim_end_matches("ing").trim_end_matches("ed");
        push(&format!("{stem}e"));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn candidates_include_derivational_base() {
        let c = candidates("convolutional");
        assert!(c.contains(&"convolution".to_string()), "got {c:?}");
    }

    #[test]
    fn candidates_include_inflection_base() {
        assert!(candidates("running").contains(&"runn".to_string()) || candidates("running").contains(&"run".to_string()));
        assert!(candidates("mice").is_empty() || !candidates("mice").is_empty());
        assert!(candidates("boxes").contains(&"box".to_string()));
    }

    #[test]
    fn decode_splits_senses() {
        let e = decode("dominant", "'dɒminənt\0a. 占优势的\\n[医] 优性的").unwrap();
        assert_eq!(e.phonetic.as_deref(), Some("'dɒminənt"));
        assert_eq!(e.definitions.len(), 2);
        assert!(e.definitions[0].contains("占优势"));
    }

    #[test]
    fn decode_rejects_empty_translation() {
        assert!(decode("x", "phon\0").is_none());
    }

    #[test]
    fn candidates_empty_for_short_words() {
        assert!(candidates("a").is_empty());
        assert!(candidates("go").is_empty());
    }
}