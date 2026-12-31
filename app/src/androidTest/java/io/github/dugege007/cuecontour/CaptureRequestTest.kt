package io.github.dugege007.cuecontour

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureRequestTest {
    private val source = PreviewStream()
    private fun window() = CaptureRequest(source, 1, choose = true, startNs = 0)

    private fun shot(time: Long, soft: Boolean = false, rotation: Int = 0): FrozenFrame {
        val bitmap = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = 0xff187858.toInt()
        canvas.drawRect(24f, 25f, 455f, 296f, paint)
        for (x in listOf(110f, 232f, 390f)) {
            if (soft) {
                for (i in 1..10) {
                    fun mix(v: Int) = v + (255 - v) * i / 10
                    paint.color = 0xff000000.toInt() or (mix(24) shl 16) or (mix(120) shl 8) or mix(88)
                    canvas.drawCircle(x, 160f, 23f - i, paint)
                }
            } else {
                paint.color = -1
                canvas.drawCircle(x, 160f, 17f, paint)
            }
        }
        return FrozenFrame(bitmap, FrameInfo(time, 480, 320), Origin.STILL, FrameCrop(0,0,480,320,rotation))
    }

    private fun CaptureRequest.put(frame: FrozenFrame): Boolean {
        assertTrue(claim(20))
        assertFalse(claim(21))
        return offer(frame,FrameClarity.measure(frame.photo()))
    }

    @Test
    fun picksTheCrispOriginalOnceAndKeepsTheEarlierOfTwoTies() {
        val q = window()
        val first = shot(1,soft = true)
        val crisp = shot(2)
        assertFalse(q.put(first))
        assertFalse(q.put(crisp))
        assertNull(q.result())
        assertTrue(q.put(shot(3)))
        assertFalse(q.claim(22))
        val picked = requireNotNull(q.result())
        assertSame(crisp.bitmap,picked.bitmap)
        assertEquals(crisp.info,picked.info)
        assertEquals(CaptureRequest.Selection(3,3),picked.selection)
        q.cancel()
        assertNull(q.result())
    }

    @Test
    fun horizonWaitsForTheInFlightPictureAndAnyNeighbourInvalidatesTheEntireWindow() {
        val q = window()
        assertFalse(q.put(shot(1)))
        assertTrue(q.claim(95))
        assertFalse(q.endWindow())
        assertFalse(q.claim(98))
        assertNull(q.result())
        assertTrue(q.offer(shot(2),FrameClarity.Rejected.MULTIPLE))
        assertNull(q.result())
        assertTrue(q.reason().contains("多张桌"))
        val delayed = window()
        assertFalse(delayed.put(shot(1)))
        assertFalse(delayed.claim(CaptureRequest.WINDOW_MS * 1_000_000))
        assertTrue(delayed.endWindow())
        assertEquals(CaptureRequest.Selection(1,1),delayed.result()?.selection)
    }

    @Test
    fun sensorTimeCannotJumpAcrossTheSamplingWindowEvenWithTimelyCallbacks() {
        val limit = CaptureRequest.WINDOW_MS * 1_000_000
        val q = window()
        assertFalse(q.put(shot(10)))
        assertFalse(q.put(shot(10 + limit / 2)))
        assertTrue(q.put(shot(10 + limit)))
        assertNull(q.result())
        assertTrue(q.reason().contains("时序"))
        val valid = window()
        assertFalse(valid.put(shot(10)))
        assertFalse(valid.put(shot(9 + limit)))
        assertTrue(valid.endWindow())
        assertEquals(CaptureRequest.Selection(2,2), valid.result()?.selection)
    }

    @Test
    fun lateOutOfOrderRotatedAndUnreadablePhotosCannotReplaceAnAcceptedCandidate() {
        for (bad in listOf(shot(3),shot(2),shot(4,rotation = 180))) {
            val q = window()
            assertFalse(q.put(shot(3)))
            assertTrue(q.put(bad))
            assertNull(q.result())
        }
        val cancelled = window()
        assertFalse(cancelled.put(shot(1)))
        assertTrue(cancelled.claim(42))
        cancelled.cancel()
        assertFalse(cancelled.offer(shot(2),FrameClarity.measure(shot(2).photo())))
        assertNull(cancelled.result())
        val empty = window()
        assertTrue(empty.claim(1))
        assertFalse(empty.offer(shot(2),FrameClarity.Rejected.NO_EDGES))
        assertTrue(empty.endWindow())
        assertNull(empty.result())
        assertTrue(empty.reason().contains("单拍"))
    }
}
