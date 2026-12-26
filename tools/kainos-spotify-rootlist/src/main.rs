use std::{collections::HashSet, env, fs, path::PathBuf, process::exit};

use librespot_core::{
    authentication::Credentials, config::SessionConfig, session::Session, SpotifyId,
};
use librespot_metadata::{Metadata, Playlist, Track};
use librespot_protocol::playlist4_external::SelectedListContent;
use protobuf::Message;
use serde::Serialize;

#[derive(Serialize)]
struct OutPlaylist {
    id: String,
    name: String,
    description: String,
    artwork_url: Option<String>,
    tracks: Vec<OutTrack>,
}

#[derive(Serialize)]
struct OutTrack {
    id: String,
    title: String,
    artists: Vec<String>,
    duration_ms: Option<i32>,
    artwork_url: Option<String>,
}

#[tokio::main]
async fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 2 {
        eprintln!(
            "Usage: {} <credentials.json> [discover-weekly|playlist:<id>|radio:<trackId>] [max tracks] [track ids to skip, comma-separated]",
            args[0]
        );
        exit(2);
    }
    let cred_path = PathBuf::from(&args[1]);
    let mode = args.get(2).map(String::as_str).unwrap_or("discover-weekly");

    // Every track costs a metadata request, so a caller that needs a few can say so.
    let max_tracks = args.get(3).and_then(|n| n.parse::<usize>().ok()).unwrap_or(usize::MAX);
    let skip: HashSet<&str> = args.get(4).map(|ids| ids.split(',').collect()).unwrap_or_default();

    let raw = fs::read_to_string(&cred_path).unwrap_or_else(|e| {
        eprintln!("cannot read {}: {e}", cred_path.display());
        exit(1);
    });
    let credentials: Credentials = serde_json::from_str(&raw).unwrap_or_else(|e| {
        eprintln!("cannot parse credentials: {e}");
        exit(1);
    });

    let session = connect_with_retry(credentials).await.unwrap_or_else(|e| {
        eprintln!("session connect failed: {e}");
        exit(1);
    });

    let playlist_id = match mode {
        "discover-weekly" => match find_discover_weekly(&session).await {
            Some(id) => id,
            None => {
                eprintln!("Discover Weekly not found in rootlist");
                println!("{{\"ok\":false,\"error\":\"not_found\"}}");
                exit(1);
            }
        },
        other if other.starts_with("playlist:") => other.trim_start_matches("playlist:").to_string(),
        other if other.starts_with("radio:") => {
            match find_track_radio(&session, other.trim_start_matches("radio:")).await {
                Ok(id) => id,
                Err(e) => {
                    eprintln!("radio failed: {e}");
                    println!("{{\"ok\":false,\"error\":{}}}", serde_json::to_string(&e).unwrap());
                    exit(1);
                }
            }
        }
        other => other.to_string(),
    };

    match fetch_playlist(&session, &playlist_id, max_tracks, &skip).await {
        Ok(out) => {
            let mut map = serde_json::to_value(&out).unwrap();
            if let Some(obj) = map.as_object_mut() {
                obj.insert("ok".into(), serde_json::Value::Bool(true));
            }
            println!("{}", serde_json::to_string(&map).unwrap());
        }
        Err(e) => {
            eprintln!("fetch failed: {e}");
            println!("{{\"ok\":false,\"error\":{}}}", serde_json::to_string(&e).unwrap());
            exit(1);
        }
    }
}

/// Spotify access points sometimes refuse or reset one connect and accept the next a few seconds
/// later (phone traces of 2026-11-03 to 11-09), so a refused connect is retried on a fresh session.
async fn connect_with_retry(credentials: Credentials) -> Result<Session, String> {
    const BACKOFF_SECS: [u64; 3] = [1, 3, 8];
    let mut attempt = 0;
    loop {
        let session = Session::new(SessionConfig::default(), None);
        match session.connect(credentials.clone(), false).await {
            Ok(()) => return Ok(session),
            Err(e) if attempt < BACKOFF_SECS.len() => {
                eprintln!("session connect attempt {} failed: {e}", attempt + 1);
                tokio::time::sleep(std::time::Duration::from_secs(BACKOFF_SECS[attempt])).await;
                attempt += 1;
            }
            Err(e) => return Err(e.to_string()),
        }
    }
}

async fn find_discover_weekly(session: &Session) -> Option<String> {
    let bytes = session.spclient().get_rootlist(0, Some(500)).await.ok()?;
    let content = SelectedListContent::parse_from_bytes(&bytes).ok()?;
    let uris: Vec<String> = content
        .contents
        .as_ref()
        .into_iter()
        .flat_map(|c| c.items.iter())
        .map(|item| item.uri().to_string())
        .collect();

    for uri in uris {
        let Some(id) = uri.strip_prefix("spotify:playlist:") else { continue };
        if id.starts_with("start-group") || id.starts_with("end-group") {
            continue;
        }
        let Ok(spotify_id) = SpotifyId::from_base62(id) else { continue };
        let Ok(bytes) = session.spclient().get_playlist(&spotify_id).await else { continue };
        let Ok(pl) = SelectedListContent::parse_from_bytes(&bytes) else { continue };
        let name = pl
            .attributes
            .as_ref()
            .and_then(|a| a.name.clone())
            .unwrap_or_default();
        if name.eq_ignore_ascii_case("Discover Weekly") {
            return Some(id.to_string());
        }
    }
    None
}

/// Spotify's own "inspired by" radio for a track: the seed_to_playlist answer names a
/// generated playlist, which is then read like any other playlist.
async fn find_track_radio(session: &Session, track_id: &str) -> Result<String, String> {
    let uri = format!("spotify:track:{track_id}");
    let spotify_uri = librespot_core::spotify_uri::SpotifyUri::from_uri(&uri)
        .map_err(|e| format!("bad track id: {e}"))?;
    let bytes = session
        .spclient()
        .get_radio_for_track(&spotify_uri)
        .await
        .map_err(|e| format!("seed_to_playlist: {e}"))?;
    let json: serde_json::Value =
        serde_json::from_slice(&bytes).map_err(|e| format!("seed_to_playlist json: {e}"))?;
    json.get("mediaItems")
        .and_then(|items| items.as_array())
        .into_iter()
        .flatten()
        .filter_map(|item| item.get("uri").and_then(|u| u.as_str()))
        .find_map(|uri| uri.strip_prefix("spotify:playlist:").map(str::to_string))
        .ok_or_else(|| "no_radio".to_string())
}

async fn fetch_playlist(
    session: &Session,
    playlist_id: &str,
    max_tracks: usize,
    skip: &HashSet<&str>,
) -> Result<OutPlaylist, String> {
    let uri = format!("spotify:playlist:{playlist_id}");
    let spotify_uri = librespot_core::spotify_uri::SpotifyUri::from_uri(&uri)
        .map_err(|e| format!("bad uri: {e}"))?;
    let plist = Playlist::get(session, &spotify_uri)
        .await
        .map_err(|e| format!("playlist metadata: {e}"))?;

    let mut tracks = Vec::new();
    let mut requests = 0;
    let mut failed = 0;
    let mut last_error = String::new();
    for track_uri in plist.tracks() {
        if requests >= max_tracks {
            break;
        }
        let id = track_uri
            .to_uri()
            .ok()
            .and_then(|u| u.strip_prefix("spotify:track:").map(|s| s.to_string()))
            .unwrap_or_default();
        if id.is_empty() || skip.contains(id.as_str()) {
            continue;
        }
        requests += 1;
        let track = match Track::get(session, track_uri).await {
            Ok(t) => t,
            Err(e) => {
                failed += 1;
                last_error = e.to_string();
                continue;
            }
        };
        tracks.push(OutTrack {
            id,
            title: track.name.clone(),
            artists: track.artists.iter().map(|a| a.name.clone()).collect(),
            duration_ms: Some(track.duration as i32),
            artwork_url: track
                .album
                .covers
                .iter()
                .max_by_key(|image| image.width)
                .and_then(|image| image.id.to_base16().ok())
                .map(|hex| format!("https://i.scdn.co/image/{hex}")),
        });
    }

    // A dropped session or a rate limit fails most reads. The app keeps a radio for days, so that
    // must not pass for a short playlist; a few songs Spotify no longer has may be missing.
    if failed * 2 > requests {
        return Err(format!("{failed} of {requests} songs could not be read: {last_error}"));
    }

    Ok(OutPlaylist {
        id: playlist_id.to_string(),
        name: plist.name().to_string(),
        description: plist.attributes.description.clone(),
        artwork_url: None,
        tracks,
    })
}
