package app.droppedneedle.mobile;

import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.SocketFactory;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class DlnaRendererTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static int status(String url) throws IOException {
        HttpURLConnection req = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
        req.setRequestMethod("HEAD");
        req.setConnectTimeout(1000);
        req.setReadTimeout(1500);
        try { return req.getResponseCode(); } finally { req.disconnect(); }
    }

    @Test public void aRendererCanAcknowledgePlayButReportAnAudioFailure() throws Exception {
        try (SyntheticSpeaker speaker = new SyntheticSpeaker("RINCON_00112233445501400")) {
            DlnaRenderer device = speaker.describe();
            device.load("http://127.0.0.1/fixture.flac", "audio/flac", "Song", "Artist", "Album");
            speaker.failAudioOnPlay = true;
            device.play();
            assertEquals("ERROR_OCCURRED", device.read().state);
            assertEquals(speaker.uri, device.read().uri);
            speaker.positionUnavailable = true;
            assertEquals("ERROR_OCCURRED", device.read().state);
            speaker.transportStatus = "OK";
            assertThrows(IOException.class, device::read);
            speaker.positionUnavailable = false;
            assertEquals("STOPPED", device.read().state);
        }
    }

    @Test public void genericRendererUsesItsOwnVolumeScaleAndPreservesMute() throws Exception {
        try (SyntheticSpeaker speaker = new SyntheticSpeaker()) {
            speaker.volumeRange = "<allowedValueRange><minimum>0</minimum><maximum>40</maximum>"
                    + "<step>2</step></allowedValueRange>";
            speaker.volume = 10;
            speaker.muted = true;
            DlnaRenderer device = speaker.describe();
            assertTrue(device.hasPlaybackVolume());
            assertEquals(new NetworkRenderer.Volume(.25, true), device.readPlaybackVolume());
            device.setPlaybackVolume(61);
            assertEquals(24, speaker.volume);
            assertEquals(new NetworkRenderer.Volume(.60, true), device.readPlaybackVolume());
            device.setPlaybackMuted(false);
            assertEquals(new NetworkRenderer.Volume(.60, false), device.readPlaybackVolume());
            assertEquals(1, speaker.volumeDescriptionReads);
        }
        try (SyntheticSpeaker speaker = new SyntheticSpeaker()) {
            speaker.volumeRange = "<allowedValueRange><minimum>0</minimum><maximum>invalid</maximum></allowedValueRange>";
            DlnaRenderer device = speaker.describe();
            assertThrows(IOException.class, () -> device.setPlaybackVolume(80));
            assertEquals(27, speaker.volume);
            assertEquals("STOPPED", device.read().state);
        }
    }

    @Test public void visibilityPreferencesUseReceiverIdentityAcrossSearches() throws Exception {
        try (SyntheticSpeaker first = new SyntheticSpeaker(); SyntheticSpeaker second = new SyntheticSpeaker();
             SyntheticSpeaker room = new SyntheticSpeaker("RINCON_ROOM123456");
             SyntheticSpeaker movedRoom = new SyntheticSpeaker("RINCON_ROOM123456")) {
            DlnaRenderer original = first.describe();
            assertEquals(original.key, first.describe().key);
            assertEquals(original.name, second.describe().name);
            assertNotEquals(original.key, second.describe().key);
            assertEquals(room.describe().key, movedRoom.describe().key);
            assertNotEquals(room.describe().key, NetworkRenderer.visibilityKey("cast", room.sonosId));
            assertEquals(Arrays.asList(original), DlnaDiscovery.uniqueOutputs(Arrays.asList(
                    original, first.describe(), room.describe(), movedRoom.describe())));
        }
    }

    @Test public void selectedSpeakerReadsOnlyPublishedSongAndControlsTransport() throws Exception {
        byte[] song = "0123456789".getBytes(StandardCharsets.US_ASCII);
        OkHttpClient dn = new OkHttpClient.Builder().addInterceptor(chain -> {
            assertEquals("https://dn.example/api/v3/stream/local/first", chain.request().url().toString());
            assertEquals("Bearer auth-token", chain.request().header("Authorization"));
            boolean range = "bytes=1-3".equals(chain.request().header("Range"));
            Response.Builder result = new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(range ? 206 : 200).message("OK").header("Content-Type", "audio/mpeg")
                    .header("Accept-Ranges", "bytes").header("Content-Length", range ? "3" : "10")
                    .header("Set-Cookie", "synthetic=auth-token");
            if (range) result.header("Content-Range", "bytes 1-3/10");
            return result.body(ResponseBody.create(MediaType.get("audio/mpeg"),
                    range ? Arrays.copyOfRange(song, 1, 4) : new byte[0])).build();
        }).build();
        String last;
        try (SyntheticSpeaker speaker = new SyntheticSpeaker();
             CastRelay relay = new CastRelay(speaker.loopback, speaker.loopback, false)) {
            DlnaRenderer target = speaker.describe();
            assertEquals("Test speaker", target.name);
            CastRelay.Publication first = relay.publish(CastRelay.fromDn(dn, "https://dn.example/api/v3/stream/local/first", "auth-token"));
            String url = relay.url(first);
            target.load(url, first.mime, "A & B <Live>", "Artist", "Album");
            assertEquals(url, speaker.uri);
            assertEquals("A & B <Live>", SyntheticSpeaker.element(speaker.metadata, "dc:title"));
            assertFalse(speaker.lastBody.contains("auth-token"));
            target.play();
            assertEquals("123", speaker.sample);
            assertEquals("bytes 1-3/10", speaker.contentRange);
            target.seek(42000);
            assertEquals(42000, target.read().position);
            assertEquals(120000, target.read().duration);
            target.pause();
            assertEquals("PAUSED_PLAYBACK", target.read().state);
            assertEquals(url, target.read().uri);
            File downloaded = temp.newFile();
            Files.write(downloaded.toPath(), "fLaCsample".getBytes(StandardCharsets.US_ASCII));
            CastRelay.Publication second = relay.publish(CastRelay.fromFile(downloaded, CastRelay.audioType(downloaded)));
            last = relay.url(second);
            assertEquals(404, status(url));
            assertEquals(200, status(last));
            assertEquals("audio/flac", second.mime);
            target.load(last, second.mime, "Saved song", "Artist", "Album");
            target.play();
            assertEquals("LaC", speaker.sample);
            target.stop();
            assertEquals("STOPPED", target.read().state);
        }
        assertThrows(IOException.class, () -> status(last));
    }

    @Test public void rejectsOtherPeersAndOffDeviceControlUrls() throws Exception {
        try (SyntheticSpeaker speaker = new SyntheticSpeaker();
             CastRelay relay = new CastRelay(speaker.loopback, speaker.loopback, false)) {
            InetAddress peer = InetAddress.getByName("127.0.0.2");
            assertThrows(IOException.class, () -> DlnaRenderer.describe(speaker.loopback, peer, SocketFactory.getDefault(),
                    "http://127.0.0.1/other"));
            File saved = temp.newFile();
            Files.write(saved.toPath(), "saved".getBytes(StandardCharsets.US_ASCII));
            URL url = new URL(relay.url(relay.publish(CastRelay.fromFile(saved, "audio/mpeg"))));
            try (Socket unauthorized = new Socket()) {
                unauthorized.bind(new InetSocketAddress(peer, 0));
                unauthorized.connect(new InetSocketAddress(speaker.loopback, url.getPort()), 1000);
                unauthorized.setSoTimeout(1500);
                try {
                    unauthorized.getOutputStream().write(("GET " + url.getPath() + " HTTP/1.1\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    assertEquals(-1, unauthorized.getInputStream().read());
                } catch (java.net.SocketException refused) { /* Peer was refused before reading a request. */ }
            }
        }
    }

    @Test public void authGatewayPagesAreNeverPublishedOrServedToTheReceiver() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (CastRelay relay = new CastRelay(loopback, loopback, false)) {
            CastRelay.Source html = (range, head) -> new CastRelay.Media(200, "text/html", 8, null, false,
                    new java.io.ByteArrayInputStream("sign-in!".getBytes(StandardCharsets.US_ASCII)), null);
            assertThrows(IOException.class, () -> relay.publish(html));
            String url = relay.url(relay.publish((range, head) -> head
                    ? new CastRelay.Media(200, "audio/mpeg", 8, null, false, null, null) : html.open(range, false)));
            HttpURLConnection request = (HttpURLConnection) new URL(url).openConnection(Proxy.NO_PROXY);
            try { assertEquals(502, request.getResponseCode()); } finally { request.disconnect(); }
        }
    }

    @Test public void onlyBrowserReceiversGetCorsHeadersAndPreflight() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        for (boolean browser : new boolean[]{true, false}) {
            try (CastRelay relay = new CastRelay(loopback, loopback, browser)) {
                URL url = new URL(relay.url(relay.publish((range, head) ->
                        new CastRelay.Media(200, "audio/mpeg", 8, null, false, null, null))));
                for (String method : new String[]{"HEAD", "OPTIONS"}) {
                    HttpURLConnection request = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
                    request.setConnectTimeout(1000);
                    request.setReadTimeout(1500);
                    request.setRequestMethod(method);
                    try {
                        assertEquals(method.equals("HEAD") ? 200 : browser ? 204 : 405, request.getResponseCode());
                        assertEquals(browser ? "*" : null, request.getHeaderField("Access-Control-Allow-Origin"));
                        assertEquals(browser ? "true" : null, request.getHeaderField("Access-Control-Allow-Private-Network"));
                    } finally { request.disconnect(); }
                }
            }
        }
    }

    @Test public void aBlockedReceiverWriteTimesOutAndClosesTheSocket() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        try (Socket receiver = new Socket() {
            @Override public OutputStream getOutputStream() {
                return new OutputStream() {
                    @Override public void write(int value) throws IOException {
                        try {
                            if (!closed.await(2, TimeUnit.SECONDS)) throw new AssertionError("Write was not timed out");
                        } catch (InterruptedException failure) {
                            Thread.currentThread().interrupt();
                            throw new IOException(failure);
                        }
                        throw new IOException("Socket closed");
                    }
                };
            }

            @Override public void close() throws IOException {
                super.close();
                closed.countDown();
            }
        }) {
            assertThrows(SocketTimeoutException.class, () ->
                    CastRelay.receiverSink(receiver, 60).writeUtf8("audio").flush());
            assertTrue(receiver.isClosed());
        }
    }
}
