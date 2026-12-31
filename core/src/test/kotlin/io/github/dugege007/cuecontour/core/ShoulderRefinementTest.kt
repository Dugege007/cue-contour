package io.github.dugege007.cuecontour.core

import kotlin.test.*

class ShoulderRefinementTest {
    @Test
    fun repeatedCameraDoesNotFinishAnIncompleteScanAndAllTwelveEndsUseTheSameMeasurement() {
        for (width in listOf(1260.0,1270.0)) with(ShoulderRig(surveyedShape(width))) {
            for (id in RailId.entries) for (start in listOf(true,false)) {
                val side = ShoulderSite(id,start)
                val old = requireNotNull(side.jaw(shape))
                val fit = open(side)
                val a = frame(5)
                val read = trace(a,side,bad=true)
                assertEquals(RefinementStep.RECORDED,fit.observe(a,read,a.stampNs))
                assertEquals(RefinementStep.REPEATED,fit.observe(a,read,a.stampNs))
                val similar = frame(17)
                assertEquals(RefinementStep.REPEATED,fit.observe(similar,trace(similar,side),similar.stampNs))
                assertEquals(1,fit.views)
                assertEquals(RefinementStep.NEED_VIEW,fit.freeze().step)
                val b = frame(71)
                assertEquals(RefinementStep.RECORDED,fit.observe(b,trace(b,side),b.stampNs))
                val trial = assertNotNull(fit.freeze().trial)
                assertEquals(RefinementStep.FROZEN,fit.observe(b,trace(b,side),b.stampNs))
                val duplicate = frame(62)
                assertEquals(RefinementStep.HOLDOUT,trial.check(duplicate,hold(duplicate,side),duplicate.stampNs).step)
                val reserved = frame(156)
                val result = trial.check(reserved,hold(reserved,side),reserved.stampNs)
                assertEquals(RefinementStep.REVIEW,result.step)
                val verified = assertNotNull(result.proposal)
                assertEquals(2,verified.summary.views)
                assertEquals(2,verified.summary.coverage.sectors.countOneBits())
                assertEquals(setOf(id),verified.next.changedRails(shape))
                val next = requireNotNull(side.jaw(verified.next))
                assertEquals(old.tangent.mm+.8,next.tangent.mm,1e-6)
                assertEquals(old.radius.mm-.3,next.radius.mm,1e-6)
                assertEquals(Evidence.FIT,next.tangent.source)
                assertEquals(old,side.jaw(shape))
                assertEquals(side.neighbour.jaw(shape),side.neighbour.jaw(verified.next))
                assertTrue(verified.summary.after.maxMm < 1e-6)
                assertEquals(RefinementStep.STALE,trial.check(reserved,hold(reserved,side),reserved.stampNs).step)
                val newFit = open(side,verified.summary.coverage.sectors)
                val sameDirection = frame(8)
                assertEquals(RefinementStep.REPEATED,
                    newFit.observe(sameDirection,trace(sameDirection,side),sameDirection.stampNs))
            }
        }
    }

    @Test
    fun heldFocusNeighbourGlobalAndBallRegressionsRejectAndCannotBeRetriedAgainstDifferentTruth() {
        with(ShoulderRig()) {
            fun attempt(
                tangent: Double = .8, radius: Double = -.3, check: (TrackedFrame) -> ShoulderHoldout,
            ): ShoulderEvaluation {
                val fit = open()
                for (angle in listOf(-80,16)) {
                    val f = frame(angle)
                    assertEquals(RefinementStep.RECORDED,
                        fit.observe(f,trace(f,tangent=tangent,radius=radius),f.stampNs))
                }
                val trial = assertNotNull(fit.freeze().trial)
                val hold = frame(100)
                val result = trial.check(hold,check(hold),hold.stampNs)
                val other = frame(170)
                assertEquals(RefinementStep.STALE,trial.check(other,hold(other),other.stampNs).step)
                return result
            }
            val noise = attempt(.08,.0) { hold(it,tangent=.08,radius=.0) }
            assertEquals(RefinementStep.NO_GAIN,noise.step)
            assertNull(noise.proposal)
            for (r in listOf(
                attempt { hold(it,tangent=-.7) },attempt { hold(it,neighbour=1.3) },
                attempt { hold(it,railShiftPx=1.7) },attempt { hold(it,ballShiftMm=2.2) },
            )) {
                assertEquals(RefinementStep.REGRESSION,r.step)
                assertNull(r.proposal)
            }
            val bounded = assertNotNull(attempt(1.6,.0) { hold(it,tangent=1.6,radius=.0) }.proposal)
            val delta = requireNotNull(site.jaw(bounded.next)).tangent.mm-requireNotNull(site.jaw(shape)).tangent.mm
            assertEquals(1.0,delta,1e-6)
            assertSame(site.jaw(shape)!!.radius,site.jaw(bounded.next)!!.radius)
            val radiusOnly = assertNotNull(attempt(.03,.62) { hold(it,tangent=.03,radius=.62) }.proposal)
            assertSame(site.jaw(shape)!!.tangent,site.jaw(radiusOnly.next)!!.tangent)
            assertEquals(2,radiusOnly.summary.views)
        }
    }

    @Test
    fun hiddenWrongRevisionScaleChangedClothMovedDeskAndLocksNeverUpdateTheOldShape() {
        with(ShoulderRig()) {
            val wrong = frame(10,other=true)
            assertNull(ShoulderRefinement.open(match,wrong,wrong.stampNs,site))
            val stale = frame(30,scan=key.copy(targetEpoch=12))
            assertNull(ShoulderRefinement.open(match,stale,stale.stampNs,site))
            val fit = open()
            val hidden = frame(50,hidden=true)
            assertEquals(RefinementStep.HIDDEN,fit.observe(hidden,trace(hidden),hidden.stampNs))
            val next = frame(70)
            assertEquals(RefinementStep.STALE,fit.observe(hidden,trace(hidden),next.stampNs))
            assertEquals(RefinementStep.UNCERTAIN,
                fit.observe(next,trace(next,source=source(next).copy(sharpness=.2)),next.stampNs))
            assertEquals(0,fit.views)
            val cases = mapOf(TableChange.CLOTH to RefinementStep.CLOTH,TableChange.RELOCATED to RefinementStep.REALIGN,
                TableChange.REPAIR to RefinementStep.REPAIR,TableChange.NONE to RefinementStep.SCALE)
            for ((event,why) in cases) {
                val collector = open()
                val f = frame(50)
                val src = source(f).copy(change=event,widthMm=if (event == TableChange.NONE) 1270.0 else 1260.0)
                assertEquals(why,collector.observe(f,trace(f,source=src),f.stampNs))
                assertEquals(why,collector.freeze().step)
            }
            val large = frame(115)
            assertEquals(RefinementStep.REPAIR,fit.observe(large,trace(large,tangent=3.2),large.stampNs))
            val j = requireNotNull(site.jaw(shape))
            val pinned = site.withJaw(shape,j.copy(radius=j.radius.copy(locked=true)))
            with(ShoulderRig(pinned)) {
                val blocked = open()
                val sample = frame(37)
                assertEquals(RefinementStep.LOCKED,blocked.observe(sample,trace(sample),sample.stampNs))
                assertEquals(0,blocked.views)
                assertEquals(j.radius.mm,site.jaw(pinned)!!.radius.mm)
            }
        }
    }

    @Test
    fun aSingleBadViewCannotDriveTheThreeOrFiveViewDecision() {
        with(ShoulderRig()) {
            for (count in listOf(1,3,5)) {
                val fit = open()
                for ((i,a) in listOf(-141,-85,-20,36,92).take(count).withIndex()) {
                    val f = frame(a)
                    assertEquals(RefinementStep.RECORDED,fit.observe(f,
                        trace(f,tangent=if (i == 1) -1.5 else .8,jitter=.03),f.stampNs))
                }
                val result = fit.freeze()
                if (count == 1) {
                    assertNull(result.trial)
                    assertEquals(RefinementStep.NEED_VIEW,result.step)
                } else {
                    val f = frame(160)
                    val check = assertNotNull(result.trial).check(f,hold(f,jitter=.02),f.stampNs)
                    val summary = assertNotNull(check.proposal).summary
                    assertEquals(count-1,summary.views)
                    assertTrue(summary.after.maxMm < .05)
                    assertTrue(summary.before.p95Mm > .8)
                }
            }
        }
    }
}
