package io.github.dugege007.cuecontour

import io.github.dugege007.cuecontour.capture.TableRevisit
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import kotlin.math.*

/** 一张独立合成实桌。定位和核验输入不共用像点，也不依赖手机相机。 */
internal class RevisionRig(
    store: TableArchive, seed: Int = 53, partial: Boolean = false, family: TableFamily? = null,
) {
    val rig = RevisitRig(store)
    private val index = seed
    private val skip = setOf(RailSite(RailId.TOP,1),RailSite(RailId.RIGHT_TOP,2))
    val original = rig.enroll(seed,if (partial) RailSite.all-skip else RailSite.all,family)
    val site = ShoulderSite(RailId.RIGHT_TOP,false)
    private fun frame(review: TableRevisit.Review, dx: Int, dy: Int) =
        requireNotNull(review.follow(requireNotNull(rig.frame(dx,dy))))

    fun pending(): TableUpdate {
        val r = rig.review(index)
        val a = frame(r,-570,280)
        val fit = requireNotNull(r.refine(a,site))
        fun trace(f: TrackedFrame, other: Boolean = false): JawSurvey {
            val source = TraceSource(f.key,f.camera.info,1260.0,2540.0,.1,.99)
            val s = if (other) site.neighbour else site
            val jaw = requireNotNull(s.jaw(rig.shape))
            val t = jaw.tangent.mm+if (other) .0 else .85
            val radius = jaw.radius.mm
            val dots = (0..16).map { i ->
                val angle = i*PI/32
                val x = 1260+radius*(1-cos(angle))
                val y = 1270+(if (other) 1 else -1)*(t-radius*sin(angle))
                ShoulderDot(angle,rig.point(x,y,35.0))
            }
            return JawSurvey(source,s,dots)
        }
        check(fit.observe(a,trace(a),rig.now) == RefinementStep.RECORDED)
        val b = frame(r,590,315)
        check(fit.observe(b,trace(b),rig.now) == RefinementStep.RECORDED)
        val locked = requireNotNull(fit.freeze().trial)
        val hold = frame(r,180,-630)
        val edges = RailId.entries.associateWith { id ->
            val from = rig.shape.anchor(id.from)
            val p = from+(rig.shape.anchor(id.to)-from)*.32
            RailCheck(.32,rig.point(p.xMm,p.yMm))
        }
        val measured = ShoulderHoldout(trace(hold),trace(hold,true),edges,
            listOf(BallCheck(TablePoint(560.0,1440.0),rig.point(560.0,1440.0,28.575))))
        return requireNotNull(r.propose(locked.check(hold,measured,rig.now)))
    }

    fun extension(heldTexture: Int = index, dy: Int = 525): TableUpdate? {
        val r = rig.review(index)
        val m = requireNotNull(rig.frame(80,dy))
        val tracked = requireNotNull(r.follow(m))
        return r.extraDetails(tracked,m,rig.texture(m,heldTexture),RailSite.all)
    }
}
