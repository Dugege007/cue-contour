package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import java.io.File
import kotlin.math.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FamilyArchiveTest {
    private val root by lazy {
        File(ApplicationProvider.getApplicationContext<Context>().cacheDir,"family-${newId()}")
    }
    private val store by lazy { TableArchive(root) }
    private val group = TableFamily(RailMount.BOLTED,NoseDatum.INSIDE_GAUGE,1260,84,86,29,35)
    private val site = ShoulderSite(RailId.RIGHT_TOP,false)

    @After fun cleanupTestOnly() { root.deleteRecursively() }

    private fun prepare(seed: Int): ArchivedTable {
        val r = RevisionRig(store,seed,family=group)
        return store.accept(r.pending(),true)
    }

    private fun checkIndex(index: TableCatalog) {
        val seed = group.generic(site)
        val measurements = List(3) { seed.copy(tangentMm=seed.tangentMm+.85) }
        val points = List(25) { i ->
            val a = i*PI/48
            GaugePoint(a,seed.tangentMm+.85-seed.radiusMm*sin(a),seed.radiusMm*(1-cos(a)))
        }
        val hold = List(12) { i -> BlindDesk("h${i%3}","d$i",group,site,.05,measurements,points) }
        val training = index.entries.filter { index.families.participating(it) }.associate { it.head.id to "train" }
        val split = FamilySplit(training,mapOf("test" to "tune"),hold)
        assertEquals(FamilyDecision.ACCEPT,index.families.compare(split))
        val prior = requireNotNull(index.families.verified(group))
        assertEquals(3,prior.tables)
        assertEquals(1,prior.parts.size)
        assertEquals(seed.tangentMm+.85,prior.parts.getValue(site).start.tangentMm,.001)
    }

    @Test
    fun onlyConfirmedNewNearestDeskGetsASeedAndEveryGrantCanBeRevoked() {
        val entries = List(3) { prepare(it+35) }
        val disabled = store.catalog().families
        assertFalse(disabled.consent.enabled)
        assertNull(disabled.counts())
        assertThrows(IllegalArgumentException::class.java) {
            store.contribute(entries[0].head,disabled.consent,true)
        }
        val grant = store.allowFamily(disabled.consent,true)
        val all = entries.map { store.contribute(it.head,grant,true) }
        val opened = TableArchive(root).catalog()
        assertEquals(FamilyCounts(3,3,0,1),opened.families.counts())
        assertNull(opened.families.verified(group))
        checkIndex(opened)
        val rig = RevisitRig(store)
        val existing = rig.visit(opened)
        rig.probe(existing,820,35)
        val match = rig.probe(existing,-820,35)
        assertEquals(RevisitStatus.DISTINCT,match.result.status)
        assertNull(existing.initialFit(match,group,site,true))
        existing.close()
        val other = rig.visit(opened)
        val one = rig.probe(other,820,260)
        assertNull(other.initialFit(one,group,site,true))
        val finding = rig.probe(other,-820,260)
        assertEquals(RevisitStatus.MODEL_ONLY,finding.result.status)
        assertNull(other.initialFit(finding,group,site,false))
        assertNull(other.initialFit(finding,group.copy(widthMm=1270),site,true))
        val start = requireNotNull(other.initialFit(finding,group,site,true))
        assertEquals(.85,start.seed.tangentMm-group.generic(site).tangentMm,.001)
        assertEquals(12,start.priority.size)
        assertEquals(site,start.priority.last())
        assertEquals(.0,site.jaw(rig.shape)!!.tangent.mm-group.generic(site).tangentMm,.001)
        rig.frame(780)
        assertNull(other.initialFit(finding,group,site,true))
        val fresh = rig.probe(other,-810,260)
        assertNotNull(other.initialFit(fresh,group,site,true))
        val revoked = store.contribute(all.first().head,grant,false)
        assertNull(other.initialFit(fresh,group,site,true))
        assertNull(opened.families.verified(group))
        assertNull(opened.families.counts())
        assertEquals(FamilyCounts(2,2,0,0),store.catalog().families.counts())
        store.contribute(revoked.head,grant,true)
        val rebuilt = store.catalog()
        assertNull(rebuilt.families.verified(group))
        checkIndex(rebuilt)
        val back = store.undo(all[1].head)
        assertFalse(store.catalog().families.participating(back))
        assertNull(rebuilt.families.verified(group))
        assertEquals(2,store.catalog().families.counts()!!.enrolled)
        assertTrue(store.forget(all[2].head))
        assertEquals(1,TableArchive(root).catalog().families.counts()!!.enrolled)
        val switched = store.allowFamily(grant,false)
        assertNull(store.catalog().families.counts())
        assertThrows(IllegalArgumentException::class.java) { store.allowFamily(grant,true) }
        val next = store.allowFamily(switched,true)
        assertNotEquals(grant.token,next.token)
        val empty = TableArchive(root).catalog()
        assertEquals(0,empty.families.counts()!!.enrolled)
        assertNull(empty.families.verified(group))
        assertTrue(empty.entries.none { empty.families.participating(it) })
        assertTrue(empty.entries.all { it.current.landmarks != null })
    }

    @Test
    fun withdrawingJustOneDeskUnderLowStorageLeavesOtherGrantsAndGeometryUntouched() {
        val first = prepare(361)
        val second = prepare(362)
        val consent = store.allowFamily(store.catalog().families.consent,true)
        val a = store.contribute(first.head,consent,true)
        val b = store.contribute(second.head,consent,true)
        val old = store.catalog()
        val low = TableArchive(root,available={ 0L })
        val removed = low.contribute(a.head,consent,false)
        assertNull(removed.head.familyToken)
        assertNull(old.families.counts())
        val next = TableArchive(root).catalog()
        assertEquals(1,next.families.counts()!!.enrolled)
        assertEquals(b.head,next.entries.single { next.families.participating(it) }.head)
        assertEquals(a.current.id,removed.current.id)
        assertEquals(a.current.shape.rails,removed.current.shape.rails)
        assertTrue(runCatching { store.open(a.head) }.isFailure)
        assertTrue(runCatching { low.contribute(removed.head,consent,true) }.isFailure)
        assertEquals(1,store.catalog().families.counts()!!.enrolled)
        val renewed = store.contribute(removed.head,consent,true)
        assertNotEquals(a.head.generation,renewed.head.generation)
        assertEquals(2,store.catalog().families.counts()!!.enrolled)
        store.markChanged(b.head,TableChange.CLOTH)
        assertEquals(1,store.catalog().families.counts()!!.enrolled)
        store.markChanged(renewed.head,TableChange.REPAIR)
        assertEquals(0,store.catalog().families.counts()!!.enrolled)
    }

    @Test
    fun unknownStructuresAndTemplatesNeverGainPermissionAndPolicyFailureDoesNotHideTables() {
        val manual = store.create("手填",TableShape.template(TableProfiles.STUDY.table))
        val unknown = RevisionRig(store,83)
        val withoutKey = store.accept(unknown.pending(),true)
        val incomplete = RevisionRig(store,84,family=group).original
        val access = store.allowFamily(store.catalog().families.consent,true)
        for (item in listOf(manual,withoutKey,incomplete)) assertThrows(IllegalArgumentException::class.java) {
            store.contribute(item.head,access,true)
        }
        assertEquals(FamilyCounts(0,0,0,0),store.catalog().families.counts())
        val noSpace = TableArchive(root,available={ 0L })
        val disabled = noSpace.allowFamily(access,false)
        assertFalse(disabled.enabled)
        assertEquals(disabled,TableArchive(root).catalog().families.consent)
        assertTrue(runCatching { noSpace.allowFamily(disabled,true) }.isFailure)
        assertFalse(store.catalog().families.consent.enabled)
        val reactivated = store.allowFamily(disabled,true)
        assertNotEquals(access.token,reactivated.token)
        val policy = File(root,"family-use.json")
        val text = policy.readText()
        assertTrue(listOf("marks","ball","room",manual.head.id).none { it in text })
        policy.writeText("""{"v":2,"enabled":true}""")
        val broken = TableArchive(root).catalog()
        assertEquals(3,broken.entries.size)
        assertFalse(broken.families.consent.enabled)
        assertTrue(broken.families.consent.unreadable)
        assertNull(broken.families.counts())
        assertTrue(runCatching { store.allowFamily(broken.families.consent,true) }.isFailure)
        assertEquals("""{"v":2,"enabled":true}""",policy.readText())
    }
}
