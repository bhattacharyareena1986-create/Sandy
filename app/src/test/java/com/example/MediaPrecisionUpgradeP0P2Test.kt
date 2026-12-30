package com.example

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.test.core.app.ApplicationProvider
import com.example.multimodal.image.BoundedBitmapDecoder
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.CarbonExecutionMode
import com.example.multimodal.video.CarbonJobStatus
import com.example.multimodal.video.CarbonVideoJob
import com.example.multimodal.video.CarbonVideoJobStore
import com.example.multimodal.video.CinemaProductionPlan
import com.example.multimodal.video.CinemaScene
import com.example.multimodal.video.StoryboardMp4Renderer
import com.example.multimodal.video.VideoProviderRouter
import com.example.multimodal.video.VideoRenderPipeline
import com.example.media.MediaExportHelper
import com.example.media.NeuralVideoClient
import com.example.providers.GatewayAuthCredential
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaPrecisionUpgradeP0P2Test {

    @Test
    fun p1_4_encodeBoundedReferenceJpegBase64_capsDimensionsAt1024AndProducesValidJpeg() {
        val rawFile = File.createTempFile("oversized_ref_", ".png")
        val bigBmp = Bitmap.createBitmap(2400, 1600, Bitmap.Config.ARGB_8888)
        try {
            bigBmp.eraseColor(Color.rgb(42, 128, 210))
            FileOutputStream(rawFile).use { out ->
                bigBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bigBmp.recycle()
        }

        try {
            val b64 = BoundedBitmapDecoder.encodeBoundedReferenceJpegBase64(
                file = rawFile,
                maxEdgePx = 1024,
                quality = 82,
                maxBytes = 4 * 1024 * 1024
            )
            assertNotNull("Expected valid Base64 encoded bounded JPEG", b64)
            val decoded = Base64.decode(b64, Base64.DEFAULT)
            assertTrue("Expected JPEG magic header", decoded.size > 4 && decoded[0] == 0xFF.toByte() && decoded[1] == 0xD8.toByte())
            val bounds = BoundedBitmapDecoder.readBounds(decoded)
            assertTrue("Expected width <= 1024 (was ${bounds.outWidth})", bounds.outWidth in 1..1024)
            assertTrue("Expected height <= 1024 (was ${bounds.outHeight})", bounds.outHeight in 1..1024)
        } finally {
            rawFile.delete()
        }
    }

    @Test
    fun p2_10_copyUriToPrivateFile_preservesMimeAndDisplayNameExtensions() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val shadowMime = Shadows.shadowOf(MimeTypeMap.getSingleton())
        shadowMime.addExtensionMimeTypeMapping("png", "image/png")
        shadowMime.addExtensionMimeTypeMapping("webp", "image/webp")

        TestMediaContentProvider.sourceDir = File(context.cacheDir, "test_provider_src_${System.nanoTime()}").apply { mkdirs() }
        Robolectric.buildContentProvider(TestMediaContentProvider::class.java)
            .create("com.example.p2test.media")

        val destDir = File(context.cacheDir, "test_copied_${System.nanoTime()}").apply { mkdirs() }
        try {
            val pngUri = Uri.parse("content://com.example.p2test.media/mime_png")
            val webpDisplayUri = Uri.parse("content://com.example.p2test.media/display_webp")

            val pngOut = MediaExportHelper.copyUriToPrivateFile(context, pngUri, destDir, "ref")
            val webpOut = MediaExportHelper.copyUriToPrivateFile(context, webpDisplayUri, destDir, "ref")

            assertNotNull("PNG copy must succeed", pngOut)
            assertNotNull("WEBP copy must succeed", webpOut)
            assertEquals("png", pngOut!!.extension)
            assertEquals("webp", webpOut!!.extension)
            assertTrue(pngOut.length() > 0L)
            assertTrue(webpOut.length() > 0L)
        } finally {
            TestMediaContentProvider.sourceDir?.deleteRecursively()
            destDir.deleteRecursively()
        }
    }

    @Test
    fun p0_5_videoProviderRouter_skipsJobsWhenNoProvidersConfigured_andForwardsTokenAndDynamicPlanWhenConfigured() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val unconfiguredServer = MockWebServer()
        unconfiguredServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/v1/video/providers" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("""{"has_paid_video_provider":false,"configured_video_provider_count":0,"providers":[]}""")
                    else -> MockResponse().setResponseCode(500).setBody("""{"error":"Unexpected call to ${request.path}"}""")
                }
            }
        }
        unconfiguredServer.start()

        val prefsA = context.getSharedPreferences("p05_unconf_${System.nanoTime()}", Context.MODE_PRIVATE)
        val storeA = SecureCredentialStore(prefsA).apply { saveGatewayClientToken("tok_test_a") }
        val storyboardA = StoryboardMp4Renderer(
            context = context,
            imageRouter = ImageProviderRouter(context, storeA, { "" }),
            credentialStore = storeA,
            gatewayBaseUrlProvider = { "" },
            keyframeGenerator = { _, _, _ -> Result.failure(IllegalStateException("Stop after Path B entry")) }
        )
        val routerA = VideoProviderRouter(
            context = context,
            credentialStore = storeA,
            storyboardRenderer = storyboardA,
            gatewayBaseUrlProvider = { unconfiguredServer.url("/").toString().trimEnd('/') },
            authCredentialProvider = { GatewayAuthCredential("tok_test_a", "MASTER_TOKEN") },
            allowInsecureLoopbackForTest = true
        )
        val plan = CinemaProductionPlan(
            title = "Discovery Test",
            detectedLanguage = "en-US",
            visualStyleLock = "cinematic",
            scenes = listOf(CinemaScene(1, 5, "Aerial coastline waves", CameraMotion.PUSH_IN, "", ""))
        )
        try {
            routerA.routeAndRender(
                plan = plan,
                aspectRatio = "16:9",
                durationSeconds = 5,
                onStage = { _, _, _ -> }
            )
            assertEquals(1, unconfiguredServer.requestCount)
            val onlyReq = unconfiguredServer.takeRequest()
            assertEquals("/v1/video/providers", onlyReq.path)
        } finally {
            unconfiguredServer.shutdown()
        }

        // Now verify configured huggingface provider -> /v1/video/jobs uses free_plan_mode=false + preferred_provider=huggingface
        // and forwards X-Video-Job-Token on poll + HTTP 410 aborts immediately without hanging
        val recorded = mutableListOf<RecordedRequest>()
        val configuredServer = MockWebServer()
        configuredServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded.add(request)
                return when (request.path) {
                    "/v1/video/providers" -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "has_paid_video_provider": false,
                              "configured_video_provider_count": 1,
                              "providers": [
                                {"provider": "huggingface", "display_name": "HF LTX-2.5", "model_id": "Lightricks/LTX-2.5", "secret_env_name": "HF_TOKEN", "configured": true}
                              ]
                            }
                            """.trimIndent()
                        )
                    "/v1/video/jobs" -> MockResponse()
                        .setResponseCode(202)
                        .setBody(
                            """
                            {
                              "job_id": "vj_p05_1",
                              "provider": "huggingface",
                              "model_id": "Lightricks/LTX-2.5",
                              "mode": "LIVE_VIDEO_RENDER",
                              "status": "QUEUED",
                              "job_token": "vjt1_hmac_sig_xyz"
                            }
                            """.trimIndent()
                        )
                    "/v1/video/jobs/vj_p05_1" -> MockResponse()
                        .setResponseCode(410)
                        .setBody("""{"error":{"message":"Video job state evicted or expired"}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        configuredServer.start()

        try {
            val routerB = VideoProviderRouter(
                context = context,
                credentialStore = storeA,
                storyboardRenderer = storyboardA,
                gatewayBaseUrlProvider = { configuredServer.url("/").toString().trimEnd('/') },
                authCredentialProvider = { GatewayAuthCredential("tok_test_a", "MASTER_TOKEN") },
                allowInsecureLoopbackForTest = true
            )
            routerB.routeAndRender(
                plan = plan,
                aspectRatio = "16:9",
                durationSeconds = 5,
                onStage = { _, _, _ -> }
            )
            val createReq = recorded.firstOrNull { it.path == "/v1/video/jobs" }
            assertNotNull("Expected POST /v1/video/jobs when huggingface configured", createReq)
            val createJson = JSONObject(createReq!!.body.readUtf8())
            assertFalse("free_plan_mode must be false when live provider configured", createJson.getBoolean("free_plan_mode"))
            assertEquals("huggingface", createJson.optString("provider"))

            val pollReq = recorded.firstOrNull { it.path == "/v1/video/jobs/vj_p05_1" }
            assertNotNull("Expected GET poll for /v1/video/jobs/vj_p05_1", pollReq)
            assertEquals("vjt1_hmac_sig_xyz", pollReq!!.getHeader("X-Video-Job-Token"))
            // HTTP 410 must abort polling immediately on the first poll request
            assertEquals(1, recorded.count { it.path == "/v1/video/jobs/vj_p05_1" })
        } finally {
            configuredServer.shutdown()
        }
    }

    @Test
    fun p0_6_videoProviderRouter_skipsGeminiOmniByDefaultEvenWhenPaidGeminiKeyExists() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val studioPrefs = context.getSharedPreferences("chronos_studio_prefs", Context.MODE_PRIVATE)
        studioPrefs.edit().remove("enable_experimental_gemini_omni").commit()

        val prefs = context.getSharedPreferences("p06_omni_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = SecureCredentialStore(prefs).apply {
            savePaidGeminiKey("AIzaSyDummyPaidGeminiKeyForRoutingTest")
        }
        var storyboardReached = false
        val storyboard = StoryboardMp4Renderer(
            context = context,
            imageRouter = ImageProviderRouter(context, store, { "" }),
            credentialStore = store,
            gatewayBaseUrlProvider = { "" },
            keyframeGenerator = { _, _, _ ->
                storyboardReached = true
                Result.failure(IllegalStateException("Entered Path B directly without Omni"))
            }
        )
        val router = VideoProviderRouter(
            context = context,
            credentialStore = store,
            storyboardRenderer = storyboard,
            gatewayBaseUrlProvider = { "" }
        )
        val plan = CinemaProductionPlan(
            title = "Omni Gate Check",
            detectedLanguage = "en-US",
            visualStyleLock = "cinematic",
            scenes = listOf(CinemaScene(1, 5, "Desert dune sunset", CameraMotion.PUSH_IN, "", ""))
        )
        val stages = mutableListOf<String>()
        router.routeAndRender(
            plan = plan,
            aspectRatio = "16:9",
            durationSeconds = 5,
            onStage = { _, _, msg -> stages.add(msg) }
        )
        assertTrue("Expected direct Path B entry", storyboardReached)
        assertFalse(
            "Expected Gemini Omni stage to be skipped by default",
            stages.any { it.contains("Gemini Omni", ignoreCase = true) }
        )
    }

    @Test
    fun p1_8_storyboardDurationCapCheckpointReuseAndCancellationCleanupWork() = runBlocking {
        assertEquals(4, StoryboardMp4Renderer.maxUniqueKeyframesForDurationSec(60, 12))
        assertEquals(6, StoryboardMp4Renderer.maxUniqueKeyframesForDurationSec(180, 36))
        assertEquals(10, StoryboardMp4Renderer.maxUniqueKeyframesForDurationSec(600, 120))

        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("p18_ckpt_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = SecureCredentialStore(prefs)
        val imageRouter = ImageProviderRouter(context, store, { "" })

        val retryJobId = "job_retry_${System.nanoTime()}"
        val resumeDir = File(context.cacheDir, "chronos_resume/$retryJobId").apply { mkdirs() }
        val ckpt0 = File(resumeDir, "keyframe_0.img")
        val tinyBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.DKGRAY) }
        FileOutputStream(ckpt0).use { tinyBmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
        tinyBmp.recycle()

        val calledPrompts = mutableListOf<String>()
        val renderer = StoryboardMp4Renderer(
            context = context,
            imageRouter = imageRouter,
            credentialStore = store,
            gatewayBaseUrlProvider = { "" },
            keyframeGenerator = { bp, _, _ ->
                calledPrompts.add(bp.masterPromptEn)
                Result.failure(RuntimeException("Simulated failure on second keyframe"))
            }
        )
        val plan = CinemaProductionPlan(
            title = "Checkpoint Retry",
            detectedLanguage = "en-US",
            visualStyleLock = "cinematic",
            scenes = listOf(
                CinemaScene(1, 5, "UNIQUE_SCENE_ZERO", CameraMotion.PUSH_IN, "", ""),
                CinemaScene(2, 5, "UNIQUE_SCENE_ONE", CameraMotion.PAN_RIGHT, "", "")
            )
        )

        try {
            // Scene 0 has a valid checkpoint -> keyframeGenerator MUST NOT be called for UNIQUE_SCENE_ZERO
            renderer.render(
                plan = plan,
                aspectRatio = "16:9",
                jobId = retryJobId,
                onStage = { _, _, _ -> }
            )
            assertFalse("Expected cached keyframe_0.img to skip regeneration", calledPrompts.contains("UNIQUE_SCENE_ZERO"))
            assertTrue("Expected uncached keyframe_1 to invoke generator", calledPrompts.contains("UNIQUE_SCENE_ONE"))
            assertTrue("Expected resumeDir preserved when mid-render fails", resumeDir.exists())
        } finally {
            resumeDir.deleteRecursively()
        }

        // Cancelled job deletes its resume directory immediately
        val cancelJobId = "job_cancel_${System.nanoTime()}"
        val cancelDir = File(context.cacheDir, "chronos_resume/$cancelJobId").apply { mkdirs() }
        File(cancelDir, "keyframe_0.img").writeBytes(byteArrayOf(1, 2, 3))
        val jobStore = CarbonVideoJobStore(context)
        jobStore.upsert(
            CarbonVideoJob(
                jobId = cancelJobId,
                localJobId = cancelJobId,
                prompt = "Cancel test",
                provider = "carbon_storyboard",
                modelId = "4d-director",
                mode = CarbonExecutionMode.FREE_DIRECTOR_STORYBOARD_MODE,
                status = CarbonJobStatus.QUEUED
            )
        )
        jobStore.markCancelled(cancelJobId)
        try {
            val cancelRes = renderer.render(
                plan = plan,
                aspectRatio = "16:9",
                jobId = cancelJobId,
                onStage = { _, _, _ -> }
            )
            assertTrue(cancelRes.isFailure)
            assertFalse("Cancelled job must delete chronos_resume directory", cancelDir.exists())
        } finally {
            cancelDir.deleteRecursively()
            jobStore.deleteByAnyId(cancelJobId)
        }
    }

    @Test
    fun p1_9_batchDetectActiveContentBounds_trackOffsetsSync_andJobTokenSerialization() {
        val w = 160
        val h = 120
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    pixels[y * w + x] = when {
                        y < 10 || y >= h - 10 -> Color.BLACK
                        x < 12 || x >= w - 12 -> Color.WHITE
                        else -> Color.rgb((x * 7) and 0xFF, (y * 11) and 0xFF, ((x + y) * 5) and 0xFF)
                    }
                }
            }
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            val bounds = StoryboardMp4Renderer.detectActiveContentBounds(bmp)
            assertTrue("Expected top letterbox trimmed >= 10 (was ${bounds.top})", bounds.top >= 10)
            assertTrue("Expected bottom letterbox trimmed <= ${h - 10} (was ${bounds.bottom})", bounds.bottom <= h - 10)
            assertTrue("Expected left bar trimmed >= 12 (was ${bounds.left})", bounds.left >= 12)
            assertTrue("Expected right bar trimmed <= ${w - 12} (was ${bounds.right})", bounds.right <= w - 12)
        } finally {
            bmp.recycle()
        }

        // Verify 10-chapter PTS advancement keeps videoOffsetUs == audioOffsetUs with 0 cumulative drift
        var vOff = 0L
        var aOff = 0L
        repeat(10) {
            val (nextV, nextA) = VideoRenderPipeline.computeNextChapterTrackOffsetsUs(
                currentVideoOffsetUs = vOff,
                maxVideoPtsChapterUs = 59_958_333L,
                currentAudioOffsetUs = aOff,
                maxAudioPtsChapterUs = 59_978_666L
            )
            assertEquals("Expected zero cumulative A/V offset drift per chapter", nextV, nextA)
            assertTrue("Expected strictly forward monotonic offset", nextV > vOff + 59_958_333L)
            vOff = nextV
            aOff = nextA
        }

        // CarbonVideoJob JSON roundtrip preserves job_token
        val job = CarbonVideoJob(
            jobId = "vj_tok_1",
            provider = "huggingface",
            modelId = "Lightricks/LTX-2.5",
            mode = CarbonExecutionMode.LIVE_VIDEO_RENDER,
            status = CarbonJobStatus.QUEUED,
            jobToken = "vjt1_signed_hmac_value"
        )
        val roundtripped = CarbonVideoJob.fromJson(job.toJson())
        assertEquals("vjt1_signed_hmac_value", roundtripped.jobToken)
    }

    class TestMediaContentProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = when (uri.lastPathSegment) {
            "mime_png" -> "image/png"
            "display_webp" -> null
            else -> null
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            if (uri.lastPathSegment == "display_webp") {
                val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME))
                cursor.addRow(arrayOf("hero_frame.webp"))
                return cursor
            }
            return null
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            val dir = sourceDir ?: return null
            val f = File(dir, uri.lastPathSegment ?: "blob.bin")
            if (!f.exists()) f.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6))
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            var sourceDir: File? = null
        }
    }
}
