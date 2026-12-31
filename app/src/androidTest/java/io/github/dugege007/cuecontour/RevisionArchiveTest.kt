package io.github.dugege007.cuecontour

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.ScanState
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RevisionArchiveTest {
    private val root by lazy {
        File(ApplicationProvider.getApplicationContext<Context>().cacheDir,"revision-"+newId())
    }
    private val store by lazy { TableArchive(root) }
    @After fun finish() { root.deleteRecursively() }

    @Test
    fun criticalChangeIsManualEvenWithAutomaticDetailsAndRoundUsesFrozenRevision() {
        val proof = RevisionRig(store)
        val old = store.allowDetails(proof.original.head,true)
        val change = proof.pending()
        assertTrue(change.active())
        assertTrue(change.critical)
        assertThrows(IllegalArgumentException::class.java) { store.accept(change,confirmed=false) }
        val fixed = requireNotNull(proof.site.jaw(old.current.shape))
        val updated = store.accept(change,confirmed=true)
        val reopened = TableArchive(root).open(updated.head)
        val next = requireNotNull(proof.site.jaw(reopened.current.shape))
        assertEquals(.85,next.tangent.mm-fixed.tangent.mm,.001)
        assertEquals(Evidence.FIT,next.tangent.source)
        assertEquals(fixed.radius,next.radius)
        assertEquals(2,reopened.current.evidence.parts.getValue(proof.site).views)
        assertEquals(change.evidence.parts,reopened.current.evidence.parts)
        assertEquals(fixed,proof.site.jaw(change.base.current.shape))
        assertTrue(reopened.current.shape.identifiable())
        assertEquals(setOf(proof.site.rail),reopened.current.shape.changedRails(old.current.shape))
        assertFalse(change.active())
        assertTrue(runCatching { store.accept(change,true) }.isFailure)
        val restore = store.undo(reopened.head)
        assertEquals(fixed,proof.site.jaw(restore.current.shape))
        assertEquals(old.head.version,restore.head.version)
        assertNotEquals(old.head.generation,restore.head.generation)
        assertTrue(restore.current.evidence.parts.isEmpty())
        assertTrue(runCatching { store.accept(change,true) }.isFailure)
    }

    @Test
    fun independentThirdViewCanAddMissingSitesOnlyAfterExplicitPermission() {
        val proof = RevisionRig(store,partial=true)
        val head = proof.original.head
        assertFalse(head.automaticDetails)
        assertNull(proof.extension(heldTexture=937))
        val partial = requireNotNull(proof.extension(dy=650))
        assertEquals(1,partial.evidence.addedSites)
        assertFalse(RailSite(RailId.TOP,1) in requireNotNull(partial.marks).cells)
        val extra = requireNotNull(proof.extension())
        assertFalse(extra.critical)
        assertEquals(2,extra.evidence.addedSites)
        assertThrows(IllegalArgumentException::class.java) { store.accept(extra,false) }
        val allowed = store.allowDetails(head,true)
        assertFalse(extra.active())
        assertTrue(runCatching { store.accept(extra,true) }.isFailure)
        val current = requireNotNull(proof.extension())
        val added = store.accept(current,false)
        assertEquals(18,added.current.landmarks?.cells?.size)
        assertEquals(16,store.previous(added.head)?.landmarks?.cells?.size)
        assertEquals(2,added.current.evidence.addedSites)
        assertEquals(allowed.current.shape.rails,added.current.shape.rails)
        assertNull(proof.extension())
        val unmarked = store.markChanged(added.head,TableChange.CLOTH)
        assertNull(unmarked.current.landmarks)
        assertFalse(unmarked.head.automaticDetails)
        assertNotNull(unmarked.current.forCalibration())
        val back = store.undo(unmarked.head)
        assertNull(TableArchive(root).open(back.head).current.landmarks)
        assertTrue(runCatching { store.allowDetails(back.head,true) }.isFailure)
        val repaired = store.markChanged(back.head,TableChange.REPAIR)
        assertThrows(IllegalArgumentException::class.java) { ScanState().useReference(repaired) }
        assertEquals(TableChange.REPAIR,store.markChanged(repaired.head,TableChange.CLOTH).head.condition)
        assertTrue(runCatching { store.revise(repaired.head,"不再使用",repaired.current.shape) }.isFailure)
    }

    @Test
    fun interruptedOrStaleCandidateCannotSwitchThePointerAndForgetCancelsAllWrites() {
        val proof = RevisionRig(store)
        val change = proof.pending()
        val fail = TableArchive(root,available={ if (it.name == "heads") 0 else Long.MAX_VALUE })
        assertTrue(runCatching { fail.accept(change,true) }.isFailure)
        assertEquals(proof.original.head,store.catalog().entries.single().head)
        val delayed = proof.pending()
        var reads = 0
        val revoked = TableArchive(root,validate={ if (++reads == 2) proof.rig.active=false })
        assertTrue(runCatching { revoked.accept(delayed,true) }.isFailure)
        assertEquals(2,reads)
        assertEquals(proof.original.head,store.catalog().entries.single().head)
        proof.rig.active=true
        val stale = proof.pending()
        assertTrue(store.forget(proof.original.head))
        assertTrue(runCatching { store.accept(stale,true) }.isFailure)
        assertTrue(store.catalog().entries.isEmpty())
    }

    @Test
    fun damagedOrInflatedReviewCannotCertifyAnArchivedCandidate() {
        val proof = RevisionRig(store)
        val applied = store.accept(proof.pending(),true)
        val file = File(root,"versions/${applied.head.id}/${applied.head.version}.json")
        val json = JSONObject(file.readText())
        val evidence = json.getJSONObject("review")
        val item = evidence.getJSONArray("parts").getJSONObject(0)
        item.put("views",20)
        file.writeText(json.toString())
        assertTrue(runCatching { store.open(applied.head) }.isFailure)
        item.put("views",2)
        item.getJSONArray("after").put(4,10.0)
        file.writeText(json.toString())
        assertEquals(1,store.catalog().unreadable)
        assertTrue(file.exists())
    }
}
