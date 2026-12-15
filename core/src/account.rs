use std::{
    collections::HashSet,
    sync::OnceLock,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

use reqwest::{blocking::Client, redirect::Policy};
use serde_json::{json, Value};
use sha1::{Digest, Sha1};

use crate::{is_video_id, parse_track, Track, CLIENT_VERSION, MUSIC_ORIGIN};

const SAVED_PLAYLISTS: &str = "FEmusic_liked_playlists";

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum AccountError {
    #[error("Sign in to YouTube Music again.")]
    Unauthorized,
    #[error("Couldn't reach YouTube Music.")]
    Connection,
    #[error("YouTube Music returned an unexpected response.")]
    Response,
}

#[derive(Debug, uniffi::Record)]
pub struct AccountCollection {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub artwork_url: Option<String>,
}

#[derive(Debug, uniffi::Enum)]
pub enum MusicItem {
    Song {
        track: Track,
        playlist_entry_id: Option<String>,
        thumbnails: Vec<MusicThumbnail>,
    },
    Collection { collection: AccountCollection },
}

#[derive(Debug, uniffi::Record)]
pub struct MusicThumbnail {
    pub url: String,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, uniffi::Record)]
pub struct MusicSection {
    pub title: String,
    pub items: Vec<MusicItem>,
}

#[derive(Debug, uniffi::Record)]
pub struct MusicPage {
    pub sections: Vec<MusicSection>,
    pub next_page: Option<String>,
    pub artwork_url: Option<String>,
    pub editable: bool,
    pub visitor_data: Option<String>,
    pub reported_track_count: Option<u32>,
}

fn account_client() -> Result<&'static Client, AccountError> {
    static CLIENT: OnceLock<Result<Client, reqwest::Error>> = OnceLock::new();
    CLIENT
        .get_or_init(|| {
            Client::builder()
                .timeout(Duration::from_secs(15))
                .redirect(Policy::none())
                .build()
        })
        .as_ref()
        .map_err(|_| AccountError::Connection)
}

#[uniffi::export]
pub fn account_music_browse(
    session: String,
    id: String,
    page: Option<String>,
    visitor_data: Option<String>,
) -> Result<MusicPage, AccountError> {
    browse(Some(&session), id, page, visitor_data)
}

#[uniffi::export]
pub fn public_music_browse(
    id: String, page: Option<String>, visitor_data: Option<String>,
) -> Result<MusicPage, AccountError> {
    if !["MPRE", "VLPL", "VLRD", "VLOLAK", "UC"].iter().any(|prefix| id.starts_with(prefix))
        && !matches!(id.as_str(), "FEmusic_explore" | "FEmusic_charts" |
            "FEmusic_moods_and_genres" | "FEmusic_new_releases" | "FEmusic_new_releases_albums")
        && !id.strip_prefix("FEmusic_moods_and_genres_category:").is_some_and(|params| !params.is_empty())
    {
        return Err(AccountError::Response);
    }
    browse(None, id, page, visitor_data)
}

fn browse(
    session: Option<&str>, id: String, page: Option<String>, visitor_data: Option<String>,
) -> Result<MusicPage, AccountError> {
    let mood_params = id.strip_prefix("FEmusic_moods_and_genres_category:");
    let mut body = json!({
        "browseId": if mood_params.is_some() { "FEmusic_moods_and_genres_category" } else { id.as_str() },
        "context": {"client": {
            "clientName": "WEB_REMIX",
            "clientVersion": CLIENT_VERSION,
            "hl": "en"
        }}
    });
    if let Some(params) = mood_params {
        body["params"] = json!(params);
    }
    let mut url = reqwest::Url::parse(&format!("{MUSIC_ORIGIN}/youtubei/v1/browse?alt=json"))
        .map_err(|_| AccountError::Response)?;
    if let Some(page) = page.as_deref() {
        if id == SAVED_PLAYLISTS {
            let encoded = page.replace('+', "%2B");
            let encoded = reqwest::Url::parse(&format!("{MUSIC_ORIGIN}/?token={encoded}"))
                .map_err(|_| AccountError::Response)?;
            let token = encoded.query_pairs().next().ok_or(AccountError::Response)?.1;
            url.query_pairs_mut()
                .append_pair("ctoken", &token)
                .append_pair("continuation", &token);
        } else if id.starts_with("VL") {
            body = json!({"context": body["context"], "continuation": page});
        } else {
            body["continuation"] = json!(page);
        }
    }
    if let Some(visitor) = visitor_data.as_deref() {
        body["context"]["client"]["visitorData"] = json!(visitor);
    }
    let mut request = account_client()?
        .post(url)
        .header("Origin", MUSIC_ORIGIN)
        .header("X-YouTube-Client-Name", "67")
        .header("X-YouTube-Client-Version", CLIENT_VERSION);
    if let Some(visitor) = visitor_data.as_deref() {
        request = request.header("X-Goog-Visitor-Id", visitor);
    }
    if let Some(session) = session {
        request = request.header("Cookie", session).header("X-Origin", MUSIC_ORIGIN)
            .header("Authorization", session_authorization(session)?);
    }
    let response = request
        .json(&body)
        .send()
        .map_err(|_| AccountError::Connection)?;
    match response.status().as_u16() {
        200 => {}
        401 | 403 => return Err(AccountError::Unauthorized),
        _ => return Err(AccountError::Response),
    }
    let data = response
        .json::<Value>()
        .map_err(|_| AccountError::Response)?;
    if session.is_some() && !is_signed_in(&data) {
        return Err(AccountError::Unauthorized);
    }
    let mut sections = Vec::new();
    collect_music_sections(&data["contents"], &mut sections);
    collect_music_sections(
        &data["contents"]["twoColumnBrowseResultsRenderer"]["secondaryContents"],
        &mut sections,
    );
    collect_music_sections(&data["continuationContents"], &mut sections);
    collect_music_sections(&data["onResponseReceivedActions"], &mut sections);
    if id.starts_with("UC") {
        sections = artist_sections(sections);
    }
    Ok(MusicPage {
        sections,
        next_page: if id == SAVED_PLAYLISTS {
            saved_playlist_next(&data)
        } else if id.starts_with("UC") {
            None
        } else if id.starts_with("VL") {
            playlist_track_next(&data)
        } else {
            continuation(&data)
        },
        artwork_url: collection_artwork(&data),
        editable: contains_key(&data["header"], "musicEditablePlaylistDetailHeaderRenderer")
            || contains_key(&data["contents"], "musicEditablePlaylistDetailHeaderRenderer"),
        visitor_data: if id.starts_with("VL") {
            visitor_data.or_else(|| data.pointer("/responseContext/visitorData").and_then(Value::as_str).map(str::to_owned))
        } else {
            None
        },
        reported_track_count: if id.starts_with("VL") && page.is_none() {
            playlist_header_track_count(&data)
        } else {
            None
        },
    })
}

fn playlist_header_track_count(data: &Value) -> Option<u32> {
    let header = data
        .pointer("/contents/twoColumnBrowseResultsRenderer/tabs/0/tabRenderer/content/sectionListRenderer/contents/0")
        .unwrap_or(&data["header"]);
    [
        &header["musicResponsiveHeaderRenderer"],
        &header["musicEditablePlaylistDetailHeaderRenderer"]["header"]["musicResponsiveHeaderRenderer"],
        &header["musicDetailHeaderRenderer"],
    ].into_iter().find_map(|renderer| {
        renderer.pointer("/secondSubtitle/runs")?.as_array()?.iter().find_map(|run| {
            let value = run["text"].as_str()?;
            let (number, unit) = value.trim().split_once(' ')?;
            if !matches!(unit, "song" | "songs" | "track" | "tracks") {
                return None;
            }
            number.replace(',', "").parse().ok()
        })
    })
}

fn playlist_track_next(data: &Value) -> Option<String> {
    if let Some(shelf) = playlist_track_shelf(&data["contents"]) {
        return continuation(shelf);
    }
    continuation(&data["onResponseReceivedActions"]).or_else(|| {
        continuation(&data["continuationContents"]["musicPlaylistShelfContinuation"])
            .or_else(|| continuation(&data["continuationContents"]["musicShelfContinuation"]))
            .or_else(|| continuation(&data["contents"]))
    })
}

fn playlist_track_shelf(node: &Value) -> Option<&Value> {
    if let Some(shelf) = node.get("musicPlaylistShelfRenderer") {
        return Some(shelf);
    }
    if let Some(items) = node.as_array() {
        return items.iter().find_map(playlist_track_shelf);
    }
    [
        "twoColumnBrowseResultsRenderer", "secondaryContents", "singleColumnBrowseResultsRenderer",
        "tabs", "tabRenderer", "content", "sectionListRenderer", "contents", "itemSectionRenderer",
    ].into_iter().filter_map(|key| node.get(key)).find_map(playlist_track_shelf)
}

fn contains_key(value: &Value, key: &str) -> bool {
    match value {
        Value::Object(fields) => fields.contains_key(key) || fields.values().any(|value| contains_key(value, key)),
        Value::Array(items) => items.iter().any(|value| contains_key(value, key)),
        _ => false,
    }
}

#[derive(Debug, uniffi::Record)]
pub struct PlaylistTarget {
    pub id: String,
    pub title: String,
    pub contains_track: bool,
}

#[derive(Debug, uniffi::Enum)]
pub enum PlaylistChange {
    Add { video_id: String },
    Remove { video_id: String, entry_id: String },
    Rename { title: String },
}

#[derive(Debug, uniffi::Record)]
pub struct AccountProfile {
    pub name: String,
    pub email: Option<String>,
    pub photo: Option<String>,
}

#[uniffi::export]
pub fn account_profile(session: String) -> Result<AccountProfile, AccountError> {
    let menu = account_action(&session, "account/account_menu", json!({}))?;
    let header = menu["actions"].as_array().into_iter().flatten()
        .find_map(|action| action.pointer(
            "/openPopupAction/popup/multiPageMenuRenderer/header/activeAccountHeaderRenderer"
        ))
        .or_else(|| menu.pointer("/header/activeAccountHeaderRenderer"))
        .ok_or(AccountError::Response)?;
    let field = |key: &str| {
        let value = &header[key];
        value.as_str().or_else(|| value["simpleText"].as_str())
            .map(str::to_owned).unwrap_or_else(|| text(value))
    };
    let name = field("accountName");
    let email = ["email", "accountEmail", "emailAddress"].iter()
        .map(|key| field(key))
        .find(|s| is_email(s))
        .or_else(|| {
            let accounts = account_action(&session, "account/accounts_list", json!({})).ok()?;
            selected_email(&accounts)
        });
    let photo = header.pointer("/accountPhoto/thumbnails").and_then(Value::as_array)
        .and_then(|images| images.iter().rev().find_map(|image| https_url(&image["url"])));
    Ok(AccountProfile { name, email, photo })
}

fn is_email(value: &str) -> bool {
    !value.contains(char::is_whitespace) && matches!(value.split_once('@'),
        Some((user, host)) if !user.is_empty() && host.contains('.') && !host.contains('@'))
}

fn selected_email(node: &Value) -> Option<String> {
    if let Some(section) = node.get("accountSectionListRenderer") {
        let selected = section["contents"].as_array()?.iter()
            .filter_map(|group| group.pointer("/accountItemSectionRenderer/contents")?.as_array())
            .flatten()
            .any(|item| item["accountItem"]["isSelected"] == true);
        if !selected {
            return None;
        }
        let value = section.pointer("/header/googleAccountHeaderRenderer/email")?;
        let address = value.as_str().or_else(|| value["simpleText"].as_str())
            .map(str::to_owned).unwrap_or_else(|| text(value));
        return is_email(&address).then_some(address);
    }
    match node {
        Value::Array(items) => items.iter().find_map(selected_email),
        Value::Object(fields) => fields.values().find_map(selected_email),
        _ => None,
    }
}

fn account_action(session: &str, endpoint: &str, mut body: Value) -> Result<Value, AccountError> {
    body["context"] = json!({"client": {
        "clientName": "WEB_REMIX", "clientVersion": CLIENT_VERSION, "hl": "en"
    }});
    let response = account_client()?
        .post(format!("{MUSIC_ORIGIN}/youtubei/v1/{endpoint}?alt=json"))
        .header("Cookie", session)
        .header("Authorization", session_authorization(session)?)
        .header("Origin", MUSIC_ORIGIN)
        .header("X-Origin", MUSIC_ORIGIN)
        .header("X-YouTube-Client-Name", "67")
        .header("X-YouTube-Client-Version", CLIENT_VERSION)
        .json(&body)
        .send()
        .map_err(|_| AccountError::Connection)?;
    match response.status().as_u16() {
        200 => {}
        401 | 403 => return Err(AccountError::Unauthorized),
        _ => return Err(AccountError::Response),
    }
    let value: Value = response.json().map_err(|_| AccountError::Response)?;
    if value.get("error").is_some() {
        return Err(AccountError::Response);
    }
    Ok(value)
}

#[uniffi::export]
pub fn account_like_song(session: String, video_id: String, liked: bool) -> Result<(), AccountError> {
    if !is_video_id(&video_id) {
        return Err(AccountError::Response);
    }
    let endpoint = if liked { "like/like" } else { "like/removelike" };
    account_action(&session, endpoint, json!({"target": {"videoId": video_id}})).map(|_| ())
}

#[uniffi::export]
pub fn account_playlist_targets(session: String, video_id: String) -> Result<Vec<PlaylistTarget>, AccountError> {
    if !is_video_id(&video_id) {
        return Err(AccountError::Response);
    }
    let data = account_action(&session, "playlist/get_add_to_playlist", json!({"videoIds": [video_id]}))?;
    let mut targets = Vec::new();
    collect_playlist_targets(&data, &mut targets, &mut HashSet::new());
    Ok(targets)
}

fn collect_playlist_targets(value: &Value, targets: &mut Vec<PlaylistTarget>, seen: &mut HashSet<String>) {
    match value {
        Value::Object(fields) => {
            for (key, row) in fields {
                if matches!(key.as_str(), "playlistAddToOptionRenderer" | "addToPlaylistItemRenderer") {
                    let title = text(&row["title"]);
                    let id = row["playlistId"].as_str().or_else(|| {
                        row.pointer("/serviceEndpoint/playlistEditEndpoint/playlistId").and_then(Value::as_str)
                    });
                    if let Some(id) = id.and_then(playlist_id) {
                        if !title.trim().is_empty() && seen.insert(id.to_owned()) {
                            targets.push(PlaylistTarget {
                                id: id.to_owned(),
                                title,
                                contains_track: row["selected"].as_bool() == Some(true)
                                    || row["containsSelectedVideos"].as_str() == Some("ALL")
                                    || row["containsSelectedVideos"].as_bool() == Some(true),
                            });
                        }
                    }
                } else {
                    collect_playlist_targets(row, targets, seen);
                }
            }
        }
        Value::Array(items) => {
            for item in items {
                collect_playlist_targets(item, targets, seen);
            }
        }
        _ => {}
    }
}

fn playlist_id(value: &str) -> Option<&str> {
    let id = value.strip_prefix("VL").unwrap_or(value);
    (id != "LM" && !id.is_empty() && id.len() <= 150 &&
        id.bytes().all(|byte| byte.is_ascii_alphanumeric() || b"-_".contains(&byte))).then_some(id)
}

#[uniffi::export]
pub fn account_edit_playlist(session: String, playlist: String, change: PlaylistChange) -> Result<(), AccountError> {
    let id = playlist_id(&playlist).ok_or(AccountError::Response)?;
    let action = match change {
        PlaylistChange::Add { video_id } if is_video_id(&video_id) => json!({
            "action": "ACTION_ADD_VIDEO", "addedVideoId": video_id, "dedupeOption": "DEDUPE_OPTION_SKIP"
        }),
        PlaylistChange::Remove { video_id, entry_id } if is_video_id(&video_id) && !entry_id.is_empty() => json!({
            "action": "ACTION_REMOVE_VIDEO", "removedVideoId": video_id, "setVideoId": entry_id
        }),
        PlaylistChange::Rename { title } if !title.trim().is_empty() => json!({
            "action": "ACTION_SET_PLAYLIST_NAME", "playlistName": title.trim()
        }),
        _ => return Err(AccountError::Response),
    };
    let data = account_action(&session, "browse/edit_playlist", json!({"playlistId": id, "actions": [action]}))?;
    if data["status"].as_str() != Some("STATUS_SUCCEEDED") {
        return Err(AccountError::Response);
    }
    Ok(())
}

fn saved_playlist_next(data: &Value) -> Option<String> {
    let tabs = data
        .pointer("/contents/singleColumnBrowseResultsRenderer/tabs")
        .and_then(Value::as_array);
    if let Some(tabs) = tabs {
        return tabs.iter()
            .filter_map(|tab| {
                tab.pointer("/tabRenderer/content/sectionListRenderer/contents")?.as_array()
            })
            .flatten()
            .filter_map(|section| {
                section.get("gridRenderer")
                    .or_else(|| section.pointer("/itemSectionRenderer/contents/0/gridRenderer"))
            })
            .find_map(continuation);
    }
    continuation(data)
}

fn collection_artwork(data: &Value) -> Option<String> {
    let header_sections = data
        .pointer("/contents/twoColumnBrowseResultsRenderer/tabs/0/tabRenderer/content/sectionListRenderer/contents")
        .and_then(Value::as_array)
        .into_iter()
        .flatten();
    std::iter::once(&data["header"])
        .chain(header_sections)
        .find_map(|section| {
            [
                &section["musicDetailHeaderRenderer"],
                &section["musicImmersiveHeaderRenderer"],
                &section["musicVisualHeaderRenderer"],
                &section["musicResponsiveHeaderRenderer"],
                &section["musicEditablePlaylistDetailHeaderRenderer"]["header"]
                    ["musicResponsiveHeaderRenderer"],
            ]
            .into_iter()
            .find_map(|header| music_artwork(&header["thumbnail"]))
        })
}

pub(crate) fn session_authorization(session: &str) -> Result<String, AccountError> {
    let cookie = |key| {
        session
            .split(';')
            .filter_map(|pair| pair.trim().split_once('='))
            .find(|(name, value)| *name == key && !value.is_empty())
            .map(|(_, value)| value)
    };
    let primary = cookie("SAPISID")
        .or_else(|| cookie("__Secure-3PAPISID"))
        .ok_or(AccountError::Unauthorized)?;
    let timestamp = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_err(|_| AccountError::Unauthorized)?
        .as_secs();
    let sign = |scheme, secret| {
        let hash = Sha1::digest(format!("{timestamp} {secret} {MUSIC_ORIGIN}").as_bytes());
        format!("{scheme} {timestamp}_{hash:x}")
    };
    let mut auth = vec![sign("SAPISIDHASH", primary)];
    for (name, scheme) in [
        ("__Secure-1PAPISID", "SAPISID1PHASH"),
        ("__Secure-3PAPISID", "SAPISID3PHASH"),
    ] {
        if let Some(value) = cookie(name) {
            auth.push(sign(scheme, value));
        }
    }
    Ok(auth.join(" "))
}

fn continuation(node: &Value) -> Option<String> {
    if let Some(token) = node
        .pointer("/continuationItemRenderer/continuationEndpoint/continuationCommand/token")
        .or_else(|| node.pointer("/nextContinuationData/continuation"))
        .and_then(Value::as_str)
    {
        return Some(token.to_owned());
    }
    if let Some(token) = node
        .pointer("/continuationItemRenderer/continuationEndpoint/commandExecutorCommand/commands")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .filter_map(|command| command.get("continuationCommand"))
        .filter(|command| command["request"] == "CONTINUATION_REQUEST_TYPE_BROWSE")
        .find_map(|command| command["token"].as_str())
    {
        return Some(token.to_owned());
    }
    if let Some(array) = node.as_array() {
        return array.iter().rev().find_map(continuation);
    }
    // Home pagination lives on the outer section list, ahead of carousel-level tokens.
    if let Some(token) = node.get("continuations").and_then(continuation) {
        return Some(token);
    }
    [
        "contents",
        "continuationContents",
        "singleColumnBrowseResultsRenderer",
        "twoColumnBrowseResultsRenderer",
        "secondaryContents",
        "tabs",
        "tabRenderer",
        "content",
        "items",
        "sectionListRenderer",
        "musicShelfRenderer",
        "musicPlaylistShelfRenderer",
        "gridRenderer",
        "sectionListContinuation",
        "musicShelfContinuation",
        "musicPlaylistShelfContinuation",
        "gridContinuation",
        "onResponseReceivedActions",
        "appendContinuationItemsAction",
        "continuationItems",
    ]
    .into_iter()
    .filter_map(|key| node.get(key))
    .find_map(continuation)
}

fn https_url(value: &Value) -> Option<String> {
    value
        .as_str()
        .filter(|value| value.starts_with("https://"))
        .map(str::to_owned)
}

fn is_signed_in(data: &Value) -> bool {
    match data
        .pointer("/responseContext/mainAppWebResponseContext/loggedOut")
        .and_then(Value::as_bool)
    {
        Some(logged_out) => !logged_out,
        None => data
            .pointer("/responseContext/serviceTrackingParams")
            .and_then(Value::as_array)
            .into_iter()
            .flatten()
            .filter_map(|service| service["params"].as_array())
            .flatten()
            .any(|param| param["key"] == "logged_in" && param["value"] == "1"),
    }
}

fn artist_sections(sections: Vec<MusicSection>) -> Vec<MusicSection> {
    let mut songs = Vec::new();
    let mut albums = Vec::new();
    let mut related = Vec::new();
    let mut seen = HashSet::new();
    for section in sections {
        let top_songs = songs.is_empty();
        for item in section.items {
            match &item {
                MusicItem::Song { .. } if top_songs => songs.push(item),
                MusicItem::Collection { collection } if collection.id.starts_with("MPRE")
                    || collection.id.starts_with("VLOLAK5uy_") => {
                    if seen.insert(collection.id.clone()) { albums.push(item); }
                }
                MusicItem::Collection { collection } if collection.id.starts_with("UC") => {
                    if seen.insert(collection.id.clone()) { related.push(item); }
                }
                _ => {}
            }
        }
    }
    [("Top songs", songs), ("Albums", albums), ("Related artists", related)]
        .into_iter()
        .filter(|(_, items)| !items.is_empty())
        .map(|(title, items)| MusicSection { title: title.to_owned(), items })
        .collect()
}

fn collect_music_sections(node: &Value, sections: &mut Vec<MusicSection>) {
    for (key, header) in [
        (
            "musicCarouselShelfRenderer",
            "/header/musicCarouselShelfBasicHeaderRenderer/title",
        ),
        ("musicShelfRenderer", "/title"),
        ("musicPlaylistShelfRenderer", "/title"),
        ("gridRenderer", "/header/gridHeaderRenderer/title"),
        ("musicShelfContinuation", "/title"),
        ("musicPlaylistShelfContinuation", "/title"),
        ("gridContinuation", "/title"),
    ] {
        if let Some(shelf) = node.get(key) {
            let entries = shelf
                .get("contents")
                .or_else(|| shelf.get("items"))
                .and_then(Value::as_array);
            let items: Vec<_> = entries
                .into_iter()
                .flatten()
                .filter_map(music_item)
                .collect();
            if !items.is_empty() {
                sections.push(MusicSection {
                    title: shelf.pointer(header).map(text).unwrap_or_default(),
                    items,
                });
            }
            return;
        }
    }
    if let Some(children) = node.as_array() {
        // Some continuations consist directly of items rather than shelves.
        let items: Vec<_> = children.iter().filter_map(music_item).collect();
        if !items.is_empty() {
            sections.push(MusicSection {
                title: String::new(),
                items,
            });
            return;
        }
        for child in children {
            collect_music_sections(child, sections);
        }
    } else {
        for key in [
            "singleColumnBrowseResultsRenderer",
            "twoColumnBrowseResultsRenderer",
            "tabs",
            "tabRenderer",
            "content",
            "sectionListRenderer",
            "contents",
            "itemSectionRenderer",
            "sectionListContinuation",
            "appendContinuationItemsAction",
            "continuationItems",
        ] {
            if let Some(child) = node.get(key) {
                collect_music_sections(child, sections);
            }
        }
    }
}

pub(crate) fn music_item(entry: &Value) -> Option<MusicItem> {
    if let Some(button) = entry.get("musicNavigationButtonRenderer") {
        let title = text(&button["buttonText"]);
        let browse = button.pointer("/clickCommand/browseEndpoint")?;
        let id = match browse["browseId"].as_str()? {
            "FEmusic_moods_and_genres_category" => {
                format!("FEmusic_moods_and_genres_category:{}", browse["params"].as_str()?)
            }
            id @ ("FEmusic_charts" | "FEmusic_moods_and_genres" | "FEmusic_new_releases") => id.to_owned(),
            _ => return None,
        };
        return Some(MusicItem::Collection {
            collection: AccountCollection { id, title, subtitle: String::new(), artwork_url: None },
        });
    }
    if let Some(row) = entry.get("musicTwoRowItemRenderer") {
        let title = text(&row["title"]);
        let subtitle = text(&row["subtitle"]);
        let endpoint = row
            .get("navigationEndpoint")
            .or_else(|| row.pointer("/title/runs/0/navigationEndpoint"))?;
        return music_target(endpoint, title, subtitle, &row["thumbnailRenderer"]);
    }
    let row = entry.get("musicResponsiveListItemRenderer")?;
    if let Some(track) = parse_track(row) {
        return Some(MusicItem::Song {
            track,
            thumbnails: music_thumbnails(&row["thumbnail"]),
            playlist_entry_id: row.pointer("/playlistItemData/playlistSetVideoId")
                .and_then(Value::as_str)
                .or_else(|| row.pointer("/playlistItemData/setVideoId").and_then(Value::as_str))
                .or_else(|| {
                    row.pointer("/menu/menuRenderer/items").and_then(Value::as_array)?
                        .iter()
                        .filter_map(|item| item.pointer("/menuServiceItemRenderer/serviceEndpoint/playlistEditEndpoint/actions")?.as_array())
                        .flatten()
                        .find(|action| action["removedVideoId"].as_str() == row.pointer("/playlistItemData/videoId").and_then(Value::as_str))?
                        .get("setVideoId")?.as_str()
                })
                .map(str::to_owned),
        });
    }
    let title = row.pointer("/flexColumns/0/musicResponsiveListItemFlexColumnRenderer/text")?;
    let subtitle = row
        .pointer("/flexColumns/1/musicResponsiveListItemFlexColumnRenderer/text")
        .map(text)
        .unwrap_or_default();
    let endpoint = row.get("navigationEndpoint")
        .or_else(|| title.pointer("/runs/0/navigationEndpoint"))
        .or_else(|| row.pointer("/overlay/musicItemThumbnailOverlayRenderer/content/musicPlayButtonRenderer/playNavigationEndpoint"))?;
    music_target(
        endpoint,
        text(title),
        subtitle,
        &row["thumbnail"],
    )
}

fn music_target(
    endpoint: &Value,
    title: String,
    subtitle: String,
    thumbnail: &Value,
) -> Option<MusicItem> {
    if title.trim().is_empty() {
        return None;
    }
    let artwork_url = music_artwork(thumbnail);
    if let Some(id) = endpoint
        .pointer("/watchEndpoint/videoId")
        .and_then(Value::as_str)
        .filter(|id| is_video_id(id))
    {
        return Some(MusicItem::Song {
            playlist_entry_id: None,
            thumbnails: music_thumbnails(thumbnail),
            track: Track {
                video_id: id.to_owned(),
                title,
                artist: subtitle,
                artwork_url,
                album: None,
            },
        });
    }
    let id = endpoint
        .pointer("/browseEndpoint/browseId")
        .and_then(Value::as_str)?;
    Some(MusicItem::Collection {
        collection: AccountCollection {
            id: id.to_owned(),
            title,
            subtitle,
            artwork_url,
        },
    })
}

fn thumbnail_entries(thumbnail: &Value) -> Option<&Vec<Value>> {
    thumbnail
        .pointer("/musicThumbnailRenderer/thumbnail/thumbnails")
        .or_else(|| thumbnail.pointer("/croppedSquareThumbnailRenderer/thumbnail/thumbnails"))?
        .as_array()
}

fn music_artwork(thumbnail: &Value) -> Option<String> {
    thumbnail_entries(thumbnail)?
        .iter()
        .rev()
        .find_map(|item| https_url(&item["url"]))
}

fn music_thumbnails(thumbnail: &Value) -> Vec<MusicThumbnail> {
    thumbnail_entries(thumbnail)
        .into_iter()
        .flatten()
        .filter_map(|item| {
            let width = u32::try_from(item["width"].as_u64()?).ok()?;
            let height = u32::try_from(item["height"].as_u64()?).ok()?;
            (width > 0 && height > 0).then_some(MusicThumbnail {
                url: https_url(&item["url"])?,
                width,
                height,
            })
        })
        .collect()
}

fn text(value: &Value) -> String {
    value["runs"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(|run| run["text"].as_str())
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn email_belongs_to_the_selected_account_group() {
        let group = |email: &str, selected: bool| json!({"accountSectionListRenderer": {
            "header": {"googleAccountHeaderRenderer": {"email": {"runs": [{"text": email}]}}},
            "contents": [{"accountItemSectionRenderer": {"contents": [
                {"accountItem": {"isSelected": selected}}
            ]}}]
        }});
        let list = json!([group("other@example.org", false), group("active@example.org", true)]);
        assert_eq!(selected_email(&list).as_deref(), Some("active@example.org"));
        assert_eq!(selected_email(&list[0]), None);
    }

    #[test]
    fn only_confirmed_account_responses_are_accepted() {
        let logged_out = json!({
            "responseContext": {
                "mainAppWebResponseContext": {"loggedOut": true},
                "serviceTrackingParams": [{"params": [{"key": "logged_in", "value": "1"}]}]
            }
        });
        assert!(!is_signed_in(&logged_out));
        assert!(!is_signed_in(&json!({"responseContext": {}})));
        assert!(is_signed_in(&json!({
            "responseContext": {"serviceTrackingParams": [{"params": [{"key": "logged_in", "value": "1"}]}]}
        })));
    }

    #[test]
    fn home_preserves_provider_section_and_item_order() {
        let song = |title: &str, video: &str| {
            json!({
                "musicTwoRowItemRenderer": {
                    "title": {"runs": [{"text": title}]},
                    "navigationEndpoint": {"watchEndpoint": {"videoId": video}}
                }
            })
        };
        let shelf = |title: &str, entries: Vec<Value>| {
            json!({
                "musicCarouselShelfRenderer": {
                    "header": {"musicCarouselShelfBasicHeaderRenderer": {"title": {"runs": [{"text": title}]}}},
                    "contents": entries
                }
            })
        };
        let content = json!({"sectionListRenderer": {
            "contents": [
                shelf("From your account", vec![song("First", "abcdefghijk"), song("Second", "abcdefghijl")]),
                shelf("For you", vec![song("Third", "abcdefghijm")])
            ],
            "continuations": [{"nextContinuationData": {"continuation": "next-home"}}]
        }});
        let mut sections = Vec::new();
        collect_music_sections(&content, &mut sections);
        assert_eq!(
            sections
                .iter()
                .map(|row| row.title.as_str())
                .collect::<Vec<_>>(),
            ["From your account", "For you"]
        );
        assert!(
            matches!(&sections[0].items[0], MusicItem::Song { track, .. } if track.title == "First")
        );
        assert!(
            matches!(&sections[0].items[1], MusicItem::Song { track, .. } if track.title == "Second")
        );
        assert_eq!(continuation(&content).as_deref(), Some("next-home"));
    }

    #[test]
    fn playlist_song_keeps_small_thumbnail_sizes_and_full_cover() {
        let entry = json!({"musicResponsiveListItemRenderer": {
            "playlistItemData": {"videoId": "abcdefghijk"},
            "flexColumns": [{"musicResponsiveListItemFlexColumnRenderer": {
                "text": {"runs": [{"text": "Song"}]}
            }}],
            "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [
                {"url": "https://images.example/small.jpg", "width": 96, "height": 96},
                {"url": "https://images.example/unknown.jpg"},
                {"url": "https://images.example/full.jpg", "width": 800, "height": 800}
            ]}}}
        }});
        let Some(MusicItem::Song { track, thumbnails, .. }) = music_item(&entry) else {
            panic!("expected a playlist song");
        };
        assert_eq!(track.artwork_url.as_deref(), Some("https://images.example/full.jpg"));
        assert_eq!(thumbnails.len(), 2);
        assert_eq!(thumbnails[0].url, "https://images.example/small.jpg");
        assert_eq!((thumbnails[0].width, thumbnails[0].height), (96, 96));
    }

    #[test]
    fn library_cards_can_link_from_the_title() {
        let entry = json!({"musicTwoRowItemRenderer": {
            "title": {"runs": [{"text": "Saved playlist", "navigationEndpoint": {
                "browseEndpoint": {"browseId": "VLsaved"}
            }}]}
        }});
        assert!(
            matches!(music_item(&entry), Some(MusicItem::Collection { collection }) if collection.id == "VLsaved")
        );
    }

    #[test]
    fn library_grid_reads_playlists_and_an_inline_next_page() {
        let data = json!({"continuationContents": {"sectionListContinuation": {"contents": [
            {"gridRenderer": {"items": [
                {"musicTwoRowItemRenderer": {
                    "title": {"runs": [{"text": "Saved playlist"}]},
                    "navigationEndpoint": {"browseEndpoint": {"browseId": "VLsaved"}}
                }},
                {"continuationItemRenderer": {"continuationEndpoint": {
                    "continuationCommand": {"token": "next-playlists"}
                }}}
            ]}}
        ]}}});
        let mut sections = Vec::new();
        collect_music_sections(&data["continuationContents"], &mut sections);
        assert!(
            matches!(&sections[0].items[0], MusicItem::Collection { collection } if collection.id == "VLsaved")
        );
        assert_eq!(continuation(&data).as_deref(), Some("next-playlists"));
        let first_page = json!({"contents": {"singleColumnBrowseResultsRenderer": {"tabs": [
            {"tabRenderer": {"content": {"sectionListRenderer": {
                "contents": data["continuationContents"]["sectionListContinuation"]["contents"],
                "continuations": [{"nextContinuationData": {"continuation": "other-section"}}]
            }}}}
        ]}}});
        assert_eq!(saved_playlist_next(&first_page).as_deref(), Some("next-playlists"));
    }

    #[test]
    fn album_cover_can_come_from_the_page_header() {
        let cover = "https://images.example/album";
        let thumbnail = json!({"croppedSquareThumbnailRenderer": {
            "thumbnail": {"thumbnails": [{"url": cover}]}
        }});
        let current = json!({"contents": {"twoColumnBrowseResultsRenderer": {"tabs": [{
            "tabRenderer": {"content": {"sectionListRenderer": {"contents": [
                {"musicResponsiveHeaderRenderer": {"thumbnail": thumbnail}}
            ]}}}
        }]}}});
        let legacy = json!({"header": {"musicDetailHeaderRenderer": {"thumbnail": thumbnail}}});
        assert_eq!(collection_artwork(&current).as_deref(), Some(cover));
        assert_eq!(collection_artwork(&legacy).as_deref(), Some(cover));
    }
}
    #[test]
    fn playlist_targets_use_edit_endpoints_and_dedupe() {
        let option = json!({"playlistAddToOptionRenderer": {
            "title": {"runs": [{"text": "Road trip"}]},
            "selected": true,
            "serviceEndpoint": {"playlistEditEndpoint": {"playlistId": "PLROADTRIP"}}
        }});
        let data = json!({"addToPlaylistRenderer": {"playlists": [option.clone(), option]}});
        let mut targets = Vec::new();
        collect_playlist_targets(&data, &mut targets, &mut HashSet::new());
        assert_eq!(targets.len(), 1);
        assert_eq!(targets[0].id, "PLROADTRIP");
        assert!(targets[0].contains_track);
    }
    #[test]
    fn playlist_pagination_follows_the_browse_command_on_the_track_shelf() {
        let more = json!({"continuationItemRenderer": {"continuationEndpoint": {
            "commandExecutorCommand": {"commands": [
                {"continuationCommand": {"request": "CONTINUATION_REQUEST_TYPE_WATCH_NEXT", "token": "other"}},
                {"continuationCommand": {"request": "CONTINUATION_REQUEST_TYPE_BROWSE", "token": "next-tracks"}}
            ]}
        }}});
        let data = json!({"contents": {"twoColumnBrowseResultsRenderer": {
            "secondaryContents": {"sectionListRenderer": {
                "continuations": [{"nextContinuationData": {"continuation": "suggested-items"}}],
                "contents": [{"musicPlaylistShelfRenderer": {"contents": [more.clone()]}}]
            }}
        }}});
        assert_eq!(playlist_track_next(&data).as_deref(), Some("next-tracks"));
        let page = json!({"onResponseReceivedActions": [{
            "appendContinuationItemsAction": {"continuationItems": [more]}
        }]});
        assert_eq!(playlist_track_next(&page).as_deref(), Some("next-tracks"));
        let mut finished = data;
        finished["contents"]["twoColumnBrowseResultsRenderer"]["secondaryContents"]["sectionListRenderer"]
            ["contents"][0]["musicPlaylistShelfRenderer"]["contents"] = json!([]);
        assert_eq!(playlist_track_next(&finished), None);
    }
