//! Online translation providers.
//!
//! The Eudic OpenAPI has no dictionary endpoint, so definitions come from three
//! key-less sources plus the bundled offline table:
//!
//!   youdao     dict.youdao.com/suggest   real dictionary senses, fast
//!   mymemory   api.mymemory.translated   literal translation, any language pair
//!   dictapi    api.dictionaryapi.dev     English definitions + phonetics
//!
//! All three are unofficial web endpoints with no SLA. A provider that starts
//! refusing traffic must not break the others, which is why each result is
//! reported per-provider rather than aborting a chain.

use std::time::Duration;

use serde::Serialize;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Provider {
    /// Offline table only; no network request is made.
    Local,
    Youdao,
    Mymemory,
    Dictapi,
}

impl Provider {
    pub fn from_id(id: &str) -> Self {
        match id {
            "mymemory" => Provider::Mymemory,
            "dictapi" => Provider::Dictapi,
            "local" => Provider::Local,
            _ => Provider::Youdao,
        }
    }

}

/// A translation result, already shaped for display.
#[derive(Debug, Clone, Serialize)]
pub struct Translation {
    pub term: String,
    pub phonetic: Option<String>,
    pub definitions: Vec<String>,
    /// Which provider answered, so the UI can attribute the result.
    pub source: String,
}

pub struct Translator {
    agent: ureq::Agent,
}

impl Translator {
    /// `proxy` is a full URL such as `http://127.0.0.1:17779`; empty means direct.
    pub fn new(proxy: Option<&str>) -> Self {
        let mut builder = ureq::AgentBuilder::new()
            .timeout_connect(Duration::from_secs(6))
            .timeout_read(Duration::from_secs(10))
            .user_agent(
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 \
                 (KHTML, like Gecko) Chrome/124.0 Safari/537.36",
            );
        if let Some(p) = proxy.filter(|p| !p.trim().is_empty()) {
            if let Ok(parsed) = ureq::Proxy::new(p.trim()) {
                builder = builder.proxy(parsed);
            }
        }
        Self { agent: builder.build() }
    }

    pub fn lookup(&self, term: &str, provider: Provider) -> Result<Translation, String> {
        match provider {
            // The caller resolves local entries through the dictionary and only
            // reaches here when nothing matched, so this is a miss rather than a
            // request.
            Provider::Local => Err("本地词典未收录".into()),
            Provider::Youdao => self.youdao(term),
            Provider::Mymemory => self.mymemory(term),
            Provider::Dictapi => self.dictapi(term),
        }
    }

    /// Youdao dictionary lookup.
    ///
    /// Uses `jsonapi`, not `suggest`. The `suggest` endpoint returns a summary
    /// line that the server has already abbreviated with an ellipsis, so long
    /// definitions arrived cut off. `jsonapi` returns the structured senses the
    /// website renders, along with the phonetic.
    fn youdao(&self, term: &str) -> Result<Translation, String> {
        let url = format!("https://dict.youdao.com/jsonapi?q={}", encode(term));
        let body: serde_json::Value = self
            .agent
            .get(&url)
            .set("Referer", "https://dict.youdao.com/")
            .call()
            .map_err(|e| format!("有道请求失败：{e}"))?
            .into_json()
            .map_err(|e| format!("有道响应解析失败：{e}"))?;

        // Primary shape: ec.word[0].trs[].tr[0].l.i[0]
        let word = body["ec"]["word"]
            .as_array()
            .and_then(|a| a.first())
            .or_else(|| body["ec"]["word"].as_object().map(|_| &body["ec"]["word"]));

        let phonetic = word.and_then(|w| {
            w["usphone"]
                .as_str()
                .or_else(|| w["ukphone"].as_str())
                .filter(|p| !p.trim().is_empty())
                .map(|p| format!("/{p}/"))
        });

        let mut definitions = senses_from(word);

        // Some entries only carry the `simple` block.
        if definitions.is_empty() {
            if let Some(simple) = body["simple"]["word"].as_array() {
                for entry in simple {
                    definitions.extend(senses_from(Some(entry)));
                }
            }
        }

        if definitions.is_empty() {
            return Err("有道没有返回释义".into());
        }

        Ok(Translation {
            term: term.to_string(),
            phonetic,
            definitions,
            source: "有道".into(),
        })
    }

    /// MyMemory returns `{"responseData":{"translatedText":"…"}}`.
    fn mymemory(&self, term: &str) -> Result<Translation, String> {
        let url = format!(
            "https://api.mymemory.translated.net/get?q={}&langpair=en|zh-CN",
            encode(term)
        );
        let body: serde_json::Value = self
            .agent
            .get(&url)
            .call()
            .map_err(|e| format!("MyMemory 请求失败：{e}"))?
            .into_json()
            .map_err(|e| format!("MyMemory 响应解析失败：{e}"))?;

        let text = body["responseData"]["translatedText"]
            .as_str()
            .unwrap_or_default();
        if text.is_empty() || text.eq_ignore_ascii_case("null") {
            return Err("MyMemory 没有返回译文".into());
        }
        Ok(Translation {
            term: term.to_string(),
            phonetic: None,
            definitions: vec![text.to_string()],
            source: "MyMemory".into(),
        })
    }

    /// dictionaryapi.dev returns an array of entries with phonetics and senses.
    fn dictapi(&self, term: &str) -> Result<Translation, String> {
        let url = format!("https://api.dictionaryapi.dev/api/v2/entries/en/{}", encode(term));
        let response = self.agent.get(&url).call();
        let body: serde_json::Value = match response {
            Ok(r) => r.into_json().map_err(|e| format!("解析失败：{e}"))?,
            Err(ureq::Error::Status(404, _)) => return Err("英文词典未收录这个词".into()),
            Err(e) => return Err(format!("英文词典请求失败：{e}")),
        };

        let entry = &body[0];
        let phonetic = entry["phonetic"]
            .as_str()
            .map(|s| s.to_string())
            .or_else(|| {
                entry["phonetics"]
                    .as_array()
                    .and_then(|a| a.iter().find_map(|p| p["text"].as_str()))
                    .map(|s| s.to_string())
            });

        let mut definitions = Vec::new();
        if let Some(meanings) = entry["meanings"].as_array() {
            for meaning in meanings {
                let pos = meaning["partOfSpeech"].as_str().unwrap_or("");
                if let Some(def) = meaning["definitions"][0]["definition"].as_str() {
                    definitions.push(if pos.is_empty() {
                        def.to_string()
                    } else {
                        format!("({pos}) {def}")
                    });
                }
                if definitions.len() >= 4 {
                    break;
                }
            }
        }
        if definitions.is_empty() {
            return Err("英文词典没有返回释义".into());
        }
        Ok(Translation {
            term: term.to_string(),
            phonetic,
            definitions,
            source: "英文词典".into(),
        })
    }
}

/// Pulls one line per sense from a `trs[].tr[0].l.i[0]` block.
fn senses_from(word: Option<&serde_json::Value>) -> Vec<String> {
    let mut out = Vec::new();
    let Some(trs) = word.and_then(|w| w["trs"].as_array()) else {
        return out;
    };
    for tr in trs {
        // `tr` is an array in jsonapi; take the first element's `l.i[0]`.
        if let Some(line) = tr["tr"]
            .as_array()
            .and_then(|a| a.first())
            .and_then(|t| t["l"]["i"].as_array())
            .and_then(|a| a.first())
            .and_then(|v| v.as_str())
        {
            let trimmed = line.trim();
            if !trimmed.is_empty() {
                out.push(trimmed.to_string());
            }
        }
    }
    out
}

/// Percent-encodes a query value; the endpoints take plain words.
fn encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char)
            }
            b' ' => out.push_str("%20"),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn provider_ids_round_trip() {
        assert_eq!(Provider::from_id("youdao"), Provider::Youdao);
        assert_eq!(Provider::from_id("mymemory"), Provider::Mymemory);
        assert_eq!(Provider::from_id("dictapi"), Provider::Dictapi);
        // Unknown ids fall back to the default rather than failing.
        assert_eq!(Provider::from_id("nope"), Provider::Youdao);
    }

    #[test]
    fn encode_keeps_safe_characters() {
        assert_eq!(encode("give-up"), "give-up");
        assert_eq!(encode("give up"), "give%20up");
        assert_eq!(encode("don't"), "don%27t");
    }
}