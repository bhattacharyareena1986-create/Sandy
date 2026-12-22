package com.example

import com.example.diagnostics.ForensicErrorStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ForensicErrorStoreTest {

    @Before
    fun setUp() {
        ForensicErrorStore.clearAllLogs()
    }

    @After
    fun tearDown() {
        ForensicErrorStore.clearAllLogs()
    }

    @Test
    fun redactSecrets_stripsAllSupportedKeyAndTokenPatterns() {
        val raw = """
            google=AIzaSyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6
            groq=gsk_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789
            openai=sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz012345
            auth: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.abcDEF123_-.sig==
            url=https://proxy.example.com/run?token=mySuperSecretToken_998877&mode=fast
        """.trimIndent()

        val sanitized = ForensicErrorStore.redactSecrets(raw)

        assertFalse("Google key leaked", sanitized.contains("AIzaSyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6"))
        assertFalse("Groq key leaked", sanitized.contains("gsk_AbCdEfGhIjKlMnOpQrStUvWxYz0123456789"))
        assertFalse("sk- key leaked", sanitized.contains("sk-proj-AbCdEfGhIjKlMnOpQrStUvWxYz012345"))
        assertFalse("Bearer token leaked", sanitized.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
        assertFalse("Query token leaked", sanitized.contains("mySuperSecretToken_998877"))
        assertTrue("Expected redaction placeholder", sanitized.contains(ForensicErrorStore.REDACTED_PLACEHOLDER))
        assertTrue("Non-secret query param should remain", sanitized.contains("&mode=fast"))
    }

    @Test
    fun ringBuffer_capsAt25EntriesAndKeepsNewestFirst() {
        for (i in 1..32) {
            ForensicErrorStore.record(
                screenTag = "VideoStudio",
                module = "CHAPTER_ENCODE",
                summary = "Failure event #$i"
            )
        }

        val entries = ForensicErrorStore.snapshot()
        assertEquals(ForensicErrorStore.MAX_RECORDS, entries.size)
        assertEquals("Failure event #32", entries.first().summary)
        assertEquals("Failure event #8", entries.last().summary)
        assertFalse(entries.any { it.summary == "Failure event #1" })
        assertFalse(entries.any { it.summary == "Failure event #7" })
    }

    @Test
    fun formatSingleErrorForCopy_returnsRedactedMarkdownWithMetadata() {
        val secret = "AIzaSySecretValue1234567890ABCDEFGHIJKLM"
        val rec = ForensicErrorStore.record(
            screenTag = "ImageStudio",
            module = "ImageProviderRouter:Exhausted",
            summary = "HTTP 401 unauthorized for key $secret",
            throwable = IllegalStateException("Auth failed with token=leakToken123456"),
            providerOrModel = "FLUX.2-Dev"
        )

        val markdown = ForensicErrorStore.formatSingleErrorForCopy(rec)

        assertTrue(markdown.contains("## Super Mixed Multi Model — Error Report"))
        assertTrue(markdown.contains("`ImageStudio`"))
        assertTrue(markdown.contains("`ImageProviderRouter:Exhausted`"))
        assertTrue(markdown.contains("`401`"))
        assertTrue(markdown.contains("`FLUX.2-Dev`"))
        assertTrue(markdown.contains("### Stack Trace"))
        assertFalse(markdown.contains(secret))
        assertFalse(markdown.contains("leakToken123456"))
        assertTrue(markdown.contains(ForensicErrorStore.REDACTED_PLACEHOLDER))
    }

    @Test
    fun formatFullDiagnosticBundle_containsAllBufferedEntriesAndRedactsSecrets() {
        val bearerSecret = "secret_bearer_token_9876543210abcdef"
        ForensicErrorStore.updateRuntimeContext(authMode = "LOCAL_OFFLINE", activeModelCount = 6)
        ForensicErrorStore.record(
            screenTag = "VideoStudio",
            module = "KEYFRAME",
            summary = "Keyframe fallback with Bearer $bearerSecret"
        )
        ForensicErrorStore.record(
            screenTag = "VideoStudio",
            module = "MEDIA3_STITCH",
            summary = "HTTP 500 stitch error"
        )

        val bundle = ForensicErrorStore.formatFullDiagnosticBundle()

        assertTrue(bundle.contains("# Super Mixed Multi Model — Forensic Diagnostic Bundle"))
        assertTrue(bundle.contains("LOCAL_OFFLINE"))
        assertTrue(bundle.contains("**Active Models:** `6`"))
        assertTrue(bundle.contains("**Recorded Errors:** `2`"))
        assertTrue(bundle.contains("[VideoStudio] MEDIA3_STITCH"))
        assertTrue(bundle.contains("[VideoStudio] KEYFRAME"))
        assertFalse(bundle.contains(bearerSecret))
        assertTrue(bundle.contains(ForensicErrorStore.REDACTED_PLACEHOLDER))
    }

    @Test
    fun buildAdHocRecord_doesNotMutateRingBuffer() {
        assertEquals(0, ForensicErrorStore.snapshot().size)
        val rec = ForensicErrorStore.buildAdHocRecord(
            screenTag = "Playground",
            module = "PlaygroundChat",
            summary = "Temporary UI error"
        )
        assertEquals(0, ForensicErrorStore.snapshot().size)
        assertTrue(ForensicErrorStore.formatSingleErrorForCopy(rec).contains("Temporary UI error"))
    }
}
