package com.example

import android.graphics.Bitmap
import androidx.work.Data
import androidx.work.testing.TestListenableWorkerBuilder
import com.example.media.ImageGenerationWorker
import com.example.media.VideoGenerationWorker
import com.example.multimodal.image.BoundedBitmapDecoder
import com.example.multimodal.video.CarbonExecutionMode
import com.example.multimodal.video.CarbonJobStatus
import com.example.multimodal.video.CarbonVideoJob
import com.example.multimodal.video.CarbonVideoJobStore
import com.example.multimodal.video.CarbonVideoRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DualTwinHardeningTest {

    @Test
    fun `image and video workers expose getForegroundInfo cleanly for Android 12+ expedited work`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val imgData = Data.Builder().putString(ImageGenerationWorker.KEY_JOB_ID, "img_job_fg_1").build()
        val imgWorker = TestListenableWorkerBuilder<ImageGenerationWorker>(context)
            .setInputData(imgData)
            .build()
        val imgFg = imgWorker.getForegroundInfo()
        assertNotNull(imgFg)
        assertNotNull(imgFg.notification)
        assertTrue(imgFg.notificationId >= 1001)

        val vidData = Data.Builder().putString(VideoGenerationWorker.KEY_JOB_ID, "vid_job_fg_1").build()
        val vidWorker = TestListenableWorkerBuilder<VideoGenerationWorker>(context)
            .setInputData(vidData)
            .build()
        val vidFg = vidWorker.getForegroundInfo()
        assertNotNull(vidFg)
        assertNotNull(vidFg.notification)
        assertTrue(vidFg.notificationId >= 2001)
    }

    @Test
    fun `bounded bitmap decoder computes power of two inSampleSize and deterministically recycles`() {
        assertEquals(1, BoundedBitmapDecoder.computeInSampleSize(0, 0, 2048))
        assertEquals(1, BoundedBitmapDecoder.computeInSampleSize(1024, 768, 2048))
        assertEquals(1, BoundedBitmapDecoder.computeInSampleSize(2048, 1536, 2048))
        assertEquals(2, BoundedBitmapDecoder.computeInSampleSize(4096, 2048, 2048))
        assertEquals(4, BoundedBitmapDecoder.computeInSampleSize(8192, 4096, 2048))
        assertEquals(2, BoundedBitmapDecoder.computeInSampleSize(1024, 3000, 2048))

        val tempBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val resultBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        BoundedBitmapDecoder.recycleIfIntermediate(tempBmp, resultBmp)
        assertTrue("Intermediate bitmap must be recycled", tempBmp.isRecycled)
        assertTrue("Distinct result bitmap must remain usable", !resultBmp.isRecycled)

        val caught = try {
            BoundedBitmapDecoder.withRecycledBitmap(resultBmp) {
                throw IllegalStateException("boom")
            }
        } catch (_: IllegalStateException) {
            true
        }
        assertTrue(caught)
        assertTrue("withRecycledBitmap must recycle even on exception", resultBmp.isRecycled)

        // Verify decodeBoundedFile returns a valid ARGB_8888 bitmap
        val tmpFile = File.createTempFile("bounded_decode_", ".png")
        try {
            val source = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
            BoundedBitmapDecoder.withRecycledBitmap(source) { bmp ->
                FileOutputStream(tmpFile).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 100, fos) }
            }
            val bounds = BoundedBitmapDecoder.readBounds(tmpFile)
            assertEquals(240, bounds.outWidth)
            assertEquals(120, bounds.outHeight)
            val decoded = BoundedBitmapDecoder.decodeBoundedFile(tmpFile, maxEdgePx = 2048)
            assertNotNull(decoded)
            BoundedBitmapDecoder.withRecycledBitmap(decoded!!) { bmp ->
                assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
            }
        } finally {
            tmpFile.delete()
        }
    }

    @Test
    fun `carbon video job store prevents late poll responses from reverting CANCELLED state`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = CarbonVideoJobStore(context)
        val jobId = "cfj1_cancel_race_test_${System.nanoTime()}"
        val localId = "local_cancel_race_${System.nanoTime()}"
        val activeJob = CarbonVideoJob(
            jobId = jobId,
            localJobId = localId,
            provider = "kling",
            modelId = "kling-v2",
            mode = CarbonExecutionMode.LIVE_VIDEO_RENDER,
            status = CarbonJobStatus.RENDERING_FINAL
        )
        store.upsert(activeJob)
        assertEquals(CarbonJobStatus.RENDERING_FINAL, store.findByAnyId(jobId)?.status)

        val repo = CarbonVideoRepository(
            context = context,
            gatewayBaseUrlProvider = { "https://invalid.local" },
            authCredentialProvider = { null },
            jobStore = store
        )
        val cancelRes = repo.cancelVideoJob(jobId)
        assertTrue(cancelRes.isSuccess)
        assertEquals(CarbonJobStatus.CANCELLED, cancelRes.getOrThrow().status)
        assertTrue(store.isCancelled(jobId))
        assertTrue(store.isCancelled(localId))

        // Simulate late poll response arriving with RENDERING_FINAL after local cancel.
        store.upsert(activeJob.copy(status = CarbonJobStatus.RENDERING_FINAL))
        assertEquals(
            "Late poll response must never revert CANCELLED status",
            CarbonJobStatus.CANCELLED,
            store.findByAnyId(jobId)?.status
        )

        // Cleanup sidecar entry
        store.deleteByAnyId(jobId)
    }
}
