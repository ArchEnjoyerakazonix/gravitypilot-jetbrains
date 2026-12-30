package dev.gravitypilot.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HubUrlParserTest {

    @Test
    fun `extracts localhost hub bootstrap url with token fragment`() {
        val line = "  Open in browser: http://localhost:4400/#t=abc123_XYZ-789  "
        assertEquals(
            "http://localhost:4400/#t=abc123_XYZ-789",
            HubUrlParser.extractBootstrapUrl(line)
        )
    }

    @Test
    fun `extracts 127_0_0_1 url stripping ANSI escapes and trailing punctuation`() {
        val line = "\u001B[32mServer listening at http://127.0.0.1:49152/#t=tok_99.\u001B[0m"
        assertEquals(
            "http://127.0.0.1:49152/#t=tok_99",
            HubUrlParser.extractBootstrapUrl(line)
        )
    }

    @Test
    fun `returns null when no local hub url exists`() {
        assertNull(HubUrlParser.extractBootstrapUrl("Starting server on https://example.com"))
    }
}
