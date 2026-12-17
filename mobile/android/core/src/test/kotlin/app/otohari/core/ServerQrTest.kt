package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class ServerQrTest {
    @Test fun addressOnly() {
        assertEquals("https://music.example", ServerQr.address("https://music.example/"))
        assertEquals("https://music.example:9443/dn", ServerQr.address("https://music.example:9443/dn/"))
        for (invalid in listOf("http://dn.example", "https://user:pw@dn.example", "https://dn.example?token=x",
            "https://dn.example/#session", "https://dn.example/dn/connect/device#code=ABC-DEF",
            "https://dn.example/connect/device", "https://dn.example/%2e%2e", "https://dn.example/a/../b",
            "https://dn.example\\@other.example", "https://dn.example:65536", "https://dn.example\n", "OTOHARI1:foo"))
            assertNull(ServerQr.address(invalid))
    }
    @Test fun approveOnlyForTheSignedInServerAndPath() {
        val page = "https://dn.example/music/connect/device"
        val scan = "$page#code=ABC-DEF"
        assertEquals(scan, ServerQr.approval(scan, page))
        for (invalid in listOf(page, "$scan&next=test", "$page#code=wrong", scan.replace("/music", ""),
            scan.replace("dn.example", "other.example"), scan.replace("https", "http")))
            assertNull(ServerQr.approval(invalid, page))
    }
}
