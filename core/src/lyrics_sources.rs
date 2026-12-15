use std::{collections::HashSet, sync::OnceLock, time::Duration};

use reqwest::{blocking::{Client, RequestBuilder}, StatusCode};
use roxmltree::{Document, Node};
use serde_json::Value;

use super::{lrc_time, track_lyrics, LyricLine, LyricWord, LyricsError};
use crate::{is_video_id, Track};

#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq, uniffi::Enum)]
pub enum LyricsProvider {
    BetterLyrics,
    UnisonSyllable,
    UnisonWord,
    LrcLib,
}

#[derive(uniffi::Record)]
pub struct ProvidedLyrics {
    pub provider: LyricsProvider,
    pub lines: Vec<LyricLine>,
    pub source_url: String,
    pub contributor_name: Option<String>,
    pub contributor_url: Option<String>,
}

impl ProvidedLyrics {
    fn with_source(provider: LyricsProvider, lines: Vec<LyricLine>, source_url: String) -> Self {
        Self { provider, lines, source_url, contributor_name: None, contributor_url: None }
    }
}

const USER_AGENT: &str = concat!("Rogue Music/", env!("CARGO_PKG_VERSION"));
const UNISON_URL: &str = "https://unison.betterlyrics.org";

#[uniffi::export]
pub fn resolve_lyrics(
    track: Track,
    duration_ms: i64,
    providers: Vec<LyricsProvider>,
) -> Result<Option<ProvidedLyrics>, LyricsError> {
    if providers.is_empty() {
        return Ok(None);
    }
    static CLIENT: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
    let client = CLIENT.get_or_init(|| Client::builder().user_agent(USER_AGENT)
        .timeout(Duration::from_secs(5)).build())
        .as_ref().map_err(|_| LyricsError::Unavailable)?;
    let duration = duration_ms.saturating_add(500) / 1_000;
    let mut unison = None;
    let mut seen = HashSet::new();
    let mut missed = false;
    for provider in providers.into_iter().filter(|provider| seen.insert(*provider)) {
        let result = match provider {
            LyricsProvider::BetterLyrics => better(client, &track, duration),
            LyricsProvider::UnisonSyllable | LyricsProvider::UnisonWord => {
                match unison.get_or_insert_with(|| fetch_unison(client, &track, duration)) {
                    Ok(versions) => Ok(versions.iter().find_map(|version| unison_record(version, provider))),
                    Err(_) => Err(LyricsError::Unavailable),
                }
            }
            LyricsProvider::LrcLib => track_lyrics(track.title.clone(), track.artist.clone(), duration_ms)
                .map(|lines| (!lines.is_empty()).then(|| {
                    ProvidedLyrics::with_source(provider, lines, "https://lrclib.net".to_owned())
                })),
        };
        match result {
            Ok(Some(lyrics)) => return Ok(Some(lyrics)),
            Ok(None) => missed = true,
            Err(_) => {}
        }
    }
    if missed { Ok(None) } else { Err(LyricsError::Unavailable) }
}

fn optional_response(req: RequestBuilder) -> Result<Option<reqwest::blocking::Response>, LyricsError> {
    let response = req.send().map_err(|_| LyricsError::Unavailable)?;
    if response.status() == StatusCode::NOT_FOUND {
        Ok(None)
    } else if response.status().is_success() {
        Ok(Some(response))
    } else {
        Err(LyricsError::Unavailable)
    }
}

fn json(req: RequestBuilder) -> Result<Option<Value>, LyricsError> {
    optional_response(req)?.map(|response| response.json().map_err(|_| LyricsError::Unavailable)).transpose()
}

fn better(client: &Client, track: &Track, duration: i64) -> Result<Option<ProvidedLyrics>, LyricsError> {
    let request = client.get("https://api.betterlyrics.org/getLyrics").query(&[
        ("s", track.title.as_str()), ("a", track.artist.as_str()),
        ("al", track.album.as_deref().unwrap_or_default()), ("videoId", track.video_id.as_str()),
    ]);
    let request = if duration > 0 { request.query(&[("d", duration)]) } else { request };
    let Some(value) = json(request)? else { return Ok(None) };
    let lines = value["ttml"].as_str().map(parse_ttml).unwrap_or_default();
    Ok(has_detail(&lines).then(|| ProvidedLyrics::with_source(
        LyricsProvider::BetterLyrics, lines, "https://betterlyrics.org".to_owned(),
    )))
}

fn fetch_unison(client: &Client, track: &Track, duration: i64) -> Result<Vec<Value>, LyricsError> {
    if !is_video_id(&track.video_id) {
        return Ok(Vec::new());
    }
    let variants = client.get(format!("{UNISON_URL}/lyrics/variants/{}", track.video_id))
        .query(&[("limit", 25)]);
    if let Some(response) = json(variants)? {
        if let Some(versions) = response["data"].as_array().filter(|versions| !versions.is_empty()) {
            return Ok(versions.clone());
        }
    }
    let mut request = client.get(format!("{UNISON_URL}/lyrics")).query(&[
        ("v", track.video_id.as_str()), ("song", track.title.as_str()), ("artist", track.artist.as_str()),
    ]);
    if let Some(album) = track.album.as_deref() { request = request.query(&[("album", album)]); }
    if duration > 0 { request = request.query(&[("duration", duration)]); }
    Ok(json(request)?.and_then(|value| value.get("data").cloned()).into_iter().collect())
}

fn unison_record(data: &Value, provider: LyricsProvider) -> Option<ProvidedLyrics> {
    if data["hidden"] == true || data["syncType"] != "richsync" {
        return None;
    }
    let text = data["lyrics"].as_str()?;
    let lines = match (data["format"].as_str()?, provider) {
        ("ttml", LyricsProvider::UnisonSyllable) => parse_ttml(text),
        ("lrc", LyricsProvider::UnisonWord) => parse_word_lrc(text),
        _ => return None,
    };
    if !has_detail(&lines) { return None; }
    let video_id = data["videoId"].as_str().filter(|id| is_video_id(id))?;
    let mut lyrics = ProvidedLyrics::with_source(provider, lines, format!("{UNISON_URL}/song/{video_id}"));
    let submitter = &data["submitter"];
    lyrics.contributor_name = submitter["displayName"].as_str().filter(|name| !name.trim().is_empty()).map(str::to_owned);
    lyrics.contributor_url = submitter["keyId"].as_str()
        .filter(|key| key.len() == 64 && key.bytes().all(|b| b.is_ascii_hexdigit()))
        .map(|key| format!("{UNISON_URL}/curator/{key}"));
    Some(lyrics)
}

fn has_detail(lines: &[LyricLine]) -> bool {
    lines.iter().any(|line| line.words.len() > 1)
}

fn parse_ttml(xml: &str) -> Vec<LyricLine> {
    let Ok(doc) = Document::parse(xml) else { return Vec::new() };
    let mut lines = Vec::new();
    for paragraph in doc.descendants().filter(|node| node.has_tag_name("p")) {
        let start = node_start(paragraph);
        let end = end_time(paragraph, start);
        let mut text = String::new();
        let mut words: Vec<LyricWord> = Vec::new();
        let mut prefix = String::new();
        for node in paragraph.descendants().filter(Node::is_text) {
            let nodes: Vec<_> = node.ancestors().skip(1).take_while(|parent| *parent != paragraph).collect();
            if nodes.iter().any(|parent| parent.attributes().any(|attr| {
                attr.name() == "role" && matches!(attr.value(), "x-bg" | "x-translation" | "x-roman")
            })) { continue; }
            let segment = node.text().unwrap_or_default();
            if segment.trim().is_empty() && segment.contains('\n') { continue; }
            text.push_str(segment);
            if let Some(span) = nodes.into_iter().find(|span| span.has_tag_name("span") && span.attribute("begin").is_some()) {
                if let Some(time) = node_start(span) {
                    let end_ms = end_time(span, Some(time));
                    if let Some(last) = words.last_mut().filter(|last| last.start_ms == time && last.end_ms == end_ms) {
                        last.text.push_str(segment);
                    } else {
                        let mut word = std::mem::take(&mut prefix);
                        word.push_str(segment);
                        words.push(LyricWord { text: word, start_ms: time, end_ms });
                    }
                }
            } else if let Some(last) = words.last_mut() {
                last.text.push_str(segment);
            } else {
                prefix.push_str(segment);
            }
        }
        if text.trim().is_empty() { continue; }
        let start_ms = start.or(words.first().map(|word| word.start_ms));
        if start_ms.is_some() {
            lines.push(LyricLine { text: text.trim().to_owned(), start_ms, end_ms: end, words });
        }
    }
    lines.sort_by_key(|line| line.start_ms);
    lines
}

fn node_start(node: Node<'_, '_>) -> Option<i64> {
    node.ancestors().filter(Node::is_element).collect::<Vec<_>>().into_iter().rev()
        .filter_map(|node| node.attribute("begin"))
        .fold(None, |origin, value| timecode(value, origin.unwrap_or(0)).or(origin))
}

fn end_time(node: Node<'_, '_>, start: Option<i64>) -> Option<i64> {
    node.attribute("end").and_then(|value| timecode(value, node.parent().and_then(node_start).unwrap_or(0)))
        .or_else(|| start.zip(node.attribute("dur").and_then(|value| timecode(value, 0))).map(|(start, dur)| start.saturating_add(dur)))
}

fn timecode(value: &str, origin: i64) -> Option<i64> {
    let value = value.trim();
    if value.matches(':').count() == 2 {
        let (hours, rest) = value.split_once(':')?;
        return hours.parse::<i64>().ok()?.checked_mul(3_600_000)?.checked_add(lrc_time(rest)?);
    }
    if value.contains(':') { return lrc_time(value); }
    let (number, multiplier) = if let Some(milliseconds) = value.strip_suffix("ms") {
        (milliseconds, 1f64)
    } else { (value.strip_suffix('s')?, 1000f64) };
    let millis = number.parse::<f64>().ok()? * multiplier;
    (millis.is_finite() && millis >= 0.0).then(|| origin.saturating_add(millis.round() as i64))
}

fn parse_word_lrc(lrc: &str) -> Vec<LyricLine> {
    let offset = lrc.lines().find_map(|line| {
        line.trim().strip_prefix("[offset:")?.strip_suffix(']')?.trim().parse::<i64>().ok()
    }).unwrap_or(0);
    let mut lines = Vec::new();
    for raw in lrc.lines() {
        let Some((stamp, mut rest)) = raw.trim_start().strip_prefix('[').and_then(|line| line.split_once(']')) else { continue };
        let Some(start) = lrc_time(stamp) else { continue };
        let mut time = start;
        let mut words = Vec::new();
        while let Some((text, after)) = rest.split_once('<') {
            let Some((tag, tail)) = after.split_once('>') else { break };
            let Some(next) = lrc_time(tag) else { break };
            if !text.is_empty() {
                words.push(LyricWord {
                    text: text.to_owned(), start_ms: time.saturating_add(offset).max(0),
                    end_ms: Some(next.saturating_add(offset).max(0)),
                });
            }
            time = next;
            rest = tail;
        }
        if !rest.is_empty() {
            words.push(LyricWord {
                text: rest.to_owned(), start_ms: time.saturating_add(offset).max(0), end_ms: None,
            });
        }
        let text: String = words.iter().map(|word| word.text.as_str()).collect();
        if !text.trim().is_empty() {
            lines.push(LyricLine {
                text: text.trim().to_owned(), start_ms: Some(start.saturating_add(offset).max(0)),
                end_ms: words.last().and_then(|word| word.end_ms), words,
            });
        }
    }
    lines.sort_by_key(|line| line.start_ms);
    lines
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    #[ignore]
    fn public_sources_smoke() {
        let cases = [
            (LyricsProvider::BetterLyrics, "4NRXx6U8ABQ", "Blinding Lights", "The Weeknd", "After Hours", 200),
            (LyricsProvider::UnisonSyllable, "Ugr4KKK_SqY", "Explorer", "Justice, Connan Mockasin", "Hyperdrama", 250),
            (LyricsProvider::UnisonWord, "N7DFP6AlevY", "Starstruck", "Juice WRLD", "", 180),
        ];
        for (provider, id, title, artist, album, seconds) in cases {
            let track = Track {
                video_id: id.into(), title: title.into(), artist: artist.into(), artwork_url: None,
                album: (!album.is_empty()).then(|| album.into()),
            };
            let result = resolve_lyrics(track, seconds * 1_000, vec![provider])
                .expect("provider reachable").expect("timed lyrics available");
            let cues: usize = result.lines.iter().map(|line| line.words.len()).sum();
            println!("{provider:?}: {} lines, {cues} timed segments", result.lines.len());
            assert_eq!(result.provider, provider);
            assert!(cues > 0);
        }
    }

    #[test]
    fn ttml_preserves_syllable_boundaries_and_skips_secondary_vocals() {
        let xml = r#"<tt xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body><div>
            <p begin="0:10.000" end="0:12.000"><span begin="0s" end="0.4s">Sing</span><span begin="0.4s" end="1s">ing</span> <span begin="11s" end="12s" ttm:role="x-bg">echo</span></p>
        </div></body></tt>"#;
        let lines = parse_ttml(xml);
        assert_eq!(lines[0].text, "Singing");
        assert_eq!(lines[0].words[1].start_ms, 10_400);
        assert_eq!(lines[0].words[1].end_ms, Some(11_000));
    }

    #[test]
    fn unison_word_and_syllable_are_selected_separately() {
        let value = serde_json::json!({
            "videoId": "abcdefghijk", "format": "lrc", "syncType": "richsync",
            "lyrics": "[00:01.00]<00:01.00>One <00:01.40>two",
            "submitter": {"displayName": "Author", "keyId": "a".repeat(64)}
        });
        assert!(unison_record(&value, LyricsProvider::UnisonSyllable).is_none());
        let words = unison_record(&value, LyricsProvider::UnisonWord).unwrap();
        assert_eq!(words.lines[0].words[1].start_ms, 1400);
        assert_eq!(words.contributor_name.as_deref(), Some("Author"));
    }
}
