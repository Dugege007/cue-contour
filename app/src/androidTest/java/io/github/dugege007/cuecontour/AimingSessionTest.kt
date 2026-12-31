package io.github.dugege007.cuecontour

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.AimingSession
import io.github.dugege007.cuecontour.capture.PreviewStream
import io.github.dugege007.cuecontour.capture.ScanState
import io.github.dugege007.cuecontour.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AimingSessionTest {
    @Test
    fun scanOwnerRequiresSameStreamRoundAndProfileAndRejectsPickerAndPauseCallbacks() {
        val owner = ScanState()
        val stream = PreviewStream()
        val other = PreviewStream()
        val first = TableProfiles.STUDY
        val second = TableProfiles.HUACAI
        fun rig() = AimingRig(scene=MeasuredPreview(owner.aimingKey(stream,1)))
        val old = rig()
        val ticket = requireNotNull(owner.requestImport())
        old.ready()
        assertFalse(owner.beginAiming(stream,first,old.session))
        val measured = rig()
        assertFalse(owner.beginAiming(stream,first,measured.session))
        val view = measured.ready()
        assertFalse(owner.beginAiming(stream,second,measured.session))
        assertFalse(owner.beginAiming(other,first,measured.session))
        assertTrue(owner.beginAiming(stream,first,measured.session))
        assertNull(owner.requestImport())
        owner.importPhoto(ticket,first) { error("旧选图不应读取") }
        assertSame(measured.session,owner.liveAim(stream,first))
        assertNull(owner.liveAim(null,first))
        assertNull(owner.liveAim(other,first))
        assertNull(owner.liveAim(stream,second))
        val delayed = rig().apply { ready() }
        owner.pause()
        assertNull(owner.aiming)
        assertFalse(view.valid(measured.scene.now))
        assertFalse(owner.beginAiming(stream,first,delayed.session))
        val current = rig().apply { ready() }
        assertTrue(owner.beginAiming(stream,first,current.session))
        owner.newTable(false)
        assertTrue(current.session.ended)
        assertNull(owner.aiming)
        assertEquals(2,owner.round.number)
        val another = rig().apply { ready() }
        assertTrue(owner.beginAiming(stream,first,another.session))
        owner.setProfile(second)
        assertNull(owner.aiming)
        assertTrue(another.session.ended)
        assertFalse(owner.beginAiming(stream,first,rig().apply { ready() }.session))
    }

    @Test
    fun delayedResultsOldGesturesAndNewLayoutWithSameNumbersNeverReplaceTheOption() {
        with(AimingRig()) {
            val view = ready(false)
            val q1 = session.request
            val result = q1.solve()
            val overlap = requireNotNull(view.pick(ImagePoint(256.0,264.0),24.0,scene.now) as? BallPick.Confirm)
            assertEquals(BallPick.Select(BallGroup.STRIPE),session.choose(view,screen(blue),24.0))
            val q2 = session.request
            assertEquals(BallPick.Select(BallGroup.SOLID),session.choose(view,screen(red),24.0))
            val fresh = session.request
            assertFalse(session.confirm(q1,overlap,blue))
            assertFalse(session.submit(q1,result))
            assertFalse(session.submit(q2,q2.solve()))
            assertFalse(session.submit(fresh,result))
            assertFalse(session.submit(fresh,fresh.solve().copy(layout=ConfirmedLayout(scene.table,layout.balls))))
            assertTrue(session.submit(fresh,fresh.solve()))
            assertFalse(session.submit(fresh,fresh.solve()))
            session.show(HudMode.AIM)
            assertEquals(HudMode.AIM,session.mode)
            val choices = requireNotNull(session.analysis)
            val route = choices.plans.indexOfFirst { it.pocketId == PocketId.TOP_LEFT }
            assertTrue(route >= 0)
            session.route(choices,route)
            val shot = requireNotNull(view.projectShot(choices,session.index,HudStyle(HudMode.AIM,true,true,1.6),scene.now))
            assertTrue(requireNotNull(shot.stance(scene.now)).eligible)
            assertTrue(shot.strokes.any { it.mark == ShotMark.CUE })
            assertTrue(shot.strokes.any { it.mark == ShotMark.GHOST })
            val selected = session.currentPlan
            session.route(result,route+1)
            assertSame(selected,session.currentPlan)
            // 跳过一次无效位姿回调。恢复时仍要重新确认两次球心。
            next(sample=false,aligned=false)
            assertFalse(session.confirm(fresh,overlap,blue))
            assertEquals(BallPick.None,session.choose(view,screen(blue),24.0))
            assertNull(next(sample=false))
            assertNull(next())
            assertNotNull(next())
            assertFalse(shot.valid(scene.now))
            assertSame(selected,session.currentPlan)
            val last = requireNotNull(session.observed)
            offset = 110_000_000
            assertEquals(BallPick.None,session.choose(last,screen(blue),24.0))
            assertFalse(session.confirm(fresh,overlap,blue))
            assertSame(fresh,session.request)
        }
    }

    @Test
    fun movingEvenWhileLostEndsTheShotAndOnlySharedSourceCanOfferAiming() {
        with(AimingRig()) {
            val view = ready()
            scene.recording = true
            lease.realign()
            assertNull(session.observe(witness(true)))
            assertTrue(session.ended && session.moving)
            assertNull(session.analysis)
            assertFalse(session.accepts(view,scene.now))
            assertNull(next())
            assertTrue(scene.recording)
            scene.recording = false
            val exclusive = scene.start(shared=false)
            assertThrows(IllegalArgumentException::class.java) {
                AimingSession(exclusive,layout,{ scene.now })
            }
            val second = scene.start()
            assertThrows(IllegalArgumentException::class.java) {
                AimingSession(second,ConfirmedLayout(TableProfiles.HUACAI.table,layout.balls),{ scene.now })
            }
        }
    }
}
