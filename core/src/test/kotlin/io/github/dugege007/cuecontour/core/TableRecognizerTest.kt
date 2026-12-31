package io.github.dugege007.cuecontour.core

import kotlin.test.*

class TableRecognizerTest {
    private val a = VisitFixture().save("A",19)
    private val b = VisitFixture().save("B",62)

    private fun verdict(
        texture: Int, direction: TableDirection = TableDirection.SAME,
        catalog: List<TableMemory> = listOf(a,b), shape: TableShape = surveyedShape(),
    ) = with(VisitFixture(shape)) {
        val first = observe(texture,-910,direction)
        val second = observe(texture,940,direction)
        search.compare(catalog,first,second,now)
    }

    @Test
    fun newCameraNewLayoutBothDirectionsAndAdjacentIdenticalModel() {
        for (direction in TableDirection.entries) {
            val result = verdict(19,direction)
            if (direction.mirrored) {
                assertEquals(RevisitStatus.MIRROR,result.status)
                assertNull(result.distinct)
                assertNull(result.direction)
            } else {
                assertEquals(RevisitStatus.DISTINCT,result.status)
                assertSame(a,result.distinct)
                assertEquals(direction,result.direction)
                assertEquals(18,result.matchingSites.size)
            }
        }
        assertSame(b,verdict(62).distinct)
        assertNull(verdict(62,catalog=listOf(a)).distinct)
        assertEquals(RevisitStatus.MODEL_ONLY,verdict(77).status)
        assertEquals(RevisitStatus.NEW,verdict(19,catalog=emptyList()).status)
    }

    @Test
    fun sameWidthDifferentPocketsAndNearDimensionsAreComparedIndependently() {
        assertEquals(RevisitStatus.NEW,verdict(19,shape=surveyedShape(1270.0)).status)
        assertEquals(RevisitStatus.NEW,verdict(19,shape=surveyedShape(rightExtra=3.0)).status)
        assertSame(a,verdict(19,shape=surveyedShape(1262.5)).distinct)
        assertEquals(RevisitStatus.MODEL_ONLY,verdict(19,catalog=listOf(a.copy(marks=null))).status)
        val guessed = TableShape.template(TableProfiles.STUDY.table)
        assertEquals(RevisitStatus.MODEL_ONLY,verdict(19,catalog=listOf(a.copy(shape=guessed))).status)
        assertEquals(RevisitStatus.MODEL_ONLY,verdict(19,shape=guessed).status)
        assertEquals(RevisitStatus.LIMIT,verdict(19,catalog=List(13) { a.copy(id="$it") }).status)
    }

    @Test
    fun tiesSymmetricEndsAndAmbiguousNearMatchesCannotEstablishIdentity() {
        assertEquals(RevisitStatus.AMBIGUOUS,verdict(19,catalog=listOf(a,a.copy(id="A2"))).status)
        val marks = requireNotNull(a.marks)
        val close = marks.cells.toMutableMap()
        for (site in close.keys.take(2)) close[site] = b.marks!!.cells.getValue(site)
        val second = b.copy(marks=LandmarkSet(marks.surface,marks.sectors,close))
        assertEquals(RevisitStatus.AMBIGUOUS,verdict(19,catalog=listOf(second,a)).status)
        val sameEnds = VisitFixture().save("symmetric",9,symmetric=true)
        with(VisitFixture()) {
            frame(9,-800)
            val p = assertNotNull(frame(9,-800,symmetric=true))
            val q = assertNotNull(frame(9,810,symmetric=true))
            assertEquals(RevisitStatus.AMBIGUOUS,search.compare(listOf(sameEnds),p,q,now).status)
        }
    }

    @Test
    fun unseenSitesWeakColorsDuplicateViewsAndExpiredResultsStayUnbound() {
        with(VisitFixture()) {
            val first = observe(19,-800)
            assertEquals(RevisitStatus.NEED_VIEW,search.compare(listOf(a),null,first,now).status)
            fun verify(view: LandmarkReader.View?) {
                assertEquals(RevisitStatus.NEED_VIEW, search.compare(listOf(a),first,assertNotNull(view),now).status)
            }
            verify(first)
            verify(frame(19,-900))
            verify(frame(19,880,sites=RailSite.all.take(5).toSet()))
            verify(frame(19,880,plain=true))
            verify(frame(19,880,glare=true))
            assertNull(frame(19,880,dim=18,cover=true)) // 连独立验位点也被遮住。
            assertNull(frame(19,880,badCheck=true))
            val last = observe(19,850)
            assertSame(a,search.compare(listOf(a),first,last,now).distinct)
            assertNull(frame(19,820,neighbour=true))
            assertEquals(RevisitStatus.EXPIRED,search.compare(listOf(a),first,last,now).status)
        }
    }

    @Test
    fun absenceOfAnOppositeViewIsNotEvidenceThatTheCurrentDirectionIsUnique() {
        val order = setOf(RailId.TOP,RailId.RIGHT_TOP,RailId.BOTTOM)
        val subset = RailSite.all.filter { it.rail in order && it.quarter != 3 }.toSet()
        val all = requireNotNull(a.marks)
        val partial = LandmarkSet(all.surface,all.sectors,all.cells.filterKeys { it in subset })
        with(VisitFixture()) {
            frame(19,-800)
            val first = assertNotNull(frame(19,-800,sites=subset))
            val next = assertNotNull(frame(19,820,sites=subset))
            val result = search.compare(listOf(a.copy(marks=partial)),first,next,now)
            assertNull(result.distinct)
            assertEquals(RevisitStatus.NEED_VIEW,result.status)
        }
    }

    @Test
    fun twoCameraOwnersWithIdenticalEpochNumbersCannotShareObservations() {
        val first = VisitFixture().observe(19,-870)
        with(VisitFixture()) {
            val last = observe(19,850)
            assertEquals(RevisitStatus.EXPIRED,search.compare(listOf(a),first,last,now).status)
            assertNull(reader.combine(first,last,now))
        }
    }
}
