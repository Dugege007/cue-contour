package io.github.dugege007.cuecontour.core

import kotlin.test.*

class FamilyPoolTest {
    @Test
    fun hundredIdenticalFramesCountOnceAndDuplicateFilesAreIsolatedInEveryDirection() {
        with(FamilyFixture()) {
            val a = desk(1)
            val b = desk(2,.6)
            val c = desk(3,.7)
            val input = List(100) { a } + listOf(b,c)
            val unique = FamilyPool.build("v1",input)
            val part = unique.groups.getValue(family).parts.getValue(site)
            assertEquals(3,unique.count)
            assertTrue(unique.issues.isEmpty())
            assertEquals(3,part.tables)
            assertEquals(baseline.tangentMm+.7,part.tangent.medianMm,1e-7)
            assertEquals(baseline.tangentMm+.6,part.tangent.lowMm,1e-7)
            assertEquals(baseline.tangentMm+.8,part.tangent.highMm,1e-7)
            assertEquals(site,unique.groups.getValue(family).priority.last())
            assertEquals(unique.groups.getValue(family).parts,
                FamilyPool.build("v2",input.reversed()).groups.getValue(family).parts)
            for (direction in TableDirection.entries) {
                val copy = assertNotNull(from(record(1,.85,direction).copy(id="second-file",revision="r2")))
                for (items in listOf(input+copy,listOf(copy)+input)) {
                    val checked = FamilyPool.build("dup",items)
                    assertEquals(2,checked.count)
                    assertEquals(2,checked.isolated)
                    assertTrue(FamilyIssue.DUPLICATE in checked.issues)
                    assertTrue(checked.groups.isEmpty())
                }
            }
            assertEquals(2,FamilyPool.build("conflict",input+desk(1,.6)).count)
        }
    }

    @Test
    fun nominalWidthDoesNotIdentifyMountCutOrGaugeAndAssumedValuesCannotTrain() {
        with(FamilyFixture()) {
            val m = record(3,.6)
            assertNull(from(m,false))
            assertNull(from(m,key=null))
            assertNull(from(m.copy(marks=null)))
            assertNull(from(m.copy(shape=TableShape.template(TableProfiles.STUDY.table))))
            assertNull(from(m,key=family.copy(widthMm=1270)))
            assertNull(from(m,key=family.copy(middleMm=95)))
            for (type in listOf(Evidence.MANUAL,Evidence.TEMPLATE,Evidence.MEASURED))
                assertNull(from(record(3,.6,source=type)))
            assertNull(from(record(3,.6,ref="family-prior")))
            assertNull(FamilyDesk.reviewed(true,family,m,emptyList()))
            val kinds = listOf(family,family.copy(widthMm=1270),family.copy(middleMm=92),
                family.copy(datum=NoseDatum.INSIDE_TRACE),family.copy(mount=RailMount.BONDED))
            val tasks = kinds.flatMapIndexed { index,group ->
                val other = FamilyFixture(group)
                List(3) { other.desk(100*index+it) }
            }
            val pool = FamilyPool.build("m",tasks)
            assertTrue(pool.issues.isEmpty())
            assertEquals(kinds.toSet(),pool.groups.keys)
            assertEquals(pool.groups.keys.toList(),FamilyPool.build("reverse",tasks.reversed()).groups.keys.toList())
            assertEquals(15,pool.count)
            assertTrue(pool.groups.values.all { it.tables == 3 && it.parts.values.single().tables == 3 })
        }
    }

    @Test
    fun onlyReviewedChangesFromARealRefinementFlowCanReachTheSummary() {
        with(ShoulderRig()) {
            val fit = open()
            for (angle in listOf(5,70)) {
                val f = frame(angle)
                assertEquals(RefinementStep.RECORDED,fit.observe(f,trace(f),f.stampNs))
            }
            val trial = assertNotNull(fit.freeze().trial)
            val h = frame(160)
            val proposal = assertNotNull(trial.check(h,hold(h,site),h.stampNs).proposal)
            val family = FamilyFixture.standard
            val next = memory.copy(shape=proposal.next,revision="verified")
            val evidence = listOf(proposal.summary)
            assertNull(FamilyDesk.reviewed(true,family,memory,evidence))
            val entry = assertNotNull(FamilyDesk.reviewed(true,family,next,evidence))
            val pool = FamilyPool.build("single",List(50) { entry })
            assertEquals(1,pool.count)
            assertEquals(setOf(FamilyIssue.INSUFFICIENT),pool.issues)
        }
    }

    @Test
    fun blindRoomsAndPhysicalDesksAreDisjointAndAWithdrawnResultCannotComeBack() {
        with(FamilyFixture()) {
            val desks = List(3) { desk(it) }
            val pool = FamilyPool.build("candidate",desks)
            val cases = List(12) { blind(it,.8) }
            val normal = split(pool,cases)
            val check = FamilyComparison.evaluate(pool,normal)
            assertEquals(FamilyDecision.ACCEPT,check.decision)
            val accepted = assertNotNull(check.selected)
            assertEquals("candidate",accepted.reference(family)?.version)
            assertEquals(12,check.trials.size)
            assertTrue(check.trials.all { it.next.p95Mm < .001 && it.next.rescans == 0 && it.generic.rescans == 2 })
            val short = split(pool,cases.drop(1))
            assertEquals(FamilyDecision.INCOMPLETE,FamilyComparison.evaluate(pool,short).decision)
            val reused = listOf(
                FamilySplit(normal.training,mapOf("r" to "build"),cases),
                FamilySplit(normal.training,mapOf("desk-1" to "tuning"),cases),
                FamilySplit(normal.training,mapOf("tune" to "hold-1"),cases),
                FamilySplit(normal.training,mapOf("test-0" to "other"),cases),
                FamilySplit(normal.training,normal.tuning,cases+cases.first()),
                FamilySplit(normal.training-"desk-1",normal.tuning,cases),
            )
            for (bad in reused) {
                val no = FamilyComparison.evaluate(pool,bad)
                assertEquals(FamilyDecision.LEAK,no.decision)
                assertNull(no.selected)
            }
            val withdrawn = FamilyPool.build("updated",desks.drop(1)+desk(4))
            val expired = FamilyComparison.evaluate(withdrawn,split(withdrawn),accepted)
            assertEquals(FamilyDecision.WITHDRAWN,expired.decision)
            assertNull(expired.selected)
        }
    }

    @Test
    fun retainOldWhenBenefitIsBelowNoiseAndRejectAContaminatedOrHarmfulGroup() {
        with(FamilyFixture()) {
            val original = List(3) { desk(it) }
            val pool = FamilyPool.build("start",original)
            val accepted = assertNotNull(FamilyComparison.evaluate(pool,split(pool)).selected)
            val extra = FamilyPool.build("extra",original+desk(4,.7))
            val noGain = FamilyComparison.evaluate(extra,split(extra),accepted)
            assertEquals(FamilyDecision.NO_GAIN,noGain.decision)
            assertSame(accepted,noGain.selected)
            val poisoned = FamilyPool.build("outlier",original+desk(5,-.95))
            assertTrue(FamilyIssue.SCATTER in poisoned.issues)
            assertEquals(FamilyDecision.SOURCE,FamilyComparison.evaluate(poisoned,split(poisoned)).decision)
            val samples = List(12) { blind(it,if (it == 4) -.45 else .8) }
            val failed = FamilyComparison.evaluate(pool,split(pool,samples))
            assertEquals(12,failed.trials.size)
            assertEquals(1,failed.trials.count { it.next.rejected })
            assertEquals(FamilyDecision.REGRESSION,failed.decision)
            assertNull(failed.selected)
            val other = FamilyFixture(family.copy(middleMm=92))
            val both = FamilyPool.build("mixed",original+List(3) { other.desk(it+80) })
            val cases = List(12) { blind(it,.8) } + List(12) { other.blind(it+80,-.45) }
            val no = FamilyComparison.evaluate(both,split(both,cases))
            assertEquals(24,no.trials.size)
            assertEquals(FamilyDecision.REGRESSION,no.decision)
            assertNull(no.selected)
        }
    }
}
