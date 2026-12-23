package com.example

import com.example.orchestration.ArtifactExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtifactExtractorTest {

    @Test
    fun `full HTML doc plus separate CSS and two JS blocks all survive inlining with doctype at byte 0`() {
        val markdown = """
            ```html
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <title>Multi-File Test</title>
              <link rel="stylesheet" href="./styles.css" />
            </head>
            <body>
              <div id="app">Hello</div>
              <script src="app.js"></script>
            </body>
            </html>
            ```

            ```css
            body { margin: 0; background: #111827; color: #f9fafb; }
            ```

            ```js
            const firstPart = "BLOCK_ONE_OK";
            console.log(firstPart);
            ```

            ```javascript
            const secondPart = "BLOCK_TWO_OK";
            document.getElementById("app").textContent = secondPart;
            ```
        """.trimIndent()

        val extracted = ArtifactExtractor.extract(markdown)
        assertEquals(4, extracted.artifacts.size)
        val paths = extracted.artifacts.map { it.path }
        assertEquals(listOf("index.html", "styles.css", "app.js", "app_2.js"), paths)

        val preview = extracted.previewHtml
        assertNotNull(preview)
        preview!!
        assertTrue("Expected <!DOCTYPE html> at byte 0, got: ${preview.take(40)}", preview.startsWith("<!DOCTYPE html>"))
        assertTrue("CSS should be inlined", preview.contains("background: #111827"))
        assertTrue("First JS block should be inlined", preview.contains("BLOCK_ONE_OK"))
        assertTrue("Second JS block should be inlined", preview.contains("BLOCK_TWO_OK"))
        assertTrue("Local stylesheet link should be replaced", !preview.contains("<link rel=\"stylesheet\" href=\"./styles.css\""))
        assertTrue("Local script src should be replaced", !preview.contains("<script src=\"app.js\"></script>"))

        val rebuilt = ArtifactExtractor.rebuildPreviewHtmlFromFiles(extracted.artifacts)
        assertNotNull(rebuilt)
        rebuilt!!
        assertTrue(rebuilt.startsWith("<!DOCTYPE html>"))
        assertTrue(rebuilt.contains("background: #111827"))
        assertTrue(rebuilt.contains("BLOCK_ONE_OK"))
        assertTrue(rebuilt.contains("BLOCK_TWO_OK"))
    }
}
