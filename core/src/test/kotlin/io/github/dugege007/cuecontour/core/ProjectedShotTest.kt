package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class ProjectedShotTest {
    @Test fun overlappingReflectedStripsHaveOnlyOneVisibleLayerPerPixel() {
        with(AimFixture(lateral = .95)) {
            val frame = frame()
            val aim = requireNotNull(CueAim.solve(TablePoint(800.0, 1549.6),
                TablePoint(1100.0, 1030.0 - table.ballDiameterMm), TablePoint(1100.0, 700.0), table.ballDiameterMm))
            val wall = TablePoint(table.widthMm - r, 1030.0)
            val first = CueLeg(aim.ghost, wall, 0.0)
            val second = CueLeg(wall, TablePoint(wall.xMm - (300 - first.lengthMm), 1030.0), first.lengthMm)
            val layers = listOf(first, second).map {
                assertNotNull(ClothRibbon.project(frame, aim, FrameInk(frame), time, it, 300.0))
            }
            val mid = screen(frame, TablePoint(1165.7, 1030.0), 0.0)
            fun alpha() = layers.map { it.opacity(mid.xPx.toInt(), mid.yPx.toInt()) }
            val before = alpha()
            assertTrue(before.all { it > 0 })
            ClothRibbon.disjoin(layers)
            assertEquals(listOf(before.first(), 0), alpha())
            assertEquals(.193, alpha().sum() / 255.0, .01)
        }
    }

    @Test fun outgoingLegUsesTheSelectedProjectionAndHasNoStaleFallback() {
        val balls = AimFixture.practice.toMutableList()
        balls[0] = balls[0].copy(center = TablePoint(180.0, 980.0))
        with(AimFixture(balls = balls)) {
            val current = ready()
            val guide = draw(current, HudMode.CONTACT)
            val path = assertNotNull(guide.travel)
            val leg = path.legs.single()
            assertTrue(leg.end.yMm > leg.start.yMm)
            val leaving = guide.strokes.filter { it.mark == ShotMark.TRAVEL }
            assertTrue(leaving.isNotEmpty())
            assertTrue(leaving.all { it.startAlpha <= .5 && it.startAlpha > it.endAlpha && it.endAlpha >= .0 })
            assertTrue(leaving.zipWithNext().all { (a, b) -> a.endAlpha + 1e-8 >= b.startAlpha })
            assertTrue(guide.strokes.filter { it.mark == ShotMark.DASH }.all { it.startAlpha == 1.0 && it.endAlpha == 1.0 })
            assertTrue(guide.travelRibbons.isEmpty())
            val band = draw(current, HudMode.CONTACT, strip = true)
            val mid = screen(current.frame,leg.start + (leg.end - leg.start) * .5,0.0)
            val strip = band.travelRibbons.single()
            assertEquals(.11, strip.opacity(mid.xPx.toInt(),mid.yPx.toInt()) / 255.0, .015)
            assertTrue(strip.pixels(0x98FFDA).all { it ushr 24 <= 56 })
            assertTrue(band.strokes.none { it.mark == ShotMark.TRAVEL })
            assertNull(draw(current,HudMode.TARGET).travel)
            assertNull(draw(current,HudMode.CONTACT, contact = false).travel)
            val off = HudStyle(HudMode.AIM,true,false,1.0,null)
            assertNull(assertNotNull(current.projectShot(result,planIndex,off,time)).travel)
            live = false
            assertFalse(guide.valid(time))
            assertNull(current.projectShot(result,planIndex,off,time))
        }
    }

    private fun ImagePoint.distance(p: ImagePoint) = hypot(xPx-p.xPx,yPx-p.yPx)

    @Test
    fun shortPathRetainsBothCenterMarksWithoutReusingAnotherLayoutOrLockedTarget() {
        val balls = AimFixture.practice.toMutableList()
        balls[0] = balls[0].copy(center=TablePoint(781.0,1270.0))
        with(AimFixture(balls=balls,lateral=.95)) {
            val now = ready()
            val style = HudStyle(HudMode.ROUTE,true,false,1.0)
            val view = assertNotNull(now.projectShot(result,planIndex,style,time))
            val path = assertNotNull(view.aim)
            assertTrue(path.ghost.distanceTo(path.cue) in 1.0..r)
            val marks = view.dots.filter { it.mark == ShotMark.END }
            assertEquals(2,marks.size)
            assertTrue(screen(now.frame,path.cue).distance(marks.first().at) < .5)
            assertTrue(screen(now.frame,path.ghost).distance(marks.last().at) < .5)
            assertNull(now.projectShot(result.copy(layout=ConfirmedLayout(table,balls)),planIndex,style,time))
            assertNull(now.projectShot(result,-1,style,time))
            assertNull(now.projectShot(result,result.plans.size,style,time))
            val plan = result.plans[planIndex]
            val wrong = result.copy(plans=listOf(plan.copy(ghostCenter=path.cue)))
            assertNull(now.projectShot(wrong,0,style,time))
            assertNull(now.projectShot(result.copy(group=BallGroup.STRIPE),planIndex,style,time))
            assertNull(now.projectShot(result.copy(clearConfirmed=true),planIndex,style,time))
            for (stale in listOf(plan.copy(cutAngleDeg=80.0),plan.copy(firstEdge=plan.lastEdge),
                plan.copy(pocketId=PocketId.MIDDLE_LEFT),plan.copy(dropPoint=plan.firstEdge))) {
                assertNull(now.projectShot(result.copy(plans=listOf(stale)),0,style,time))
            }
            val stripe = balls.single { it.kind == BallKind.STRIPE }
            assertFalse(now.visible(stripe.copy(center=path.cue),time))
        }
    }

    @Test
    fun endpointsAndContactUseBallHeightButRibbonUsesActualClothInEveryOrientation() {
        for (rotation in listOf(0,90,180,270)) for (flip in listOf(false,true))
            with(AimFixture(turn=rotation,mirror=flip,zoom=flip)) {
                val now = ready()
                val f = now.frame
                val targets = draw(now,HudMode.TARGET)
                assertTrue(targets.strokes.any { it.mark == ShotMark.CUE })
                assertTrue(targets.strokes.any { it.mark == ShotMark.SELECTED })
                assertTrue(targets.strokes.any { it.mark == ShotMark.ARROW })
                assertTrue(targets.dots.isEmpty())
                val route = draw(now,HudMode.ROUTE)
                val aim = assertNotNull(route.aim)
                assertTrue(route.strokes.any { it.mark == ShotMark.CENTER })
                assertTrue(route.strokes.any { it.mark == ShotMark.BOUNDARY })
                assertTrue(route.strokes.any { it.mark == ShotMark.POCKET })
                val contact = route.dots.single { it.mark == ShotMark.CONTACT }
                assertTrue(screen(f,aim.contact).distance(contact.at) < .5)
                val dashes = route.strokes.filter { it.mark == ShotMark.DASH }
                assertTrue(dashes.size > 4)
                assertTrue(screen(f,aim.cue).distance(dashes.first().line.from) < .5)
                assertTrue(screen(f,aim.cue,.0).distance(dashes.first().line.from) > 5)
                assertNull(route.ribbon)
                val ribbon = draw(now,HudMode.AIM,strip=true)
                assertTrue(ribbon.strokes.none { it.mark == ShotMark.DASH })
                assertTrue(ribbon.strokes.any { it.mark == ShotMark.GHOST })
                assertTrue(ribbon.stance(time)!!.eligible)
                assertEquals(route.plan,ribbon.plan)
                assertEquals(aim.thickness,ribbon.aim!!.thickness)
                val strip = assertNotNull(ribbon.ribbon)
                fun alpha(p: TablePoint): Int {
                    val point = screen(f,p,.0)
                    return strip.opacity(point.xPx.toInt(),point.yPx.toInt())
                }
                val center = aim.cue+(aim.ghost-aim.cue)*.5
                assertTrue(alpha(center) in 53..59)
                assertTrue(alpha(center+Vec(.0,r-3)) > 25)
                assertEquals(0,alpha(center+Vec(.0,r+3)))
                assertEquals(0,alpha(aim.ghost))
                val hidden = draw(now,HudMode.ROUTE,contact=false)
                assertTrue(hidden.dots.isEmpty())
                assertTrue(hidden.strokes.none { it.mark == ShotMark.GHOST || it.mark == ShotMark.DASH })
                assertEquals(route.plan,hidden.plan)
                for (b in balls) {
                    val choice = now.pick(screen(f,b.center),24.0,time)
                    when (b.kind) {
                        BallKind.CUE -> assertEquals(BallPick.Cue,choice)
                        BallKind.EIGHT -> assertEquals(BallPick.None,choice)
                        else -> assertEquals(BallPick.Select(requireNotNull(b.kind.playingGroup())),choice)
                    }
                }
            }
    }

    @Test
    fun backSurfaceIsHiddenAndSphericalRimIsTangentToTheOpticalRay() {
        with(AimFixture(sign=-1)) {
            val current = ready()
            val camera = current.frame.camera
            val view = draw(current,HudMode.AIM)
            assertFalse(view.stance(time)!!.eligible)
            assertTrue(view.dots.none { it.mark == ShotMark.CONTACT })
            val center = requireNotNull(view.aim).target.atHeight(r)
            val contour = camera.silhouette(center,r,72)
            assertEquals(72,contour.size)
            for (p in contour) {
                assertEquals(r,(p-center).length,1e-7)
                assertEquals(.0,(camera.eye-p).dot(p-center),1e-7)
            }
        }
    }

    @Test
    fun oneHiddenRowCutsBothGuidesAndTheBackOfTheCueIsRound() {
        val first = AimFixture()
        val active = first.ready()
        val aim = requireNotNull(first.draw(active,HudMode.AIM).aim)
        val center = aim.cue+(aim.ghost-aim.cue)*.5
        val yCloth = first.raw(center,.0).yPx.toInt()
        val yBall = first.raw(center).yPx.toInt()
        with(AimFixture(hide={ _,y -> y == yCloth || y == yBall })) {
            val current = ready()
            val strip = assertNotNull(draw(current,HudMode.ROUTE,true).ribbon)
            val mid = screen(current.frame,center,.0)
            assertEquals(0,strip.opacity(mid.xPx.toInt(),mid.yPx.toInt()))
            for (dash in draw(current,HudMode.CONTACT).strokes.filter { it.mark == ShotMark.DASH }) {
                val a = current.frame.preview.inverse(dash.line.from).yPx
                val b = current.frame.preview.inverse(dash.line.to).yPx
                for (row in listOf(yBall,yCloth)) assertFalse(row+.5 in min(a,b)..max(a,b))
            }
            val clean = FrameInk(current.frame)
            val geom = assertNotNull(ClothRibbon.project(current.frame,aim,clean,time))
            fun sample(x: Double,y: Double): Int {
                val p = screen(current.frame,aim.cue+Vec(x*r,y*r),.0)
                return geom.opacity(p.xPx.toInt(),p.yPx.toInt())
            }
            assertTrue(sample(-.6,.3) in 110..113)
            assertEquals(0,sample(-.9,.9))
            assertEquals(0,sample(-1.25,.0))
            assertTrue(sample(.0,.2) in 110..113)
        }
    }

    @Test
    fun frontBallAlwaysWinsAndCloseEmptyTargetsRequireAnExplicitChoice() {
        val close = AimFixture.practice.toMutableList()
        close[2] = close[2].copy(center=TablePoint(850.0,1340.0))
        with(AimFixture(balls=close)) {
            val current = ready()
            val mid = screen(current.frame,TablePoint(850.0,1305.0))
            val overlap = assertIs<BallPick.Confirm>(current.pick(mid,24.0,time))
            assertEquals(setOf("s","t"),overlap.candidates.map { it.id }.toSet())
            assertEquals(BallPick.None,current.pick(mid,.0,time))
            assertEquals(BallPick.None,current.pick(ImagePoint(5.0,1.0),1000.0,time))
        }
        with(AimFixture(lateral=.05)) {
            val current = ready()
            val behind = screen(current.frame,balls[1].center)
            assertFalse(current.visible(balls[1],time))
            assertEquals(BallPick.Cue,current.pick(behind,60.0,time))
            assertNull(draw(current,HudMode.ROUTE).aim)
        }
    }

    @Test
    fun blockedBallRemainsSelectableUnconfirmedAndStalePositionsNeverRespond() {
        val list = AimFixture.practice + Ball("obstacle",BallKind.STRIPE,TablePoint(500.0,1270.0))
        with(AimFixture(balls=list)) {
            val now = ready()
            val view = draw(now,HudMode.ROUTE)
            assertTrue(view.strokes.any { it.mark == ShotMark.BLOCKED })
            assertTrue(view.strokes.none { it.mark == ShotMark.CENTER })
            assertNull(view.aim)
            assertNull(view.ribbon)
            val p = screen(now.frame,balls[1].center)
            assertEquals(BallPick.Select(BallGroup.SOLID),now.pick(p,20.0,time))
            val lost = assertNotNull(observe(frame(),skip="t"))
            assertEquals(BallPick.None,lost.pick(p,24.0,time))
            assertFalse(view.valid(time))
            assertEquals(BallPick.None,now.pick(p,24.0,time))
            assertEquals(BallPick.None,assertNotNull(observe(frame())).pick(p,24.0,time))
            val back = assertNotNull(observe(frame()))
            assertEquals(BallPick.Select(BallGroup.SOLID),back.pick(p,24.0,time))
            assertNull(observe(frame(),shift=4.0))
            assertTrue(matcher.stopped)
            assertFalse(back.valid(time))
            assertNull(observe(frame()))
        }
        with(AimFixture()) {
            val current = ready()
            val view = draw(current,HudMode.AIM)
            assertNull(observe(frame(),move=true))
            assertFalse(view.valid(time))
            assertNull(view.stance(time))
            assertNull(current.projectShot(result,planIndex,HudStyle(HudMode.AIM,true,true,2.0),time))
        }
    }
}
