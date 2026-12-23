package com.example

import com.example.data.models.GeneratedArtifactFile
import com.example.workspace.GeneratedCodeValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeneratedCodeValidatorTest {

    @Test
    fun `JS regex literals containing quotes and braces pass with zero false errors`() {
        val js = """
            const re = /['"{}]/g;
            function clean(input) {
                if (!input) return input;
                const bracketed = /[(\[{]/.test(input);
                const escaped = /\/['"{}]+\//.exec(input);
                return bracketed || escaped ? input.replace(re, '') : input;
            }
        """.trimIndent()
        val files = listOf(GeneratedArtifactFile(path = "app.js", language = "js", content = js))
        val result = GeneratedCodeValidator.validate(files, previewHtml = null)
        assertTrue("Expected 0 errors, got: ${result.errors}", result.isValid)
        assertTrue(result.errors.isEmpty())
    }

    @Test
    fun `inline script with regex literal passes while genuinely unbalanced brace fails`() {
        val validHtml = """
            <!DOCTYPE html><html><body><script>
            const re = /['"{}]/g;
            console.log(re.test("{"));
            </script></body></html>
        """.trimIndent()
        assertTrue(GeneratedCodeValidator.validate(emptyList(), validHtml).isValid)

        val brokenJs = "function oops() { const x = 1; "
        val brokenResult = GeneratedCodeValidator.validate(
            listOf(GeneratedArtifactFile(path = "broken.js", language = "js", content = brokenJs)),
            previewHtml = null
        )
        assertFalse(brokenResult.isValid)
        assertTrue(brokenResult.errors.isNotEmpty())
    }
}
