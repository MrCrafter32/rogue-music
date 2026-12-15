use rogue_core::search_tracks;

fn main() -> Result<(), rogue_core::SearchError> {
    let query = std::env::args().skip(1).collect::<Vec<_>>().join(" ");
    for track in search_tracks(query)? {
        println!("{} | {} | {}", track.video_id, track.title, track.artist);
    }
    Ok(())
}
