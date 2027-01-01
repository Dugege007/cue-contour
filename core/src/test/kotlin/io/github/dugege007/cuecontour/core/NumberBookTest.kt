package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.test.*

class NumberBookTest {
    private val options = NumberOptions(adapt=true,allocate=true)
    private val kinds = mapOf(1L to BallKind.SOLID,2L to BallKind.STRIPE)
    private val blue = surface(224.0)
    private val blueStripe = surface(224.0,PaintBand.STRIPE)
    private fun surface(
        hue: Double, band: PaintBand = PaintBand.SOLID, saturation: Double = .77, brightness: Double = .78,
    ) = BallSurface(hue,saturation,brightness,band,.95,if (band == PaintBand.STRIPE) .48 else .76,.41)
    private fun time(i: Int) = i*200_000_000L
    private fun value(
        i: Int, key: Long = 1L, paint: BallSurface? = blue, read: Int? = null, angle: Double = i*.25,
    ) = NumberEvidence(key,time(i),30.0,Vec3(sin(angle),.0,cos(angle)),paint,
        read?.let { DigitRead(it,.94,.12,15.0,30,"READ",.0,.0) },.90)
    private fun NumberBook.observe(i: Int, vararg values: NumberEvidence) =
        assertNotNull(update(time(i),kinds,values.toList()))

    @Test fun aSingleReadingStaysTentativeUntilTwoIndependentDirectionsThenFollowsWithoutVoting() {
        val book = NumberBook(NumberOptions(colors=false))
        val first = book.observe(1,value(1,read=2))
        assertEquals(NumberState.TENTATIVE,first.choices.getValue(1L).state)
        val repeat = book.observe(2,value(2,read=2,angle=.25))
        assertEquals(1,repeat.readings.getValue(1L).size)
        assertFalse(repeat.choices.getValue(1L).show)
        val good = book.observe(3,value(3,read=2))
        assertEquals(NumberState.CONFIRMED,good.choices.getValue(1L).state)
        val back = book.observe(4)
        assertEquals(2,back.choices.getValue(1L).number)
        assertTrue(back.choices.getValue(1L).description(time(4)).contains("沿用"))
        val changed = book.observe(5,value(5,read=3))
        assertFalse(changed.choices.getValue(1L).show)
        assertEquals(2,back.choices.getValue(1L).number)
    }

    @Test fun bandAndHueWithoutCharactersDoNotTeachThemselvesOrConfirm() {
        val book = NumberBook(options)
        val one = book.observe(1,value(1),value(1,2,blueStripe))
        assertEquals(NumberState.TENTATIVE,one.choices.getValue(2L).state)
        val two = book.observe(2,value(2),value(2,2,blueStripe))
        for ((id,n) in listOf(1L to 2,2L to 10)) {
            val row = two.choices.getValue(id)
            assertEquals(n,row.number)
            assertEquals(NumberState.INFERRED,row.state)
            assertTrue(row.description(time(2)).startsWith("推断"))
        }
        assertEquals(0,book.observe(3).references)
        assertEquals(0,book.observe(4).references)
    }

    @Test fun paleBlueAloneCannotTellTwoFromTenAndThereIsNoCueNumber() {
        val book = NumberBook(options)
        val surface = blue.copy(band=PaintBand.UNCLEAR)
        val kinds = mapOf(1L to BallKind.UNKNOWN,2L to BallKind.CUE)
        var result: NumberSnapshot? = null
        for (i in 1..4) result = book.update(time(i),kinds,listOf(value(i,paint=surface),value(i,2,blueStripe,10)))
        val snapshot = assertNotNull(result)
        val row = snapshot.choices.getValue(1L)
        assertNull(row.number)
        assertEquals(setOf(2,10),row.candidates.keys)
        assertEquals(NumberState.UNKNOWN,snapshot.choices.getValue(2L).state)
        assertFailsWith<IllegalArgumentException> { snapshot.correct(2L,10) }
        assertEquals(0,snapshot.references)
    }

    @Test fun onlyAnEarlierIndependentReferenceMayChangeTheOtherBall() {
        val book = NumberBook(options)
        book.observe(1,value(1,read=2),value(1,2,blueStripe))
        val now = book.observe(2,value(2,read=2),value(2,2,blueStripe))
        assertEquals(0,now.references)
        val next = book.observe(3)
        assertEquals(1,next.references)
        val inferred = next.choices.getValue(2L)
        assertEquals(NumberSource.LOCAL_COLOR,inferred.source)
        assertEquals(listOf(1L),inferred.learnedFrom)
        assertEquals(10,inferred.number)
        assertEquals(1,book.observe(4).references)
        val corrected = next.correct(1L,null)
        assertEquals(0,corrected.references)
        assertEquals(0,corrected.choices.getValue(2L).learnedFrom.size)
        assertEquals(1,next.references)
    }

    @Test fun correctingWrongDigitRebuildsDerivedColorWithoutOverwritingTheHistoricalResult() {
        val book = NumberBook(options)
        val orange = surface(29.0,brightness=.93)
        val stripe = orange.copy(band=PaintBand.STRIPE)
        book.observe(1,value(1,1,orange,4),value(1,2,stripe))
        book.observe(2,value(2,1,orange,4),value(2,2,stripe))
        val wrong = book.observe(3)
        val right = wrong.correct(1L,5)
        assertEquals(13,right.choices.getValue(2L).number)
        assertEquals(NumberSource.MANUAL,right.choices.getValue(1L).source)
        assertEquals(4,wrong.choices.getValue(1L).number)
        assertNotEquals(13,wrong.choices.getValue(2L).number)
        assertTrue(right.revision > wrong.revision)
        val independent = NumberBook(options)
        independent.observe(1,value(1,1,orange),value(1,2,stripe))
        val fresh = independent.observe(2,value(2,1,orange),value(2,2,stripe)).correct(1L,5)
        assertEquals(fresh.choices,right.choices)
    }

    @Test fun pinkDoesNotImplyAnOrangeFiveOrMakeEveryOtherColorKnown() {
        val book = NumberBook(options)
        val pink = surface(345.0,saturation=.33,brightness=.91)
        val striped = pink.copy(band=PaintBand.STRIPE)
        book.observe(1,value(1,1,pink),value(1,2,striped))
        val verified = book.observe(2,value(2,1,pink),value(2,2,striped)).correct(1L,4)
        assertEquals(12,verified.choices.getValue(2L).number)
        assertTrue(verified.choices.getValue(2L).show)
        val violet = surface(274.0,saturation=.37,brightness=.95)
        assertEquals(setOf(4,5),PoolColors.matches(violet).filterValues { it > .81 }.keys)
    }

    @Test fun staleInputResetAndLightingChangesRevokePriorLearning() {
        val book = NumberBook(options)
        for (i in 1..2) book.update(time(i),kinds,listOf(value(i,read=2),value(i,2,blueStripe)),light=1)
        val before = book.observe(3)
        assertEquals(1,before.references)
        val version = book.version
        val switched = assertNotNull(book.update(time(4),kinds,listOf(value(4,2,blueStripe)),light=2))
        assertEquals(0,switched.references)
        assertFalse(switched.choices.getValue(2L).show)
        assertNull(book.update(time(4),kinds,emptyList()))
        book.reset()
        val late = assertNotNull(book.update(time(5),kinds,listOf(value(4,read=2)),requestVersion=version))
        assertTrue(late.readings.values.all { it.isEmpty() })
        assertEquals(0,late.references)
        assertEquals(NumberState.UNKNOWN,book.observe(12,value(1,read=2)).choices.getValue(1L).state)
    }

    @Test fun hiddenBallReservesItsNumberAndIdentityNeverTransfersWhenANewTrackAppears() {
        val book = NumberBook(options)
        book.observe(1,value(1,read=2))
        book.observe(2,value(2,read=2))
        for (t in 3..4) {
            val next = assertNotNull(book.update(time(t),mapOf(3L to BallKind.SOLID),listOf(value(t,3,blue))))
            assertFalse(next.choices.containsKey(1))
            assertFalse(next.choices.getValue(3).show)
        }
        val other = book.update(time(36),mapOf(3L to BallKind.SOLID),emptyList())
        assertEquals(NumberState.UNKNOWN,other!!.choices.getValue(3).state)
    }

    @Test fun inferredNumberCannotJumpToANewSimilarTrackWhileTemporarilyOffScreen() {
        for (allocate in listOf(false,true)) {
            val book = NumberBook(options.copy(allocate=allocate))
            book.observe(1,value(1))
            assertTrue(book.observe(2,value(2)).choices.getValue(1L).show)
            val other = mapOf(3L to BallKind.SOLID)
            book.update(time(3),other,listOf(value(3,3)))
            val uncertain = assertNotNull(book.update(time(4),other,listOf(value(4,3))))
            assertEquals("RESERVED",uncertain.choices.getValue(3L).reason)
            assertFalse(uncertain.choices.getValue(3L).show)
            assertTrue(book.observe(5).choices.getValue(1L).show)
        }
    }

    @Test fun editUsesOriginalCentersAndRevokesOnlyTheChangedNumberAndItsDependents() {
        val book = NumberBook(options)
        for (t in 1..2) book.observe(t,value(t,read=2),value(t,2,blueStripe))
        val first = Ball("a",BallKind.SOLID,TablePoint(123.0,275.0))
        val second = Ball("b",BallKind.STRIPE,TablePoint(248.0,275.0))
        fun moved(d: Double) = first.copy(center=TablePoint(123+d,275.0))
        val both = listOf(first,second)
        val review = NumberReview(book.observe(3),mapOf("a" to 1L,"b" to 2L),
            both.associateBy { it.id },57.15)
        val small = assertNotNull(review.retain(listOf(moved(13.0),second)))
        assertEquals(listOf(1L),small.choice("b")?.learnedFrom)
        val edited = assertNotNull(small.retain(listOf(moved(25.0),second)))
        assertNull(edited.choice("a"))
        assertEquals(0,edited.snapshot.references)
        assertEquals(emptyList(),edited.choice("b")?.learnedFrom)
        assertNull(edited.retain(both)?.choice("a"))
        assertNull(edited.retain(listOf(first)))
        assertNull(review.retain(listOf(first.copy(kind=BallKind.CUE))))
        val locked = review.correct("b",10).retain(listOf(second))
        assertEquals(NumberSource.MANUAL,locked?.choice("b")?.source)
        assertEquals(2,review.choice("a")?.number)
    }

    @Test fun exactAndAlmostTiedAssignmentsAbstainAndNoEmptyNumberIsEverFilled() {
        fun choice(score: Double) = NumberChoice(NumberState.INFERRED,13,NumberSource.PATTERN,
            mapOf(13 to score,12 to .44),listOf(1,2),"test")
        for (enabled in listOf(true,false)) {
            val both = NumberAssignment.resolve(mapOf(1L to choice(.90),2L to choice(.89)),enabled)
            assertTrue(both.values.none { it.show })
        }
        val clear = NumberAssignment.resolve(mapOf(1L to choice(.96),2L to choice(.67),
            3L to NumberChoice.unknown("empty")),true)
        assertEquals(13,clear.getValue(1).number)
        assertNull(clear.getValue(2).number)
        assertNull(clear.getValue(3).number)
        assertTrue(NumberAssignment.resolve(emptyMap(),true).isEmpty())
        val twoLocks = mapOf(1L to choice(.90).copy(state=NumberState.CONFIRMED,source=NumberSource.MANUAL),
            2L to choice(.88).copy(state=NumberState.CONFIRMED,source=NumberSource.DIGIT))
        val dispute = NumberAssignment.resolve(twoLocks,true)
        assertEquals(13,dispute.getValue(1).number)
        assertFalse(dispute.getValue(1).show)
        assertNull(dispute.getValue(2).number)
    }
}
