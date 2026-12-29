package com.bloodaura.workspace.ui

import android.content.res.Resources
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorldArtTest {
    private val resources: Resources = RuntimeEnvironment.getApplication().resources

    @Before fun clearCacheBefore() { WorldPictureCache.clear() }
    @After fun clearCacheAfter() { WorldPictureCache.clear() }

    @Test fun picturesLoadOffMainAndReuseTheCachedBitmap() = runBlocking {
        val caller = Thread.currentThread()
        val bitmap = FakeBitmap(4, 4)
        var decodeThread: Thread? = null
        var decodes = 0
        val decode: (Resources, Int) -> ImageBitmap? = { _, _ ->
            decodes++
            decodeThread = Thread.currentThread()
            bitmap
        }

        val first = loadWorldPicture(resources, 41, decode)
        val second = loadWorldPicture(resources, 41, decode)

        assertSame(bitmap, first)
        assertSame(bitmap, second)
        assertEquals(1, decodes)
        assertNotNull(decodeThread)
        assertNotSame(caller, decodeThread)
    }

    @Test fun concurrentCardsShareOneDecode() = runBlocking {
        val decodes = AtomicInteger()
        val jobs = List(12) {
            async {
                loadWorldPicture(resources, 42) { _, _ ->
                    decodes.incrementAndGet()
                    Thread.sleep(20)
                    FakeBitmap(16, 16)
                }
            }
        }
        val images = jobs.awaitAll()
        assertEquals(1, decodes.get())
        images.forEach { assertSame(images.first(), it) }
    }

    @Test fun cancelledDecodeIsNotTreatedAsMissingArt() {
        assertThrows(CancellationException::class.java) {
            runBlocking { loadWorldPicture(resources, 43) { _, _ -> throw CancellationException() } }
        }
        assertNull(WorldPictureCache.get(43))
    }

    @Test fun cacheEvictsLeastRecentlyUsedPicturesToBoundMemory() {
        val pictures = (1..6).associateWith { FakeBitmap(512, 512) } // 1 MiB each.
        pictures.forEach { (key, bitmap) -> WorldPictureCache.put(key, bitmap) }
        assertNotNull(WorldPictureCache.get(1)) // Make the first entry recently used.
        val newest = FakeBitmap(512, 512)
        WorldPictureCache.put(7, newest)

        assertNull(WorldPictureCache.get(2))
        assertSame(pictures.getValue(1), WorldPictureCache.get(1))
        assertSame(newest, WorldPictureCache.get(7))
    }

    private class FakeBitmap(override val width: Int, override val height: Int) : ImageBitmap {
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override fun prepareToDraw() = Unit
        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit
    }
}
