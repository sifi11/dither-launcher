package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.agents.AgentCatalog
import dev.sifi11.ditherlauncher.apps.AiCatalog
import dev.sifi11.ditherlauncher.apps.PairingLinks
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAppsTest {
    // As `t3 pair` 0.1.18 printed it in the launcher's Ubuntu, less the QR code.
    private val paired = """
        Pairing with dither (http://127.0.0.1:3773).

        Pairing URL: http://127.0.0.1:3773/pair#token=N53Y554CQ4ZQ
        App link: t3code://pair?pairingUrl=http%3A%2F%2F127.0.0.1%3A3773%2Fpair%23token%3DN53Y554CQ4ZQ
        Token: N53Y554CQ4ZQ
        Expires: 2026-12-29T15:53:09.692Z

        Note: This URL is only reachable from this machine. To reach it from your other devices, run `t3 up`, or re-run with --tailscale.
    """.trimIndent()

    @Test fun readsBothPairingLinks() {
        val links = PairingLinks.parse(paired)!!
        assertEquals("http://127.0.0.1:3773/pair#token=N53Y554CQ4ZQ", links.page)
        assertEquals("t3code://pair?pairingUrl=http%3A%2F%2F127.0.0.1%3A3773%2Fpair%23token%3DN53Y554CQ4ZQ", links.app)
    }

    @Test fun anythingButThoseLinksIsRefused() {
        assertNull(PairingLinks.parse("No running T3 Code server found."))
        assertNull(PairingLinks.parse("Pairing URL: http://127.0.0.1:3773/pair#token=A"))
        assertNull(PairingLinks.parse(paired.replace("t3code://", "intent://")))
    }

    @Test fun noAiAppIsAlsoAnAgent() {
        val agents = AgentCatalog.parse(JSONObject(File("src/main/assets/agents/agents.json").readText()))
        assertTrue(AiCatalog.all.none { ai -> agents.any { it.id == ai.id || it.bin == ai.bin } })
        assertEquals(AiCatalog.all.size, AiCatalog.all.map { it.id }.distinct().size)
    }
}
