package com.example.workspace

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.data.models.GeneratedArtifactFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class PwaExportResult(
    val zipFile: File,
    val savedDisplayName: String,
    val savedToDownloads: Boolean,
    val includedEntries: List<String>
)

/**
 * Generates a real, installable Progressive Web App (PWA) ZIP bundle containing:
 * - index.html (with manifest link & Service Worker registration injected safely if missing)
 * - manifest.json (standalone display mode, relative start_url, vector icon)
 * - icon.svg (clean vector app icon)
 * - sw.js (offline cache-first Service Worker)
 * - any additional generated workspace files (path-traversal sanitized)
 */
object PwaBundleExporter {

    private const val DOWNLOADS_SUBDIR = "SuperMixedMultiModel"

    fun sanitizeEntryPath(rawPath: String): String? {
        val normalized = rawPath.replace('\\', '/').trim().trimStart('/')
        if (normalized.isEmpty()) return null
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty() || segments.any { it == ".." }) return null
        return segments.joinToString("/")
    }

    fun buildManifestJson(appTitle: String): String {
        val cleanTitle = appTitle.trim().ifBlank { "Super Mixed Web App" }
            .replace("\"", "")
            .take(60)
        val shortName = cleanTitle.take(12).trim().ifBlank { "WebApp" }
        return """
            {
              "name": "$cleanTitle",
              "short_name": "$shortName",
              "start_url": "./index.html",
              "scope": "./",
              "display": "standalone",
              "background_color": "#070D14",
              "theme_color": "#00E5FF",
              "icons": [
                {
                  "src": "./icon.svg",
                  "sizes": "any",
                  "type": "image/svg+xml",
                  "purpose": "any maskable"
                }
              ]
            }
        """.trimIndent()
    }

    fun buildIconSvg(appTitle: String): String {
        val initial = appTitle.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: 'S'
        return """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 512 512">
              <defs>
                <linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
                  <stop offset="0%" stop-color="#00E5FF"/>
                  <stop offset="100%" stop-color="#10B981"/>
                </linearGradient>
              </defs>
              <rect width="512" height="512" rx="112" fill="#070D14"/>
              <circle cx="256" cy="256" r="184" fill="url(#g)" opacity="0.22"/>
              <circle cx="256" cy="256" r="144" fill="none" stroke="url(#g)" stroke-width="18"/>
              <text x="256" y="308" text-anchor="middle" font-family="sans-serif" font-size="180" font-weight="700" fill="#F1F5F9">$initial</text>
            </svg>
        """.trimIndent()
    }

    fun buildServiceWorkerJs(cacheEntries: List<String>): String {
        val quoted = cacheEntries.distinct().joinToString(",\n  ") { "\"./$it\"" }
        return """
            const CACHE_NAME = 'super-mixed-pwa-v1';
            const ASSETS = [
              "./",
              $quoted
            ];

            self.addEventListener('install', (event) => {
              event.waitUntil(
                caches.open(CACHE_NAME).then((cache) => cache.addAll(ASSETS)).then(() => self.skipWaiting())
              );
            });

            self.addEventListener('activate', (event) => {
              event.waitUntil(
                caches.keys().then((keys) =>
                  Promise.all(keys.filter((k) => k !== CACHE_NAME).map((k) => caches.delete(k)))
                ).then(() => self.clients.claim())
              );
            });

            self.addEventListener('fetch', (event) => {
              if (event.request.method !== 'GET') return;
              event.respondWith(
                caches.match(event.request).then((cached) =>
                  cached || fetch(event.request).then((resp) => {
                    if (resp && resp.status === 200 && resp.type === 'basic') {
                      const copy = resp.clone();
                      caches.open(CACHE_NAME).then((cache) => cache.put(event.request, copy));
                    }
                    return resp;
                  }).catch(() => caches.match('./index.html'))
                )
              );
            });
        """.trimIndent()
    }

    internal fun enhanceHtmlWithPwaHooks(rawHtml: String, appTitle: String): String {
        var html = rawHtml
        val cleanTitle = appTitle.trim().ifBlank { "Super Mixed Web App" }
            .replace("<", "")
            .replace(">", "")
        val headTags = buildString {
            if (!html.contains("rel=\"manifest\"", ignoreCase = true) &&
                !html.contains("rel='manifest'", ignoreCase = true)
            ) {
                appendLine("""  <link rel="manifest" href="./manifest.json">""")
            }
            if (!html.contains("name=\"theme-color\"", ignoreCase = true)) {
                appendLine("""  <meta name="theme-color" content="#070D14">""")
            }
            if (!html.contains("rel=\"icon\"", ignoreCase = true)) {
                appendLine("""  <link rel="icon" type="image/svg+xml" href="./icon.svg">""")
            }
        }
        val swSnippet = """
            <script>
              if ('serviceWorker' in navigator && location.protocol.startsWith('http')) {
                window.addEventListener('load', () => {
                  navigator.serviceWorker.register('./sw.js').catch(() => {});
                });
              }
            </script>
        """.trimIndent()

        if (!html.contains("<html", ignoreCase = true)) {
            html = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>$cleanTitle</title>
                $headTags</head>
                <body>
                $html
                $swSnippet
                </body>
                </html>
            """.trimIndent()
        } else {
            if (headTags.isNotBlank() && html.contains("</head>", ignoreCase = true)) {
                html = html.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "$headTags</head>")
            }
            if (!html.contains("serviceWorker.register", ignoreCase = true) &&
                html.contains("</body>", ignoreCase = true)
            ) {
                html = html.replaceFirst(Regex("</body>", RegexOption.IGNORE_CASE), "$swSnippet\n</body>")
            }
        }
        return html
    }

    fun buildPwaZip(
        appTitle: String,
        previewHtml: String?,
        files: List<GeneratedArtifactFile>,
        outputZipFile: File
    ): Result<List<String>> = runCatching {
        val rawHtml = previewHtml?.takeIf { it.isNotBlank() }
            ?: files.firstOrNull { it.path.equals("index.html", ignoreCase = true) }?.content
            ?: files.firstOrNull { it.path.endsWith(".html", ignoreCase = true) }?.content
            ?: error("No HTML app or preview artifact exists yet. Generate a web app first to export an installable PWA.")

        val enhancedHtml = enhanceHtmlWithPwaHooks(rawHtml, appTitle)
        val entries = linkedMapOf<String, ByteArray>()
        entries["index.html"] = enhancedHtml.toByteArray(Charsets.UTF_8)
        entries["manifest.json"] = buildManifestJson(appTitle).toByteArray(Charsets.UTF_8)
        entries["icon.svg"] = buildIconSvg(appTitle).toByteArray(Charsets.UTF_8)

        files.forEach { file ->
            val safePath = sanitizeEntryPath(file.path) ?: return@forEach
            if (!entries.containsKey(safePath) &&
                safePath != "sw.js" &&
                safePath != "manifest.json" &&
                safePath != "icon.svg" &&
                file.content.isNotBlank()
            ) {
                entries[safePath] = file.content.toByteArray(Charsets.UTF_8)
            }
        }

        val cacheList = entries.keys.toList() + "sw.js"
        entries["sw.js"] = buildServiceWorkerJs(cacheList).toByteArray(Charsets.UTF_8)

        outputZipFile.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(outputZipFile)).use { zos ->
            entries.forEach { (path, bytes) ->
                val entry = ZipEntry(path)
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        entries.keys.toList()
    }

    fun exportToDownloads(
        context: Context,
        appTitle: String,
        previewHtml: String?,
        files: List<GeneratedArtifactFile>
    ): Result<PwaExportResult> = runCatching {
        val safeBase = appTitle.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(36)
            .ifBlank { "super_mixed_webapp" }
        val displayName = "${safeBase}_pwa.zip"
        val cacheDir = File(context.cacheDir, "pwa_exports").apply { mkdirs() }
        val zipFile = File(cacheDir, displayName)
        val included = buildPwaZip(appTitle, previewHtml, files, zipFile).getOrThrow()

        val saved = saveZipToDownloads(context, zipFile, displayName)
        PwaExportResult(
            zipFile = zipFile,
            savedDisplayName = displayName,
            savedToDownloads = saved,
            includedEntries = included
        )
    }

    private fun saveZipToDownloads(context: Context, sourceFile: File, displayName: String): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBDIR")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            runCatching {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                true
            }.getOrDefault(false)
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    DOWNLOADS_SUBDIR
                ).apply { mkdirs() }
                sourceFile.copyTo(File(dir, displayName), overwrite = true)
                true
            }.getOrDefault(false)
        }
    }
}
