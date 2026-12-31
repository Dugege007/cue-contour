package io.github.dugege007.cuecontour

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.PreviewRegistration
import io.github.dugege007.cuecontour.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** 同一条模拟取景流。不给设备发起录制，不赋予相机权限。 */
internal class MeasuredPreview(val key: ScanKey = ScanKey("local",1,1)) {
    val table = TableProfiles.STUDY.table
    val nearest = NearestTable(2,120_000_000,.0)
    var recording = false
    val registration = PreviewRegistration(nearest,100_000_000,3.0) { recording }
    var now = 0L
        private set
    lateinit var ticket: TableDecision.Selected
        private set
    val info get() = ticket.mask.info
    val k get() = CameraIntrinsics(info,660.0,660.0,320.0,360.0)

    init { advance(); advance() }

    fun advance(hide: ((Int,Int) -> Boolean)? = null) {
        now += 20_000_000
        val frame = FrameInfo(now,640,720)
        val p = TableMask.polygon(frame,listOf(ImagePoint(.0,.0),ImagePoint(640.0,.0),
            ImagePoint(640.0,720.0),ImagePoint(.0,720.0)))
        val visible = if (hide == null) p else p.retaining { x,y -> !hide(x,y) }
        val seen = TableSight(7,"mm",DistanceBand(830.0,850.0),true,p,visible)
        val selected = nearest.observe(frame,listOf(seen),now)
        if (selected is TableDecision.Selected) ticket = selected
    }

    fun anchor(p: TablePoint): PoseAnchor {
        val d = 2600 - (p.yMm - 1270)*.8
        return PoseAnchor(info,p.atHeight(.0),ImagePoint(320 + 660*(p.xMm-630)/d,360 + 396*(p.yMm-1270)/d))
    }

    fun start(shared: Boolean = true) =
        (registration.begin(key,table,ticket,now,shared) as PreviewRegistration.Result.Open).lease

    fun solve(lease: PreviewRegistration.Lease): PreviewRegistration.Solved? {
        val sample = listOf(TablePoint(.0,330.0),TablePoint(1260.0,330.0),
            TablePoint(.0,2100.0),TablePoint(1260.0,2100.0),
            TablePoint(315.0,.0),TablePoint(945.0,2540.0))
        return lease.solve(ticket,k,sample.map(::anchor),table.pockets.values.map { anchor(it.entry) },now)
    }

    fun screen(turn: Int = 0) = PreviewTransform(info,FrameCrop(0,0,640,720,turn),640,720)
    fun present(lease: PreviewRegistration.Lease, turn: Int = 0) =
        lease.display(ticket,solve(lease),screen(turn),now,oriented=true)
}

@RunWith(AndroidJUnit4::class)
class PreviewRegistrationTest {
    @Test
    fun switchingSourceRejectsOldResultsAndNeverTakesCameraFromActiveRecording() {
        val scene = MeasuredPreview()
        with(scene) {
            val primary = start()
            assertNull(present(primary))
            advance()
            val frame = requireNotNull(present(primary,90))
            val old = requireNotNull(solve(primary))
            recording = true
            val rejected = registration.begin(key,table,ticket,now,sharesRecordingCamera=false)
            assertSame(PreviewRegistration.Result.RecordingConflict,rejected)
            assertSame(frame,primary.current(now))
            assertTrue(recording)
            recording = false
            val second = start(shared=false)
            assertFalse(frame.valid(now))
            assertNull(second.display(ticket,old,screen(),now,true))
            assertNull(present(second))
            advance()
            val fresh = requireNotNull(present(second))
            recording = true
            assertFalse(fresh.valid(now))
            assertNull(second.current(now))
            assertTrue(recording)
            val shared = start()
            assertNull(present(shared))
            advance()
            assertNotNull(present(shared))
            assertNull(shared.display(ticket,null,screen(),now,true,moved=true))
            assertTrue(recording)
            advance()
            assertNull(present(shared))
        }
    }

    @Test
    fun invisibleValidationPointAndExpiredFrameHideProjectionUntilTwoFreshSamples() {
        with(MeasuredPreview()) {
            val lease = start()
            assertNull(present(lease))
            advance()
            val frame = requireNotNull(present(lease))
            val mark = anchor(table.pockets.getValue(PocketId.MIDDLE_LEFT).entry).pixel
            advance { x,y -> x==mark.xPx.toInt() && y==mark.yPx.toInt() }
            assertNull(solve(lease))
            assertNull(present(lease))
            assertFalse(frame.valid(now))
            advance()
            assertNull(present(lease))
            advance()
            val recovered = requireNotNull(present(lease,270))
            assertFalse(recovered.valid(now+110_000_000))
            registration.stop()
            assertNull(lease.current(now))
        }
    }
}
