"""Run the native Apple listening journey using only a disposable simulator and local audio."""
import argparse
import io
import json
import math
import re
import secrets
import ssl
import struct
import subprocess
import tempfile
import threading
import time
import wave
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

ADDRESS = ("127.0.0.1", 37230)
ROOT = "https://127.0.0.1:37230/dn"
PREFIX = "/dn/api/v3/"
ALBUMS = {"record01": ("First Light", "Northbound"), "record02": ("Return Trip", "Night Train"),
          "record03": ("Starboard", "Open Sea")}
# Fill the first grid and require a real cursor request to reach the last row.
ALBUMS.update({f"record{i:02}": (f"Studio take {i:02}", f"Signal {i:02}") for i in range(4, 44)})


def album_cover(channel):
    """A distinct solid RGB channel per album for the swipe screenshot check."""
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    pixel = bytes(224 if i == channel else 36 for i in range(3))
    header = struct.pack(">IIBBBBB", 64, 64, 8, 2, 0, 0, 0)
    rows = (b"\0" + pixel * 64) * 64
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) +
            chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def audio(seconds, hz, marker_start=None, *, silent_start=0, silent_end=0, residual=0, marker_level=256, ringing=False, soft_end=False):
    def tone(amplitude):
        return b"".join(struct.pack("<h", round(amplitude * math.sin(2 * math.pi * hz * i / 44100)))
                        for i in range(44100))

    # The player clock alone cannot prove the requested samples are audible.
    # Keep both tones quiet, but make the last part distinct on the PCM meter.
    split = seconds if marker_start is None else marker_start
    pcm = tone(32) * split
    if split < seconds:
        pcm += tone(marker_level) * (seconds - split)
    if silent_start:
        assert 0 < silent_start < seconds - silent_end
        quiet_bytes = silent_start * 44100 * 2
        pcm = bytes(quiet_bytes) + pcm[quiet_bytes:]
    if silent_end:
        assert 0 < silent_end < seconds
        quiet_bytes = silent_end * 44100 * 2
        # A lossy decoder can leave a small nonzero floor in padded audio.
        suffix = tone(residual) * silent_end if residual else bytes(quiet_bytes)
        if ringing:
            # One peak in the first bin after the tone. RMS qualifies as
            # quiet, but it cannot be skipped by the late-standby recovery.
            suffix = struct.pack("<h", 48) + suffix[2:]
        if soft_end:
            # One second of audible music below the planner's soft threshold.
            pcm = pcm[:-(quiet_bytes + 44100 * 2)] + tone(64)
        else:
            pcm = pcm[:-quiet_bytes]
        pcm += suffix
    out = io.BytesIO()
    with wave.open(out, "wb") as sound:
        sound.setparams((1, 2, 44100, 0, "NONE", ""))
        sound.writeframes(pcm)
    return out.getvalue()


class Fixture(ThreadingHTTPServer):
    def __init__(self, client, port=ADDRESS[1]):
        super().__init__((ADDRESS[0], port), Handler)
        self.client = client
        self.listener = secrets.token_hex(12)
        self.token = secrets.token_hex(24)
        self.conversion_checks = 0
        self.rating = 0
        self.favorite = False
        self.scan_started = False
        self.events = []
        self.streams = []
        self.transfers = []
        self.polls = 0
        self.password_mode = False
        self.password_sign_ins = 0
        self.allow_code_review = client == "otohari"
        self.reviewed = False
        self.decision = None
        self.unavailable = False
        self.tail_ready = threading.Event()
        self.tail_ready.set()
        self.tail_waiting = threading.Event()
        self.mix_rotated = False
        self.prepare_week = False
        self.song_requested = False
        self.refused = 0
        self.station_requests = 0
        self.sound_refreshes = 0
        self.autoplay_retries = 0
        self.finder_requests = 0
        self.follow_checks = 0
        self.city_writes = 0
        self.cities = [dict(city_name=f"Test {i}", latitude=i, longitude=1, radius_km=20.75)
                       for i in range(1, 50)]
        self.audio = {"1": audio(8, 220), "2": audio(32, 330, marker_start=23), "track-record01": audio(12, 262)}

        self.audio["dawn"] = self.audio["1"]
        self.audio["dusk"] = self.audio["2"]

        # Synthetic tracks with separate IDs avoid reusing the seek test's cached bytes.
        self.audio["fade-tail"] = audio(20, 330, silent_end=3)
        self.audio["fade-ring"] = audio(32, 330, marker_start=0, marker_level=1024, silent_end=3, ringing=True)
        self.audio["fade-decay"] = audio(32, 330, marker_start=0, marker_level=1024, silent_end=3, soft_end=True)
        # Quiet enough to plan a splice, above the two-step late-cut floor.
        self.audio["fade-floor"] = audio(32, 330, marker_start=0, marker_level=1024, silent_end=3, residual=4)
        self.audio["fade-ring-head"] = audio(12, 440, marker_start=0, marker_level=1024)
        self.audio["fade-short"] = audio(20, 330, marker_start=0, marker_level=1024, silent_end=1)
        self.audio["fade-intro"] = audio(12, 440, marker_start=0, marker_level=1024, silent_start=2)
        self.audio["fade-long"] = audio(32, 330, silent_end=6)
        self.audio["fade-residual"] = audio(32, 330, marker_start=0, silent_end=6, residual=2)
        self.audio["fade-head"] = audio(12, 440, marker_start=0)
        self.audio["fade-retry"] = self.audio["fade-head"]
        self.next_available = threading.Event()

    def enable_tls(self, directory):
        # A speculative AVFoundation connection can sit idle. Defer the handshake
        # to each request thread so it cannot block accept() or server shutdown.
        self.socket = tls(directory).wrap_socket(self.socket, server_side=True, do_handshake_on_connect=False)

    def get_request(self):
        request, address = super().get_request()
        request.settimeout(15)
        return request, address


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, value, status=200):
        body = json.dumps(value).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def stream(self, track):
        if track == "1" and self.server.unavailable:
            self.server.refused += 1
            return self.reply({}, 404)
        if track == "fade-retry" and not self.server.next_available.is_set():
            # Keep returning a transient refusal through all of StreamReader's
            # internal retries, without interfering with the playing track.
            self.send_response(503)
            self.send_header("Retry-After", "1")
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        data = self.server.audio[track]
        start, end = 0, len(data) - 1
        requested = self.headers.get("Range")
        if requested:
            match = re.fullmatch(r"bytes=(\d+)-(\d*)", requested)
            if not match:
                return self.reply({}, 416)
            start = int(match[1])
            end = min(end, int(match[2])) if match[2] else end
            if start > end:
                return self.reply({}, 416)
        self.send_response(206 if requested else 200)
        self.send_header("Content-Type", "audio/wav")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("ETag", '"song-' + track + '"')
        self.send_header("Content-Length", str(end - start + 1))
        if requested:
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(data)}")
        self.end_headers()
        self.server.streams.append(track)
        # A successful two-byte format probe is not a delivered song. Track only
        # synthetic IDs and byte ranges, never request headers or query strings.
        transfer = [track, start, end, "pending"]
        self.server.transfers.append(transfer)
        try:
            # Withhold the late audio across both sequential reads and new
            # range requests. Leave small end-of-file metadata probes alone.
            cut = 44 + 16 * 44100 * 2
            if (track == "2" and not self.server.tail_ready.is_set() and
                    end >= cut and start < len(data) - 32768):
                if start < cut:
                    self.wfile.write(data[start:cut])
                    start = cut
                self.server.tail_waiting.set()
                if not self.server.tail_ready.wait(timeout=20):
                    transfer[3] = "timed out"
                    return
            self.wfile.write(data[start:end + 1])
            transfer[3] = "sent"
        except (BrokenPipeError, ConnectionResetError, ssl.SSLEOFError):
            transfer[3] = "cancelled"  # AVFoundation may abandon a speculative read.
        except OSError:
            transfer[3] = "failed"
            raise

    def authorized(self):
        return self.headers.get("Authorization") == "Bearer " + self.server.token

    def do_GET(self):
        url = urlsplit(self.path)
        if url.path == "/dn/fixture/evidence":
            return self.reply(dict(events=self.server.events, streams=self.server.streams, refused=self.server.refused,
                                   cityWrites=self.server.city_writes, tailWaiting=self.server.tail_waiting.is_set()))
        if url.path == PREFIX + "auth/providers":
            registration = parse_qs(url.query).get("client_id")
            # The phone checks eligibility for the TV before displaying the scanner.
            if registration != [self.server.client] and not (
                self.server.client == "otohari" and registration == ["otohari-tv"]
            ):
                return self.reply({}, 400)
            if self.server.password_mode:
                return self.reply(dict(local=True, device_authorization=False))
            return self.reply(dict(device_authorization=True))
        if not self.authorized():
            return self.reply({}, 401)
        if url.path == PREFIX + "me":
            return self.reply(dict(id=self.server.listener, display_name="Fixture",
                                   role="admin" if self.server.client == "otohari" else "user"))
        if self.server.client == "otohari" and url.path == PREFIX + "requests/active":
            if parse_qs(url.query) != {"mine_only": ["true"]}:
                return self.reply({}, 400)
            return self.reply(dict(items=[dict(request_kind="album", album_title="Waiting for Signal",
                                               artist_name="Band", user_id=self.server.listener, status="queued")]))
        if self.server.client == "otohari" and url.path in (PREFIX + "requests/history", PREFIX + "downloads/tasks"):
            params = parse_qs(url.query)
            downloads = url.path.endswith("downloads/tasks")
            # The client checks for outstanding work alongside every history page.
            if downloads and params.get("status") in (["downloading"], ["processing"], ["queued"]):
                if params != {"page": ["1"], "page_size": ["100"], "status": params["status"]}:
                    return self.reply({}, 400)
                return self.reply(dict(items=[], page=1, page_size=100, has_more=False))
            if (set(params) != {"page", "page_size"} or params["page_size"] != ["30"]
                    or params["page"] not in (["1"], ["2"])):
                return self.reply({}, 400)
            page = int(params["page"][0])
            numbers = range(1, 31) if page == 1 else [31]
            if downloads:
                items = [dict(id=f"finished-{n}", user_id=self.server.listener, download_type="album",
                              album_title=f"Finished album {n}", artist_name="Band", status="completed",
                              source="fixture") for n in numbers]
                return self.reply(dict(items=items, page=page, page_size=30, has_more=page == 1))
            items = [dict(request_kind="album", album_title=f"Imported album {n}", artist_name="Band",
                          user_id=self.server.listener, status="imported") for n in numbers]
            return self.reply(dict(items=items, page=page, page_size=30, total_pages=2, total=31))
        if url.path == PREFIX + "acquire/spotify/playlists":
            return self.reply(dict(
                liked_songs=dict(access="ready", track_count=7, imported_playlist_id=None, synced=False),
                playlists=[dict(id="spotify-1", name="Morning playlist", track_count=3, owner="Fixture",
                                imported_playlist_id="mixed", synced=False)]))
        if url.path == PREFIX + "playlist-folders":
            return self.reply(dict(
                folders=[dict(id="desk", name="Studio folder", parent_id=None, sort_order=1)],
                placements=[dict(playlist_id="mixed", folder_id="desk", sort_order=1)]))
        # Deliberately share a raw ID across two different playlist kinds.
        if url.path == PREFIX + "playlists":
            return self.reply(dict(playlists=[dict(id="mixed", name="Z studio set", track_count=2)]))
        if url.path in (PREFIX + "smart-playlists", PREFIX + "smart-playlists/mixed"):
            playlist = dict(id="mixed", name="A smart mix", min_rating=4)
            return self.reply(playlist if url.path.endswith("/mixed") else [playlist])
        if url.path == PREFIX + "smart-playlists/mixed/tracks":
            song = dict(id="1", title="First signal", artist_name="Band", album_id="record",
                        album_title="Signals", duration_seconds=8, file_format="wav")
            return self.reply(dict(items=[song], total=1, next_cursor=None))
        if url.path == PREFIX + "auth/sessions":
            return self.reply(dict(sessions=[dict(id="this", kind="companion", current=True,
                                                  label="Fixture device", created_at=40,
                                                  last_seen_at=120, expires_at=5000000000)]))
        if url.path.startswith((PREFIX + "admin/", PREFIX + "library/scan/", PREFIX + "settings/")):
            if self.server.client != "otohari":
                return self.reply({}, 403)
            if url.path == PREFIX + "admin/queue-stats":
                return self.reply(dict(queues=[dict(kind="Audio", queued=7, running=1, failed=0)],
                                       jobs=[dict(name="Metadata", state="healthy")]))
            if url.path == PREFIX + "admin/provider-stats":
                return self.reply(dict(calls=[], limiters=[]))
            if url.path == PREFIX + "settings/library":
                return self.reply(dict(enabled=True, policy_revision="fixture-policy"))
            if url.path == PREFIX + "library/scan/runs/current":
                active = dict(kind="incremental", state="indexing", queued_at=1745000000)
                return self.reply(dict(active=active if self.server.scan_started else None, queued=None))
            if url.path == PREFIX + "library/scan/runs/history":
                return self.reply(dict(items=[]))
            if url.path == PREFIX + "settings/preferences":
                return self.reply(dict(primary_types=["album", "ep"], secondary_types=["studio"]))
            if url.path == PREFIX + "settings/edition-preferences":
                return self.reply(dict(status_order=["official", "promotion"], format_order=["cd"],
                                       countries=["JP", "XW"], avoid_types=["live"], date="earliest",
                                       version="any", manage_unconfirmed=False))
        if url.path == PREFIX + "playback/conversion":
            self.server.conversion_checks += 1
            return self.reply(dict(conversion="off" if self.server.conversion_checks == 1 else "on"))
        if url.path == PREFIX + "library/stats":
            return self.reply(dict(total_artists=123, total_albums=385, total_tracks=4982,
                                   total_size_bytes=10737418240, lossless_tracks=3215, your_plays=12,
                                   favorite_artists=9, favorite_albums=81, favorite_tracks=160,
                                   format_breakdown={"FLAC": 3215, "MP3": 1767}))
        if url.path == PREFIX + "me/appearance":
            return self.reply(dict(track_popularity_flames="standouts", theme="midnight",
                                   site=dict(allow_user_css=False),
                                   custom_css=dict(enabled=True, text=":root{--color-primary:#ace}")))
        if url.path == PREFIX + "me/scrobble-preferences":
            return self.reply(dict(now_playing_visibility="full", scrobble_to_lastfm=False,
                                   scrobble_to_listenbrainz=True, navidrome_handles_external_scrobbles=True,
                                   year_review_include_listens=True, auto_request_state="none",
                                   auto_request_personal_mix=False))
        if url.path == PREFIX + "me/section-prefs":
            return self.reply(dict(pages={"discover": [{"key": "weekly_set", "enabled": True},
                                                       {"key": "sound_bench", "enabled": True},
                                                       {"key": "daily_mixes", "enabled": True},
                                                       {"key": "genre_list", "enabled": self.server.client == "otohari"},
                                                       {"key": "radio_sections", "enabled": True}]}))
        if url.path == PREFIX + "library/tracks/2/lyrics":
            return self.reply(dict(lines=[
                dict(text="Intro", start_seconds=1),
                dict(text="Translation"),
                dict(text="<00:09.000>Second <00:09.500>signal", start_seconds=9),
                dict(text="Longer edition", start_seconds=32)
            ]))
        if url.path.startswith(PREFIX + "covers/album/"):
            album = url.path.removeprefix(PREFIX + "covers/album/")
            if album not in ALBUMS:
                return self.reply({}, 404)
            body = album_cover(list(ALBUMS).index(album) % 3)
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)
            return
        if url.path in (PREFIX + "library/artists", PREFIX + "library/artists/band"):
            artist = dict(id="band", name="Band", album_count=len(ALBUMS), track_count=len(ALBUMS))
            return self.reply(artist if url.path.endswith("/band") else dict(items=[artist]))
        if url.path in (PREFIX + "search", PREFIX + "library/albums", PREFIX + "library/artists/band/albums"):
            query = parse_qs(url.query)
            term = query.get("q", [""])[0].strip().casefold()
            albums = [(key, title) for key, (title, _) in ALBUMS.items() if term in title.casefold()]
            if url.path == PREFIX + "search":
                if (term == "https://music.apple.com/jp/song/407" and query.get("scope") == ["all"]
                        and query.get("buckets") == ["tracks"]):
                    return self.reply(dict(link="read", tracks=[
                        dict(kind="track", in_library=True, id="2", title="Second signal", artist="Band",
                             track=dict(album_id="record", album_title="Signals", duration_seconds=32))
                    ]))
                if query.get("scope") != ["library"] or not term:
                    return self.reply({}, 400)
                return self.reply(dict(artists=[], tracks=[], albums=[
                    dict(id=key, kind="album", title=title, artist="Band", in_library=True)
                    for key, title in albums
                ]))
            cursor = query.get("after")
            if cursor:
                if len(albums) <= 40 or cursor != [albums[39][0]]:
                    return self.reply({}, 400)
                albums = albums[40:]
            page = dict(items=[dict(id=key, title=title, artist_name="Band", track_count=1)
                               for key, title in albums[:40]])
            if len(albums) > 40:
                page["next"] = albums[39][0]
            return self.reply(page)
        if url.path == PREFIX + "sound/status":
            return self.reply(dict(enabled=True, is_indexing=False, albums_mapped=1, analysed_count=12))
        if url.path == PREFIX + "sound/clock":
            if not parse_qs(url.query).get("tz"):
                return self.reply({}, 400)
            song = dict(track_id="dawn", title="Sunrise", artist_name="Band", album_id="record",
                        place="yours", playable=True)
            return self.reply(dict(current_slot="morning", status=dict(state="ready"),
                                   hourly_plays=[0] * 7 + [4, 8, 12] + [0] * 14,
                                   mixes=[dict(slot="morning", name="Early light", tracks=[song])]))
        if url.path == PREFIX + "library/tracks/2/similar":
            if parse_qs(url.query) != {"limit": ["50"]}:
                return self.reply({}, 400)
            return self.reply(dict(tracks=[dict(track_id="1", title="First signal", artist_name="Band",
                                                duration_seconds=8, file_format="wav")]))
        if url.path in (PREFIX + "library/tracks/seed/sound", PREFIX + "library/tracks/dusk/sound"):
            shift = 1 if "/dusk/" in url.path else 0
            return self.reply(dict(measures=[(i + shift) % 11 for i in range(200)]))
        if url.path in (PREFIX + "library/tracks/seed/similar", PREFIX + "library/tracks/river/similar"):
            if parse_qs(url.query) != {"limit": ["10"]}:
                return self.reply({}, 400)
            if url.path.endswith("/river/similar"):
                return self.reply(dict(tracks=[dict(track_id="bay", title="Quiet bay", artist_name="Band")]))
            return self.reply(dict(tracks=[dict(track_id="dawn", title="Sunrise", artist_name="Band", duration_seconds=8, file_format="wav"),
                                           dict(track_id="dusk", title="Sunset", artist_name="Band", duration_seconds=32, file_format="wav",
                                                shared_tags=["Warm synths"])]))
        if url.path == PREFIX + "library/genres":
            return self.reply(dict(items=[dict(name="Jazz", track_count=1)]))
        if url.path == PREFIX + "library/tracks":
            params = parse_qs(url.query)
            if params.get("genre") == ["Jazz"]:
                return self.reply(dict(items=[dict(id="2", title="Second signal", artist_name="Band",
                                                   album_id="record", album_title="Signals", genre="Jazz",
                                                   duration_seconds=32, file_format="wav")]))
            if params == {"q": ["Rivers"], "limit": ["12"]}:
                return self.reply(dict(items=[dict(id="river", title="River road", artist_name="Band",
                                                   album_id="record", album_title="Signals")]))
            if params.get("after") == ["finder-page"]:
                if params.get("limit") != ["100"]:
                    return self.reply({}, 400)
                self.server.finder_requests += 1
                if self.server.finder_requests == 1:
                    return self.reply({}, 503)
                return self.reply(dict(items=[dict(id="1", title="First signal", artist_name="Band",
                                                  album_id="record", album_title="Signals",
                                                  duration_seconds=8, file_format="wav")]))
            album = params.get("album_id", [None])[0]
            if album in ALBUMS:
                title, song = ALBUMS[album]
                return self.reply(dict(items=[dict(id="track-" + album, title=song, album_id=album,
                                                  album_title=title, artist_name="Band", file_format="wav",
                                                  track_number=1, duration_seconds=8)]))
            if parse_qs(url.query) == {"q": ["Second signal"], "limit": ["40"]}:
                song = dict(id="2", title="Second signal", album_id="record", album_title="Signals", favorite=self.server.favorite,
                            artist_name="Band", album_artist_name="Various artists", genre="Jazz", year=2024,
                            disc_number=1, track_number=2, duration_seconds=32, format="wav", sample_rate=44100,
                            channels=1, bit_depth=16, file_size_bytes=len(self.server.audio["2"]))
                return self.reply(dict(items=[dict(song, id="3", album_title="Other edition"), song]))
            return self.reply(dict(items=[]))
        if url.path == PREFIX + "home":
            return self.reply(dict(sections=[]))
        if url.path == PREFIX + "download/access":
            return self.reply(dict(allowed=False))
        if url.path == PREFIX + "home/genre/Jazz":
            args = parse_qs(url.query)
            if args != {"limit": ["24"], "artist_offset": ["0"], "album_offset": ["0"]}:
                return self.reply({}, 400)
            album = dict(title="Guest record", artist_name="Guest", in_library=False)
            return self.reply(dict(genre="Jazz", popular=dict(albums=[album])))
        editions = PREFIX + "albums/22222222-2222-4222-8222-222222222221/editions"
        release = "33333333-3333-4333-8333-333333333333"
        if url.path == editions:
            return self.reply(dict(items=[dict(release_mbid=release, title="Deluxe", is_owned=False, is_pinned=False)]))
        if url.path == editions + "/" + release + "/tracks":
            song = dict(disc_number=1, position=1, title="A & B", length=198000,
                        recording_id="44444444-4444-4444-8444-444444444444")
            return self.reply(dict(selected_release_mbid=release, tracks=[song]))
        if url.path == PREFIX + "discover/track-preview":
            if parse_qs(url.query) != {"track": ["A & B"], "artist": ["Band"]}:
                return self.reply({}, 400)
            return self.reply({})
        if url.path == PREFIX + "discover/album-preview":
            params = {"album": ["Outside"], "artist": ["Band"], "count": ["8"]}
            if parse_qs(url.query) not in (params, dict(params, mode=["audition"])):
                return self.reply({}, 400)
            # Exercise the empty state without ever contacting a third-party clip host.
            return self.reply(dict(tracks=[]))
        if url.path == PREFIX + "discover/weeks":
            query = parse_qs(url.query)
            if query not in ({"limit": ["8"]}, {"limit": ["8"], "state": ["kept"]}):
                return self.reply({}, 400)
            picks = [dict(state="asked", album=dict(title="Blue Lantern", artist_name="Band"))]
            if "state" not in query:
                picks.append(dict(state="no", album=dict(title="Side Street", artist_name="Band")))
            return self.reply(dict(items=[dict(week_start_at=1700000000000, picks=picks)],
                                   record=dict(picked=2, sampled=1, answers=dict(kept=1))))
        if url.path == PREFIX + "discover/week":
            if self.server.prepare_week:
                self.server.prepare_week = False
                previous = dict(title="Previous choice", artist_name="Band", in_library=False,
                                musicbrainz_id="33333333-3333-4333-8333-333333333333")
                return self.reply(dict(status="kept_last_week", set=dict(picks=[dict(album=previous, state="open")])))
            album = dict(title="Outside", artist_name="Band", artist_id="11111111-1111-4111-8111-111111111111",
                         musicbrainz_id="22222222-2222-4222-8222-222222222222", in_library=False)
            owned = dict(title=ALBUMS["record01"][0], artist_name="Band", in_library=True, local_id="record01")
            return self.reply(dict(status="ready", set=dict(short_line="From your library", picks=[
                dict(album=album, state="open", reason=dict(line="Near The Harbour")),
                dict(album=owned, state="arrived", reason=dict(line="Similar to Sunset"))])))
        if url.path == PREFIX + "artists/11111111-1111-4111-8111-111111111111/top-albums":
            query = parse_qs(url.query)
            if query not in ({"count": ["3"]}, {"count": ["20"]}):
                return self.reply({}, 400)
            albums = [dict(title=name, artist_name="Band", in_library=i == 0, local_id="copy" if i == 0 else None,
                           musicbrainz_id=f"22222222-2222-4222-8222-22222222222{i}", requested=False)
                      for i, name in enumerate(("Signals", "Return Trip", "Last Train", "Starboard"))]
            return self.reply(dict(albums=albums[:int(query["count"][0])]))
        if url.path == PREFIX + "following/concerts/cities":
            return self.reply(dict(items=self.server.cities))
        if url.path == PREFIX + "following/concerts/city-search":
            if parse_qs(url.query) != {"q": ["Osaka"]}:
                return self.reply({}, 400)
            return self.reply(dict(items=[dict(name=" Osaka ", country_code="JP", country="Japan",
                                               latitude=34.7, longitude=135.5)]))
        if url.path == PREFIX + "artists/11111111-1111-4111-8111-111111111111/follow-status":
            self.server.follow_checks += 1
            if self.server.follow_checks == 1:
                return self.reply({})  # Missing status must not offer a write.
            return self.reply(dict(artist_mbid="11111111-1111-4111-8111-111111111111", followed=True,
                                   auto_download=True, auto_download_state="pending"))
        if url.path == PREFIX + "artists/11111111-1111-4111-8111-111111111111/top-songs":
            if parse_qs(url.query) != {"count": ["20"]}:
                return self.reply({}, 400)
            match = dict(title="First signal", release_group_mbid="33333333-3333-4333-8333-333333333333", track_number=1)
            return self.reply(dict(songs=[dict(title="Preview only"), match]))
        if url.path == PREFIX + "discover":
            songs = [dict(local_track_id=n, title=name, artist_name="Band", file_format="wav", genre="Jazz",
                          duration_seconds=seconds) for n, name, seconds in
                     [("1", "First signal", 8), ("2", "Second signal", 32)]]
            if self.server.mix_rotated:
                # Same slot and audio, new metadata. Keep the playback assertions independent.
                songs[0]["title"] = "Fresh signal"
            songs.insert(1, dict(kind="new", title="Distant signal", artist_name="Band",
                                 reason=dict(line="Near Sunset"),
                                 recording_mbid="55555555-5555-4555-8555-555555555555",
                                 album=dict(title="Distant", in_library=False, requested=False,
                                            musicbrainz_id="66666666-6666-4666-8666-666666666666")))
            daily = dict(id="daily-1", name="Morning", tracks=songs)
            seed = dict(track_id="seed", title="Daylight", artist_name="Band")
            sections = [
                dict(key="daily_mixes", content=dict(shape="mixes", mixes=[daily])),
                dict(key="sound_bench", content=dict(shape="sound_bench", sound_bench=dict(seed=seed))),
                dict(key="radio_sections", content=dict(shape="shelves", shelves=[
                    dict(title="Radio: Sundown", radio_seed_type="genre", radio_seed_id="Jazz", items=[
                        dict(kind="genre", name="Cool jazz"),
                        dict(kind="track", title="Dawn", artist_name="June"),
                        dict(kind="album", title="Dusk", in_library=True, local_id="copy"),
                        dict(kind="album", title="Duplicate", in_library=True, local_id="copy"),
                        dict(kind="artist", name="Miles", in_library=True, local_id="a"),
                        dict(kind="track", title="Dawn", artist_name="Miles")
                    ])
                ]))
            ]
            if self.server.client == "otohari":
                genres = ["Electronic", "Hip-Hop", "Rock", "Soul", "Ambient", "Acid Jazz", "Café", "Jazz"]
                sections.append(dict(key="genre_list", content=dict(shape="shelf", shelf=dict(
                    title="Genres", items=[dict(kind="genre", name=name) for name in genres]))))
            return self.reply(dict(sections=sections))
        if url.path == PREFIX + "stream/local/track-record01" and self.headers.get("Range") != "bytes=0-2097151":
            return self.reply({}, 416)
        if url.path in [PREFIX + "stream/local/" + i for i in self.server.audio]:
            return self.stream(url.path.rsplit("/", 1)[1])
        self.reply({}, 404)

    def do_PUT(self):
        if not self.authorized():
            return self.reply({}, 401)
        if self.path in (PREFIX + "favorites/track/2", PREFIX + "ratings/track/2"):
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 256:
                return self.reply({}, 400)
            body = json.loads(self.rfile.read(size))
            if self.path.endswith("/favorites/track/2") and type(body.get("favorited")) is bool:
                self.server.favorite = body["favorited"]
                return self.reply(dict(kind="track", item_id="2", favorited=self.server.favorite))
            if self.path.endswith("/ratings/track/2") and type(body.get("rating")) is int and 0 <= body["rating"] <= 5:
                self.server.rating = body["rating"]
                return self.reply(dict(kind="track", item_id="2", rating=self.server.rating))
            return self.reply({}, 400)
        if self.path != PREFIX + "following/concerts/cities":
            return self.reply({}, 404)
        size = int(self.headers.get("Content-Length", "0"))
        if not 0 < size <= 65536:
            return self.reply({}, 400)
        self.server.city_writes += 1
        last = dict(city_name="Osaka", country_code="JP", latitude=34.7, longitude=135.5, radius_km=80)
        try:
            body = json.loads(self.rfile.read(size))
        except ValueError:
            return self.reply({}, 400)
        if self.server.city_writes != 1 or body != dict(items=self.server.cities + [last]):
            return self.reply({}, 409)
        self.server.cities = body["items"]
        # Persisted, but the confirmation was incomplete.
        self.reply({})

    def do_POST(self):
        size = int(self.headers.get("Content-Length", "0"))
        if size == 0 and urlsplit(self.path).path == PREFIX + "requests/personal-mix/refresh":
            if not self.authorized():
                return self.reply({}, 401)
            return self.reply(dict(status="started"))
        if not 0 < size <= 65536:
            return self.reply({}, 400)
        raw = self.rfile.read(size)
        path = urlsplit(self.path).path
        if self.server.password_mode and path == PREFIX + "auth/login":
            try:
                login = json.loads(raw)
            except ValueError:
                return self.reply({}, 400)
            if login != dict(username="listener", password="fixture", transport="bearer"):
                return self.reply({}, 401)
            self.server.password_sign_ins += 1
            return self.reply(dict(token=self.server.token))
        if path == PREFIX + "requests/tracks":
            if not self.authorized():
                return self.reply({}, 401)
            try:
                request = json.loads(raw)
            except ValueError:
                return self.reply({}, 400)
            if request != dict(track_title="Distant signal", artist_name="Band", album_title="Distant",
                               recording_mbid="55555555-5555-4555-8555-555555555555",
                               release_group_mbid="66666666-6666-4666-8666-666666666666"):
                return self.reply({}, 400)
            self.server.song_requested = True
            return self.reply(dict(status="awaiting_approval"), 202)
        if path == PREFIX + "library/scan/runs":
            if not self.authorized():
                return self.reply({}, 401)
            if self.server.client != "otohari":
                return self.reply({}, 403)
            try:
                request = json.loads(raw)
            except ValueError:
                return self.reply({}, 400)
            if request != dict(kind="incremental", scope_ids=[], expected_policy_revision="fixture-policy"):
                return self.reply({}, 409)
            if self.server.scan_started:
                return self.reply(dict(disposition="coalesced"), 202)
            self.server.scan_started = True
            return self.reply(dict(disposition="started"), 202)
        if path == "/dn/fixture/prepare-week" and raw == b"prepare":
            self.server.prepare_week = True
            return self.reply({})
        if path == "/dn/fixture/rotate-mix" and raw == b"rotate":
            self.server.mix_rotated = True
            return self.reply({})
        if path == "/dn/fixture/fade-retry" and raw == b"release":
            self.server.next_available.set()
            return self.reply({})
        if path == "/dn/fixture/audio-tail" and raw in (b"hold", b"release"):
            if raw == b"hold":
                self.server.tail_waiting.clear()
                self.server.tail_ready.clear()
            else:
                self.server.tail_ready.set()
            return self.reply({})
        if path == "/dn/fixture/first-song" and raw in (b"missing", b"ready"):
            self.server.unavailable = raw == b"missing"
            return self.reply({})
        # The signed-in phone reviews a *different* device. Never issue credentials here.
        consent = PREFIX + "auth/app-connect/device/"
        if path in (consent + "request", consent + "decision"):
            if not self.authorized():
                return self.reply({}, 401)
            if not self.server.allow_code_review:
                return self.reply({}, 403)
            try:
                fields = json.loads(raw)
            except ValueError:
                return self.reply({}, 400)
            if not isinstance(fields, dict) or fields.get("user_code") != "DEF-567" or self.server.decision is not None:
                return self.reply({}, 404)
            if path.endswith("/request"):
                if set(fields) != {"user_code"}:
                    return self.reply({}, 400)
                self.server.reviewed = True
                return self.reply(dict(user_code="DEF-567", request_id="test-request", client_name="OtoHari TV",
                                       device_name="Lounge", replaces_existing=False, at_limit=False))
            if (not self.server.reviewed or fields.get("request_id") != "test-request"
                    or not isinstance(fields.get("approved"), bool)):
                return self.reply({}, 409)
            self.server.decision = fields["approved"]
            self.send_response(204)
            self.end_headers()
            return
        if path.startswith(PREFIX + "auth/app-connect/"):
            form = parse_qs(raw.decode())
            if form.get("client_id") != [self.server.client]:
                return self.reply({}, 400)
            if path.endswith("/device"):
                page = ROOT + "/connect/device"
                return self.reply(dict(user_code="ABC-234", device_code="fixture", expires_in=90, interval=1,
                                       verification_uri=page, verification_uri_complete=page + "#code=ABC-234"))
            if path.endswith("/token") and form.get("device_code") == ["fixture"]:
                self.server.polls += 1
                if self.server.polls == 1:
                    return self.reply(dict(error="authorization_pending"), 400)
                return self.reply(dict(credential_kind="device_session", token_type="Bearer",
                                       access_token=self.server.token))
        if not self.authorized():
            return self.reply({}, 401)
        if path == PREFIX + "ratings/lookup" and json.loads(raw) == {"track_ids": ["2"]}:
            return self.reply(dict(tracks={"2": self.server.rating}))
        if path == PREFIX + "library/resolve-tracks":
            position = dict(release_group_mbid="33333333-3333-4333-8333-333333333333", disc_number=1, track_number=1)
            if json.loads(raw) != {"items": [position]}:
                return self.reply({}, 400)
            return self.reply(dict(items=[dict(position, source="local", track_source_id="1", duration=8)]))
        if path == PREFIX + "discover/radio/plan":
            plan = json.loads(raw)
            if plan.get("seed_type") == "genre" and plan.get("seed_id") == "Jazz":
                # The genre station starts with 25 and requests 15 on refill.
                # Autoplay also supplies history, but keeps the initial count.
                history = [row.get("local_track_id") for row in plan.get("station_tracks", [])]
                refill = plan.get("count") == 15 and history == ["2", "1"]
                if plan.get("mode") != "library" or (plan.get("count") != 25 and not refill):
                    return self.reply({}, 400)
                # Only the paused retry exercise uses this exact pair of occurrences.
                if history == ["2", "2"]:
                    self.server.autoplay_retries += 1
                    if self.server.autoplay_retries == 1:
                        return self.reply({}, 503)
                return self.reply(dict(tracks=[dict(in_library=True, local_file_id="2", track_name="Already queued"),
                                               dict(in_library=True, local_file_id="1", track_name="First signal",
                                                    artist_name="Band", file_format="wav", duration_s=8)]))
            if plan.get("seed_id") in ("dawn", "dusk"):
                initial = dict(seed_type="track", seed_id=plan["seed_id"], sound_only=True, mode="library", count=25)
                if plan == dict(initial, station_tracks=[dict(local_track_id="1")]):
                    self.server.sound_refreshes += 1
                    if self.server.sound_refreshes == 1:
                        return self.reply({}, 503)
                    return self.reply(dict(tracks=[dict(in_library=True, local_file_id="2", track_name="Fresh signal",
                                                        artist_name="Band", file_format="wav", duration_s=8)]))
                if plan != initial:
                    return self.reply({}, 400)
                return self.reply(dict(tracks=[dict(in_library=True, local_file_id="1", track_name="First signal",
                                                    artist_name="Band", file_format="wav", duration_s=8)]))
            if plan.get("seed_id") != "2" or plan.get("sound_only") is not True:
                return self.reply({}, 400)
            self.server.station_requests += 1
            if self.server.station_requests == 1:
                return self.reply({}, 503)
            return self.reply(dict(tracks=[dict(in_library=True, local_file_id="1", track_name="First signal",
                                                artist_name="Band", file_format="wav", duration_s=8)]))
        if path in [PREFIX + "playback/" + op for op in ("start", "progress", "stop")]:
            report = json.loads(raw)
            op = path.rsplit("/", 1)[1]
            if op == "stop":
                op = "count" if report["ignore_scrobble"] is False else "skip"
            self.server.events.append(op + ":" + report["track_id"])
            return self.reply(dict(accepted=True, scrobbled=op == "count"))
        self.reply({}, 404)


def tls(directory):
    def openssl(*args):
        subprocess.run(["openssl", *args], cwd=directory, check=True, stderr=subprocess.PIPE)

    # Single-use test CA. Its only trust store is the disposable simulator below.
    (directory / "ca.conf").write_text("""[req]
distinguished_name=dn
x509_extensions=ca
[dn]
[ca]
basicConstraints=critical,CA:true
keyUsage=critical,keyCertSign,cRLSign
subjectKeyIdentifier=hash
""")
    (directory / "tls.conf").write_text("""basicConstraints=CA:false
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
authorityKeyIdentifier=keyid:always
subjectKeyIdentifier=hash
subjectAltName=IP:127.0.0.1
""")
    openssl("req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1", "-sha256",
            "-config", "ca.conf", "-subj", "/CN=Simulator test CA", "-keyout", "ca.key", "-out", "ca.pem")
    # Import the certificate itself, without depending on the simulator's PEM parser.
    openssl("x509", "-in", "ca.pem", "-outform", "der", "-out", "ca.der")
    openssl("req", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=127.0.0.1",
            "-keyout", "server.key", "-out", "server.csr")
    openssl("x509", "-req", "-in", "server.csr", "-CA", "ca.pem", "-CAkey", "ca.key",
            "-CAcreateserial", "-days", "1", "-sha256", "-extfile", "tls.conf", "-out", "server.pem")
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(str(directory / "server.pem"), str(directory / "server.key"))
    return context


def simctl(*args, check=True, timeout=None):
    return subprocess.run(["xcrun", "simctl", *args], check=check, timeout=timeout,
                          stdout=subprocess.PIPE, text=True).stdout.strip()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify-advance", action="store_true")
    parser.add_argument("--password", action="store_true", help="Use the iPhone password form instead of a code")
    parser.add_argument("--timeout", type=int, help="Total seconds for this platform before cleanup")
    parser.add_argument("platform", choices=["tvOS", "iOS"])
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if args.password and args.platform != "iOS":
        parser.error("Password sign-in requires iOS")
    started = time.monotonic()

    def phase(label):
        elapsed = int(time.monotonic() - started)
        print(f"[fixture] {args.platform} {elapsed}s {label}", flush=True)
        if args.timeout is None:
            return None
        if elapsed >= args.timeout:
            raise TimeoutError(f"Time budget exhausted before {label}")
        return args.timeout - elapsed

    devices = json.loads(simctl("list", "devices", "available", "-j", timeout=phase("list devices")))["devices"]
    label = "iPhone" if args.platform == "iOS" else "Apple TV"
    options = [(runtime, d["deviceTypeIdentifier"]) for runtime, rows in devices.items()
               if runtime.startswith("com.apple.CoreSimulator.SimRuntime." + args.platform + "-")
               for d in rows if d["name"].startswith(label)]
    runtime, model = options[-1]
    command = args.command
    if not command or not any("FIXTURE_UDID" in word for word in command):
        parser.error("Supply a simulator command containing FIXTURE_UDID")
    with tempfile.TemporaryDirectory() as folder, Fixture("otohari" if args.platform == "iOS" else "otohari-tv") as server:
        directory = Path(folder)
        server.password_mode = args.password
        server.enable_tls(directory)
        udid = simctl("create", "OtoHari listening test", model, runtime, timeout=phase("create"))
        try:
            simctl("boot", udid, timeout=phase("boot"))
            simctl("bootstatus", udid, "-b", timeout=phase("wait for startup"))
            simctl("keychain", udid, "add-root-cert", str(directory / "ca.der"), timeout=phase("trust fixture"))
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                subprocess.run([word.replace("FIXTURE_UDID", udid) for word in command],
                               check=True, timeout=phase("run tests"))
                if args.verify_advance:
                    expected = ["start:1", "count:1", "start:2"]
                    actual = [e for e in server.events if not e.startswith("progress:")]
                    expected_sign_ins = (1, 0) if args.password else (0, 2)
                    if (server.password_sign_ins, server.polls) != expected_sign_ins:
                        raise RuntimeError("Expected one sign-in across all launches")
                    if actual[:3] != expected or actual.count("count:1") != 1:
                        raise RuntimeError("Expected one full play and automatic advance")
            finally:
                server.shutdown()
                print("[fixture] stream writes", len(server.transfers), "first six", server.transfers[:6], flush=True)
                print("Polls", server.polls, "stream IDs", sorted(set(server.streams)),
                      "refused", server.refused, "events", server.events)
        finally:
            print(f"[fixture] {args.platform} cleaning up", flush=True)
            try:
                simctl("shutdown", udid, check=False, timeout=25)
            finally:
                simctl("delete", udid, timeout=25)


if __name__ == "__main__":
    main()
