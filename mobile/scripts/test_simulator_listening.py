"""Local HTTPS fixture regression test. No Xcode or Apple account needed."""
import contextlib
import http.client
import io
import math
import struct
import wave
import json
import runpy
import socket
import ssl
import tempfile
import threading
import unittest
import zlib
from unittest.mock import patch
from pathlib import Path

fixture = runpy.run_path(str(Path(__file__).with_name("simulator-listening.py")))
Fixture = fixture["Fixture"]


class FixtureTests(unittest.TestCase):
    def test_smart_fade_window_contains_only_real_decoded_zeros(self):
        with Fixture("otohari", port=0) as server:
            with wave.open(io.BytesIO(server.audio["fade-long"])) as tail:
                self.assertEqual(tail.getnframes(), 32 * 44100)
                tail.setpos(25 * 44100)
                self.assertNotEqual(tail.readframes(44100), bytes(44100 * 2))
                self.assertEqual(tail.readframes(6 * 44100), bytes(6 * 44100 * 2))

    def test_short_splice_has_one_second_out_and_two_seconds_in(self):
        with Fixture("otohari", port=0) as server:
            with wave.open(io.BytesIO(server.audio["fade-short"])) as tail:
                tail.setpos(18 * 44100)
                self.assertEqual(max(struct.unpack("<44100h", tail.readframes(44100))), 1024)
                self.assertEqual(tail.readframes(44100), bytes(44100 * 2))
                self.assertEqual(tail.readframes(1), b"")
            with wave.open(io.BytesIO(server.audio["fade-intro"])) as head:
                self.assertEqual(head.readframes(88200), bytes(88200 * 2))
                self.assertEqual(max(struct.unpack("<4410h", head.readframes(4410))), 1024)

    def test_soft_music_precedes_three_seconds_of_silence(self):
        with Fixture("otohari", port=0) as server:
            with wave.open(io.BytesIO(server.audio["fade-decay"])) as tail:
                self.assertEqual(tail.getnframes(), 32 * 44100)
                tail.setpos(27 * 44100)
                self.assertEqual(max(struct.unpack("<44100h", tail.readframes(44100))), 1024)
                self.assertEqual(max(struct.unpack("<44100h", tail.readframes(44100))), 64)
                self.assertEqual(tail.readframes(3 * 44100), bytes(3 * 44100 * 2))

    def test_quiet_tail_cannot_be_mistaken_for_a_late_silent_cut(self):
        with Fixture("otohari", port=0) as server:
            with wave.open(io.BytesIO(server.audio["fade-floor"])) as tail:
                tail.setpos(28 * 44100)
                self.assertEqual(max(struct.unpack("<44100h", tail.readframes(44100))), 1024)
                for _ in range(30):
                    samples = struct.unpack("<4410h", tail.readframes(4410))
                    self.assertEqual(max(map(abs, samples)), 4)
                self.assertEqual(tail.readframes(1), b"")

    def test_short_residual_precedes_silent_remainder(self):
        with Fixture("otohari", port=0) as server:
            with wave.open(io.BytesIO(server.audio["fade-ring"])) as tail:
                self.assertEqual(tail.getnframes(), 32 * 44100)
                tail.setpos(28 * 44100)
                self.assertEqual(max(struct.unpack("<44100h", tail.readframes(44100))), 1024)
                self.assertEqual(tail.readframes(1), struct.pack("<h", 48))
                self.assertEqual(tail.readframes(3 * 44100), bytes((3 * 44100 - 1) * 2))
            with wave.open(io.BytesIO(server.audio["fade-ring-head"])) as head:
                self.assertEqual(max(struct.unpack("<4410h", head.readframes(4410))), 1024)

    def test_tagged_tail_has_residual_pcm_in_every_bin(self):
        with Fixture("otohari", port=0) as server:
            with wave.open(io.BytesIO(server.audio["fade-residual"])) as tail:
                self.assertEqual(tail.getnframes(), 32 * 44100)
                tail.setpos(25 * 44100)
                self.assertEqual(max(struct.unpack("<44100h", tail.readframes(44100))), 256)
                for _ in range(60):
                    samples = struct.unpack("<4410h", tail.readframes(4410))
                    self.assertEqual(max(map(abs, samples)), 2)

    def test_smart_fade_has_three_seconds_of_dead_air_and_a_distinct_next_song(self):
        with Fixture("otohari", port=0) as server:
            with wave.open(io.BytesIO(server.audio["fade-tail"])) as tail:
                self.assertEqual(tail.getnframes(), 20 * 44100)
                tail.setpos(16 * 44100)
                self.assertNotEqual(tail.readframes(44100), bytes(44100 * 2))
                self.assertEqual(tail.readframes(3 * 44100), bytes(3 * 44100 * 2))
            with wave.open(io.BytesIO(server.audio["fade-head"])) as head:
                pcm = struct.unpack("<4410h", head.readframes(4410))
                self.assertAlmostEqual(max(pcm), 256, delta=1)

    def test_scrub_marker_distinguishes_early_and_late_audio(self):
        with Fixture("otohari", port=0) as server, wave.open(io.BytesIO(server.audio["2"])) as wav:
            self.assertEqual(wav.getnframes(), 32 * 44100)
            for when in (4, 9, 22, 23, 24.5, 28, 31):
                wav.setpos(int(when * 44100))
                samples = struct.unpack("<4410h", wav.readframes(4410))
                rms = math.sqrt(sum(x * x for x in samples) / len(samples)) / 32768
                low, high = (0.003, 0.008) if when >= 23 else (0.0003, 0.0015)
                self.assertTrue(low < rms < high, (when, rms))

    def test_next_track_can_be_temporarily_busy_without_blocking_current_or_bypassing_auth(self):
        with Fixture("otohari", port=0) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            def fetch(track, expected, token=server.token):
                with contextlib.closing(http.client.HTTPConnection(*server.server_address, timeout=3)) as conn:
                    conn.request("GET", "/dn/api/v3/stream/local/" + track,
                                 headers={"Authorization": "Bearer " + token, "Range": "bytes=0-63"})
                    with conn.getresponse() as response:
                        self.assertEqual(response.status, expected)
                        if expected == 503:
                            self.assertEqual(response.getheader("Retry-After"), "1")
                        if expected == 206:
                            self.assertEqual(response.read(), server.audio[track][:64])
            try:
                fetch("fade-retry", 401, "invalid")
                for _ in range(4):
                    fetch("fade-retry", 503)
                fetch("fade-long", 206)
                with contextlib.closing(http.client.HTTPConnection(*server.server_address, timeout=3)) as conn:
                    conn.request("POST", "/dn/fixture/fade-retry", body=b"release")
                    self.assertEqual(conn.getresponse().status, 200)
                fetch("fade-retry", 401, "invalid")
                fetch("fade-retry", 206)
            finally:
                server.shutdown()

    def test_scrub_past_available_audio_blocks_only_late_ranges_until_release(self):
        with Fixture("otohari", port=0) as server:
            threading.Thread(target=server.serve_forever, daemon=True).start()
            def gate(action):
                conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                try:
                    conn.request("POST", "/dn/fixture/audio-tail", body=action)
                    self.assertEqual(conn.getresponse().status, 200)
                finally:
                    conn.close()

            def read(offset, size):
                conn = http.client.HTTPConnection(*server.server_address, timeout=3)
                headers = {"Authorization": "Bearer " + server.token,
                           "Range": f"bytes={offset}-{offset + size - 1}"}
                conn.request("GET", "/dn/api/v3/stream/local/2", headers=headers)
                response = conn.getresponse()
                self.assertEqual(response.status, 206)
                return response

            cut = 44 + 16 * 44100 * 2
            target = 44 + 26 * 44100 * 2
            try:
                gate("hold")
                with read(cut - 512, 1024) as sequential, read(target, 1024) as seek:
                    self.assertTrue(server.tail_waiting.wait(1))
                    self.assertEqual(sequential.read(512), server.audio["2"][cut - 512:cut])
                    with read(0, 44) as head:
                        self.assertEqual(head.read(), server.audio["2"][:44])
                    self.assertEqual([row[3] for row in server.transfers[:2]], ["pending", "pending"])
                    gate("release")
                    self.assertEqual(sequential.read(), server.audio["2"][cut:cut + 512])
                    self.assertEqual(seek.read(), server.audio["2"][target:target + 1024])
            finally:
                server.tail_ready.set()
                server.shutdown()

    def test_password_mode_accepts_one_sign_in_and_reuses_the_bearer(self):
        with Fixture("otohari", port=0) as server:
            server.password_mode = True
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                def request(method, path, status, **kwargs):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        conn.request(method, "/dn/api/v3/" + path, **kwargs)
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, status)
                        return json.load(reply)
                    finally:
                        conn.close()
                providers = request("GET", "auth/providers?client_id=otohari", 200)
                self.assertEqual(providers, {"local": True, "device_authorization": False})
                request("POST", "auth/login", 401, body="{}")
                login = json.dumps(dict(username="listener", password="fixture", transport="bearer"))
                token = request("POST", "auth/login", 200, body=login)["token"]
                for _ in range(2):
                    profile = request("GET", "me", 200, headers={"Authorization": "Bearer " + token})
                    self.assertEqual(profile["id"], server.listener)
                self.assertEqual((server.password_sign_ins, server.polls), (1, 0))
            finally:
                server.shutdown()

    def test_platform_timeout_still_removes_only_the_created_simulator(self):
        calls = []

        def simctl(*args, **kwargs):
            calls.append(args)
            if args[0] == "list":
                return json.dumps({"devices": {"com.apple.CoreSimulator.SimRuntime.tvOS-26-5": [
                    {"name": "Apple TV", "deviceTypeIdentifier": "model"}
                ]}})
            if args[0] == "create":
                return "fixture-id"
            if args[0] == "bootstatus":
                self.assertTrue(0 < kwargs["timeout"] <= 60)
                raise TimeoutError("slow startup")

        main = fixture["main"]
        with patch.dict(main.__globals__, simctl=simctl, Fixture=lambda name: Fixture(name, port=0)), \
                patch("sys.argv", ["fixture", "--timeout", "60", "tvOS", "test", "FIXTURE_UDID"]):
            with self.assertRaisesRegex(TimeoutError, "slow startup"):
                main()
        self.assertEqual(calls[-2:], [("shutdown", "fixture-id"), ("delete", "fixture-id")])

    def test_conversion_recheck_requires_sign_in_and_does_not_play(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                for expected in (None, "off", "on"):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        headers = {"Authorization": "Bearer " + server.token} if expected else {}
                        conn.request("GET", "/dn/api/v3/playback/conversion", headers=headers)
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 200 if expected else 401)
                        if expected:
                            self.assertEqual(json.load(reply), {"conversion": expected})
                    finally:
                        conn.close()
                self.assertEqual(server.streams, [])
            finally:
                server.shutdown()
                worker.join(timeout=3)

    def test_only_a_confirmed_exact_mix_recording_is_accepted_without_streaming(self):
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()

                def submit(body, authenticated=True):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        headers = {"Authorization": "Bearer " + server.token} if authenticated else {}
                        conn.request("POST", "/dn/api/v3/requests/tracks", json.dumps(body), headers)
                        reply = conn.getresponse()
                        return reply.status, json.load(reply)
                    finally:
                        conn.close()

                try:
                    body = dict(track_title="Distant signal", artist_name="Band", album_title="Distant",
                                recording_mbid="55555555-5555-4555-8555-555555555555",
                                release_group_mbid="66666666-6666-4666-8666-666666666666")
                    self.assertEqual(submit(body, False)[0], 401)
                    self.assertEqual(submit(dict(body, recording_mbid=body["release_group_mbid"]))[0], 400)
                    self.assertFalse(server.song_requested)
                    self.assertEqual(submit(body), (202, {"status": "awaiting_approval"}))
                    self.assertTrue(server.song_requested)
                    self.assertEqual((server.streams, server.events), ([], []))
                finally:
                    server.shutdown()
                    worker.join(timeout=3)

    def test_only_phone_fixture_admin_can_start_reviewed_incremental_scan(self):
        path = "/dn/api/v3/library/scan/runs"
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()

                def request(method, route, data=None, signed_in=True):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        headers = {"Authorization": "Bearer " + server.token} if signed_in else {}
                        conn.request(method, route, json.dumps(data) if data else None, headers)
                        reply = conn.getresponse()
                        return reply.status, json.load(reply)
                    finally:
                        conn.close()

                try:
                    admin = client == "otohari"
                    self.assertEqual(request("GET", "/dn/api/v3/me")[1]["role"], "admin" if admin else "user")
                    body = dict(kind="incremental", scope_ids=[], expected_policy_revision="fixture-policy")
                    self.assertEqual(request("POST", path, body, False)[0], 401)
                    self.assertEqual(request("POST", path, dict(body, kind="full"))[0], 409 if admin else 403)
                    self.assertFalse(server.scan_started)
                    if admin:
                        self.assertIsNone(request("GET", path + "/current")[1]["active"])
                        self.assertEqual(request("POST", path, body), (202, {"disposition": "started"}))
                        self.assertEqual(request("GET", path + "/current")[1]["active"]["state"], "indexing")
                    else:
                        self.assertEqual(request("GET", path + "/current")[0], 403)
                        self.assertEqual(request("POST", path, body)[0], 403)
                        self.assertFalse(server.scan_started)
                finally:
                    server.shutdown()
                    worker.join(timeout=3)

    def test_library_totals_require_a_session_and_keep_listener_counts_separate(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                for signed_in in (False, True):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        headers = {"Authorization": "Bearer " + server.token} if signed_in else {}
                        conn.request("GET", "/dn/api/v3/library/stats", headers=headers)
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 200 if signed_in else 401)
                        if signed_in:
                            stats = json.load(reply)
                            self.assertEqual(stats["total_tracks"], sum(stats["format_breakdown"].values()))
                            self.assertEqual(stats["total_size_bytes"], 10 * 1024 ** 3)
                            self.assertEqual(stats["your_plays"], 12)
                            self.assertEqual(stats["favorite_tracks"], 160)
                    finally:
                        conn.close()
            finally:
                server.shutdown()
                worker.join(timeout=3)

    def test_rotation_changes_the_next_read_without_replacing_the_slot(self):
        with Fixture("otohari-tv", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()

            def request(method, path, data=None):
                conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                try:
                    conn.request(method, "/dn/" + path, data, {"Authorization": "Bearer " + server.token})
                    reply = conn.getresponse()
                    self.assertEqual(reply.status, 200)
                    return json.load(reply)
                finally:
                    conn.close()

            try:
                def read_mix():
                    return request("GET", "api/v3/discover")["sections"][0]["content"]["mixes"][0]

                self.assertEqual(request("GET", "api/v3/me/appearance")["track_popularity_flames"], "standouts")
                prefs = request("GET", "api/v3/me/scrobble-preferences")
                self.assertNotIn("primary_music_source", prefs)
                self.assertFalse(prefs["scrobble_to_lastfm"])
                self.assertTrue(prefs["scrobble_to_listenbrainz"])
                self.assertEqual(request("POST", "api/v3/requests/personal-mix/refresh")["status"], "started")
                original = read_mix()
                request("POST", "fixture/rotate-mix", b"rotate")
                updated = read_mix()
                self.assertEqual(original["tracks"][0]["title"], "First signal")
                self.assertEqual(updated["tracks"][0]["title"], "Fresh signal")
                original["tracks"][0]["title"] = "Fresh signal"
                self.assertEqual(updated, original)
            finally:
                server.shutdown()
                worker.join(timeout=2)

    def test_library_search_scope_filters_albums_without_playing(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                def read(path, status=200):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        conn.request("GET", "/dn/api/v3/" + path, headers={"Authorization": "Bearer " + server.token})
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, status)
                        return json.load(reply)
                    finally:
                        conn.close()

                result = read("search?q=https%3A%2F%2Fmusic.apple.com%2Fjp%2Fsong%2F407&scope=all&buckets=tracks&limit_tracks=24")
                self.assertEqual(result["link"], "read")
                self.assertEqual(result["tracks"][0]["id"], "2")
                top = read("search?q=first&scope=library")
                self.assertEqual([row["title"] for row in top["albums"]], ["First Light"])
                self.assertTrue(top["albums"][0]["in_library"])
                scoped = read("library/albums?limit=40&q=First")
                self.assertEqual([row["id"] for row in scoped["items"]], ["record01"])
                self.assertEqual(read("library/albums?limit=40&q=unknown")["items"], [])
                first = read("library/albums?limit=40")
                self.assertEqual(len(first["items"]), 40)
                tail = read("library/albums?limit=40&after=" + first["next"])
                self.assertEqual([row["title"] for row in tail["items"]],
                                 ["Studio take 41", "Studio take 42", "Studio take 43"])
                self.assertNotIn("next", tail)
                genres = read("library/genres")["items"]
                self.assertEqual(genres, [dict(name="Jazz", track_count=1)])
                songs = read("library/tracks?genre=Jazz&limit=40")["items"]
                self.assertEqual([(item["genre"], item["title"]) for item in songs], [("Jazz", "Second signal")])
                artists = read("library/artists?limit=40&scope=album_artists")["items"]
                self.assertEqual([item["name"] for item in artists], ["Band"])
                artist = "library/artists/" + artists[0]["id"]
                self.assertEqual(read(artist)["album_count"], len(first["items"]) + len(tail["items"]))
                self.assertEqual(read(artist + "/albums?limit=40"), first)
                self.assertEqual(read(artist + "/albums?limit=40&after=" + first["next"]), tail)
                read("library/albums?limit=40&after=bogus", 400)
                read("search?q=first&scope=external", 400)
                self.assertFalse(server.streams)
            finally:
                server.shutdown()
                worker.join(timeout=2)

    def test_album_swipes_have_distinct_tracks_and_do_not_start_streams(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                def read(path):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        conn.request("GET", "/dn/api/v3/library/" + path, headers={"Authorization": "Bearer " + server.token})
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 200)
                        return json.load(reply)["items"]
                    finally:
                        conn.close()

                albums = read("albums?limit=40")
                self.assertEqual([album["title"] for album in albums[:3]], ["First Light", "Return Trip", "Starboard"])
                self.assertEqual(len({album["id"] for album in albums}), 40)
                self.assertEqual(albums[-1]["title"], "Studio take 40")
                self.assertEqual(read("tracks?limit=40&album_id=record40")[0]["title"], "Signal 40")
                for channel, (album, name) in enumerate(zip(albums, ["Northbound", "Night Train", "Open Sea"])):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        path = "/dn/api/v3/covers/album/" + album["id"] + "?size=500"
                        conn.request("GET", path, headers={"Authorization": "Bearer " + server.token})
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 200)
                        self.assertEqual(reply.getheader("Content-Type"), "image/png")
                        png = reply.read()
                        self.assertTrue(png.startswith(b"\x89PNG\r\n\x1a\n"))
                        pixels = zlib.decompress(png.split(b"IDAT", 1)[1])
                        color = bytes(224 if i == channel else 36 for i in range(3))
                        self.assertEqual(pixels, (b"\0" + color * 64) * 64)
                    finally:
                        conn.close()
                    song, = read("tracks?limit=40&album_id=" + album["id"])
                    self.assertEqual((song["album_id"], song["title"]), (album["id"], name))
                self.assertFalse(server.streams)
                self.assertFalse(server.events)
            finally:
                server.shutdown()
                worker.join(timeout=2)

    def test_only_eligible_stop_confirms_history_change(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                for op, ignored, recorded in [("start", None, False), ("progress", None, False),
                                               ("stop", True, False), ("stop", False, True)]:
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        body = dict(track_id="1")
                        if ignored is not None:
                            body["ignore_scrobble"] = ignored
                        conn.request("POST", "/dn/api/v3/playback/" + op, json.dumps(body),
                                     {"Authorization": "Bearer " + server.token, "Content-Type": "application/json"})
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 200)
                        self.assertEqual(json.load(reply), dict(accepted=True, scrobbled=recorded))
                    finally:
                        conn.close()
            finally:
                server.shutdown()
                worker.join(timeout=2)
            self.assertEqual(server.events, ["start:1", "progress:1", "skip:1", "count:1"])

    def test_distinguishes_format_probe_from_song_transfer(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                for byte_range, expected in [("0-1", server.audio["1"][:2]), ("0-", server.audio["1"])]:
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        conn.request("GET", "/dn/api/v3/stream/local/1", headers={
                            "Authorization": "Bearer " + server.token, "Range": "bytes=" + byte_range})
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 206)
                        self.assertEqual(reply.read(), expected)
                    finally:
                        conn.close()
            finally:
                server.shutdown()
                worker.join(timeout=2)
            self.assertEqual(server.transfers, [
                ["1", 0, 1, "sent"], ["1", 0, len(server.audio["1"]) - 1, "sent"]])
            self.assertEqual(server.events, [])

    def test_device_review_checks_access_before_code_and_again_before_decision(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()

            def post(fields, signed=True, endpoint="request"):
                conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                try:
                    headers = {"Authorization": "Bearer " + server.token} if signed else {}
                    conn.request("POST", "/dn/api/v3/auth/app-connect/device/" + endpoint, json.dumps(fields), headers)
                    reply = conn.getresponse()
                    return reply.status, reply.read()
                finally:
                    conn.close()

            try:
                valid, unknown = dict(user_code="DEF-567"), dict(user_code="XYZ-987")
                self.assertEqual(post(valid, signed=False)[0], 401)
                server.allow_code_review = False
                self.assertEqual(post(valid), (403, b"{}"))
                self.assertEqual(post(valid), post(unknown))
                self.assertFalse(server.reviewed)
                server.allow_code_review = True
                self.assertEqual(post(unknown)[0], 404)
                status, data = post(valid)
                self.assertEqual(status, 200)
                self.assertIsNone(server.decision)
                decision = dict(valid, approved=True, request_id=json.loads(data)["request_id"])
                server.allow_code_review = False
                self.assertEqual(post(decision, endpoint="decision")[0], 403)
                self.assertIsNone(server.decision)
                server.allow_code_review = True
                self.assertEqual(post(valid)[0], 200)
                self.assertEqual(post(dict(decision, request_id="other"), endpoint="decision")[0], 409)
                self.assertEqual(post(decision, endpoint="decision")[0], 204)
                self.assertTrue(server.decision)
                self.assertEqual(post(valid)[0], 404)
            finally:
                server.shutdown()
                worker.join(timeout=3)

    def test_weekly_library_sample_needs_this_session_and_bounded_range(self):
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()
                try:
                    login = {"Authorization": "Bearer " + server.token}
                    bounded = {"Range": "bytes=0-2097151"}
                    for headers, status in ((bounded, 401), (login, 416), ({**login, **bounded}, 206)):
                        conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                        try:
                            conn.request("GET", "/dn/api/v3/stream/local/track-record01", headers=headers)
                            reply = conn.getresponse()
                            self.assertEqual(reply.status, status)
                            if status == 206:
                                self.assertEqual(reply.read(), server.audio["track-record01"])
                        finally:
                            conn.close()
                finally:
                    server.shutdown()
                    worker.join(timeout=3)
                self.assertEqual(server.streams, ["track-record01"])
                self.assertEqual(server.events, [])

    def test_home_album_preview_needs_artist_and_session_without_streaming(self):
        path = "/dn/api/v3/discover/album-preview?album=Outside&count=8"
        valid = path + "&artist=Band"
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()
                try:
                    for request, status in ((valid, 401), (path, 400), (valid + "&mode=unknown", 400),
                                            (valid, 200), (valid + "&mode=audition", 200)):
                        conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                        try:
                            headers = {} if status == 401 else {"Authorization": "Bearer " + server.token}
                            conn.request("GET", request, headers=headers)
                            reply = conn.getresponse()
                            self.assertEqual(reply.status, status)
                            if status == 200:
                                self.assertEqual(json.load(reply), {"tracks": []})
                        finally:
                            conn.close()
                    self.assertEqual(server.streams, [])
                    self.assertEqual(server.events, [])
                finally:
                    server.shutdown()
                    worker.join(timeout=3)

    def test_past_weeks_keep_the_original_totals_when_filtered(self):
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()
                try:
                    for suffix, status in (("", 401), ("", 200), ("&state=kept", 200), ("&state=saved", 400)):
                        conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                        try:
                            headers = {} if status == 401 else {"Authorization": "Bearer " + server.token}
                            conn.request("GET", "/dn/api/v3/discover/weeks?limit=8" + suffix, headers=headers)
                            reply = conn.getresponse()
                            self.assertEqual(reply.status, status)
                            if status == 200:
                                page = json.load(reply)
                                self.assertEqual(page["record"]["picked"], 2)
                                states = [pick["state"] for pick in page["items"][0]["picks"]]
                                self.assertEqual(states, ["asked"] if suffix else ["asked", "no"])
                        finally:
                            conn.close()
                    self.assertEqual(server.streams, [])
                    self.assertEqual(server.events, [])
                finally:
                    server.shutdown()
                    worker.join(timeout=3)

    def test_concert_city_confirmation_lost(self):
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()

                def request(path, body=None, auth=True, status=200):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        headers = {"Authorization": "Bearer " + server.token} if auth else {}
                        conn.request("GET" if body is None else "PUT", "/dn/api/v3/following/concerts/" + path,
                                     body=body, headers=headers)
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, status)
                        return json.load(reply)
                    finally:
                        conn.close()

                try:
                    cities = request("cities")["items"]
                    self.assertEqual(len(cities), 49)
                    result = request("city-search?q=Osaka")["items"][0]
                    cities.append(dict(city_name=result["name"].strip(), country_code=result["country_code"],
                                       latitude=result["latitude"], longitude=result["longitude"], radius_km=80))
                    body = json.dumps(dict(items=cities))
                    request("cities", body, auth=False, status=401)
                    self.assertEqual(request("cities", body), {})
                    self.assertEqual(request("cities")["items"], cities)
                    self.assertEqual(server.city_writes, 1)
                finally:
                    server.shutdown()
                    worker.join()

    def test_discover_artist_chart_and_by_ear_matches_without_streaming(self):
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()

                def read(path):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        conn.request("GET", "/dn/api/v3/" + path, headers={"Authorization": "Bearer " + server.token})
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 200)
                        return json.load(reply)
                    finally:
                        conn.close()

                try:
                    sections = read("discover")["sections"]
                    if client == "otohari":
                        genres = next(s for s in sections if s["key"] == "genre_list")["content"]["shelf"]["items"]
                        self.assertGreater(len(genres), 4)
                        self.assertEqual(genres[-1]["name"], "Jazz")
                        self.assertEqual(read("home/genre/Jazz?limit=24&artist_offset=0&album_offset=0")["genre"], "Jazz")
                    weekly = read("discover/week")["set"]["picks"]
                    self.assertEqual([pick["state"] for pick in weekly], ["open", "arrived"])
                    self.assertEqual(weekly[0]["reason"]["line"], "Near The Harbour")
                    arrived = weekly[1]["album"]
                    self.assertTrue(arrived["in_library"])
                    self.assertEqual(read("library/tracks?album_id=" + arrived["local_id"])["items"][0]["title"], "Northbound")
                    artist = weekly[0]["album"]["artist_id"]
                    status = f"artists/{artist}/follow-status"
                    self.assertEqual(read(status), {})
                    self.assertEqual(read(status), dict(artist_mbid=artist, followed=True, auto_download=True,
                                                        auto_download_state="pending"))
                    chart = f"artists/{artist}/top-albums?count="
                    preview = read(chart + "3")["albums"]
                    full = read(chart + "20")["albums"]
                    self.assertEqual(len(preview), 3)
                    self.assertEqual(preview, full[:3])
                    self.assertEqual(full[3]["title"], "Starboard")
                    editions = "albums/" + preview[1]["musicbrainz_id"] + "/editions"
                    release = read(editions)["items"][0]["release_mbid"]
                    songs = read(editions + "/" + release + "/tracks")
                    self.assertEqual(songs["selected_release_mbid"], release)
                    self.assertEqual(songs["tracks"][0]["title"], "A & B")
                    self.assertEqual(read("discover/track-preview?track=A+%26+B&artist=Band"), {})
                    self.assertEqual([a["local_id"] for a in preview if a["in_library"]], ["copy"])
                    seed = next(s for s in sections if s["key"] == "sound_bench")["content"]["sound_bench"]["seed"]
                    base = "library/tracks"
                    original = read(base + "/" + seed["track_id"] + "/similar?limit=10")
                    self.assertEqual(original["tracks"][1]["shared_tags"], ["Warm synths"])
                    self.assertTrue(read("sound/status")["enabled"])
                    clock = read("sound/clock?tz=Asia%2FTokyo")
                    self.assertEqual(len(clock["hourly_plays"]), 24)
                    self.assertEqual(clock["mixes"][0]["tracks"][0]["track_id"], "dawn")
                    first = read(base + "/" + seed["track_id"] + "/sound")["measures"]
                    second = read(base + "/" + original["tracks"][1]["track_id"] + "/sound")["measures"]
                    self.assertEqual((len(first), len(second)), (200, 200))
                    self.assertNotEqual(first, second)
                    self.assertTrue(any(item["key"] == "radio_sections" and item["enabled"]
                                        for item in read("me/section-prefs")["pages"]["discover"]))
                    self.assertEqual(read(base + "?limit=40&q=Rivers")["items"], [])
                    song = read(base + "?limit=12&q=Rivers")["items"][0]
                    matches = read(base + "/" + song["id"] + "/similar?limit=10")
                    self.assertEqual(matches["tracks"][0]["title"], "Quiet bay")
                    for match in original["tracks"]:
                        plan = dict(seed_type="track", seed_id=match["track_id"], sound_only=True, mode="library", count=25)
                        cases = [(plan, 200), (dict(plan, sound_only=False), 400)]
                        if match["track_id"] == "dusk":
                            refresh = dict(plan, station_tracks=[dict(local_track_id="1")])
                            cases.extend([(refresh, 503), (refresh, 200)])
                        for body, expected in cases:
                            conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                            try:
                                conn.request("POST", "/dn/api/v3/discover/radio/plan", json.dumps(body),
                                             {"Authorization": "Bearer " + server.token})
                                reply = conn.getresponse()
                                self.assertEqual(reply.status, expected)
                                if expected == 200:
                                    self.assertEqual(json.load(reply)["tracks"][0]["local_file_id"],
                                                     "2" if "station_tracks" in body else "1")
                            finally:
                                conn.close()
                    for match in original["tracks"]:
                        with wave.open(io.BytesIO(server.audio[match["track_id"]])) as wav:
                            self.assertEqual(wav.getnframes() / wav.getframerate(), match["duration_seconds"])
                    self.assertEqual(server.sound_refreshes, 2)
                    self.assertEqual(server.station_requests, 0)
                    self.assertFalse(server.streams)
                    self.assertFalse(server.transfers)
                finally:
                    server.shutdown()
                    worker.join(timeout=3)

    def test_player_discovery_uses_separate_plans_and_does_not_start_radio(self):
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()
                try:
                    base = dict(seed_type="genre", seed_id="Jazz", mode="library")
                    plan = json.dumps(dict(base, count=25))
                    refill = json.dumps(dict(base, count=15, station_tracks=[dict(local_track_id=k) for k in ("2", "1")]))
                    for method, path, body, expected in (
                        ("POST", "discover/radio/plan", plan, 200),
                        ("POST", "discover/radio/plan", refill, 200),
                        ("POST", "discover/radio/plan", json.dumps(dict(base, count=15)), 400),
                        ("GET", "library/tracks/2/similar?limit=50", None, 200),
                        ("GET", "library/tracks/2/similar?limit=30", None, 400),
                    ):
                        conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                        try:
                            conn.request(method, "/dn/api/v3/" + path, body, {"Authorization": "Bearer " + server.token})
                            reply = conn.getresponse()
                            self.assertEqual(reply.status, expected)
                            if expected == 200:
                                rows = json.load(reply)["tracks"]
                                if method == "POST":
                                    self.assertEqual([row["local_file_id"] for row in rows], ["2", "1"])
                                    candidate = rows[1]["local_file_id"]
                                else:
                                    self.assertEqual([row["track_id"] for row in rows], ["1"])
                        finally:
                            conn.close()
                    self.assertEqual(server.station_requests, 0)
                    self.assertFalse(server.streams)
                    # Only pressing Preview should read the selected file, never report a listen.
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        conn.request("GET", "/dn/api/v3/stream/local/" + candidate, headers={
                            "Authorization": "Bearer " + server.token, "Range": "bytes=0-2097151"})
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, 206)
                        self.assertEqual(reply.read(), server.audio[candidate][:2097152])
                    finally:
                        conn.close()
                    self.assertEqual(server.streams, [candidate])
                    self.assertEqual(server.events, [])
                    self.assertEqual(server.station_requests, 0)
                finally:
                    server.shutdown()
                    worker.join(timeout=3)

    def test_request_activity_and_dn_downloads_have_independent_second_pages(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            try:
                def read(path, status=200):
                    conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                    try:
                        headers = {} if status == 401 else {"Authorization": "Bearer " + server.token}
                        conn.request("GET", "/dn/api/v3/" + path, headers=headers)
                        reply = conn.getresponse()
                        self.assertEqual(reply.status, status, path)
                        return json.load(reply)
                    finally:
                        conn.close()

                active = "requests/active?mine_only=true"
                read(active, 401)
                read("requests/active?mine_only=false", 400)
                waiting = read(active)["items"][0]
                self.assertEqual((waiting["album_title"], waiting["user_id"]), ("Waiting for Signal", server.listener))
                for endpoint, title in (("requests/history", "Imported album"), ("downloads/tasks", "Finished album")):
                    path = endpoint + "?page_size=30&page="
                    read(path + "1", 401)
                    read(path + "3", 400)
                    first, last = read(path + "1"), read(path + "2")
                    self.assertEqual((first["page"], last["page"]), (1, 2))
                    self.assertEqual((len(first["items"]), len(last["items"])), (30, 1))
                    rows = first["items"] + last["items"]
                    self.assertEqual([row["album_title"] for row in rows], [f"{title} {n}" for n in range(1, 32)])
                    self.assertTrue(all(row["user_id"] == server.listener for row in rows))
                    if endpoint == "requests/history":
                        self.assertEqual((last["total"], last["total_pages"]), (31, 2))
                    else:
                        self.assertTrue(first["has_more"])
                        self.assertFalse(last["has_more"])
                        self.assertEqual(len({row["id"] for row in rows}), len(rows))
                    self.assertEqual(read(path + "1"), first)
                for status in ("queued", "downloading", "processing"):
                    lookup = "downloads/tasks?page=1&page_size=100&status=" + status
                    self.assertEqual(read(lookup), dict(items=[], page=1, page_size=100, has_more=False))
                read("downloads/tasks?page=1&page_size=100&status=invalid", 400)
                self.assertEqual(server.streams, [])
                self.assertEqual(server.events, [])
            finally:
                server.shutdown()
                worker.join(timeout=2)

    def test_queue_finder_retries_without_streaming(self):
        path = "/dn/api/v3/library/tracks?after=finder-page&limit=100"
        for client in ("otohari", "otohari-tv"):
            with Fixture(client, port=0) as server:
                worker = threading.Thread(target=server.serve_forever, daemon=True)
                worker.start()
                try:
                    for status in (401, 503, 200):
                        conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                        try:
                            headers = {} if status == 401 else {"Authorization": "Bearer " + server.token}
                            conn.request("GET", path, headers=headers)
                            reply = conn.getresponse()
                            self.assertEqual(reply.status, status)
                            if status == 200:
                                self.assertEqual([it["id"] for it in json.load(reply)["items"]], ["1"])
                        finally:
                            conn.close()
                    self.assertEqual(server.finder_requests, 2)
                    self.assertEqual(server.streams, [])
                finally:
                    server.shutdown()
                    worker.join(timeout=3)

    def test_phone_can_check_tv_registration_but_devices_require_sign_in(self):
        with Fixture("otohari", port=0) as server:
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()

            def get(path, signed_in=False):
                conn = http.client.HTTPConnection(*server.server_address, timeout=2)
                try:
                    headers = {"Authorization": "Bearer " + server.token} if signed_in else {}
                    conn.request("GET", "/dn/api/v3/auth/" + path, headers=headers)
                    reply = conn.getresponse()
                    return reply.status, json.load(reply)
                finally:
                    conn.close()

            try:
                self.assertEqual(get("providers?client_id=otohari-tv"), (200, {"device_authorization": True}))
                self.assertEqual(get("providers?client_id=unknown")[0], 400)
                self.assertEqual(get("sessions")[0], 401)
                self.assertTrue(get("sessions", True)[1]["sessions"][0]["current"])
            finally:
                server.shutdown()
                worker.join(timeout=3)

    def test_idle_connection_does_not_block_requests_or_shutdown(self):
        with tempfile.TemporaryDirectory() as tmp, Fixture("otohari", port=0) as server:
            folder = Path(tmp)
            server.enable_tls(folder)
            context = ssl.create_default_context(cafile=str(folder / "ca.pem"))
            worker = threading.Thread(target=server.serve_forever, daemon=True)
            worker.start()
            with socket.create_connection(server.server_address, timeout=2):
                conn = http.client.HTTPSConnection(*server.server_address, timeout=2, context=context)
                try:
                    conn.request("GET", "/dn/api/v3/auth/providers?client_id=otohari")
                    reply = conn.getresponse()
                    self.assertEqual(reply.status, 200)
                    self.assertEqual(json.load(reply), {"device_authorization": True})
                finally:
                    conn.close()
                    threading.Thread(target=server.shutdown, daemon=True).start()
                    worker.join(timeout=2)
                self.assertFalse(worker.is_alive())


if __name__ == "__main__":
    unittest.main()
