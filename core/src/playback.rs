use reqwest::Url;
use serde_json::{json, Value};

use crate::{http_client, is_video_id};

const ORIGIN: &str = "https://www.youtube.com";
// This player profile exposes progressive audio URLs in its response.
const PLAYER_VERSION: &str = "1.02";
const PLAYER_USER_AGENT: &str = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";

#[derive(Debug, uniffi::Record)]
pub struct AudioStream {
    pub url: String,
    pub mime_type: String,
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum PlaybackError {
    #[error("Invalid track ID.")]
    InvalidTrack,
    #[error("Couldn't reach YouTube.")]
    Connection,
    #[error("YouTube didn't provide a playable audio stream.")]
    Unavailable,
}

#[uniffi::export]
pub fn resolve_audio(video_id: String) -> Result<AudioStream, PlaybackError> {
    if !is_video_id(&video_id) {
        return Err(PlaybackError::InvalidTrack);
    }
    let client = http_client().map_err(|_| PlaybackError::Connection)?;
    let page = client
        .get(format!("{ORIGIN}/watch?v={video_id}"))
        .header("User-Agent", PLAYER_USER_AGENT)
        .send()
        .and_then(reqwest::blocking::Response::error_for_status)
        .and_then(reqwest::blocking::Response::text)
        .map_err(|_| PlaybackError::Connection)?;

    let visitor = config_value(&page, "\"VISITOR_DATA\"")
        .and_then(|value| value.as_str().map(str::to_owned))
        .ok_or(PlaybackError::Unavailable)?;
    let timestamp = config_value(&page, "\"STS\"")
        .and_then(|value| value.as_u64())
        .ok_or(PlaybackError::Unavailable)?;

    let response = client
        .post(format!("{ORIGIN}/youtubei/v1/player?prettyPrint=false"))
        .header("User-Agent", PLAYER_USER_AGENT)
        .header("Origin", ORIGIN)
        .header("X-YouTube-Client-Name", "101")
        .header("X-YouTube-Client-Version", PLAYER_VERSION)
        .header("X-Goog-Visitor-Id", visitor)
        .json(&json!({
            "videoId": video_id,
            "context": {"client": {
                "clientName": "VISIONOS",
                "clientVersion": PLAYER_VERSION,
                "deviceMake": "Apple",
                "deviceModel": "RealityDevice17,1",
                "userAgent": PLAYER_USER_AGENT,
                "osName": "visionOS",
                "osVersion": "26.5.23O471",
                "hl": "en",
                "timeZone": "UTC",
                "utcOffsetMinutes": 0
            }},
            "playbackContext": {"contentPlaybackContext": {
                "html5Preference": "HTML5_PREF_WANTS",
                "signatureTimestamp": timestamp
            }}
        }))
        .send()
        .and_then(reqwest::blocking::Response::error_for_status)
        .map_err(|_| PlaybackError::Connection)?
        .json::<Value>()
        .map_err(|_| PlaybackError::Unavailable)?;
    if response
        .pointer("/playabilityStatus/status")
        .and_then(Value::as_str)
        != Some("OK")
    {
        return Err(PlaybackError::Unavailable);
    }

    response
        .pointer("/streamingData/adaptiveFormats")
        .and_then(Value::as_array)
        .ok_or(PlaybackError::Unavailable)?
        .iter()
        .filter_map(|format| {
            let mime_type = format["mimeType"].as_str()?.split(';').next()?;
            if mime_type != "audio/mp4" {
                return None;
            }
            let url = Url::parse(format["url"].as_str()?).ok()?;
            let host = url.host_str()?;
            if url.scheme() != "https" || !host.ends_with(".googlevideo.com") {
                return None;
            }
            Some((
                format["bitrate"].as_u64().unwrap_or_default(),
                AudioStream {
                    url: url.into(),
                    mime_type: mime_type.to_owned(),
                },
            ))
        })
        .max_by_key(|(bitrate, _)| *bitrate)
        .map(|(_, stream)| stream)
        .ok_or(PlaybackError::Unavailable)
}

fn config_value(page: &str, name: &str) -> Option<Value> {
    page.match_indices(name).find_map(|(index, name)| {
        let value = page[index + name.len()..]
            .trim_start()
            .strip_prefix(':')?
            .trim_start();
        serde_json::Deserializer::from_str(value)
            .into_iter()
            .next()?
            .ok()
    })
}
