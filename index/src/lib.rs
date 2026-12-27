//! Immutable per-corpus index. Each input row contains the original UTF-8 text and one
//! space-separated reading per UTF-16 unit. Offsets always refer to the original text.
use std::collections::HashMap;
const RULES: [(&str, &str); 12] = [
    ("z", "zh"),
    ("c", "ch"),
    ("s", "sh"),
    ("l", "n"),
    ("f", "h"),
    ("r", "l"),
    ("k", "g"),
    ("an", "ang"),
    ("en", "eng"),
    ("in", "ing"),
    ("ian", "iang"),
    ("uan", "uang"),
];
const MAX_BYTES: usize = 4 * 1024 * 1024;
const MAX_ROWS: usize = 5000;
const MAX_UNITS: usize = 1024;
const MAX_QUERY: usize = 64;
fn digit(b: u8) -> u8 {
    match b {
        b'a'..=b'c' => b'2',
        b'd'..=b'f' => b'3',
        b'g'..=b'i' => b'4',
        b'j'..=b'l' => b'5',
        b'm'..=b'o' => b'6',
        b'p'..=b's' => b'7',
        b't'..=b'v' => b'8',
        b'w'..=b'z' => b'9',
        _ => b,
    }
}
fn variants(s: &str, mask: u16) -> Vec<String> {
    let mut out = vec![s.to_owned()];
    for (i, (short, long)) in RULES.iter().copied().enumerate().take(7) {
        if mask & (1 << i) == 0 {
            continue;
        }
        if let Some(t) = s.strip_prefix(long) {
            out.push(format!("{short}{t}"))
        } else if let Some(t) = s.strip_prefix(short) {
            out.push(format!("{long}{t}"))
        }
    }
    // Longest final wins, so enabling an/ang cannot also enable ian/iang or uan/uang.
    for (i, (short, long)) in RULES.iter().copied().enumerate().skip(7).rev() {
        let pair = if s.ends_with(long) {
            (long, short)
        } else if s.ends_with(short) {
            (short, long)
        } else {
            continue;
        };
        if mask & (1 << i) != 0 {
            for j in 0..out.len() {
                if let Some(t) = out[j].strip_suffix(pair.0) {
                    out.push(format!("{t}{}", pair.1))
                }
            }
        }
        break;
    }
    out
}
struct Row {
    text: String,
    tokens: Vec<u16>,
}
#[derive(Default)]
pub struct Index {
    rows: Vec<Row>,
    readings: Vec<Vec<String>>,
    starts: HashMap<u8, Vec<usize>>,
}
impl Index {
    pub fn build(data: &[u8], mask: u16) -> Option<Self> {
        if data.len() > MAX_BYTES || mask > 4095 {
            return None;
        }
        let mut index = Self::default();
        let mut dictionary = HashMap::new();
        for (id, line) in std::str::from_utf8(data).ok()?.lines().enumerate() {
            let (text, py) = line.split_once('\0')?;
            if id >= MAX_ROWS || text.is_empty() || text.encode_utf16().count() > MAX_UNITS {
                return None;
            }
            let mut tokens = Vec::new();
            let mut seen = [false; 128];
            for (offset, word) in py.split(' ').enumerate() {
                if offset >= MAX_UNITS || word.is_empty() || word.len() > 8 || !word.is_ascii() {
                    return None;
                }
                let key = if let Some(k) = dictionary.get(word) {
                    *k
                } else {
                    if dictionary.len() >= 8192 {
                        return None;
                    }
                    let k = index.readings.len() as u16;
                    let parts = if word.starts_with('+') {
                        variants(word.get(1..)?, mask)
                    } else {
                        vec![word.to_owned()]
                    };
                    if parts.iter().any(String::is_empty) {
                        return None;
                    }
                    index.readings.push(parts);
                    dictionary.insert(word, k);
                    k
                };
                for v in &index.readings[key as usize] {
                    let first = v.as_bytes()[0];
                    seen[first as usize] = true;
                    seen[digit(first) as usize] = true;
                }
                tokens.push(key);
            }
            if tokens.len() != text.encode_utf16().count() {
                return None;
            }
            for (b, used) in seen.iter().enumerate() {
                if *used {
                    index.starts.entry(b as u8).or_default().push(id);
                }
            }
            index.rows.push(Row {
                text: text.to_ascii_lowercase(),
                tokens,
            });
        }
        Some(index)
    }
    fn phonetic(&self, row: &Row, q: &[u8]) -> Option<(usize, usize)> {
        let t9 = q.iter().all(u8::is_ascii_digit);
        // Bit i means a suffix ending at this token matched the first i query letters.
        // Keep the original start as well for mixed initials/full readings and fuzzy pairs.
        let mut active = 1u64;
        let mut start = [0; MAX_QUERY];
        for (pos, &key) in row.tokens.iter().enumerate() {
            let mut next = 1u64;
            let mut offsets = [0; MAX_QUERY];
            start[0] = pos;
            while active != 0 {
                let i = active.trailing_zeros() as usize;
                active &= active - 1;
                for word in &self.readings[key as usize] {
                    for (j, b) in word.bytes().enumerate() {
                        if (if t9 { digit(b) } else { b }) != q[i + j] {
                            break;
                        }
                        let end = i + j + 1;
                        if end == q.len() {
                            return Some((start[i], pos + 1));
                        }
                        if j == 0 || j + 1 == word.len() {
                            next |= 1 << end;
                            offsets[end] = start[i];
                        }
                    }
                }
            }
            active = next;
            start = offsets;
        }
        None
    }
    pub fn find(&self, query: &str) -> Vec<i32> {
        let mut out = Vec::new();
        if query.is_empty() || query.encode_utf16().count() > MAX_QUERY {
            return out;
        }
        let q = query.to_ascii_lowercase();
        let ascii = q.bytes().all(|b| b.is_ascii_alphanumeric());
        let postings = self.starts.get(&q.as_bytes()[0]);
        for (id, row) in self.rows.iter().enumerate() {
            let span = if let Some(p) = row.text.find(&q) {
                let start = row.text[..p].encode_utf16().count();
                Some((start, start + q.encode_utf16().count()))
            } else if ascii && postings.is_some_and(|p| p.binary_search(&id).is_ok()) {
                self.phonetic(row, q.as_bytes())
            } else {
                None
            };
            if let Some((a, b)) = span {
                out.extend([id as i32, a as i32, b as i32]);
                if out.len() >= 600 {
                    break;
                }
            }
        }
        out
    }
}
#[cfg(target_os = "android")]
mod bridge;
#[cfg(test)]
mod tests {
    use super::*;
    fn index(mask: u16) -> Index {
        Index::build("😀重庆设置\0_ _ +chong +qing +she +zhi\n银行\0+yin +hang\nA+B.C\0a _ b _ c\n时间\0+shi +jian\n".as_bytes(),mask).unwrap()
    }
    #[test]
    fn utf16() {
        assert_eq!(index(0).find("重庆"), [0, 2, 4]);
        assert_eq!(index(0).find("😀"), [0, 0, 2]);
    }
    #[test]
    fn polyphones() {
        assert_eq!(index(0).find("chongqing"), [0, 2, 4]);
        assert_eq!(index(0).find("yinhang"), [1, 0, 2]);
        assert!(index(0).find("yinxing").is_empty())
    }
    #[test]
    fn initials_and_t9() {
        for s in ["SZ", "79", "743944", "shez"] {
            assert_eq!(index(0).find(s), [0, 4, 6])
        }
    }
    #[test]
    fn fuzzy() {
        assert!(index(0).find("si").is_empty());
        assert_eq!(index(4).find("si"), [3, 0, 1]);
        assert!(index(128).find("jiang").is_empty());
        assert_eq!(index(1024).find("jiang"), [3, 1, 2]);
        for (i, (a, b)) in RULES.iter().enumerate() {
            assert!(variants(a, 1 << i).contains(&b.to_string()));
            assert!(variants(b, 1 << i).contains(&a.to_string()));
        }
    }
    #[test]
    fn punctuation() {
        assert_eq!(index(0).find("a+b."), [2, 0, 4]);
        assert!(index(0).find(".*").is_empty())
    }
    #[test]
    fn limits() {
        assert!(index(0).find("").is_empty());
        assert!(index(0).find(&"a".repeat(65)).is_empty());
        assert!(Index::build(&[255], 0).is_none());
        assert!(Index::build(&vec![0; MAX_BYTES + 1], 0).is_none());
        assert!(Index::build(b"x\0+", 0).is_none());
        assert!(Index::build(b"a\0a\n".repeat(5001).as_slice(), 0).is_none());
        let row = format!("{}\0{}", "时".repeat(65), vec!["+shi"; 65].join(" "));
        assert_eq!(
            Index::build(row.as_bytes(), 0)
                .unwrap()
                .find(&"s".repeat(64)),
            [0, 0, 64]
        )
    }
}
