use std::{collections::HashSet, sync::OnceLock, time::Duration};

use reqwest::blocking::Client;
use serde_json::{json, Value};

mod account;
mod lyrics;
mod playback;

uniffi::setup_scaffolding!();

const MUSIC_ORIGIN: &str = "https://music.youtube.com";
const CLIENT_VERSION: &str = "1.20261130.01.00";
const SONG_FILTER: &str = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D";

#[derive(Debug, uniffi::Record)]
pub struct Track {
    pub video_id: String,
    pub title: String,
    pub artist: String,
    pub artwork_url: Option<String>,
    pub album: Option<String>,
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum SearchError {
    #[error("Enter a song or artist to search.")]
    EmptyQuery,
    #[error("Couldn't reach YouTube Music.")]
    Connection,
    #[error("YouTube Music search is temporarily unavailable.")]
    Service,
    #[error("YouTube Music sent an unexpected response.")]
    Response,
}

#[uniffi::export]
pub fn search_tracks(query: String) -> Result<Vec<Track>, SearchError> {
    parse_results(&search_response(query, SONG_FILTER)?)
}

#[derive(Debug, uniffi::Enum)]
pub enum SearchCategory {
    Albums,
    Artists,
    Playlists,
}

#[uniffi::export]
pub fn search_collections(query: String, category: SearchCategory) -> Result<Vec<account::AccountCollection>, SearchError> {
    let filter = match category {
        SearchCategory::Albums => "EgWKAQIYAWoMEA4QChADEAQQCRAF",
        SearchCategory::Artists => "EgWKAQIgAWoMEA4QChADEAQQCRAF",
        SearchCategory::Playlists => "Eg-KAQwIABAAGAAgACgBMABqChAEEAMQCRAFEAo%3D",
    };
    let data = search_response(query, filter)?;
    let Some(sections) = search_sections(&data) else { return Ok(Vec::new()) };
    let mut seen = HashSet::new();
    Ok(sections.iter()
        .filter_map(|section| section.pointer("/musicShelfRenderer/contents")?.as_array())
        .flatten()
        .filter_map(account::music_item)
        .filter_map(|item| match item {
            account::MusicItem::Collection { collection } if seen.insert(collection.id.clone()) => Some(collection),
            _ => None,
        })
        .take(25)
        .collect())
}

#[uniffi::export]
pub fn search_suggestions(query: String) -> Result<Vec<String>, SearchError> {
    let response = search_request(query, "music/get_search_suggestions", None)?;
    Ok(response["contents"].as_array().into_iter().flatten()
        .filter_map(|section| section.pointer("/searchSuggestionsSectionRenderer/contents")?.as_array())
        .flatten()
        .filter_map(|item| item.pointer("/searchSuggestionRenderer/navigationEndpoint/searchEndpoint/query")?.as_str())
        .filter(|query| !query.trim().is_empty())
        .take(5)
        .map(str::to_owned)
        .collect())
}

fn search_response(query: String, filter: &str) -> Result<Value, SearchError> {
    search_request(query, "search", Some(filter))
}

fn search_request(query: String, endpoint: &str, filter: Option<&str>) -> Result<Value, SearchError> {
    let query = query.trim();
    if query.is_empty() {
        return Err(SearchError::EmptyQuery);
    }

    let client = http_client().map_err(|_| SearchError::Connection)?;
    let mut body = json!({
            "context": {"client": {
                "clientName": "WEB_REMIX",
                "clientVersion": CLIENT_VERSION,
                "hl": "en"
            }}
        });
    if let Some(filter) = filter {
        body["query"] = json!(query);
        body["params"] = json!(filter);
    } else {
        body["input"] = json!(query);
    }
    let response = client
        .post(format!("{MUSIC_ORIGIN}/youtubei/v1/{endpoint}?alt=json"))
        .header("Origin", MUSIC_ORIGIN)
        .header("X-YouTube-Client-Name", "67")
        .header("X-YouTube-Client-Version", CLIENT_VERSION)
        .json(&body)
        .send()
        .map_err(|_| SearchError::Connection)?
        .error_for_status()
        .map_err(|_| SearchError::Service)?;
    response.json::<Value>().map_err(|_| SearchError::Response)
}

#[uniffi::export]
pub fn radio_tracks(video_id: String, session: Option<String>) -> Result<Vec<Track>, SearchError> {
    if !is_video_id(&video_id) {
        return Err(SearchError::Response);
    }
    let client = http_client().map_err(|_| SearchError::Connection)?;
    let mut request = client
        .post(format!("{MUSIC_ORIGIN}/youtubei/v1/next?alt=json"))
        .header("Origin", MUSIC_ORIGIN)
        .header("X-YouTube-Client-Name", "67")
        .header("X-YouTube-Client-Version", CLIENT_VERSION);
    if let Some(session) = session {
        let auth = account::session_authorization(&session).map_err(|_| SearchError::Service)?;
        request = request.header("Cookie", session).header("Authorization", auth).header("X-Origin", MUSIC_ORIGIN);
    }
    let data = request
        .json(&json!({
            "context": {"client": {
                "clientName": "WEB_REMIX",
                "clientVersion": CLIENT_VERSION,
                "hl": "en"
            }},
            "videoId": video_id,
            "playlistId": format!("RDAMVM{video_id}"),
            "isAudioOnly": true
        }))
        .send()
        .map_err(|_| SearchError::Connection)?
        .error_for_status()
        .map_err(|_| SearchError::Service)?
        .json::<Value>()
        .map_err(|_| SearchError::Response)?;
    let tabs = data
        .pointer("/contents/singleColumnMusicWatchNextResultsRenderer/tabbedRenderer/watchNextTabbedResultsRenderer/tabs")
        .and_then(Value::as_array)
        .ok_or(SearchError::Response)?;
    let entries = tabs.iter().find_map(|tab| {
        tab.pointer("/tabRenderer/content/musicQueueRenderer/content/playlistPanelRenderer/contents")?.as_array()
    }).ok_or(SearchError::Response)?;
    let mut seen = HashSet::from([video_id]);
    Ok(entries.iter()
        .filter_map(|entry| {
            let row = entry.get("playlistPanelVideoRenderer").or_else(|| {
                entry.pointer("/playlistPanelVideoWrapperRenderer/primaryRenderer/playlistPanelVideoRenderer")
            })?;
            let id = row["videoId"].as_str()?;
            let title = panel_text(&row["title"]);
            if !is_video_id(id) || title.trim().is_empty() || !seen.insert(id.to_owned()) {
                return None;
            }
            Some(Track {
                video_id: id.to_owned(),
                title,
                artist: panel_text(&row["shortBylineText"]),
                artwork_url: row.pointer("/thumbnail/thumbnails")
                    .and_then(Value::as_array)
                    .and_then(|images| images.last())
                    .and_then(|image| image["url"].as_str())
                    .filter(|url| url.starts_with("https://"))
                    .map(str::to_owned),
                album: None,
            })
        })
        .collect())
}

fn panel_text(value: &Value) -> String {
    value["runs"].as_array().into_iter().flatten().filter_map(|run| run["text"].as_str()).collect()
}

#[cfg(test)]
mod radio_tests {
    use super::*;

    #[test]
    #[ignore = "calls YouTube Music"]
    fn radio_changes_with_seed_and_excludes_the_seed() {
        let first = "4NRXx6U8ABQ";
        let second = "34Na4j8AVgA";
        let ids = |seed: &str| {
            let tracks = radio_tracks(seed.to_owned(), None).unwrap();
            assert!(tracks.len() >= 12);
            assert!(tracks.iter().all(|track| track.video_id != seed));
            tracks.into_iter().map(|track| track.video_id).collect::<Vec<_>>()
        };
        assert_ne!(ids(first), ids(second));
    }
}

fn http_client() -> Result<&'static Client, &'static reqwest::Error> {
    static CLIENT: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
    CLIENT
        .get_or_init(|| Client::builder().timeout(Duration::from_secs(15)).build())
        .as_ref()
}

fn is_video_id(value: &str) -> bool {
    value.len() == 11
        && value
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"-_".contains(&byte))
}

fn search_sections(data: &Value) -> Option<&Vec<Value>> {
    data.pointer("/contents/tabbedSearchResultsRenderer/tabs")
        .and_then(Value::as_array)
        .and_then(|tabs| tabs.iter().find_map(|tab| {
            tab.pointer("/tabRenderer/content/sectionListRenderer/contents")
                .and_then(Value::as_array)
        }))
        .or_else(|| data.pointer("/contents/sectionListRenderer/contents").and_then(Value::as_array))
}

fn parse_results(data: &Value) -> Result<Vec<Track>, SearchError> {
    let Some(sections) = search_sections(data) else { return Ok(Vec::new()) };
    let mut seen = HashSet::new();
    Ok(sections
        .iter()
        .filter_map(|section| section.pointer("/musicShelfRenderer/contents")?.as_array())
        .flatten()
        .filter_map(|entry| parse_track(&entry["musicResponsiveListItemRenderer"]))
        .filter(|track| seen.insert(track.video_id.clone()))
        .take(25)
        .collect())
}

fn parse_track(row: &Value) -> Option<Track> {
    let columns = row["flexColumns"].as_array()?;
    let title_runs = columns
        .first()?
        .pointer("/musicResponsiveListItemFlexColumnRenderer/text/runs")?
        .as_array()?;
    let watch = title_runs
        .first()?
        .pointer("/navigationEndpoint/watchEndpoint");
    let video_id = row
        .pointer("/playlistItemData/videoId")
        .or_else(|| watch.and_then(|value| value.get("videoId")))?
        .as_str()?;
    if !is_video_id(video_id) {
        return None;
    }
    let title: String = title_runs
        .iter()
        .filter_map(|run| run["text"].as_str())
        .collect();
    if title.trim().is_empty() {
        return None;
    }
    let subtitle_runs = columns
        .get(1)
        .and_then(|column| column.pointer("/musicResponsiveListItemFlexColumnRenderer/text/runs"))
        .and_then(Value::as_array)
        .map(Vec::as_slice)
        .unwrap_or_default();
    let artist: String = subtitle_runs
        .iter()
        .map_while(|run| run["text"].as_str())
        .take_while(|text| !text.contains('•'))
        .collect();
    let artwork_url = row
        .pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails")
        .and_then(Value::as_array)
        .and_then(|images| images.last())
        .and_then(|image| image["url"].as_str())
        .filter(|url| url.starts_with("https://"))
        .map(str::to_owned);
    let album = subtitle_runs.iter().find_map(|run| {
        let id = run.pointer("/navigationEndpoint/browseEndpoint/browseId")?.as_str()?;
        if id.starts_with("MPRE") { run["text"].as_str().map(str::to_owned) } else { None }
    });
    Some(Track {
        video_id: video_id.to_owned(),
        title,
        artist: artist.trim().to_owned(),
        artwork_url,
        album,
    })
}
mod recognition;
