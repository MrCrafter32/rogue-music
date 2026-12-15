use std::{
    sync::{Mutex, OnceLock},
    time::{Duration, Instant},
};

use reqwest::{blocking::Client, StatusCode};
use serde::Deserialize;

#[path = "lyrics_sources.rs"]
mod sources;

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum LyricsError {
    #[error("Couldn't reach the lyrics service.")]
    Unavailable,
}

#[derive(Deserialize, uniffi::Record)]
pub struct LyricWord {
    pub text: String,
    pub start_ms: i64,
    pub end_ms: Option<i64>,
}

#[derive(Deserialize, uniffi::Record)]
pub struct LyricLine {
    pub text: String,
    pub start_ms: Option<i64>,
    pub end_ms: Option<i64>,
    #[serde(default)]
    pub words: Vec<LyricWord>,
}

#[derive(Deserialize)]
struct LyricsFile {
    #[serde(default)]
    lines: Vec<LyricLine>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Record {
    plain_lyrics: Option<String>,
    synced_lyrics: Option<String>,
    lyricsfile: Option<String>,
    instrumental: bool,
}

fn track_lyrics(
    title: String,
    artist: String,
    duration_ms: i64,
) -> Result<Vec<LyricLine>, LyricsError> {
    if title.trim().is_empty() || artist.trim().is_empty() {
        return Ok(Vec::new());
    }
    static CLIENT: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
    static RETRY_AFTER: Mutex<Option<Instant>> = Mutex::new(None);
    let mut retry_after = RETRY_AFTER.lock().map_err(|_| LyricsError::Unavailable)?;
    if retry_after.is_some_and(|until| until > Instant::now()) {
        return Err(LyricsError::Unavailable);
    }
    let client = CLIENT.get_or_init(|| {
        Client::builder()
            .user_agent(concat!("Rogue Music/", env!("CARGO_PKG_VERSION")))
            .timeout(Duration::from_secs(8))
            .build()
    }).as_ref().map_err(|_| LyricsError::Unavailable)?;
    let mut request = client.get("https://lrclib.net/api/get")
        .query(&[("track_name", title.trim()), ("artist_name", artist.trim())]);
    let seconds = duration_ms.saturating_add(500) / 1_000;
    if (1..=3_600).contains(&seconds) {
        request = request.query(&[("duration", seconds)]);
    }
    let response = request.send().map_err(|_| LyricsError::Unavailable)?;
    match response.status() {
        StatusCode::OK => {}
        StatusCode::NOT_FOUND => return Ok(Vec::new()),
        StatusCode::TOO_MANY_REQUESTS | StatusCode::SERVICE_UNAVAILABLE => {
            let wait = response.headers().get(reqwest::header::RETRY_AFTER)
                .and_then(|header| header.to_str().ok())
                .and_then(|value| value.parse::<u64>().ok())
                .unwrap_or(30);
            *retry_after = Instant::now().checked_add(Duration::from_secs(wait));
            return Err(LyricsError::Unavailable);
        }
        _ => return Err(LyricsError::Unavailable),
    }
    response.json::<Record>().map(Record::into_lines).map_err(|_| LyricsError::Unavailable)
}

impl Record {
    fn into_lines(self) -> Vec<LyricLine> {
        if self.instrumental {
            return Vec::new();
        }
        if let Some(mut file) = self.lyricsfile.as_deref()
            .and_then(|yaml| serde_yaml_ng::from_str::<LyricsFile>(yaml).ok())
            .filter(|file| file.lines.iter().any(|line| line.start_ms.is_some()))
        {
            file.lines.retain(|line| !line.text.trim().is_empty() || !line.words.is_empty());
            file.lines.sort_by_key(|line| line.start_ms);
            return file.lines;
        }
        let mut timed = Vec::new();
        if let Some(lrc) = self.synced_lyrics {
            let offset = lrc.lines().find_map(|line| {
                line.trim().strip_prefix("[offset:")?.strip_suffix(']')?.trim().parse::<i64>().ok()
            }).unwrap_or(0);
            for line in lrc.lines() {
                let mut times = Vec::new();
                let mut text = line.trim_start();
                while let Some((tag, rest)) = text.strip_prefix('[').and_then(|s| s.split_once(']')) {
                    let Some(time) = lrc_time(tag) else { break };
                    times.push(time.saturating_add(offset).max(0));
                    text = rest;
                }
                if !text.trim().is_empty() {
                    timed.extend(times.into_iter().map(|time| LyricLine {
                        text: text.trim().to_owned(),
                        start_ms: Some(time),
                        end_ms: None,
                        words: Vec::new(),
                    }));
                }
            }
        }
        if !timed.is_empty() {
            timed.sort_by_key(|line| line.start_ms);
            return timed;
        }
        self.plain_lyrics.unwrap_or_default().lines().filter(|line| !line.trim().is_empty())
            .map(|line| LyricLine {
                text: line.to_owned(), start_ms: None, end_ms: None, words: Vec::new(),
            }).collect()
    }
}

fn lrc_time(tag: &str) -> Option<i64> {
    let (minutes, seconds) = tag.split_once(':')?;
    let seconds = seconds.parse::<f64>().ok()?;
    if !(0.0..60.0).contains(&seconds) {
        return None;
    }
    let minutes = minutes.parse::<i64>().ok()?.checked_mul(60_000)?;
    (minutes >= 0).then(|| minutes.saturating_add((seconds * 1_000.0).round() as i64))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn karaoke_uses_provider_word_timestamps() {
        let record = Record {
            plain_lyrics: None, synced_lyrics: None, instrumental: false,
            lyricsfile: Some("lines:\n  - text: One two\n    start_ms: 500\n    words:\n      - text: 'One '\n        start_ms: 500\n      - text: two\n        start_ms: 900".into()),
        };
        let lines = record.into_lines();
        assert_eq!(lines[0].words[1].start_ms, 900);
    }

    #[test]
    fn lrc_applies_offsets_and_shared_lines() {
        let record = Record {
            plain_lyrics: None, lyricsfile: None, instrumental: false,
            synced_lyrics: Some("[offset:-50]\n[00:03.12][00:01.500]A line\n[00:04.00]".into()),
        };
        let lines = record.into_lines();
        assert_eq!(lines.iter().map(|line| line.start_ms).collect::<Vec<_>>(), [Some(1450), Some(3070)]);
    }
}
