package io.github.dugege007.cuecontour.core

import kotlin.random.Random

/** 独立命令行对照，逐桌输出，不随普通单元测试计入额外的实桌样本。 */
object FamilyStudy {
    private val standard = FamilyFixture.standard
    private val families = listOf(standard,standard.copy(widthMm=1270,middleMm=87),standard.copy(middleMm=92))
    private val offsets = listOf(.68,.82,.86,.54,.74,.78,.83,.91,.92)

    private fun measure(group: Int, index: Int, shift: Double, serial: Int): FamilyDesk {
        val fixture = FamilyFixture(families[group])
        val base = fixture.record(serial,.0,source=Evidence.MEASURED,ref="caliper").shape
        val rig = ShoulderRig(base,serial)
        val fit = rig.open()
        for (angle in listOf(-105,15)) {
            val frame = rig.frame(angle)
            val trace = rig.trace(frame,tangent=shift,radius=.0,jitter=if (angle < 0) .012 else -.012)
            check(fit.observe(frame,trace,frame.stampNs) == RefinementStep.RECORDED)
        }
        val fixed = requireNotNull(fit.freeze().trial)
        val last = rig.frame(125)
        val judge = rig.hold(last,tangent=shift,radius=.0,jitter=.015)
        val proposal = requireNotNull(fixed.check(last,judge,last.stampNs).proposal)
        val current = rig.memory.copy(revision="verified-$group-$index",shape=proposal.next)
        return requireNotNull(FamilyDesk.reviewed(true,families[group],current,listOf(proposal.summary)))
    }

    private fun budgetCheck(): Map<String,String> {
        val rooms = mutableMapOf<String,String>()
        for ((group,key) in families.withIndex()) {
            val base = key.generic(ShoulderSite(RailId.RIGHT_TOP,false))
            val far = base.copy(tangentMm=base.tangentMm+1.5)
            for ((i,seed) in listOf(base,far).withIndex()) {
                val value = fitFromSeed(base,List(3) { seed },.05)
                check(value.resolved == (i == 0) && value.rescans == i*2)
                rooms["tune-$group-$i"] = "cal-$group"
            }
        }
        return rooms
    }

    private fun trials(): List<BlindDesk> = families.flatMapIndexed { group, family ->
        val fixture = FamilyFixture(family)
        val center = listOf(.81,.76,.84)[group]
        val random = Random(31120+group)
        List(12) { i -> fixture.blind(1000*group+i,center+random.nextDouble(-.04,.04),.025) }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val calibration = budgetCheck()
        val records = families.mapIndexed { group,_ ->
            offsets.mapIndexed { index,shift -> measure(group,index,shift,6200+group*100+index) }
        }
        val cases = trials()
        println("batch,order,group,room,desk,version,decision,initial,p95mm,worstmm,rescans,rejected")
        val positive = mutableMapOf<Int,List<PairedTrial>>()
        for (reverse in listOf(false,true)) {
            var previous: CheckedFamily? = null
            val order = if (reverse) "reverse" else "forward"
            for (count in listOf(3,6,9)) {
                val batch = records.flatMap { it.take(count) }.let { if (reverse) it.reversed() else it }
                val rooms = records.flatMapIndexed { g,xs ->
                    xs.take(count).mapIndexed { i,d -> d.id to "build-$g-${i%3}" }
                }.toMap()
                val pool = FamilyPool.build("batch-$count",batch)
                check(pool.issues.isEmpty() && pool.count == count*3)
                val split = FamilySplit(rooms,calibration,cases)
                val start = System.nanoTime()
                val report = FamilyComparison.evaluate(pool,split,previous)
                val cold = System.nanoTime()-start
                check(report.trials.size == cases.size)
                if (!reverse) positive[count] = report.trials else check(positive[count] == report.trials)
                for (r in report.trials) {
                    val group = families.indexOf(r.family)
                    val key = report.decision.name
                    fun row(name: String, score: TrialScore) {
                        println(listOf(count,order,group,r.room,r.desk,report.selected?.reference(r.family)?.version
                            ?: "generic",key,name,score.p95Mm,score.worstMm,score.rescans,score.rejected).joinToString(","))
                    }
                    row("generic",r.generic)
                    row("previous",r.previous ?: r.generic)
                    row("candidate",r.next)
                }
                val times = List(31) {
                    val t = System.nanoTime()
                    val replay = FamilyComparison.evaluate(pool,split,previous)
                    val dt = System.nanoTime()-t
                    check(replay.decision == report.decision && replay.trials == report.trials)
                    dt
                }.sorted()
                System.err.println("TIMING $order $count $cold ${times[15]} ${times[29]} ${report.decision}")
                previous = report.selected
            }
        }
        val outside = measure(0,12,-.8,7902)
        val all = records.flatten()
        val polluted = FamilyPool.build("bad",all+outside)
        val duplicate = FamilyPool.build("duplicate",all+all.first())
        check(FamilyIssue.SCATTER in polluted.issues && duplicate.count == 27)
        val contaminated = FamilySplit(polluted.sources.mapValues { "dev" },calibration,cases)
        check(FamilyComparison.evaluate(polluted,contaminated).decision == FamilyDecision.SOURCE)
        val leak = FamilySplit(duplicate.sources.mapValues { cases.first().room },calibration,cases)
        check(FamilyComparison.evaluate(duplicate,leak).decision == FamilyDecision.LEAK)
        System.err.println("CHECKS contamination=SOURCE repeat=${duplicate.count} room=LEAK")
    }
}
