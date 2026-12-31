package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.random.Random

/** 合成检具。每个编号独立生成扶手纹理，量测站与盲测的噪声分开取样。 */
internal class FamilyFixture(val family: TableFamily = standard) {
    val site = ShoulderSite(RailId.RIGHT_TOP,false)
    val baseline = family.generic(site)
    private val proof = ShoulderComparison(ShoulderCoverage(site,5),2,.08,
        ShapeErrors(.72,.8,.15,.08,.1),ShapeErrors(.09,.11,.15,.08,.1))

    fun marks(seed: Int, direction: TableDirection = TableDirection.SAME): LandmarkSet {
        val random = Random(seed)
        val all = RailSite.all.associate { s ->
            val bits = (0..31).shuffled(random).take(16).fold(0) { mask,i -> mask or (1 shl i) }
            val stamp = RailTexture(bits,-1)
            direction.site(s) to if (direction.mirrored) stamp.reverse() else stamp
        }
        return LandmarkSet(RailStrip(85.0,42.0),5,all)
    }

    fun record(
        seed: Int, offset: Double, orientation: TableDirection = TableDirection.SAME,
        source: Evidence = Evidence.FIT, ref: String = "shoulder-trace",
    ): TableMemory {
        val shape = surveyedShape(family.widthMm.toDouble())
        val canonical = RailId.entries.associateWith { id ->
            val axis = requireNotNull(shape.rails[id])
            fun side(start: Boolean): Shoulder {
                val position = ShoulderSite(id,start)
                val old = requireNotNull(position.jaw(shape))
                val key = family.generic(position)
                val t = if (site == position) Dimension(key.tangentMm+offset,source,ref,.1,2)
                    else old.tangent.copy(mm=key.tangentMm)
                return Shoulder(t,old.radius.copy(mm=key.radiusMm))
            }
            RailShape(axis.height.copy(mm=family.noseMm.toDouble()),side(true),side(false))
        }
        return TableMemory("desk-$seed","review-$seed",
            TableShape(shape.width,shape.length,shape.ball,canonical),marks(seed,orientation))
    }

    fun from(m: TableMemory, allow: Boolean = true, key: TableFamily? = family) =
        FamilyDesk.reviewed(allow,key,m,listOf(proof))

    fun desk(seed: Int, offset: Double = .8) = requireNotNull(from(record(seed,offset)))

    fun blind(index: Int, offset: Double, jitter: Double = .0): BlindDesk {
        val random = Random(41000+index)
        val t = baseline.tangentMm+offset
        val r = baseline.radiusMm
        fun noise() = jitter*(random.nextDouble()*2-1)
        val measured = List(3) { JawSeed(t+noise(),r+noise()) }
        val judge = List(25) { i ->
            val a = i*PI/48
            GaugePoint(a,t-r*sin(a)+noise(),r*(1-cos(a))+noise())
        }
        return BlindDesk("hold-${index%3}","test-$index",family,site,.05,measured,judge)
    }

    fun split(pool: FamilyPool, samples: List<BlindDesk> = List(12) { blind(it,.8) }) =
        FamilySplit(pool.sources.mapValues { "build" },mapOf("crosscheck" to "tune"),samples)

    companion object {
        val standard = TableFamily(RailMount.BOLTED,NoseDatum.INSIDE_GAUGE,1260,84,86,29,35)
    }
}
