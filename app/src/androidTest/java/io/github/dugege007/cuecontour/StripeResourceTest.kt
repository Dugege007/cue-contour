package io.github.dugege007.cuecontour

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.FrozenFrame
import io.github.dugege007.cuecontour.capture.Origin
import io.github.dugege007.cuecontour.capture.StripeStore
import io.github.dugege007.cuecontour.core.FrameInfo
import io.github.dugege007.cuecontour.ui.StripeSettings
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StripeResourceTest {
    @get:Rule val ui = createComposeRule()
    private val file by lazy {
        File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "stripe-${UUID.randomUUID()}.txt")
    }

    @Test
    fun installedApplicationHasAReadableClassificationProfile() {
        assertNotNull(FrozenFrame.calibration)
    }

    @Test
    fun boundedImportRejectsBrokenInputAndKeepsTheLastValue() {
        val store = StripeStore(file)
        assertNull(store.custom)
        store.save(requireNotNull(StripeStore.read("cuecontour-stripe-v1 24\r\n".byteInputStream())))
        assertEquals("cuecontour-stripe-v1 24\n", file.readText())
        assertEquals(24, StripeStore(file).current.whitePercent)
        for (bad in listOf("", "cuecontour-stripe-v1 31", "cuecontour-stripe-v1 21\nmore",
            "cuecontour-stripe-v2 20", "21", "cuecontour-stripe-v1 22\u0000")) {
            assertNull(StripeStore.read(bad.byteInputStream()))
        }
        val huge = ByteArrayInputStream(ByteArray(1024))
        assertNull(StripeStore.read(huge))
        assertEquals(1024 - 33, huge.available())
        // 写入区被占用时，旧值必须仍可从内存和磁盘读回。
        assertTrue(File(file.parentFile, file.name + ".pending").mkdir())
        try {
            store.save(null)
            fail("write should fail")
        } catch (_: IOException) { }
        assertEquals(24, store.current.whitePercent)
        assertEquals(24, StripeStore(file).current.whitePercent)
    }

    @Test
    fun resettingTheProfileKeepsAReviewOnItsOriginalValue() {
        val store = StripeStore(file)
        store.save(requireNotNull(StripeStore.read("cuecontour-stripe-v1 29".byteInputStream())))
        val bitmap = Bitmap.createBitmap(5, 5, Bitmap.Config.ARGB_8888)
        val frame = FrozenFrame(bitmap, FrameInfo(1L, 5, 5), Origin.IMPORT, captured = store.current)
        ui.setContent { StripeSettings(store) }
        ui.onNodeWithText("导入校准文件").assertDoesNotExist()
        ui.onNodeWithText("识球校准", substring = true).performClick()
        ui.onNodeWithText("本机 · 白面分界 29%", substring = true).assertExists()
        ui.onNodeWithText("恢复随包值").performClick()
        ui.waitUntil(timeoutMillis = 5000) {
            ui.onAllNodesWithText("随包 · 白面分界", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("随包 · 白面分界", substring = true).assertExists()
        assertNull(StripeStore(file).custom)
        assertEquals(StripeStore.bundled.whitePercent, StripeStore(file).current.whitePercent)
        assertEquals(29, frame.photo().stripes.whitePercent)
    }
}
