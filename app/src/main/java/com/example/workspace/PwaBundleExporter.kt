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
              "start_url": "/",
              "scope": "/",
              "display": "standalone",
              "background_color": "#070D14",
              "theme_color": "#00E5FF",
              "icons": [
                {
                  "src": "/icon.svg",
                  "sizes": "any",
                  "type": "image/svg+xml",
                  "purpose": "any maskable"
                }
              ]
            }
        """.trimIndent()
    }

    fun buildVercelJson(): String = """
        {
          "${'$'}schema": "https://openapi.vercel.sh/vercel.json",
          "outputDirectory": ".",
          "rewrites": [
            {
              "source": "/((?!assets/|.*\\.(?:js|mjs|css|png|jpg|jpeg|gif|svg|ico|webp|woff2?|ttf|json|wasm|glb|gltf|ktx2|mp3|wav|ogg|txt|xml)$).*)",
              "destination": "/index.html"
            }
          ],
          "headers": [
            {
              "source": "/sw.js",
              "headers": [
                { "key": "Cache-Control", "value": "no-cache, no-store, must-revalidate" },
                { "key": "Content-Type", "value": "application/javascript; charset=utf-8" }
              ]
            },
            {
              "source": "/index.html",
              "headers": [
                { "key": "Cache-Control", "value": "no-cache, must-revalidate" }
              ]
            },
            {
              "source": "/assets/(.*)",
              "headers": [
                { "key": "Cache-Control", "value": "public, max-age=31536000, immutable" }
              ]
            }
          ]
        }
    """.trimIndent()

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
        val filtered = cacheEntries
            .filter { it.isNotBlank() && !it.equals("vercel.json", ignoreCase = true) }
            .distinct()
        val quoted = filtered.joinToString(",\n  ") { "\"./$it\"" }
        val assetsBody = if (quoted.isNotBlank()) "\"./\",\n  $quoted" else "\"./\""
        return """
            const CACHE_NAME = 'super-mixed-pwa-v2';
            const ASSETS = [
              $assetsBody
            ];

            self.addEventListener('install', (event) => {
              event.waitUntil(
                caches.open(CACHE_NAME)
                  .then((cache) => Promise.all(ASSETS.map((url) => cache.add(url).catch(() => {}))))
                  .then(() => self.skipWaiting())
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
              const reqUrl = new URL(event.request.url);
              if (reqUrl.origin !== self.location.origin) return;

              // Network-First for HTML navigations so fresh Vercel deploys load immediately.
              if (event.request.mode === 'navigate') {
                event.respondWith(
                  fetch(event.request)
                    .then((resp) => {
                      if (resp && resp.status === 200 && resp.type === 'basic') {
                        const copy = resp.clone();
                        caches.open(CACHE_NAME).then((cache) => cache.put(event.request, copy));
                      }
                      return resp;
                    })
                    .catch(() => caches.match('./index.html').then((cached) => cached || caches.match('/index.html')))
                );
                return;
              }

              // Stale-While-Revalidate for static assets; NEVER return index.html for non-navigation requests.
              event.respondWith(
                caches.match(event.request).then((cached) => {
                  const networkFetch = fetch(event.request)
                    .then((resp) => {
                      if (resp && resp.status === 200 && resp.type === 'basic') {
                        const copy = resp.clone();
                        caches.open(CACHE_NAME).then((cache) => cache.put(event.request, copy));
                      }
                      return resp;
                    })
                    .catch(() => cached || Response.error());
                  return cached || networkFetch;
                })
              );
            });
        """.trimIndent()
    }

    internal fun enhanceHtmlWithPwaHooks(rawHtml: String, appTitle: String): String {
        var html = rawHtml
        val cleanTitle = appTitle.trim().ifBlank { "Super Mixed Web App" }
            .replace("<", "")
            .replace(">", "")
        val mobileViewportTag = """<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover">"""
        val viewportRegex = Regex("""<meta\s+name=["']viewport["'][^>]*>""", RegexOption.IGNORE_CASE)
        if (viewportRegex.containsMatchIn(html)) {
            html = html.replaceFirst(viewportRegex, mobileViewportTag)
        }
        val headTags = buildString {
            if (!viewportRegex.containsMatchIn(html)) {
                appendLine("  $mobileViewportTag")
            }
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
            if (!html.contains("id=\"sm-pwa-mobile-style\"", ignoreCase = true)) {
                appendLine(
                    """
                    <style id="sm-pwa-mobile-style">
                      html, body { min-height: 100dvh; margin: 0; overscroll-behavior: none; }
                      canvas { touch-action: none; user-select: none; -webkit-user-select: none; -webkit-touch-callout: none; }
                    </style>
                    """.trimIndent()
                )
            }
            if (!html.contains("id=\"sm-pwa-runtime-shield\"", ignoreCase = true)) {
                appendLine(
                    """
                    <script id="sm-pwa-runtime-shield">
                    (function () {
                      if (window.__smPwaRuntimeGuard) return;
                      window.__smPwaRuntimeGuard = true;
                      if (typeof window.AndroidPreviewBridge === 'undefined') {
                        window.AndroidPreviewBridge = { onRuntimeError: function () {} };
                      }
                      window.__smClampedDpr = function () {
                        return Math.min(window.devicePixelRatio || 1, 2);
                      };
                      function installMemoryStorage(name) {
                        var mem = {};
                        var fallback = {
                          getItem: function (k) { return Object.prototype.hasOwnProperty.call(mem, k) ? mem[k] : null; },
                          setItem: function (k, v) { mem[String(k)] = String(v); },
                          removeItem: function (k) { delete mem[String(k)]; },
                          clear: function () { mem = {}; },
                          key: function (i) { return Object.keys(mem)[i] || null; },
                          get length() { return Object.keys(mem).length; }
                        };
                        try {
                          Object.defineProperty(window, name, { configurable: true, get: function () { return fallback; } });
                        } catch (_) {}
                      }
                      ['localStorage', 'sessionStorage'].forEach(function (name) {
                        try {
                          var s = window[name];
                          s.setItem('__sm_probe', '1');
                          s.removeItem('__sm_probe');
                        } catch (_) {
                          installMemoryStorage(name);
                        }
                      });
                      if (typeof HTMLCanvasElement !== 'undefined' && HTMLCanvasElement.prototype.getContext) {
                        var origGetContext = HTMLCanvasElement.prototype.getContext;
                        HTMLCanvasElement.prototype.getContext = function (type, attrs) {
                          var ctx = null;
                          try { ctx = origGetContext.call(this, type, attrs); } catch (_) { ctx = null; }
                          if (!ctx && type === 'webgl2') {
                            try { ctx = origGetContext.call(this, 'webgl', attrs) || origGetContext.call(this, 'experimental-webgl', attrs); } catch (_) { ctx = null; }
                          }
                          if (ctx && (type === 'webgl2' || type === 'webgl' || type === 'experimental-webgl') && !this.__smGlBound) {
                            this.__smGlBound = true;
                            this.addEventListener('webglcontextlost', function (e) { if (e && e.preventDefault) e.preventDefault(); }, false);
                          }
                          return ctx;
                        };
                      }
                      var unlockedAudio = false;
                      function unlockAudioOnce() {
                        if (unlockedAudio) return;
                        unlockedAudio = true;
                        try {
                          var AC = window.AudioContext || window.webkitAudioContext;
                          if (AC && typeof AC.prototype.resume === 'function' && window.__smAudioCtx && window.__smAudioCtx.state === 'suspended') {
                            window.__smAudioCtx.resume().catch(function () {});
                          }
                        } catch (_) {}
                      }
                      window.addEventListener('pointerdown', unlockAudioOnce, { once: true, passive: true });
                      function showCrashOverlay(msg) {
                        try {
                          if (!document.body || document.getElementById('sm-crash-overlay')) return;
                          var box = document.createElement('div');
                          box.id = 'sm-crash-overlay';
                          box.setAttribute('style', 'position:fixed;inset:16px auto auto 16px;right:16px;z-index:2147483647;background:#111827;color:#F9FAFB;border:1px solid #EF4444;border-radius:12px;padding:14px 16px;font-family:system-ui,sans-serif;box-shadow:0 12px 32px rgba(0,0,0,0.45);');
                          var title = document.createElement('div');
                          title.textContent = 'Runtime error detected';
                          title.setAttribute('style', 'font-weight:700;color:#FCA5A5;margin-bottom:6px;font-size:14px;');
                          var detail = document.createElement('div');
                          detail.textContent = String(msg || 'Unexpected error');
                          detail.setAttribute('style', 'font-size:12px;color:#E5E7EB;word-break:break-word;margin-bottom:10px;');
                          var btn = document.createElement('button');
                          btn.textContent = 'Reload Game';
                          btn.setAttribute('style', 'background:#00E5FF;color:#070D14;border:none;border-radius:8px;padding:8px 14px;font-weight:700;cursor:pointer;');
                          btn.onclick = function () { location.reload(); };
                          box.appendChild(title);
                          box.appendChild(detail);
                          box.appendChild(btn);
                          document.body.appendChild(box);
                        } catch (_) {}
                      }
                      window.addEventListener('error', function (e) {
                        if (e && e.message) showCrashOverlay(e.message);
                      });
                      window.addEventListener('unhandledrejection', function (e) {
                        var reason = e && e.reason ? (e.reason.message || String(e.reason)) : 'Unhandled promise rejection';
                        showCrashOverlay(reason);
                      });
                    })();
                    </script>
                    """.trimIndent()
                )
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
                  <title>$cleanTitle</title>
                $headTags</head>
                <body>
                $html
                $swSnippet
                </body>
                </html>
            """.trimIndent()
        } else {
            if (headTags.isNotBlank()) {
                when {
                    html.contains("</head>", ignoreCase = true) -> {
                        html = html.replaceFirst(Regex("</head>", RegexOption.IGNORE_CASE), "$headTags</head>")
                    }
                    html.contains("<body", ignoreCase = true) -> {
                        html = html.replaceFirst(Regex("<body", RegexOption.IGNORE_CASE), "<head>\n$headTags</head>\n<body")
                    }
                    else -> {
                        html = "$headTags\n$html"
                    }
                }
            }
            if (!html.contains("serviceWorker.register", ignoreCase = true)) {
                html = if (html.contains("</body>", ignoreCase = true)) {
                    html.replaceFirst(Regex("</body>", RegexOption.IGNORE_CASE), "$swSnippet\n</body>")
                } else {
                    "$html\n$swSnippet"
                }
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
        entries["vercel.json"] = buildVercelJson().toByteArray(Charsets.UTF_8)

        files.forEach { file ->
            val safePath = sanitizeEntryPath(file.path) ?: return@forEach
            if (!entries.containsKey(safePath) &&
                safePath != "sw.js" &&
                safePath != "manifest.json" &&
                safePath != "icon.svg" &&
                safePath != "vercel.json" &&
                file.content.isNotBlank()
            ) {
                entries[safePath] = file.content.toByteArray(Charsets.UTF_8)
            }
        }

        val cacheList = entries.keys.filter { !it.equals("vercel.json", ignoreCase = true) } + "sw.js"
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
