package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class KeyframeReaderTest {
    private val table = TableProfiles.STUDY.table
    private val key = ScanKey("sample", 2, 1)
    private val info = FrameInfo(3, 900, 1600)
    private val base = listOf(ImagePoint(135.0,165.0), ImagePoint(765.0,165.0),
        ImagePoint(765.0,1435.0), ImagePoint(135.0,1435.0))

    @Test
    fun greenSphereIsSeparateFromClothButNeutralShadowIsNotASphere() {
        val image = IntArray(900 * 1600) { 0xff6ab49e.toInt() }
        val camera = CameraCalibration.fit(table, info, base, 1480.0)
        for ((i, center) in listOf(TablePoint(440.0, 810.0), TablePoint(770.0,1300.0)).withIndex()) {
            val at = camera.ballPixel(center)
            for (dx in -18..18) for (dy in -18..18) {
                if (hypot(dx.toDouble(),dy.toDouble()) <= camera.radiusPx(center)) {
                    image[(at.yPx.toInt()+dy) * 900 + at.xPx.toInt()+dx] =
                        if (i == 0) 0xff0a9b5d.toInt() else 0xff355a4f.toInt()
                }
            }
        }
        val hit = ClothAssist.locate(TablePhoto(info, image), camera).single()
        assertEquals(BallKind.SOLID, hit.observation.kind)
        assertTrue(hit.center.distanceTo(TablePoint(440.0, 810.0)) < 4)
    }

    @Test
    fun knownSeamNeedsFourIndependentEdgesAndCompensatesForItsHeight() {
        // 焦距按俯拍近似值取长边的 0.9 倍。接缝在台布上方 42 mm。
        val camera = CameraCalibration.fit(table, info, base)
        val band = RailBand(44.0, 42.0)
        val rim = listOf(TablePoint(-44.0,-44.0),TablePoint(1304.0,-44.0),
            TablePoint(1304.0,2584.0),TablePoint(-44.0,2584.0)).map { camera.project(it, 42.0) }
        val mask = TableMask.polygon(info, rim)
        val pixels = IntArray(900 * 1600) { if (mask.contains(it % 900,it / 900)) 0xff55b596.toInt() else 0xff753d26.toInt() }
        val first = CameraCalibration.fit(table, info, rim)
        val recovered = assertNotNull(band.refine(TablePhoto(info, pixels), first))
        for (p in table.pockets.values) {
            val measured = assertNotNull(recovered.unproject(camera.project(p.entry)))
            assertTrue(measured.distanceTo(p.entry) < 4)
        }
        assertNull(band.refine(TablePhoto(info, IntArray(900 * 1600) { 0xff119f8a.toInt() }), first))
        assertFailsWith<IllegalArgumentException> { RailBand(.0, 42.0) }
    }

    @Test
    fun initialManualCalibrationAlsoExcludesHiddenClothFromRevisitCoverage() {
        val pixels = IntArray(900 * 1600) { i ->
            if (i % 900 > 450 && i / 900 in 550..950) 0xff925033.toInt() else 0xff228757.toInt()
        }
        val reader = KeyframeReader(table)
        val camera = CameraCalibration.fit(table, info, base)
        val visible = reader.visibleZones(TablePhoto(info, pixels), camera)
        assertEquals(TableZone.entries.toSet() - TableZone.MIDDLE_RIGHT, visible)
        assertFailsWith<IllegalArgumentException> {
            reader.visibleZones(TablePhoto(info.copy(timestampNs = 4), pixels), camera)
        }
    }

    @Test
    fun suppliedIntersectionsOnlyRecoverASingleVisibleCloth() {
        val reader = KeyframeReader(table)
        val pixels = IntArray(900*1600) { 0xff188867.toInt() }
        val camera = CameraCalibration.fit(table,info,base)
        val center = TablePoint(430.0,1320.0)
        val ball = camera.ballPixel(center)
        for (dx in -18..18) for (dy in -18..18) {
            if (hypot(dx.toDouble(),dy.toDouble()) <= camera.radiusPx(center)) {
                pixels[(ball.yPx.toInt()+dy)*900+ball.xPx.toInt()+dx] = 0xffce3231.toInt()
            }
        }
        val photo = TablePhoto(info,pixels)
        assertIs<KeyframeReader.Result.Skip>(reader.read(key,photo))
        val found = assertIs<KeyframeReader.Result.Read>(reader.readMarked(key,photo,base))
        assertTrue(found.view.balls.single().center.distanceTo(center) < 4)
        assertEquals(KeyframeReader.Result.Skip(KeyframeReader.Failure.INVALID),
            reader.readMarked(key,photo,base.reversed()))
        assertIs<KeyframeReader.Result.Skip>(reader.readMarked(key,TablePhoto(info,IntArray(pixels.size)),base))
        assertIs<KeyframeReader.Result.Skip>(KeyframeReader(table,RailBand(44.0,42.0)).readMarked(key,photo,base))
    }

    @Test
    fun multipleClothsAndCroppedFrameAreNeverSentToFusion() {
        val read = KeyframeReader(table)
        val pixels = IntArray(900 * 1600)
        for (y in 100..1499) for (x in 120..780) pixels[y*900+x] = 0xff188867.toInt()
        for (y in 200..1279) for (x in 5..45) pixels[y*900+x] = 0xff15599f.toInt()
        assertEquals(KeyframeReader.Result.Skip(KeyframeReader.Failure.MULTIPLE), read.read(key, TablePhoto(info,pixels)))
        assertEquals(KeyframeReader.Result.Skip(KeyframeReader.Failure.MULTIPLE),
            read.readMarked(key,TablePhoto(info,pixels),base))
        pixels.fill(0xff188867.toInt())
        assertEquals(KeyframeReader.Result.Skip(KeyframeReader.Failure.INCOMPLETE), read.read(key, TablePhoto(info,pixels)))
    }
}
