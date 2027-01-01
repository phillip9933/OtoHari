package app.otohari.listening;

import app.otohari.core.DroppedNeedle;
import app.otohari.core.Reply;
import java.nio.charset.StandardCharsets;
import kotlin.Unit;

/** In-memory DN responses. No transport or real credentials are used. */
final class JourneyServer {
    private static final String ROOT = "https://music.example/dn";
    final java.util.List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<String> counted = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<Boolean> pauses = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile kotlinx.coroutines.CompletableDeferred<Unit> approval;
    final java.util.concurrent.atomic.AtomicInteger exchanges = new java.util.concurrent.atomic.AtomicInteger();
    volatile String jam, sharedQueue;
    volatile boolean supportsHandoff;
    volatile String handoffCommand;
    final String peerID = "11111111-1111-4111-8111-111111111111";
    final java.util.List<org.json.JSONObject> syncs = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<org.json.JSONObject> controls = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile String startedJam;
    final java.util.List<org.json.JSONObject> jamStarts = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile String door = "{\"link\":null}";
    final java.util.List<String> guestCalls = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<org.json.JSONObject> hostWrites = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.atomic.AtomicInteger queueWrites = new java.util.concurrent.atomic.AtomicInteger();
    volatile String libraryStats = "{}";
    volatile boolean serverAdmin;
    volatile int scanWrites, preferenceWrites;
    volatile String releaseTypes = "{\"primary_types\":[\"album\",\"ep\"],\"secondary_types\":[\"studio\"],\"other\":27}";
    volatile String editionDefaults = "{\"status_order\":[\"official\",\"promotion\"],\"format_order\":[\"cd\"],\"countries\":[\"JP\",\"XW\"],\"avoid_types\":[\"live\"],\"date\":\"earliest\",\"version\":\"any\",\"manage_unconfirmed\":false}";

    final java.util.List<org.json.JSONObject> songRequests = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile String radioReply;
    final java.util.List<org.json.JSONObject> radioBodies = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.atomic.AtomicInteger plans = new java.util.concurrent.atomic.AtomicInteger();
    private final kotlinx.coroutines.CompletableDeferred<Reply> plan =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void finishMix() {
        String body = """
            {"tracks":[{"in_library":true,"local_file_id":"2","track_name":"Late mix","artist_name":"Band","duration_s":12}]}
            """;
        plan.complete(new Reply(200, body.getBytes(StandardCharsets.UTF_8), "application/json"));
    }

    final java.util.List<String> feedbackWrites = new java.util.concurrent.CopyOnWriteArrayList<>();
    java.util.Set<String> weeklyGroups = java.util.Set.of("22222222-2222-4222-8222-222222222222");
    final java.util.List<String> picks = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final kotlinx.coroutines.CompletableDeferred<Reply> delayedHint =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);
    final java.util.List<String> hints = new java.util.concurrent.CopyOnWriteArrayList<>();

    final java.util.List<String> soundSearches = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<String> similarReads = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final kotlinx.coroutines.CompletableDeferred<Reply> delayedSeed =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void finishSeed() {
        delayedSeed.complete(new Reply(200, """
            {"items":[{"id":"old","title":"Obsolete result","artist_name":"Band","album_title":"Album","album_id":"album"}]}
            """.getBytes(StandardCharsets.UTF_8), "application/json"));
    }

    void finishHint() {
        delayedHint.complete(new Reply(200, searchRows("Old match").getBytes(StandardCharsets.UTF_8), "application/json"));
    }

    private static String searchRows(String title) {
        return """
            {"artists":[],"albums":[],"tracks":[{"kind":"track","id":"1","title":"%s","artist":"Band",
             "in_library":true,"track":{"album_id":"record01","album_title":"Album","duration_seconds":12}}]}
            """.formatted(title);
    }

    final java.util.List<String> catalogOffsets = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile byte[] librarySample;
    volatile boolean ignoreSampleRange;
    volatile boolean offerSample;
    volatile boolean multipleSamples;
    volatile boolean fullSamples;
    final java.util.List<String> sampleModes = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile boolean includeTV;
    volatile boolean quickPanels;
    volatile String conversion;
    final java.util.List<String> laterEdits = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.atomic.AtomicInteger sampleRequests = new java.util.concurrent.atomic.AtomicInteger();
    private final kotlinx.coroutines.CompletableDeferred<Reply> sample =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void finishSample(byte[] audio) { sample.complete(new Reply(200, audio, "audio/wav")); }

    final java.util.List<String> pageReads = new java.util.concurrent.CopyOnWriteArrayList<>();
    final kotlinx.coroutines.CompletableDeferred<Reply> refill =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void finishRefill() {
        String body = """
            {"items":[{"id":"2","title":"Next song","artist_name":"Band","album_id":"record02","album_title":"Record","file_format":"wav","duration_seconds":12}]}
            """;
        finishRefill(body);
    }

    void finishRefill(String body) {
        refill.complete(new Reply(200, body.getBytes(StandardCharsets.UTF_8), "application/json"));
    }

    volatile boolean pageAlbum, highResolutionAlbum;
    volatile boolean twoTracks;
    volatile boolean includeSuggestion;
    volatile String soundPreview;
    volatile String discoverDocument;
    volatile boolean soundTools;
    volatile String registry;
    volatile String homeWidgetLayout;
    volatile String favorites;
    volatile String filteredSongs;
    final java.util.concurrent.atomic.AtomicInteger appearanceReads = new java.util.concurrent.atomic.AtomicInteger();
    void finishAppearance(String body) {
        waitingListPath = null;
        waitingList.complete(new Reply(200, body.getBytes(StandardCharsets.UTF_8), "application/json"));
    }
    volatile String waitingListPath;
    private final kotlinx.coroutines.CompletableDeferred<Reply> waitingList =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void failPlaylistRead() {
        waitingListPath = null;
        waitingList.complete(new Reply(503, new byte[0], "application/json"));
    }

    volatile boolean holdDiscover;
    volatile boolean holdWeekly;
    volatile boolean waitingForPastFilter;
    final java.util.List<String> feedbackRemovals = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final kotlinx.coroutines.CompletableDeferred<Reply> heldWeekly =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);
    void finishWeekly(String body) {
        holdWeekly = false;
        heldWeekly.complete(new Reply(200, body.getBytes(StandardCharsets.UTF_8), "application/json"));
    }
    private volatile kotlinx.coroutines.CompletableDeferred<Reply> heldProfile;
    volatile boolean waitingForProfile;

    void holdProfile() {
        heldProfile = kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);
    }

    void disconnectProfile() {
        holdProfile();
        heldProfile.completeExceptionally(new java.net.ConnectException("Disconnected fixture"));
    }

    void finishProfile(String id) {
        String body = "{\"id\":" + org.json.JSONObject.quote(id) + "}";
        heldProfile.complete(new Reply(200, body.getBytes(StandardCharsets.UTF_8), "application/json"));
    }
    final java.util.concurrent.atomic.AtomicInteger rebuilds = new java.util.concurrent.atomic.AtomicInteger();
    private final kotlinx.coroutines.CompletableDeferred<Reply> heldDiscover =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void failDiscoverRead() {
        holdDiscover = false;
        heldDiscover.complete(new Reply(503, new byte[0], "application/json"));
    }

    volatile String homeDocument;
    final java.util.concurrent.atomic.AtomicInteger sharedCoverReads = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.List<String> suggestionSeeds = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<String> playlistReads = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile int sampleRating = 4;
    final java.util.Map<String, byte[]> sampleCovers = new java.util.HashMap<>();
    final java.util.List<String> swipeAlbums = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile boolean swipeSongs;
    volatile String slowAlbum;
    volatile String slowCover;
    volatile kotlinx.coroutines.Job coverJob;
    final java.util.List<String> swipeCovers = new java.util.concurrent.CopyOnWriteArrayList<>();
    final kotlinx.coroutines.CompletableDeferred<Reply> coverResponse =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void finishCover() {
        coverResponse.complete(new Reply(200, sampleCovers.get(slowCover), "image/png"));
    }
    final kotlinx.coroutines.CompletableDeferred<Reply> albumResponse =
        kotlinx.coroutines.CompletableDeferredKt.CompletableDeferred((kotlinx.coroutines.Job) null);

    void finishAlbum() {
        String body = """
            {"items":[{"id":"delayed","title":"Late song","artist_name":"Band","album_id":"record02","album_title":"Return Trip"}]}
            """;
        albumResponse.complete(new Reply(200, body.getBytes(StandardCharsets.UTF_8), "application/json"));
    }
    final java.util.List<String> lovedWrites = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<String> exploreOffsets = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.List<String> citySearches = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile boolean loseCityConfirmation;
    final java.util.List<String> citySaves = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.atomic.AtomicInteger weeklyReads = new java.util.concurrent.atomic.AtomicInteger();
    volatile java.util.Map<String, String> artistCapture = java.util.Collections.emptyMap();
    final java.util.List<String> missingRequests = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.atomic.AtomicInteger homeReads = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.List<String> previews = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile boolean allowDownloads;
    final java.util.concurrent.atomic.AtomicInteger downloadChecks = new java.util.concurrent.atomic.AtomicInteger();
    volatile boolean legacy;
    volatile boolean phoneOnly;
    volatile String profileName;
    volatile String connectedPlaylists;
    volatile String flameSetting;
    volatile String discoverySource;
    volatile boolean discoveryViaListenBrainzOnly;
    volatile boolean lastFmEnabled;
    volatile int personalRefreshes;
    volatile String signInProviders;
    volatile boolean restrictedApproval;
    final java.util.concurrent.atomic.AtomicInteger sessionReads = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.List<String> deviceDecisions = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile String listener = "listener";
    volatile boolean albumTransfers, dismissedAlbum, albumAdmin;
    final java.util.concurrent.atomic.AtomicInteger coverRefreshes = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.List<String> transferWrites = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static final String GROUP = "11111111-1111-4111-8111-111111111111";

    private String albumTransfer(okhttp3.Request request) {
        var url = request.url();
        if (request.method().equals("POST")) transferWrites.add(url.encodedPath() + "?" + url.query());
        return switch (url.encodedPath()) {
            case "/dn/openapi.json" -> {
                if (request.header("Authorization") != null) throw new AssertionError("Private token sent to schema");
                yield """
                    {"paths":{"/api/v3/downloads/clear":{"post":{"parameters":[
                        {"in":"query","name":"release_group_mbid","schema":{"type":"string"}}]}}}}
                    """;
            }
            case "/dn/api/v3/downloads/tasks" -> {
                if (!GROUP.equals(url.queryParameter("release_group_mbid"))) throw new AssertionError("Missing album filter");
                yield dismissedAlbum ? "{\"page_size\":30,\"items\":[]}" : """
                    {"page_size":30,"items":[{"id":"last","status":"partial","user_id":"listener","download_type":"album",
                     "album_title":"Record","artist_name":"Band","origin":"user","source":"soulseek","edition_pinned":true,
                     "release_group_mbid":"%s","release_mbid":"22222222-2222-4222-8222-222222222222",
                     "attempt_number":1,"retry_count":0,"held_for_review":false,"created_at":10}]}
                    """.formatted(GROUP);
            }
            case "/dn/api/v3/downloads/clear" -> {
                if (!GROUP.equals(url.queryParameter("release_group_mbid"))) throw new AssertionError("Unscoped clear");
                dismissedAlbum = true;
                yield "{\"cleared\":1}";
            }
            case "/dn/api/v3/downloads/tasks/last/retry" -> "{\"success\":true,\"task_id\":\"new\"}";
            default -> throw new AssertionError("Unexpected transfer request");
        };
    }
    final java.util.List<String> searches = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.atomic.AtomicInteger profileWrites = new java.util.concurrent.atomic.AtomicInteger();
    volatile String spotifyListing;
    volatile int spotifyReads;
    volatile String spotifyPost;
    volatile boolean playlistFixture;
    volatile int folderReads;
    volatile String parentFolderName = "Personal";
    volatile boolean folderUnfiled, noFolders, failSecondMove, createdFolder;
    volatile int folderWrites;
    volatile String firstFolder = "child", secondFolder;
    volatile String createdPlaylist;
    final java.util.List<String> imported = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile boolean ruleGroups, rulesUnavailable;
    volatile String historyPage;
    volatile String importStage;
    final java.util.concurrent.atomic.AtomicInteger historyReads = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.List<String> historyCursors = new java.util.concurrent.CopyOnWriteArrayList<>();
    final java.util.concurrent.atomic.AtomicInteger genreRequests = new java.util.concurrent.atomic.AtomicInteger();
    volatile String groupWrite;
    volatile String groupRevision;
    volatile boolean staleGroup;
    volatile boolean removedSmart;
    volatile boolean failSmart;
    volatile boolean viewOnlySmart;
    volatile String smartMatches = "{\"items\":[],\"next_cursor\":null}";
    final java.util.concurrent.atomic.AtomicInteger smartReads = new java.util.concurrent.atomic.AtomicInteger();

    private Reply playlistFixture(okhttp3.Request request) {
        String path = request.url().encodedPath();
        String list = "{\"id\":\"reorder\",\"name\":\"Night stars\",\"min_rating\":4}";
        if (ruleGroups) {
            list = "{\"id\":\"reorder\",\"name\":\"Night stars\",\"revision\":7,\"sort\":\"date_added\",\"order\":\"desc\",\"limit\":25," +
                "\"rule_group\":{\"match\":\"all\",\"rules\":[{\"field\":\"rating\",\"op\":\"at_least\",\"value\":4}]}}";
            if (request.method().equals("PUT") && path.endsWith("/reorder")) {
                try {
                    okio.Buffer buffer = new okio.Buffer();
                    request.body().writeTo(buffer);
                    groupWrite = buffer.readUtf8();
                    groupRevision = request.url().queryParameter("expected_revision");
                } catch (Exception e) { throw new AssertionError(e); }
                return new Reply(staleGroup ? 409 : 200, list.getBytes(StandardCharsets.UTF_8), "application/json");
            }
        }
        if (viewOnlySmart) list = list.replace("{\"id\":", "{\"unknown_rule\":true,\"id\":");
        if ("DELETE".equals(request.method()) && path.equals("/dn/api/v3/smart-playlists/reorder")) {
            if (removedSmart) throw new AssertionError("Repeated smart delete");
            removedSmart = true;
            return new Reply(204, new byte[0], "application/json");
        }
        if (request.method().equals("POST") && path.equals("/dn/api/v3/playlists")) {
            if (createdPlaylist != null) throw new AssertionError("Duplicate playlist write");
            try {
                okio.Buffer buffer = new okio.Buffer();
                request.body().writeTo(buffer);
                createdPlaylist = new org.json.JSONObject(buffer.readUtf8()).getString("name");
                String reply = new org.json.JSONObject().put("name", createdPlaylist).put("id", "new")
                    .put("tracks", new org.json.JSONArray()).put("track_count", 0).put("kind", "own")
                    .put("updated_at", 99).put("is_owner", true).put("is_redacted", false).put("can_edit", true).toString();
                return new Reply(200, reply.getBytes(StandardCharsets.UTF_8), "application/json");
            } catch (Exception e) { throw new AssertionError(e); }
        }
        if (request.method().equals("POST") && path.equals("/dn/api/v3/playlists/import")) {
            try {
                okio.Buffer buffer = new okio.Buffer();
                request.body().writeTo(buffer);
                imported.add(buffer.readUtf8());
            } catch (Exception e) { throw new AssertionError(e); }
            String reply = """
                {"playlist_id":"imported","name":"Road trip","matched":1,"kept":0,"over_limit":0,
                 "unmatched":[{"title":"Missing","artist":"Other","reason":"no_match"}]}
                """;
            return new Reply(200, reply.getBytes(StandardCharsets.UTF_8), "application/json");
        }
        if (!request.method().equals("GET")) throw new AssertionError("Unexpected playlist mutation");
        if (path.equals("/dn/api/v3/smart-playlists") && failSmart)
            return new Reply(503, new byte[0], "application/json");
        String body = switch (path) {
            case "/dn/api/v3/playlists" -> createdPlaylist != null ?
                "{\"playlists\":[{\"id\":\"reorder\",\"name\":\"Regular list\"},{\"id\":\"new\",\"name\":" + org.json.JSONObject.quote(createdPlaylist) + "}]}" :
                regularDeleted ? "{\"playlists\":[]}" : imported.isEmpty() ?
                "{\"playlists\":[{\"id\":\"reorder\",\"name\":" + org.json.JSONObject.quote(regularName) + "}]}" :
                "{\"playlists\":[{\"id\":\"reorder\",\"name\":\"Regular list\"},{\"id\":\"imported\",\"name\":\"Road trip\"}]}";
            case "/dn/api/v3/smart-playlists" -> removedSmart ? "[]" : "[" + list + "]";
            case "/dn/api/v3/smart-playlists/reorder" -> list;
            case "/dn/api/v3/smart-playlists/reorder/tracks" -> {
                smartReads.incrementAndGet();
                yield smartMatches;
            }
            default -> throw new AssertionError("Unexpected playlist path " + path);
        };
        return new Reply(200, body.getBytes(StandardCharsets.UTF_8), "application/json");
    }

    final java.util.List<String> playlistEntries = new java.util.concurrent.CopyOnWriteArrayList<>(
        java.util.List.of("first", "missing", "repeat"));
    final java.util.List<String> moves = new java.util.concurrent.CopyOnWriteArrayList<>();

    volatile boolean allowAppends;
    volatile String regularName = "Regular list";
    volatile boolean regularDeleted;
    volatile boolean playlistReadOnly;
    final java.util.List<String> appended = new java.util.concurrent.CopyOnWriteArrayList<>();
    private Reply editPlaylist(okhttp3.Request request) {
        try {
            var json = new org.json.JSONObject();
            if (request.method().equals("PUT")) {
                var body = new okio.Buffer();
                request.body().writeTo(body);
                regularName = new org.json.JSONObject(body.readUtf8()).getString("name");
            }
            if (request.method().equals("DELETE")) {
                if (request.url().encodedPath().endsWith("/reorder")) regularDeleted = true;
                else if (!playlistEntries.remove(request.url().pathSegments().get(request.url().pathSize() - 1)))
                    throw new AssertionError("Expected entry id");
                json.put("status", "ok");
            } else if (request.method().equals("POST") && request.url().encodedPath().endsWith("/tracks/remove")) {
                var body = new okio.Buffer();
                request.body().writeTo(body);
                var rows = new org.json.JSONObject(body.readUtf8()).getJSONArray("track_ids");
                for (int i = 0; i < rows.length(); i++) {
                    if (!playlistEntries.remove(rows.getString(i))) throw new AssertionError("Expected entry id");
                }
                json.put("status", "ok").put("removed", rows.length());
            } else if (allowAppends && request.method().equals("POST")) {
                var body = new okio.Buffer();
                request.body().writeTo(body);
                var tracks = new org.json.JSONObject(body.readUtf8()).getJSONArray("tracks");
                for (int i = 0; i < tracks.length(); i++) {
                    var track = tracks.getJSONObject(i);
                    if (!track.getString("source_type").equals("local")) throw new AssertionError();
                    var id = "added-" + appended.size();
                    appended.add(track.getString("track_source_id"));
                    playlistEntries.add(id);
                    track.put("id", id);
                }
                json.put("tracks", tracks);
            } else if (request.method().equals("PATCH")) {
                var body = new okio.Buffer();
                request.body().writeTo(body);
                var change = new org.json.JSONObject(body.readUtf8());
                var id = change.getString("track_id");
                var to = change.getInt("new_position");
                if (!playlistEntries.remove(id)) throw new AssertionError("Expected entry id");
                playlistEntries.add(to, id);
                moves.add(id + ":" + to);
                json.put("status", "ok").put("actual_position", to);
            } else {
                var tracks = new org.json.JSONArray();
                for (String id : playlistEntries) {
                    boolean missing = id.equals("missing");
                    tracks.put(new org.json.JSONObject().put("id", id).put("position", tracks.length())
                        .put("track_name", missing ? "Remote" : "Repeat").put("artist_name", "Band")
                        .put("album_name", "Album").put("source_type", missing ? "remote" : "local")
                        .put("library_file_id", missing ? "" : "same"));
                }
                json.put("tracks", tracks).put("track_count", tracks.length()).put("is_redacted", false)
                    .put("name", playlistFixture ? regularName : "Saved").put("id", "reorder").put("kind", "own")
                    .put("is_owner", !playlistReadOnly).put("can_delete", !playlistReadOnly).put("is_public", false)
                    .put("updated_at", 99).put("can_edit", !playlistReadOnly);
            }
            return new Reply(200, json.toString().getBytes(StandardCharsets.UTF_8), "application/json");
        } catch (Exception e) { throw new AssertionError(e); }
    }

    volatile String lyricSheet;
    volatile int lyricStatus = 200;
    final java.util.List<String> lyricReads = new java.util.concurrent.CopyOnWriteArrayList<>();
    volatile String mix = "Morning";

    DroppedNeedle client() { return client("otohari-tv"); }

    DroppedNeedle client(String registration) {
        return client(registration, request -> { throw new AssertionError("Unexpected offline listen"); });
    }

    DroppedNeedle client(String registration, okhttp3.Call.Factory offlineCalls) {
        return new DroppedNeedle(ROOT, registration, (request, limit, continuation) -> {
            if (request.url().encodedPath().startsWith("/dn/api/v3/playback/devices/")) {
                if (!request.method().equals("POST")) throw new AssertionError("Unexpected handoff method");
                try {
                    okio.Buffer buffer = new okio.Buffer();
                    request.body().writeTo(buffer);
                    var payload = new org.json.JSONObject(buffer.readUtf8());
                    if (request.url().encodedPath().endsWith("/control")) {
                        controls.add(payload);
                        return new Reply(204, new byte[0], "application/json");
                    }
                    syncs.add(payload);
                    if (!supportsHandoff) return new Reply(404, new byte[0], "application/json");
                    var devices = new org.json.JSONArray();
                    devices.put(new org.json.JSONObject().put("id", payload.getString("id"))
                        .put("name", payload.getString("name")).put("title", payload.opt("title"))
                        .put("playing", payload.getBoolean("playing")).put("can_transfer", payload.getBoolean("can_transfer"))
                        .put("busy", false));
                    devices.put(new org.json.JSONObject().put("id", peerID).put("name", "Listening room")
                        .put("playing", true).put("can_transfer", true).put("busy", false).put("title", "Midnight Lines"));
                    var update = new org.json.JSONObject().put("devices", devices);
                    String command = handoffCommand;
                    if (command != null) update.put("command", new org.json.JSONObject(command));
                    return new Reply(200, update.toString().getBytes(StandardCharsets.UTF_8), "application/json");
                } catch (Exception e) { throw new AssertionError(e); }
            }
            if (request.url().encodedPath().equals("/dn/api/v3/playlists/shared/cover") && sampleCovers.containsKey("record00")) {
                int attempt = sharedCoverReads.getAndIncrement();
                return new Reply(200, sampleCovers.get(attempt == 0 ? "record00" : "record03"), "image/png");
            }
            if (request.url().encodedPath().startsWith("/dn/api/v3/covers/")) {
                String id = request.url().pathSegments().get(request.url().pathSegments().size() - 1);
                if (swipeSongs && request.url().encodedPath().startsWith("/dn/api/v3/covers/album/")) {
                    swipeCovers.add(id);
                    if (id.equals(slowCover)) {
                        coverJob = continuation.getContext().get(kotlinx.coroutines.Job.Key);
                        return coverResponse.await(continuation);
                    }
                }
                byte[] cover = sampleCovers.get(id);
                if (cover != null) return new Reply(200, cover, "image/png");
            }
            if (request.method().equals("POST") && artistCapture.containsKey("/dn/api/v3/playlists/list1/request-state")) {
                String path = request.url().encodedPath();
                if (path.equals("/dn/api/v3/playlists/list1/tracks/gap/request-song") ||
                    path.equals("/dn/api/v3/playlists/list1/request-missing")) {
                    missingRequests.add(path);
                    String result = path.endsWith("request-song") ? "{\"status\":\"awaiting_approval\"}" :
                        "{\"requested\":1,\"needs_approval\":true,\"in_library\":0,\"already_requested\":0,\"over_quota\":0,\"over_cap\":0,\"rejected_before\":0}";
                    return new Reply(202, result.getBytes(StandardCharsets.UTF_8), "application/json");
                }
            }
            if (request.method().equals("PUT") && request.url().encodedPath().startsWith("/dn/api/v3/discover/stated-artists/")) {
                String id = request.url().pathSegments().get(request.url().pathSegments().size() - 1);
                lovedWrites.add(id);
                String artist = "{\"artist_name\":\"The Harbour\",\"stated_at\":1,\"artist_mbid\":\"" + id + "\"}";
                return new Reply(200, artist.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.method().equals("POST") && artistCapture.containsKey("/dn/api/v3/discover/feedback")
                    && request.url().encodedPath().equals("/dn/api/v3/discover/feedback")) {
                try {
                    var buffer = new okio.Buffer();
                    request.body().writeTo(buffer);
                    var body = new org.json.JSONObject(buffer.readUtf8());
                    String group = body.getString("release_group_mbid");
                    feedbackWrites.add(group + ":" + body.getString("kind") + ":" + body.getString("made_from"));
                    body.put("target", "album").put("target_mbid", group).put("created_at", 99);
                    return new Reply(200, body.toString().getBytes(StandardCharsets.UTF_8), "application/json");
                } catch (Exception e) { throw new AssertionError(e); }
            }
            if (request.method().equals("DELETE") && artistCapture.containsKey("/dn/api/v3/discover/feedback")
                    && request.url().encodedPath().startsWith("/dn/api/v3/discover/feedback/")) {
                feedbackRemovals.add(request.url().encodedPath());
                return new Reply(204, new byte[0], "application/json");
            }
            if (holdWeekly && request.url().encodedPath().equals("/dn/api/v3/discover/weeks")) {
                waitingForPastFilter = true;
                return heldWeekly.await(continuation);
            }
            if (request.method().equals("GET") && request.url().encodedPath().equals("/dn/api/v3/me/appearance"))
                appearanceReads.incrementAndGet();
            if (request.url().encodedPath().equals(waitingListPath))
                return waitingList.await(continuation);
            if (holdWeekly && request.url().encodedPath().equals("/dn/api/v3/discover/week"))
                return heldWeekly.await(continuation);
            if (request.url().encodedPath().equals("/dn/api/v3/home/popular/albums"))
                exploreOffsets.add(request.url().queryParameter("offset"));
            String cities = "/dn/api/v3/following/concerts/cities";
            if (artistCapture.containsKey(cities)) {
                if (request.method().equals("GET") && request.url().encodedPath().equals("/dn/api/v3/following/concerts/city-search"))
                    citySearches.add(request.url().queryParameter("q"));
                if (request.method().equals("PUT") && request.url().encodedPath().equals(cities)) {
                    okio.Buffer body = new okio.Buffer();
                    try { request.body().writeTo(body); } catch (java.io.IOException error) { throw new AssertionError(error); }
                    String json = body.readUtf8();
                    citySaves.add(json);
                    if (loseCityConfirmation) {
                        loseCityConfirmation = false;
                        return new Reply(200, "{}".getBytes(StandardCharsets.UTF_8), "application/json");
                    }
                    return new Reply(200, json.getBytes(StandardCharsets.UTF_8), "application/json");
                }
            }
            if (request.method().equals("POST") && request.url().encodedPath().equals("/dn/api/v3/discover/playlist-suggestions")) {
                okio.Buffer body = new okio.Buffer();
                try { request.body().writeTo(body); } catch (java.io.IOException error) { throw new AssertionError(error); }
                try { suggestionSeeds.add(new org.json.JSONObject(body.readUtf8()).getString("playlist_id")); }
                catch (org.json.JSONException error) { throw new AssertionError(error); }
                String json = """
                    {"playlist_id":"mix","suggestions":{"type":"tracks","source":"local","items":[
                        {"kind":"track","title":"Harbour Lights","album_name":"Album","artist_name":"Band",
                         "local_album_id":"local","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}]}}
                    """;
                return new Reply(200, json.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.method().equals("GET") && !artistCapture.isEmpty()) {
                String path = request.url().encodedPath();
                if (path.equals("/dn/api/v3/discover/week")) weeklyReads.incrementAndGet();
                if (path.startsWith("/dn/api/v3/playlists") || path.startsWith("/dn/api/v3/smart-playlists"))
                    playlistReads.add(path);
                String sort = request.url().queryParameter("sort");
                String order = request.url().queryParameter("order");
                String document = artistCapture.getOrDefault(path + "?sort=" + sort + "&order=" + order,
                        artistCapture.get(path));
                String album = request.url().queryParameter("album_id");
                if (swipeSongs && album != null && request.url().encodedPath().equals("/dn/api/v3/library/tracks")) {
                    swipeAlbums.add(album);
                    if (album.equals(slowAlbum)) return albumResponse.await(continuation);
                    document = """
                        {"items":[{"id":"song-%1$s","title":"Song %1$s","artist_name":"The Slow Hours","album_id":"%1$s","album_title":"Record %1$s","track_number":1,"file_format":"flac","duration_seconds":203}]}
                        """.formatted(album);
                }
                if (document != null) return new Reply(200, document.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (albumTransfers && (request.url().encodedPath().startsWith("/dn/api/v3/downloads/")
                    || request.url().encodedPath().equals("/dn/openapi.json")))
                return new Reply(200, albumTransfer(request).getBytes(StandardCharsets.UTF_8), "application/json");
            if (highResolutionAlbum && request.url().encodedPath().equals("/dn/api/v3/library/tracks")
                    && "record01".equals(request.url().queryParameter("album_id"))) {
                String page = """
                    {"items":[{"id":"1","title":"Opening","artist_name":"Band","album_id":"record01",
                      "album_title":"Pinned album","format":"flac","bit_depth":24},
                      {"id":"2","title":"Finale","artist_name":"Band","album_id":"record01",
                      "album_title":"Pinned album","format":"alac","sample_rate":96000}]}
                    """;
                return new Reply(200, page.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (albumAdmin && request.url().encodedPath().equals("/dn/api/v3/library/tracks")
                    && "true".equals(request.url().queryParameter("include_server_plays"))) {
                if (!"server_plays".equals(request.url().queryParameter("sort"))) throw new AssertionError("Expected track ranking");
                String totals = "desc".equals(request.url().queryParameter("order")) ? "{\"1\":1}" : "{}";
                String page = """
                    {"items":[{"id":"1","title":"Ranked track","artist_name":"Band","album_id":"record01",
                    "album_title":"Ranked record"}],"server_plays":%s}
                    """.formatted(totals);
                return new Reply(200, page.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (ruleGroups && request.url().encodedPath().equals("/dn/api/v3/library/genres")) {
                genreRequests.incrementAndGet();
                String genres = """
                    {"items":[{"name":"Café","track_count":12,"album_count":1},{"name":"Soul","track_count":1,"album_count":0}]}
                    """;
                return new Reply(200, genres.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (ruleGroups && request.url().encodedPath().equals("/dn/api/v3/library/tracks")
                    && request.url().queryParameter("rule_group") != null) {
                if (rulesUnavailable) return new Reply(503, new byte[0], "application/json");
                String group = request.url().queryParameter("rule_group");
                if (group.contains("\"rules\":[]")) return new Reply(400,
                    "{\"error\":{\"message\":\"rule_group must include at least 1 rule\"}}".getBytes(StandardCharsets.UTF_8), "application/json");
                if (historyPage != null && group.contains("in_last")) {
                    String after = request.url().queryParameter("after");
                    historyCursors.add(after == null ? "first" : after);
                    if (after != null) return new Reply(400,
                        "{\"error\":{\"message\":\"cursor has expired; start from the first page\"}}".getBytes(StandardCharsets.UTF_8), "application/json");
                    if (historyPage.isEmpty()) return new Reply(503, new byte[0], "application/json");
                    return new Reply(200, historyPage.getBytes(StandardCharsets.UTF_8), "application/json");
                }
                return new Reply(200, "{\"items\":[]}".getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (quickPanels && request.url().encodedPath().equals("/dn/api/v3/discover/later/22222222-2222-4222-8222-222222222222")) {
                if (request.method().equals("PUT")) {
                    try {
                        var buffer = new okio.Buffer();
                        request.body().writeTo(buffer);
                        var album = new org.json.JSONObject(buffer.readUtf8());
                        if (!album.getString("title").equals("Night & Day") || !album.getString("artist_name").equals("First + Last"))
                            throw new AssertionError("Wrong album");
                    } catch (Exception e) { throw new AssertionError(e); }
                }
                laterEdits.add(request.method());
                return new Reply(204, new byte[0], "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/auth/sessions")) sessionReads.incrementAndGet();
            if (request.url().encodedPath().equals("/dn/api/v3/requests/tracks") && request.method().equals("POST")) {
                try {
                    var buffer = new okio.Buffer();
                    request.body().writeTo(buffer);
                    songRequests.add(new org.json.JSONObject(buffer.readUtf8()));
                } catch (Exception ex) { throw new AssertionError(ex); }
                return new Reply(202, "{\"status\":\"queued\"}".getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/auth/app-connect/device/decision")) {
                try {
                    var buffer = new okio.Buffer();
                    request.body().writeTo(buffer);
                    deviceDecisions.add(buffer.readUtf8());
                } catch (Exception ex) { throw new AssertionError(ex); }
                return new Reply(204, new byte[0], "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/auth/app-connect/device/request")) {
                var response = """
                    {"user_code":"ABC-234","client_name":"OtoHari TV","device_name":"Lounge","request_id":"bound",
                    "replaces_existing":true,"at_limit":false}
                    """;
                return new Reply(restrictedApproval ? 403 : 200, response.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (allowAppends && request.url().encodedPath().equals("/dn/api/v3/playlists")) {
                var options = """
                    {"playlists":[{"id":"reorder","name":"Saved","is_redacted":false,"can_edit":true,"kind":"own"},
                    {"id":"generated","name":"Auto mix","is_redacted":false,"can_edit":true,"kind":"own","source_ref":"personal-mix:1"}]}
                    """;
                return new Reply(200, options.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (allowAppends && request.url().encodedPath().equals("/dn/api/v3/playlists/reorder/tracks"))
                return editPlaylist(request);
            if (spotifyListing != null && request.url().encodedPath().startsWith("/dn/api/v3/acquire/spotify/")) {
                if (request.method().equals("GET") && request.url().encodedPath().endsWith("/playlists")) {
                    spotifyReads++;
                    return new Reply(200, spotifyListing.getBytes(StandardCharsets.UTF_8), "application/json");
                }
                if (!request.method().equals("POST") || spotifyPost != null)
                    throw new AssertionError("Unexpected Spotify mutation");
                spotifyPost = request.url().encodedPath();
                return new Reply(200, "{\"playlist_id\":\"existing\"}".getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (playlistFixture && (request.url().encodedPath().equals("/dn/api/v3/playlist-folders") ||
                    request.url().encodedPath().matches("/dn/api/v3/playlists/(reorder|new)/folder"))) {
                if (noFolders) return new Reply(404, new byte[0], "application/json");
                try {
                    if (request.method().equals("GET")) folderReads++;
                    else {
                        var buffer = new okio.Buffer();
                        request.body().writeTo(buffer);
                        var body = new org.json.JSONObject(buffer.readUtf8());
                        if (request.method().equals("POST") && request.url().encodedPath().endsWith("/playlist-folders")) {
                            if (!body.getString("name").equals("Late night") || createdFolder)
                                throw new AssertionError("Unexpected folder creation");
                            createdFolder = true;
                        } else if (request.method().equals("PUT") && request.url().encodedPath().endsWith("/folder")) {
                            if (++folderWrites == 2 && failSecondMove) return new Reply(409, new byte[0], "application/json");
                            var target = body.get("folder_id").equals(org.json.JSONObject.NULL) ? null : body.getString("folder_id");
                            if (request.url().encodedPath().endsWith("/reorder/folder")) {
                                firstFolder = target;
                                folderUnfiled = target == null;
                            } else secondFolder = target;
                        } else throw new AssertionError("Unexpected folder mutation");
                    }
                    var entries = new org.json.JSONArray();
                    if (firstFolder != null)
                        entries.put(new org.json.JSONObject().put("folder_id", firstFolder).put("playlist_id", "reorder"));
                    if (secondFolder != null)
                        entries.put(new org.json.JSONObject().put("folder_id", secondFolder).put("playlist_id", "new"));
                    var snapshot = """
                        {"folders":[{"id":"parent","name":%s},{"id":"child","name":"Favourites","parent_id":"parent"}%s],
                         "placements":%s}
                        """.formatted(org.json.JSONObject.quote(parentFolderName),
                            createdFolder ? ",{\"id\":\"created\",\"name\":\"Late night\"}" : "", entries);
                    return new Reply(200, snapshot.getBytes(StandardCharsets.UTF_8), "application/json");
                } catch (Exception e) { throw new AssertionError(e); }
            }
            if (playlistFixture && (request.url().encodedPath().equals("/dn/api/v3/playlists") ||
                    request.url().encodedPath().equals("/dn/api/v3/playlists/import") ||
                    request.url().encodedPath().startsWith("/dn/api/v3/smart-playlists")))
                return playlistFixture(request);
            if (lyricSheet != null && request.url().encodedPath().equals("/dn/api/v3/library/tracks/1/lyrics")) {
                lyricReads.add(String.valueOf(request.header("Cache-Control")));
                return new Reply(lyricStatus, lyricSheet.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/playlists/reorder") ||
                request.url().encodedPath().startsWith("/dn/api/v3/playlists/reorder/tracks/")) return editPlaylist(request);
            if (librarySample != null && (request.url().encodedPath().equals("/dn/api/v3/stream/local/second") ||
                    request.url().encodedPath().equals("/dn/api/v3/stream/local/2"))) {
                if (!"bytes=0-2097151".equals(request.header("Range")) || request.header("Authorization") == null ||
                        request.url().query() != null || limit != 2097152L) throw new AssertionError("Expected bounded library preview");
                sampleRequests.incrementAndGet();
                return new Reply(ignoreSampleRange ? 200 : 206, librarySample, "audio/wav");
            }
            if (offerSample && (request.url().toString().equals("https://fixture.mzstatic.com/preview.wav") ||
                    (multipleSamples && request.url().toString().equals("https://fixture.mzstatic.com/second.wav")) ||
                    (fullSamples && request.url().toString().equals("https://fixture.mzstatic.com/8.wav")))) {
                if (request.header("Authorization") != null) throw new AssertionError("Library token on preview");
                sampleRequests.incrementAndGet();
                return sample.await(continuation);
            }
            if (request.url().encodedPath().equals("/dn/api/v3/discover/radio/plan")) {
                try {
                    var buffer = new okio.Buffer();
                    request.body().writeTo(buffer);
                    radioBodies.add(new org.json.JSONObject(buffer.readUtf8()));
                } catch (Exception e) { throw new AssertionError(e); }
                plans.incrementAndGet();
                String response = radioReply;
                if (response != null) return new Reply(200, response.getBytes(StandardCharsets.UTF_8), "application/json");
                return plan.await(continuation);
            }
            if (request.url().encodedPath().equals("/dn/api/v3/library/tracks") &&
                    "page-two".equals(request.url().queryParameter("after"))) {
                pageReads.add(request.url().query());
                if (pageReads.size() == 1) return new Reply(503, new byte[0], "application/json");
                return refill.await(continuation);
            }
            if (heldProfile != null && request.url().encodedPath().equals("/dn/api/v3/me")) {
                waitingForProfile = true;
                return heldProfile.await(continuation);
            }
            if (holdDiscover && request.url().encodedPath().equals("/dn/api/v3/discover"))
                return heldDiscover.await(continuation);
            if (request.url().encodedPath().equals("/dn/api/v3/discover/refresh")) {
                if (!request.method().equals("POST")) throw new AssertionError("Expected a rebuild request");
                rebuilds.incrementAndGet();
                return new Reply(202, "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/search") &&
                "library".equals(request.url().queryParameter("scope"))) {
                String term = request.url().queryParameter("q");
                if ("5".equals(request.url().queryParameter("limit_tracks"))) {
                    hints.add(term);
                    if ("Old".equals(term)) return delayedHint.await(continuation);
                } else searches.add(term);
                return new Reply(200, searchRows("River road").getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.url().encodedPath().endsWith("/similar")) {
                similarReads.add(request.url().encodedPath());
                if (soundPreview != null) return new Reply(200, soundPreview.getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/library/tracks") &&
                "12".equals(request.url().queryParameter("limit")) && request.url().queryParameter("q") != null) {
                String term = request.url().queryParameter("q");
                soundSearches.add(term);
                if ("Late seed".equals(term)) return delayedSeed.await(continuation);
                if ("Retry seed".equals(term) && java.util.Collections.frequency(soundSearches, term) == 1)
                    return new Reply(503, new byte[0], "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/library/scan/runs")) {
                if (!serverAdmin || !request.method().equals("POST")) throw new AssertionError("Expected admin scan");
                scanWrites++;
                return new Reply(202, "{\"disposition\":\"started\"}".getBytes(StandardCharsets.UTF_8), "application/json");
            }
            if (request.url().encodedPath().equals("/dn/api/v3/discover/album-preview")) {
                if (!"8".equals(request.url().queryParameter("count"))) throw new AssertionError("Expected eight samples");
                String mode = request.url().queryParameter("mode");
                sampleModes.add(mode == null ? "first" : mode);
                // DN 3.5 audition offers up to three highlights. Exercise the older server fallback
                // for long lists, where the first eight tracks with clips can be returned.
                if (fullSamples && mode != null) return new Reply(422, new byte[0], "application/json");
            }
            String body = switch (request.url().encodedPath()) {
                case "/dn/api/v3/admin/queue-stats" ->
                    "{\"queues\":[{\"kind\":\"Audio\",\"queued\":7,\"running\":1,\"failed\":0}],\"jobs\":[{\"name\":\"Metadata\",\"state\":\"healthy\"}]}";
                case "/dn/api/v3/admin/provider-stats" ->
                    "{\"calls\":[{\"source\":\"Catalog\",\"priority\":\"image_fetch\",\"outcome\":\"success\",\"calls\":20,\"calls_last_minute\":7}],\"limiters\":[{\"source\":\"MusicBrainz\",\"remaining\":2,\"burst\":4,\"per_second\":0.5}]}";
                case "/dn/api/v3/settings/library" -> "{\"enabled\":true,\"policy_revision\":\"revision1\"}";
                case "/dn/api/v3/library/scan/runs/current" -> scanWrites == 0 ? "{\"active\":null,\"queued\":null}" :
                    "{\"active\":{\"kind\":\"incremental\",\"state\":\"indexing\",\"queued_at\":1745000000},\"queued\":null}";
                case "/dn/api/v3/library/scan/runs/history" ->
                    "{\"items\":[{\"kind\":\"incremental\",\"state\":\"completed\",\"queued_at\":1744000000}]}";
                case "/dn/api/v3/settings/preferences", "/dn/api/v3/settings/edition-preferences" -> {
                    if (!serverAdmin) throw new AssertionError("No server preference access");
                    boolean editions = request.url().encodedPath().endsWith("edition-preferences");
                    if (request.method().equals("PUT")) {
                        var bytes = new okio.Buffer();
                        try { request.body().writeTo(bytes); } catch (Exception ex) { throw new AssertionError(ex); }
                        if (editions) editionDefaults = bytes.readUtf8(); else releaseTypes = bytes.readUtf8();
                        preferenceWrites++;
                    }
                    yield editions ? editionDefaults : releaseTypes;
                }
                case "/dn/api/v3/requests/active" -> {
                    if (!quickPanels) yield null;
                    if (!request.method().equals("GET") || !"true".equals(request.url().queryParameter("mine_only")))
                        throw new AssertionError("Expected personal requests only");
                    yield """
                        {"items":[{"album_title":"Waiting for morning","status":"pending","artist_name":"Band"}]}
                        """;
                }
                case "/dn/api/v3/me/year-in-review" -> quickPanels ?
                    """
                        {"years":[{"year":2025,"plays":42,"state":"complete"}]}
                        """ : null;
                case "/dn/api/v3/discover/prefs" -> {
                    if (!quickPanels) yield null;
                    if (!request.method().equals("GET")) throw new AssertionError("Unexpected preferences write");
                    yield """
                        {"set_day":"wednesday","depth":"next_door","app_playlists":true}
                        """;
                }
                case "/dn/api/v3/me/play-queue" -> {
                    if (request.method().equals("GET")) yield sharedQueue;
                    if (!request.method().equals("PUT")) throw new AssertionError("Unexpected queue mutation");
                    try {
                        var buffer = new okio.Buffer();
                        request.body().writeTo(buffer);
                        var update = new org.json.JSONObject(buffer.readUtf8());
                        if (!update.getJSONArray("track_ids").getString(0).equals("2")) throw new AssertionError();
                        var stamp = 7 + queueWrites.incrementAndGet();
                        sharedQueue = new org.json.JSONObject(sharedQueue).put("position_ms", update.getLong("position_ms"))
                            .put("changed_at", stamp).put("changed_by", "Phone").toString();
                        yield new org.json.JSONObject().put("changed_at", stamp).toString();
                    } catch (Exception ex) { throw new AssertionError(ex); }
                }
                case "/dn/api/v3/jam/people/12", "/dn/api/v3/jam/songs/place", "/dn/api/v3/jam/songs" -> {
                    try {
                        var doc = new org.json.JSONObject(jam);
                        var live = doc.getJSONObject("jam");
                        var path = request.url().encodedPath();
                        if (path.endsWith("people/12")) {
                            if (!"POST".equals(request.method()) || !live.getJSONArray("people").getJSONObject(0).getBoolean("host"))
                                throw new AssertionError("Unapproved admission");
                            live.getJSONArray("people").getJSONObject(1).put("state", "joined");
                        } else {
                            var buffer = new okio.Buffer();
                            request.body().writeTo(buffer);
                            var change = new org.json.JSONObject(buffer.readUtf8());
                            var ids = change.getJSONArray("song_ids").toString();
                            if (ids.equals("[8,9]")) {
                                if (!live.getJSONArray("people").getJSONObject(0).getBoolean("host")) throw new AssertionError();
                                if (path.endsWith("place")) {
                                    if (!"POST".equals(request.method()) || change.has("after")) throw new AssertionError();
                                    live.put("queue", new org.json.JSONArray("[7,8,9]"));
                                    live.put("waiting", new org.json.JSONArray());
                                } else {
                                    if (!"DELETE".equals(request.method())) throw new AssertionError();
                                    live.put("queue", new org.json.JSONArray("[7]"));
                                    live.getJSONArray("songs").remove(2);
                                    live.getJSONArray("songs").remove(1);
                                }
                            } else if (!ids.equals("[9]")) throw new AssertionError("Wrong occurrence");
                            else if (path.endsWith("place")) {
                                if (!"POST".equals(request.method()) || change.getInt("after") != 7) throw new AssertionError();
                                live.put("queue", new org.json.JSONArray("[7,9,8]"));
                            } else {
                                if (!"DELETE".equals(request.method())) throw new AssertionError();
                                live.put("queue", new org.json.JSONArray("[7,8]"));
                                live.getJSONArray("songs").remove(2);
                            }
                        }
                        live.put("revision", live.getInt("revision") + 1);
                        jam = doc.toString();
                        yield "{}";
                    } catch (Exception ex) { throw new AssertionError(ex); }
                }
                case "/dn/api/v3/jam/guests" -> {
                    guestCalls.add(request.method());
                    if (request.method().equals("DELETE")) {
                        door = "{\"link\":null}";
                        yield "{\"id\":\"r\"}";
                    }
                    if (request.method().equals("POST")) {
                        door = """
                            {"link":{"path":"/share/jam/r?sig=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","guests_wait":false,"code":"003456"}}
                            """;
                    }
                    yield door;
                }
                case "/dn/api/v3/jam/playing/ask" -> {
                    if (!request.method().equals("POST")) throw new AssertionError();
                    try {
                        var buffer = new okio.Buffer();
                        request.body().writeTo(buffer);
                        var ask = new org.json.JSONObject(buffer.readUtf8());
                        var doc = new org.json.JSONObject(jam);
                        var live = doc.getJSONObject("jam");
                        var line = live.getJSONObject("playing");
                        if (!live.getBoolean("members_steer") || !line.getBoolean("is_playing") ||
                            line.has("asked") || ask.getLong("song_id") != line.getLong("song_id")) throw new AssertionError();
                        line.put("asked", ask.put("at_ms", live.getLong("now_ms")));
                        live.put("revision", live.getLong("revision") + 1);
                        jam = doc.toString();
                        yield live.toString();
                    } catch (Exception ex) { throw new AssertionError(ex); }
                }
                case "/dn/api/v3/jam/playing" -> {
                    if (!request.method().equals("PUT")) throw new AssertionError();
                    try {
                        var buffer = new okio.Buffer();
                        request.body().writeTo(buffer);
                        var word = new org.json.JSONObject(buffer.readUtf8());
                        var doc = new org.json.JSONObject(jam);
                        var live = doc.getJSONObject("jam");
                        if (!live.getJSONArray("people").getJSONObject(0).getBoolean("host")) throw new AssertionError();
                        if (!word.getBoolean("take") && !word.getString("player").equals(live.getJSONObject("playing").getString("player")))
                            throw new AssertionError("Lost ownership");
                        hostWrites.add(word);
                        live.put("revision", live.getInt("revision") + 1);
                        live.put("playing", word.put("at_ms", live.getLong("now_ms")));
                        jam = doc.toString();
                        yield "{}";
                    } catch (Exception ex) { throw new AssertionError(ex); }
                }
                case "/dn/api/v3/jam" -> {
                    if (request.method().equals("POST") && startedJam != null) {
                        try {
                            var buffer = new okio.Buffer();
                            request.body().writeTo(buffer);
                            jamStarts.add(new org.json.JSONObject(buffer.readUtf8()));
                            jam = startedJam;
                            startedJam = null;
                            yield jam;
                        } catch (Exception ex) { throw new AssertionError(ex); }
                    }
                    if (!request.method().equals("GET")) throw new AssertionError("Listening must never drive the host");
                    yield jam;
                }
                case "/dn/api/v3/me/section-prefs" -> registry;
                case "/dn/api/v3/me/layouts/home" -> {
                    if (!request.method().equals("GET")) throw new AssertionError("History must never edit DN Home");
                    yield homeWidgetLayout;
                }
                case "/dn/api/v3/auth/sessions" -> includeTV ? """
                    {"sessions":[
                    {"id":"my-phone","kind":"companion","label":"OtoHari phone","created_at":1700000000,"last_seen_at":1800000000,"expires_at":1900000000,"current":true},
                    {"id":"my-tv","kind":"companion","label":"Living room TV","created_at":1700000000,"last_seen_at":1800000000,"expires_at":1900000000,"current":false}]}
                    """ : """
                    {"sessions":[{"id":"this","kind":"standard","label":"Phone","created_at":1,
                    "last_seen_at":1,"expires_at":2000000000,"current":true}]}
                    """;
                case "/dn/api/v3/auth/providers" -> signInProviders != null ? signInProviders : legacy ? "{}" :
                    phoneOnly && "otohari-tv".equals(request.url().queryParameter("client_id"))
                        ? "{\"device_authorization\":false}" : "{\"device_authorization\":true}";
                case "/dn/api/v3/auth/app-connect/device" -> """
                    {"user_code":"ABC-234","device_code":"fixture","expires_in":60,"interval":2,
                     "verification_uri":"https://music.example/dn/connect/device",
                     "verification_uri_complete":"https://music.example/dn/connect/device#code=ABC-234"}
                    """;
                case "/dn/api/v3/auth/app-connect/token" -> {
                    exchanges.incrementAndGet();
                    yield "{\"credential_kind\":\"device_session\",\"token_type\":\"Bearer\",\"access_token\":\"fixture\"}";
                }
                case "/dn/api/v3/download/access" -> {
                    downloadChecks.incrementAndGet();
                    yield "{\"allowed\":" + allowDownloads + "}";
                }
                case "/dn/api/v3/search/tracks" -> {
                    String offset = request.url().queryParameter("offset");
                    catalogOffsets.add(offset);
                    if (!"River".equals(request.url().queryParameter("q")) || !"24".equals(request.url().queryParameter("limit")))
                        throw new AssertionError("Unexpected catalog page");
                    if ("0".equals(offset)) {
                        var results = new org.json.JSONArray();
                        try {
                            var hit = new org.json.JSONObject(searchRows("River road")).getJSONArray("tracks").getJSONObject(0);
                            for (int index = 0; index < 24; index++) results.put(hit);
                        } catch (Exception e) { throw new AssertionError(e); }
                        yield """
                            {"bucket":"tracks","offset":0,"limit":24,"status":"error","results":%s}
                            """.formatted(results);
                    }
                    if (!"24".equals(offset)) throw new AssertionError("Unexpected catalog offset");
                    if (catalogOffsets.size() == 2) yield "{}";
                    yield """
                        {"bucket":"tracks","offset":24,"limit":24,"status":"ok","results":[
                          {"kind":"track","in_library":false,"title":"Preview track","artist":"River"},
                          {"kind":"track","in_library":true,"id":"2","title":"Second page","artist":"River",
                           "track":{"album_id":"record01","album_title":"Album","duration_seconds":12}}]}
                        """;
                }
                case "/dn/api/v3/search" -> {
                    searches.add(request.url().queryParameter("q"));
                    if ("artists,albums,tracks".equals(request.url().queryParameter("buckets"))) {
                        if (!"all".equals(request.url().queryParameter("scope"))) throw new AssertionError("Wrong search scope");
                        yield """
                            {"artists":[],"albums":[],"tracks":[{"kind":"track","title":"New song","artist":"River","in_library":false}]}
                            """;
                    }
                    yield """
                        {"link":"read","tracks":[{"kind":"track","in_library":true,"id":"track01","title":"Here","artist":"Band","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":true,"id":"other","title":"Here","artist":"Band","remote_track":{},"track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":false,"requested":false,"title":"Missing","artist":"Band","musicbrainz_id":"12345678-1234-4234-8234-123456789012","remote_track":{"album_title":"Disc","duration_seconds":129}}]}
                        """;
                }
                case "/dn/api/v3/albums/track-popularity" -> """
                    {"recordings":{"11111111-1111-4111-8111-111111111111":{"listeners":21,"listens":306}}}
                    """;
                case "/dn/api/v3/ratings/lookup" -> sampleCovers.isEmpty() ? null : "{\"tracks\":{\"1\":" + sampleRating + "}}";
                case "/dn/api/v3/ratings/track/1" -> {
                    if (sampleCovers.isEmpty() || !request.method().equals("PUT")) throw new AssertionError("Unexpected rating");
                    try {
                        okio.Buffer buffer = new okio.Buffer();
                        request.body().writeTo(buffer);
                        sampleRating = new org.json.JSONObject(buffer.readUtf8()).getInt("rating");
                    } catch (Exception e) { throw new AssertionError(e); }
                    yield "{\"kind\":\"track\",\"item_id\":\"1\",\"rating\":" + sampleRating + "}";
                }
                case "/dn/api/v3/playback/conversion" -> conversion != null ? conversion : quickPanels ? "{\"conversion\":\"off\"}" : null;
                case "/dn/api/v3/library/stats" -> libraryStats;
                case "/dn/api/v3/library/artists" -> quickPanels ?
                    "{\"items\":[{\"id\":\"artist01\",\"name\":\"The Slow Hours\",\"album_count\":1,\"track_count\":3}]}" : null;
                case "/dn/api/v3/library/artists/artist01" -> quickPanels ?
                    "{\"id\":\"artist01\",\"name\":\"The Slow Hours\",\"genres\":[\"Rock\"]}" : null;
                case "/dn/api/v3/library/artists/artist01/albums" -> quickPanels ?
                    "{\"items\":[{\"id\":\"record01\",\"title\":\"Signals\",\"artist_name\":\"The Slow Hours\"}]}" : null;
                case "/dn/api/v3/library/albums" -> {
                    if (!albumAdmin) yield null;
                    boolean totals = "true".equals(request.url().queryParameter("include_server_plays"));
                    String count = "asc".equals(request.url().queryParameter("order")) ? "{}" : "{\"record01\":42}";
                    yield """
                        {"items":[{"id":"record01","title":"Ranked record","artist_name":"Band"}],"server_plays":%s}
                        """.formatted(totals ? count : "null");
                }
                case "/dn/api/v3/library/albums/record01/copies" -> albumAdmin ? "{\"items\":[]}" : null;
                case "/dn/api/v3/covers/refresh" -> {
                    if (!albumAdmin || !request.method().equals("POST")) throw new AssertionError("Unexpected cover change");
                    coverRefreshes.incrementAndGet();
                    yield """
                        {"outcome":"missing","has_local_art":false,"prefer_local_cover_art":false,"cover_hash":null}
                        """;
                }
                case "/dn/api/v3/library/albums/record01" -> albumTransfers || albumAdmin
                    ? "{\"id\":\"record01\",\"release_group_mbid\":\"" + GROUP + "\"}" : null;
                case "/dn/api/v3/version" -> importStage == null ? "{\"version\":\"3.5.0-test\"}" : "{\"version\":\"3.4.0\"}";
                case "/dn/api/v3/home/integration-status" -> importStage == null ? null : "{\"listenbrainz\":true}";
                case "/dn/api/v3/me/listening-history" -> {
                    if (!request.method().equals("GET")) throw new AssertionError("Unexpected change to listening history");
                    historyReads.incrementAndGet();
                    yield importStage == null ? null : "{\"state\":" + importStage + ",\"plays\":12,\"imported_listens\":0}";
                }
                case "/dn/api/v3/me/listening-history/import" -> throw new AssertionError("Unexpected import");
                case "/dn/api/v3/me/connect-apps" -> {
                    if (connectedPlaylists == null) yield null;
                    if (request.method().equals("PUT")) {
                        try {
                            var buffer = new okio.Buffer();
                            request.body().writeTo(buffer);
                            connectedPlaylists = buffer.readUtf8();
                        } catch (Exception ex) { throw new AssertionError(ex); }
                    }
                    yield connectedPlaylists;
                }
                case "/dn/api/v3/me/appearance", "/dn/api/v3/me/scrobble-preferences" -> {
                    boolean appearance = request.url().encodedPath().endsWith("/appearance");
                    if (appearance ? flameSetting == null : discoverySource == null && !discoveryViaListenBrainzOnly) yield null;
                    try {
                        if (request.method().equals("PUT")) {
                            var buffer = new okio.Buffer();
                            request.body().writeTo(buffer);
                            var fields = new org.json.JSONObject(buffer.readUtf8());
                            if (fields.length() != 1) throw new AssertionError("Unexpected preference fields");
                            if (appearance) flameSetting = fields.getString("track_popularity_flames");
                            else if (discoveryViaListenBrainzOnly) lastFmEnabled = fields.getBoolean("scrobble_to_lastfm");
                            else discoverySource = fields.getString("primary_music_source");
                        }
                        if (!appearance && discoveryViaListenBrainzOnly) {
                            yield new org.json.JSONObject().put("scrobble_to_lastfm", lastFmEnabled)
                                .put("scrobble_to_listenbrainz", true).put("navidrome_handles_external_scrobbles", true)
                                .put("now_playing_visibility", "full").put("auto_request_personal_mix", false)
                                .put("auto_request_state", "none").put("year_review_include_listens", true).toString();
                        }
                        yield appearance ? new org.json.JSONObject().put("track_popularity_flames", flameSetting).toString()
                            : new org.json.JSONObject().put("primary_music_source", discoverySource)
                                .put("now_playing_visibility", "full").put("scrobble_to_lastfm", false)
                                .put("scrobble_to_listenbrainz", true).put("auto_request_personal_mix", false).toString();
                    } catch (Exception ex) { throw new AssertionError(ex); }
                }
                case "/dn/api/v3/requests/personal-mix/refresh" -> {
                    if (!request.method().equals("POST")) throw new AssertionError("Expected refresh");
                    personalRefreshes++;
                    yield "{\"status\":\"started\"}";
                }
                case "/dn/api/v3/playlists/reorder/members" -> """
                    {"members":[{"user_id":"m","display_name":"Min","can_edit":false}]}
                    """;
                case "/dn/api/v3/users/directory" -> """
                    {"users":[{"id":"m","display_name":"Min"},{"id":"r","display_name":"River"}]}
                    """;
                case "/dn/api/v3/me/connections" -> """
                    {"connections":[{"service":"ListenBrainz","username":"Listener","enabled":true}]}
                    """;
                case "/dn/api/v3/me" -> {
                    if (albumAdmin || serverAdmin) yield "{\"id\":\"listener\",\"role\":\"admin\"}";
                    if (albumTransfers) yield "{\"id\":\"listener\",\"role\":\"user\"}";
                    if (profileName == null) yield "{\"id\":" + org.json.JSONObject.quote(listener) + "}";
                    try {
                        if (request.method().equals("PATCH")) {
                            var buffer = new okio.Buffer();
                            request.body().writeTo(buffer);
                            var fields = new org.json.JSONObject(buffer.readUtf8());
                            if (fields.length() != 1) throw new AssertionError("Unexpected profile fields");
                            profileName = fields.getString("display_name");
                            profileWrites.incrementAndGet();
                        }
                        yield new org.json.JSONObject().put("id", listener).put("display_name", profileName)
                            .put("email", "private@dn.test").put("username", "private-login")
                            .put("avatar_url", org.json.JSONObject.NULL).toString();
                    } catch (Exception ex) { throw new AssertionError(ex); }
                }
                case "/dn/api/v3/home" -> {
                    homeReads.incrementAndGet();
                    yield homeDocument;
                }
                case "/dn/api/v3/discover/taste" -> """
                    {"updating":false,"groups":[{"anchor_name":"Road songs","share":0.72,"artists":[
                    {"artist_mbid":"11111111-1111-4111-8111-111111111111","name":"Band","plays":1,"imported_listens":4}]}]}
                    """;
                case "/dn/api/v3/discover/stated-artists" -> """
                    {"limit":10,"items":[{"artist_name":"Band","artist_mbid":"11111111-1111-4111-8111-111111111111","stated_at":1}]}
                    """;
                case "/dn/api/v3/artists/11111111-1111-4111-8111-111111111111/top-songs" -> """
                    {"songs":[{"title":"Sample only"},{"title":"Local hit",
                    "release_group_mbid":"22222222-2222-4222-8222-222222222222","track_number":1}]}
                    """;
                case "/dn/api/v3/library/resolve-tracks" -> """
                    {"items":[{"source":"local","release_group_mbid":"22222222-2222-4222-8222-222222222222",
                    "track_number":1,"track_source_id":"2","duration":12}]}
                    """;
                case "/dn/api/v3/library/tracks/fresh-seed/similar" -> """
                    {"tracks":[{"track_id":"fresh-match","title":"New match","artist_name":"Band"}]}
                    """;
                case "/dn/api/v3/sound/status" -> soundTools ? """
                    {"enabled":true,"albums_mapped":1,"analysed_count":12}
                    """ : null;
                case "/dn/api/v3/sound/journey" -> """
                    {"steps":[{"track_id":"seed","title":"First","album_id":"a","place":"yours","playable":true},
                              {"track_id":"mid","title":"Bridge song","album_id":"b","place":"yours","playable":true,"smoothness_pct":93},
                              {"track_id":"fresh-seed","title":"River road","album_id":"c","place":"yours","playable":true,"smoothness_pct":76}],
                     "weakest_hop_index":2}
                    """;
                case "/dn/api/v3/sound/clock" -> """
                    {"hourly_plays":[0,0,0,0,0,0,1,1,2,3,4,0,0,0,0,0,0,0,0,0,0,0,0,0],"current_slot":"morning",
                     "mixes":[{"slot":"morning","name":"Early light","tracks":[{"track_id":"x","album_id":"a",
                     "title":"Morning song","artist_name":"River","playable":true,"place":"yours"}]}]}
                    """;
                case "/dn/api/v3/sound/map" -> """
                    {"xs":[0],"ys":[0],"album_ids":["a"],"primary_tags":[0],"regions":[]}
                    """;
                case "/dn/api/v3/sound/map/inspect" -> """
                    {"albums":[{"title":"Region album","album_id":"a","place":"yours","playable":true}]}
                    """;
                case "/dn/api/v3/sound/map/tracks" -> """
                    {"tracks":[{"track_id":"x","album_id":"a","title":"Map song","artist_name":"Band","playable":true,"place":"yours"}]}
                    """;
                case "/dn/api/v3/library/tracks/seed/similar" -> """
                    {"tracks":[{"track_id":"match","title":"Sunrise","artist_name":"Band","closeness":"very_close"},
                    {"track_id":"other","title":"Sunset","artist_name":"Band","closeness":"close"}]}
                    """;
                case "/dn/api/v3/library/tracks" -> quickPanels && "artist01".equals(request.url().queryParameter("artist_id"))
                        ? favorites : filteredSongs != null && "Rivers".equals(request.url().queryParameter("q"))
                        ? filteredSongs : favorites != null && "true".equals(request.url().queryParameter("favorites"))
                        ? favorites : "record01".equals(request.url().queryParameter("album_id")) ? """
                    {"items":[{"id":"1","title":"Birthday song","artist_name":"Band","album_id":"record01",
                    "album_title":"Milestone record","file_format":"wav","duration_seconds":12}], "next":%s, "total":%d}
                    """.formatted(pageAlbum ? org.json.JSONObject.quote("page-two") : "null", pageAlbum ? 2 : 1) : "{\"items\":[]}";
                case "/dn/api/v3/home/genre/Jazz" -> "24".equals(request.url().queryParameter("artist_offset")) ? """
                    {"genre":"Jazz","popular":{"artists":[{"name":"Second artist","in_library":true,"local_id":"b"}]}}
                    """ : """
                    {"genre":"Jazz","library":{"albums":[{"title":"Owned record","local_id":"1","in_library":true}]},
                     "popular":{"artists":[{"name":"First artist","in_library":true,"local_id":"a"}],"has_more_artists":true}}
                    """;
                case "/dn/api/v3/discover/picks/22222222-2222-4222-8222-222222222222/why" -> """
                    {"release_group_mbid":"22222222-2222-4222-8222-222222222222","found_by":"sound"}
                    """;
                case "/dn/api/v3/discover/week" -> quickPanels ? """
                    {"status":"ready","set":{"picks":[{"state":"open","album":{"title":"Night & Day","artist_name":"First + Last",
                    "artist_id":"11111111-1111-4111-8111-111111111111",
                    "musicbrainz_id":"22222222-2222-4222-8222-222222222222","in_library":false}}]}}
                    """ : """
                    {"status":"ready","set":{"picks":[{"album":{"title":"Night & Day","artist_name":"First + Last",
                    "artist_id":"11111111-1111-4111-8111-111111111111",
                    "musicbrainz_id":"22222222-2222-4222-8222-222222222222","in_library":false}}]}}
                    """;
                case "/dn/api/v3/discover/picks/events" -> {
                    var buffer = new okio.Buffer();
                    try {
                        request.body().writeTo(buffer);
                        var payload = new org.json.JSONObject(buffer.readUtf8());
                        if (!weeklyGroups.contains(payload.getString("release_group_mbid")))
                            throw new AssertionError("Wrong weekly album");
                        picks.add(payload.getString("event"));
                    } catch (Exception e) { throw new AssertionError(e); }
                    yield "{}";
                }
                case "/dn/api/v3/discover/album-preview" -> {
                    previews.add(request.url().queryParameter("artist") + "/" + request.url().queryParameter("album"));
                    if (fullSamples) {
                        var samples = new java.util.StringJoiner(",", "{\"tracks\":[", "]}");
                        for (int n = 1; n <= 8; n++) samples.add("{\"title\":\"Sample " + n +
                                "\",\"preview_url\":\"https://fixture.mzstatic.com/" + (n == 1 ? "preview" : n) + ".wav\"}");
                        yield samples.toString();
                    }
                    if (multipleSamples) yield """
                        {"tracks":[{"title":"Sample track","position":1,"role":"opener","preview_url":"https://fixture.mzstatic.com/preview.wav"},
                            {"title":"Second track","position":7,"role":"best_known","artist_name":"Guest","preview_url":"https://fixture.mzstatic.com/second.wav"}]}
                        """;
                    yield """
                        {"tracks":[{"title":"Sample track","preview_url":"https://fixture.mzstatic.com/preview.wav"}]}
                        """;
                }
                case "/dn/api/v3/discover/track-preview" -> {
                    previews.add(request.url().queryParameter("artist") + "/" + request.url().queryParameter("track"));
                    if (offerSample) yield """
                        {"preview_url":"https://fixture.mzstatic.com/preview.wav"}
                        """;
                    yield "{}";
                }
                case "/dn/api/v3/discover" -> discoverDocument != null ? discoverDocument : mix == null ? "{\"sections\":[]}" : """
                    {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
                     {"id":"daily-1","name":"%1$s","tracks":[{"local_track_id":"1","title":"%1$s song",
                     "artist_name":"Band","file_format":"wav","duration_seconds":12}%2$s%3$s]}]}}]}
                    """.formatted(mix, includeSuggestion ? ",{\"kind\":\"new\",\"recording_mbid\":\"11111111-1111-4111-8111-111111111111\",\"title\":\"New song\",\"artist_name\":\"Another band\",\"album\":{\"title\":\"Rare\",\"musicbrainz_id\":\"22222222-2222-4222-8222-222222222222\"}}" : "",
                        twoTracks ? ",{\"local_track_id\":\"2\",\"title\":\"Next\",\"file_format\":\"wav\",\"duration_seconds\":12}" : "");
                case "/dn/api/v3/playback/start", "/dn/api/v3/playback/progress", "/dn/api/v3/playback/stop" -> {
                    okio.Buffer buffer = new okio.Buffer();
                    try {
                        request.body().writeTo(buffer);
                        var report = new org.json.JSONObject(buffer.readUtf8());
                        String id = report.getString("track_id");
                        if (request.url().encodedPath().endsWith("/progress")) pauses.add(report.getBoolean("is_paused"));
                        boolean recorded = request.url().encodedPath().endsWith("/stop") && !report.getBoolean("ignore_scrobble");
                        if (recorded) counted.add(id);
                        events.add(request.url().pathSegments().get(4) + ":" + id);
                        yield "{\"accepted\":true,\"scrobbled\":" + recorded + "}";
                    } catch (Exception e) { throw new AssertionError(e); }
                }
                default -> null;
            };
            return new Reply(body == null ? 404 : 200,
                (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8), "application/json");
        }, () -> 0L, (delay, continuation) -> approval == null ? Unit.INSTANCE : approval.await(continuation), offlineCalls);
    }
}
