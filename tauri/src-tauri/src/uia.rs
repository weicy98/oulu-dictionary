//! Reads the focused application's text selection through UI Automation.
//!
//! Key discovery from the prototype: in browsers the focused node is an inner
//! Group, and the Document that implements IUIAutomationTextPattern is several
//! parents up. `RawViewWalker` does not reach it; `ControlViewWalker` does.
//! Anything that walks the wrong view will read an empty selection forever.
//!
//! UI Automation is COM and must run on a thread that initialised it. Every call
//! here happens on the capture thread, never on the webview thread.

use uiautomation::patterns::UITextPattern;
use uiautomation::UIAutomation;

/// How far up the control view to look for a text-capable ancestor.
const MAX_ANCESTOR_HOPS: usize = 8;

/// Longest selection treated as a dictionary headword.
///
/// Longer selections are prose: a dictionary lookup cannot answer them, and the
/// popup's fixed layout cannot show them well.
const MAX_PHRASE_WORDS: usize = 4;

/// Character budget for a Latin headword or short phrase, which may legitimately
/// be longer ("in terms of", "well-known").
const MAX_PHRASE_CHARS: usize = 48;

/// Outcome of a capture, including why nothing was read.
#[derive(Debug, Clone, serde::Serialize)]
pub struct CaptureResult {
    pub text: Option<String>,
    /// Human readable reason when `text` is None.
    pub reason: Option<String>,
    /// Which ancestor level provided the pattern, for diagnostics.
    pub hop: Option<usize>,
}

impl CaptureResult {
    fn ok(text: String, hop: usize) -> Self {
        Self { text: Some(text), reason: None, hop: Some(hop) }
    }

    fn miss(reason: &str) -> Self {
        Self { text: None, reason: Some(reason.to_string()), hop: None }
    }
}

/// Reads the current selection of whatever window has keyboard focus.
pub fn read_selection() -> CaptureResult {
    let automation = match UIAutomation::new() {
        Ok(a) => a,
        Err(e) => return CaptureResult::miss(&format!("UIA 初始化失败：{e}")),
    };
    let walker = match automation.get_control_view_walker() {
        Ok(w) => w,
        Err(e) => return CaptureResult::miss(&format!("无法获取控件树：{e}")),
    };
    let mut element = match automation.get_focused_element() {
        Ok(e) => e,
        Err(e) => return CaptureResult::miss(&format!("没有焦点窗口：{e}")),
    };

    for hop in 0..MAX_ANCESTOR_HOPS {
        if let Ok(pattern) = element.get_pattern::<UITextPattern>() {
            let ranges = match pattern.get_selection() {
                Ok(r) => r,
                Err(_) => return CaptureResult::miss("控件存在但没有选区"),
            };
            // Take the last range: that is the most recent selection when a
            // control supports multiple disjoint spans.
            for range in ranges.iter().rev() {
                if let Ok(text) = range.get_text(-1) {
                    let trimmed = text.trim().to_string();
                    if !trimmed.is_empty() {
                        return CaptureResult::ok(trimmed, hop);
                    }
                }
            }
            return CaptureResult::miss("没有选中文字");
        }
        match walker.get_parent(&element) {
            Ok(parent) => element = parent,
            Err(_) => break,
        }
    }
    CaptureResult::miss("这个程序不支持读取选中文字")
}

/// Trims a selection down to something worth looking up.
///
/// A drag often carries trailing punctuation or line breaks; the dictionary and
/// the API both want a clean headword.
pub fn normalize(raw: &str) -> Option<String> {
    let cleaned: String = raw
        .chars()
        .map(|c| if c == '\u{00A0}' { ' ' } else { c })
        .collect();
    let single: String = cleaned
        .lines()
        .map(|l| l.trim())
        .filter(|l| !l.is_empty())
        .collect::<Vec<_>>()
        .join(" ");
    let trimmed = single.trim().trim_matches(|c: char| {
        !c.is_alphanumeric() && c != '\'' && c != '-' && c != ' '
    });

    if trimmed.is_empty() {
        return None;
    }
    if !trimmed.chars().any(|c| c.is_alphanumeric()) {
        return None;
    }

    // Chinese, Japanese and Korean cannot be looked up here: the offline table is
    // English to Chinese and the online providers are asked for English entries.
    // A drag across Chinese text is a copy, so it is rejected outright rather
    // than opening a popup that can only say "not found".
    let has_cjk = trimmed
        .chars()
        .any(|c| matches!(c as u32, 0x3040..=0x30FF | 0x3400..=0x4DBF | 0x4E00..=0x9FFF | 0xF900..=0xFAFF));
    if has_cjk {
        return None;
    }
    let char_count = trimmed.chars().count();
    if char_count > MAX_PHRASE_CHARS {
        return None;
    }
    if trimmed.split_whitespace().count() > MAX_PHRASE_WORDS {
        return None;
    }
    Some(trimmed.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trims_surrounding_punctuation() {
        assert_eq!(normalize("\"hello,\""), Some("hello".into()));
        assert_eq!(normalize("  world!  "), Some("world".into()));
    }

    #[test]
    fn collapses_short_multiline_selection() {
        // Two short lines are still one phrase; only prose is rejected.
        assert_eq!(normalize("give\nup"), Some("give up".into()));
    }

    #[test]
    fn rejects_paragraph_selection() {
        let paragraph = "第一行内容\n第二行内容\n第三行内容\n第四行内容\n第五行内容";
        assert_eq!(normalize(paragraph), None);
    }

    #[test]
    fn keeps_hyphens_and_apostrophes() {
        assert_eq!(normalize("well-known"), Some("well-known".into()));
        assert_eq!(normalize("don't"), Some("don't".into()));
    }

    #[test]
    fn rejects_empty_and_punctuation_only() {
        assert_eq!(normalize(""), None);
        assert_eq!(normalize("   "), None);
        assert_eq!(normalize("!!!..."), None);
    }

    #[test]
    fn rejects_overlong_selection() {
        assert_eq!(normalize(&"a".repeat(49)), None);
    }

    #[test]
    fn rejects_chinese_sentences() {
        // No spaces means the word limit alone cannot catch this.
        assert_eq!(
            normalize("挂载态 present 批量失败会删掉远端真实文件已实测复现"),
            None
        );
        assert_eq!(normalize("这是用来测试的一个很长的中文句子"), None);
    }

    #[test]
    fn rejects_chinese_words_too() {
        // Not a length problem: this table has no Chinese headwords, so opening a
        // popup for them would only ever fail.
        assert_eq!(normalize("拒绝"), None);
        assert_eq!(normalize("生词本"), None);
        assert_eq!(normalize("卸了重挂成只读"), None);
    }

    #[test]
    fn rejects_sentences() {
        // A drag across prose must not become a lookup.
        assert_eq!(
            normalize("现在永远返回 NOIF 代码块 自动换行 复制 实测"),
            None
        );
        assert_eq!(normalize("this is a full sentence of prose"), None);
    }

    #[test]
    fn accepts_short_phrases() {
        assert_eq!(normalize("give up"), Some("give up".into()));
        assert_eq!(normalize("in terms of"), Some("in terms of".into()));
    }
}