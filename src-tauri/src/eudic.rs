//! Eudic OpenAPI client.
//!
//! The API only manages the word list; it has no dictionary lookup endpoint, so
//! definitions come from the bundled offline database instead.
//!
//! Rate limits matter: 30 requests/minute and 500 per 30 minutes, and exceeding
//! them suspends access for an hour. That is why every write is serialised by
//! the caller and a 403 is reported rather than retried in a loop.

use std::time::Duration;

use serde::{Deserialize, Serialize};

const BASE_URL: &str = "https://api.frdic.com/api/open/v1";

/// Any failure the UI should surface, with a message already fit to display.
#[derive(Debug, Clone, Serialize)]
pub struct ApiError {
    pub kind: ErrorKind,
    pub message: String,
}

#[derive(Debug, Clone, Copy, Serialize, PartialEq, Eq)]
pub enum ErrorKind {
    Unauthorized,
    RateLimited,
    NotFound,
    Network,
    Server,
}

impl ApiError {
    fn new(kind: ErrorKind, message: impl Into<String>) -> Self {
        Self { kind, message: message.into() }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct WordList {
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
}

/// One row in a word list.
///
/// The field names are the ones the OpenAPI actually returns, not the ones the
/// Eudic UI shows: `phon`, `exp`, `add_time`, `star`, `context_line`. Reading
/// `trans`/`phonetic` silently produced empty definitions for every row.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct WordEntry {
    #[serde(default)]
    pub word: String,
    /// Phonetic transcription.
    #[serde(default, alias = "phonetic")]
    pub phon: String,
    /// Explanation, which is what the Eudic client displays as the definition.
    #[serde(default, alias = "trans")]
    pub exp: String,
    /// When the word was added, ISO 8601.
    #[serde(default, rename = "add_time")]
    pub add_time: String,
    /// Star rating the user gave the word, 0 when unset.
    #[serde(default)]
    pub star: i64,
    /// Captured sentence the word came from, when the client recorded one.
    #[serde(default, rename = "context_line")]
    pub context_line: String,
    /// Which lists contain the word.
    #[serde(default, rename = "category_ids")]
    pub category_ids: Vec<String>,
}

impl WordEntry {
    /// True when the row carries no definition of its own, so the caller knows
    /// it is worth looking the word up locally.
    pub fn needs_definition(&self) -> bool {
        self.exp.trim().is_empty()
    }
}

#[derive(Deserialize)]
struct ListEnvelope<T> {
    #[serde(default)]
    data: Vec<T>,
}

#[derive(Serialize)]
struct AddWordBody<'a> {
    id: &'a str,
    language: &'a str,
    words: Vec<&'a str>,
}

pub struct EudicClient {
    authorization: String,
    agent: ureq::Agent,
}

impl EudicClient {
    /// `proxy` is a full URL such as `http://127.0.0.1:17779`; None connects directly.
    pub fn new(authorization: impl Into<String>, proxy: Option<&str>) -> Self {
        let mut builder = ureq::AgentBuilder::new()
            .timeout_connect(Duration::from_secs(10))
            .timeout_read(Duration::from_secs(20));
        if let Some(p) = proxy.filter(|p| !p.trim().is_empty()) {
            match ureq::Proxy::new(p.trim()) {
                Ok(parsed) => builder = builder.proxy(parsed),
                Err(e) => log::error!("proxy [{p}] rejected: {e}"),
            }
        } else {
            log::info!("no proxy configured; connecting directly");
        }
        Self { authorization: authorization.into(), agent: builder.build() }
    }

    /// Validates the token by listing word lists.
    pub fn categories(&self, language: &str) -> Result<Vec<WordList>, ApiError> {
        let url = format!("{BASE_URL}/studylist/category?language={language}");
        let body: ListEnvelope<WordList> = self.get_json(&url)?;
        Ok(body.data)
    }

    pub fn words(&self, language: &str, category_id: &str) -> Result<Vec<WordEntry>, ApiError> {
        let url = format!("{BASE_URL}/studylist/words?language={language}&id={category_id}");
        let body: ListEnvelope<WordEntry> = self.get_json(&url)?;
        Ok(body.data)
    }

    pub fn add_word(
        &self,
        language: &str,
        category_id: &str,
        word: &str,
    ) -> Result<(), ApiError> {
        let url = format!("{BASE_URL}/studylist/word");
        let payload = AddWordBody {
            id: category_id,
            language,
            words: vec![word],
        };
        let response = self
            .agent
            .post(&url)
            .set("Authorization", &self.authorization)
            .set("Content-Type", "application/json")
            .send_json(serde_json::to_value(&payload).unwrap_or_default());

        match response {
            Ok(_) => Ok(()),
            Err(e) => Err(map_error(e)),
        }
    }

    pub fn delete_word(
        &self,
        language: &str,
        category_id: &str,
        word: &str,
    ) -> Result<(), ApiError> {
        let url = format!(
            "{BASE_URL}/studylist/word?language={language}&id={category_id}&word={}",
            urlencode(word)
        );
        match self
            .agent
            .delete(&url)
            .set("Authorization", &self.authorization)
            .call()
        {
            Ok(_) => Ok(()),
            Err(e) => Err(map_error(e)),
        }
    }

    fn get_json<T: serde::de::DeserializeOwned>(&self, url: &str) -> Result<T, ApiError> {
        let response = self
            .agent
            .get(url)
            .set("Authorization", &self.authorization)
            .call();
        match response {
            Ok(r) => r
                .into_json::<T>()
                .map_err(|e| ApiError::new(ErrorKind::Server, format!("响应解析失败：{e}"))),
            Err(e) => Err(map_error(e)),
        }
    }
}

/// Turns a ureq error into a message a user can act on.
///
/// 403 is overloaded: the API returns it both for quota breaches and for a token
/// without permission. Reporting it as rate limiting sends the user into a retry
/// loop for what is really a credential problem, so the body decides.
fn map_error(e: ureq::Error) -> ApiError {
    match e {
        ureq::Error::Status(401, _) => {
            ApiError::new(ErrorKind::Unauthorized, "授权失效，请重新获取授权码")
        }
        ureq::Error::Status(403, resp) => {
            let body = resp.into_string().unwrap_or_default();
            let quota = body.contains("frequent")
                || body.contains("limit")
                || body.contains("exceed")
                || body.contains("频繁")
                || body.contains("限制");
            if quota {
                ApiError::new(ErrorKind::RateLimited, "请求过于频繁，请稍后重试（官方限制 30 次/分钟）")
            } else {
                ApiError::new(
                    ErrorKind::Unauthorized,
                    "接口拒绝访问（403）：授权码可能无效或没有开放平台权限",
                )
            }
        }
        ureq::Error::Status(429, _) => {
            ApiError::new(ErrorKind::RateLimited, "请求过于频繁，请稍后重试")
        }
        ureq::Error::Status(404, _) => ApiError::new(ErrorKind::NotFound, "资源不存在"),
        ureq::Error::Status(code, _) => {
            ApiError::new(ErrorKind::Server, format!("服务异常 HTTP {code}"))
        }
        ureq::Error::Transport(t) => ApiError::new(ErrorKind::Network, format!("网络异常：{t}")),
    }
}

/// Minimal percent-encoding for query values; the API takes plain words.
fn urlencode(s: &str) -> String {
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
    fn urlencode_keeps_safe_characters() {
        assert_eq!(urlencode("give-up"), "give-up");
        assert_eq!(urlencode("don't"), "don%27t");
    }

    #[test]
    fn urlencode_encodes_space_and_unicode() {
        assert_eq!(urlencode("give up"), "give%20up");
        assert_eq!(urlencode("中"), "%E4%B8%AD");
    }

    #[test]
    fn envelope_parses_word_list() {
        let json = r#"{"data":[{"id":"0","name":"默认生词本"}]}"#;
        let env: ListEnvelope<WordList> = serde_json::from_str(json).unwrap();
        assert_eq!(env.data.len(), 1);
        assert_eq!(env.data[0].name, "默认生词本");
    }

    #[test]
    fn envelope_tolerates_missing_data() {
        let env: ListEnvelope<WordList> = serde_json::from_str(r#"{}"#).unwrap();
        assert!(env.data.is_empty());
    }

}