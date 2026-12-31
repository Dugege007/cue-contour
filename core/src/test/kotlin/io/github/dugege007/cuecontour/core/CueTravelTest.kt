package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class CueTravelTest {
    private val table = TableProfiles.STUDY.table
    private val d = table.ballDiameterMm
    private fun trace(
        x: Double = 620.0, y: Double = 1030.0, run: Double = 600.0,
        heading: Vec = Vec(.5, -sqrt(.75)), normal: Vec = Vec(0.0, -1.0),
        mode: CueMotion = CueMotion.STUN, blocker: TablePoint? = null,
    ): CueTravel {
        val g = TablePoint(x,y)
        val cue = g - heading.unit * run
        val target = g + normal.unit * d
        val balls = mutableListOf(Ball("c", BallKind.CUE, cue), Ball("t", BallKind.SOLID, target))
        if (blocker != null) balls += Ball("b", BallKind.EIGHT, blocker)
        val aim = assertNotNull(CueAim.solve(cue, target, target + normal * 100.0, d))
        return assertNotNull(aim.travel(ConfirmedLayout(table, balls), mode))
    }

    @Test fun departureFadesFromHalfOfTheMatchingGuideAcrossTheWholeDistance() {
        for (ribbon in listOf(true, false)) {
            val start = if (ribbon) .22 else .50
            assertEquals(start, travelOpacity(0.0, ribbon), 1e-12)
            assertEquals(start * .5, travelOpacity(.5, ribbon), 1e-12)
            assertEquals(0.0, travelOpacity(1.0, ribbon))
            assertTrue((0..100).map { travelOpacity(it / 100.0, ribbon) }
                .zipWithNext().all { (a, b) -> a > b })
        }
    }

    @Test fun stunIsTangentAndMirrorReversesTravel() {
        for (side in listOf(-1,1)) {
            val travel = trace(heading = Vec(side * .5,-sqrt(.75)))
            assertEquals(90.0, assertNotNull(travel.separationDeg), 1e-8)
            val leg = travel.legs.single()
            assertEquals(620.0, leg.start.xMm, 1e-8)
            assertEquals(1030.0, leg.end.yMm, 1e-8)
            assertEquals(620.0 + side * 300, leg.end.xMm, 1e-8)
            assertNull(travel.scratch)
        }
    }

    @Test fun fullStunStopsAndRollUsesFinalDirectionNotAFixedAngle() {
        val stop = trace(heading = Vec(0.0,-1.0))
        assertEquals(TravelEnd.STOP, stop.end)
        assertTrue(stop.legs.isEmpty())
        assertNull(stop.separationDeg)
        val straight = trace(heading = Vec(0.0,-1.0), mode = CueMotion.ROLL)
        assertEquals(730.0, straight.legs.single().end.yMm, 1e-8)
        val rolled = trace(mode = CueMotion.ROLL)
        val leg = rolled.legs.single()
        assertEquals(300.0, leg.lengthMm, 1e-8)
        assertEquals(atan(7 / (2 * sqrt(3.0))) * 180 / PI, assertNotNull(rolled.separationDeg), 1e-7)
    }

    @Test fun reboundUsesOnlyTheRemainingBudgetAndTheBallCenterBoundary() {
        val travel = trace(x = 1100.0)
        val (a, b) = travel.legs
        assertEquals(table.widthMm - d / 2, a.end.xMm, 1e-7)
        assertEquals(a.end, b.start)
        assertEquals(a.lengthMm, b.beforeMm, 1e-8)
        assertTrue(b.end.xMm < b.start.xMm)
        assertEquals(300.0, a.lengthMm + b.lengthMm, 1e-8)
        val exact = trace(x = table.widthMm - d / 2 - 300)
        assertEquals(TravelEnd.RAIL, exact.end)
        assertEquals(1, exact.legs.size)
        val wall = trace(x = table.widthMm - d / 2)
        assertTrue(wall.legs.single().end.xMm < wall.legs.single().start.xMm)
    }

    @Test fun obliqueReflectionReversesOnlyTheNormal() {
        val travel = trace(x = 1110.0, heading = Vec(.94,-.34), normal = Vec(.6,-.8))
        val (a,b) = travel.legs
        val u = (a.end - a.start).unit
        val v = (b.end - b.start).unit
        assertEquals(-u.x,v.x,1e-7)
        assertEquals(u.y,v.y,1e-7)
        assertEquals(300.0,travel.legs.sumOf { it.lengthMm },1e-7)
    }

    @Test fun pocketJawAndInterveningBallsAreDistinct() {
        val pocket = trace(x = 920.0,y = 1270.0,run = 1000.0)
        assertEquals(PocketId.MIDDLE_RIGHT, pocket.scratch)
        assertEquals(TravelEnd.POCKET, pocket.end)
        assertFalse(pocket.beyond)
        assertEquals(1308.0,pocket.legs.single().end.xMm,1e-7)
        val short = trace(x = 920.0,y = 1270.0)
        assertTrue(short.beyond)
        assertEquals(PocketId.MIDDLE_RIGHT, short.scratch)
        assertEquals(300.0,short.legs.single().lengthMm,1e-7)
        val jaw = trace(x = 920.0,y = 1304.0,run = 1000.0)
        assertEquals(TravelEnd.JAW, jaw.end)
        assertTrue(jaw.legs.single().end.xMm < 1260)
        val obstructed = trace(x = 920.0,y = 1270.0,run = 1000.0,blocker = TablePoint(1150.0,1270.0))
        assertNull(obstructed.scratch)
        assertEquals(TravelEnd.BALL, obstructed.end)
        assertEquals(1150.0 - d,obstructed.legs.single().end.xMm,1e-7)
    }

    @Test fun scratchAfterBankAndDirectCornerHit() {
        // 右库反射后瞄向左中袋；预算只够看到反射，末段延长仍有风险。
        val bank = trace(x=1100.0, y=1270.0 + (table.widthMm - d / 2 - 1100.0 + table.widthMm - d / 2) / 2,
            normal=Vec(-.5,-1.0),heading=Vec(.25,-1.0),run=480.0)
        assertEquals(2,bank.legs.size)
        assertTrue(bank.beyond)
        assertEquals(PocketId.MIDDLE_LEFT,bank.scratch)
        val corner = trace(x=1060.0,y=200.0,normal=Vec(-1.0,-1.0),heading=Vec(0.0,-1.0),run=800.0)
        assertEquals(PocketId.TOP_RIGHT, corner.scratch)
        assertEquals(TravelEnd.POCKET,corner.end)
    }

    @Test fun staleOrMismatchedTableAndBallAreRejected() {
        val g = TablePoint(500.0, 1000.0)
        val straight = assertNotNull(CueAim.solve(TablePoint(500.0, 1500.0), g + Vec(0.0, -d),
            TablePoint(500.0,0.0),d))
        val occupied = listOf(Ball("c",BallKind.CUE,straight.cue), Ball("t",BallKind.SOLID,straight.target),
            Ball("b",BallKind.EIGHT,g + Vec(0.0,10.0)))
        assertNull(straight.travel(ConfirmedLayout(table,occupied),CueMotion.STUN))
        val cue = TablePoint(400.0,1200.0)
        val target = TablePoint(800.0,600.0)
        val balls = listOf(Ball("c", BallKind.CUE, cue), Ball("t", BallKind.SOLID, target))
        val aim = assertNotNull(CueAim.solve(cue, target, TablePoint(800.0,0.0),d))
        assertNull(aim.travel(ConfirmedLayout(table,balls.dropLast(1)), CueMotion.STUN))
        val other = TableSpec(table.widthMm,table.heightMm,d,table.pockets,"unknown")
        assertNull(aim.travel(ConfirmedLayout(other,balls),CueMotion.STUN))
    }
}
