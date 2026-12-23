package com.example

import com.example.audio.PlaygroundReadAloudEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaygroundReadAloudEngineTest {

    @Test
    fun `long text over 4500 chars is not silently truncated at 6 chunks`() {
        val sentence = "This is a clear spoken sentence for long-form playback verification without silent clipping."
        val sentences = List(60) { idx -> "Part ${idx + 1}. $sentence" }
        val totalChars = sentences.sumOf { it.length }
        assertTrue("Expected test input > 4500 chars, got $totalChars", totalChars > 4500)

        val chunks = PlaygroundReadAloudEngine.buildSpeechChunks(sentences, maxChars = 580)
        assertTrue("Expected > 6 chunks for long text, got ${chunks.size}", chunks.size > 6)
        assertTrue("Last original sentence should be preserved", chunks.last().contains("Part 60."))
    }

    @Test
    fun `text exceeding MAX_SPEECH_CHUNKS includes explicit trailing truncation notice`() {
        val sentences = List(40) { idx -> "Chunk-${idx + 1}-" + "x".repeat(520) }
        val chunks = PlaygroundReadAloudEngine.buildSpeechChunks(
            sentences = sentences,
            maxChars = 580,
            maxChunks = PlaygroundReadAloudEngine.MAX_SPEECH_CHUNKS
        )
        assertEquals(PlaygroundReadAloudEngine.MAX_SPEECH_CHUNKS + 1, chunks.size)
        assertEquals(PlaygroundReadAloudEngine.TRUNCATION_NOTICE, chunks.last())
    }
}
