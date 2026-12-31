package io.github.dugege007.cuecontour

import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.history.*
import kotlin.random.Random

/** 独立的模拟量具和固定纹理。复访时重建流，重新测量库点、用袋口做留出。 */
internal class RevisitRig(val store: TableArchive, val key: ScanKey = ScanKey("synthetic",1,1)) {
    private fun measured(v: Double) = Dimension(v,Evidence.MEASURED,"synthetic",.3,2)
    private fun jaw(v: Shoulder?) = Shoulder(measured(v!!.tangent.mm),measured(v.radius.mm))
    private val template = TableShape.template(TableProfiles.STUDY.table)
    val shape = TableShape(measured(1260.0),measured(2540.0),measured(57.15),
        template.rails.mapValues { (_,s) -> RailShape(measured(s.height.mm),jaw(s.start),jaw(s.end)) })
    val nearest = NearestTable(2,100_000_000L,.0)
    val reader = LandmarkReader(key,nearest,shape,RailStrip(85.0,42.0))
    var active = true
    var now = 0L
    private var shift = .0
    private var vertical = .0
    private val registration = PreviewRegistration(nearest,100_000_000L,3.0) { true }

    init { frame(-780) }

    fun point(x: Double, y: Double, h: Double = .0) =
        ImagePoint(488+835*(x-630-shift)/(3000-h),560+835*(y-1270-vertical)/(3000-h))

    fun frame(
        dx: Int, dy: Int = 0, fail: Boolean = false, hidden: ((Int,Int) -> Boolean)? = null,
    ): RevisitFrame? {
        shift = dx.toDouble()
        vertical = dy.toDouble()
        now += 30_000_000L
        val info = FrameInfo(now,976,1120)
        val mask = TableMask.polygon(info,listOf(
            ImagePoint(.0,.0),ImagePoint(976.0,.0),ImagePoint(976.0,1120.0),ImagePoint(.0,1120.0)))
        val seen = if (hidden == null) mask else mask.retaining { x,y -> !hidden(x,y) }
        val ticket = nearest.observe(info,listOf(TableSight(9,"mm",DistanceBand(2980.0,3040.0),true,mask,seen)),now)
            as? TableDecision.Selected ?: return null
        val k = CameraIntrinsics(info,835.0,835.0,488.0,560.0)
        val preview = PreviewTransform(info,FrameCrop(0,0,976,1120,0),488,560)
        val controls = listOf(
            RailControl(RailId.TOP,.5,point(630.0,.0)),RailControl(RailId.BOTTOM,.5,point(630.0,2540.0)),
            RailControl(RailId.RIGHT_TOP,.5,point(1260.0,635.0)),RailControl(RailId.RIGHT_BOTTOM,.5,point(1260.0,1905.0)),
            RailControl(RailId.LEFT_BOTTOM,.5,point(.0,1905.0)),RailControl(RailId.LEFT_TOP,.5,point(.0,635.0)),
        )
        val checks = reader.table.pockets.mapValues { (id,p) ->
            point(p.entry.xMm + if (id == PocketId.TOP_RIGHT && fail) 45 else 0,p.entry.yMm)
        }
        return RevisitFrame(ticket,k,preview,controls,checks)
    }

    fun texture(m: RevisitFrame, seed: Int): TablePhoto {
        val image = IntArray(976*1120) { 0xff31472f.toInt() }
        for ((index,s) in RailSite.all.withIndex()) {
            val start = reader.table.pockets.getValue(s.rail.from).entry
            val end = reader.table.pockets.getValue(s.rail.to).entry
            val u = (end-start).unit
            val origin = start + (end-start)*(s.quarter/4.0)
            val pattern = (0..31).shuffled(Random(11*seed+index)).take(16)
            for (i in 0..31) {
                val p = origin + u*((i%8-3.5)*20) - u.right*(85+(i/8-1.5)*14)
                val xy = point(p.xMm,p.yMm,42.0)
                for (x in -1..1) for (y in -1..1) {
                    val column = xy.xPx.toInt()+x
                    val row = xy.yPx.toInt()+y
                    if (column !in 0 until 976 || row !in 0 until 1120) continue
                    image[row*976+column] =
                        if (i in pattern) 0xffca9975.toInt() else 0xff413924.toInt()
                }
            }
        }
        return TablePhoto(m.optics.info,image)
    }

    fun enroll(seed: Int, sites: Set<RailSite> = RailSite.all, family: TableFamily? = null): ArchivedTable {
        fun read(side: Int): LandmarkReader.View {
            val m = requireNotNull(frame(side))
            return requireNotNull(reader.read(m.ticket,now,texture(m,seed),m.optics,
                m.points(reader.table,TableDirection.SAME),m.checks(reader.table,TableDirection.SAME),sites))
        }
        val marks = requireNotNull(reader.combine(read(-780),read(780),now))
        return store.create("训练桌",shape,marks,family)
    }

    fun visit(catalog: TableCatalog = store.catalog()) = TableRevisit(reader,catalog,registration,{ active },{ now })

    fun begin(scan: ScanState) = scan.beginRevisit(nearest,requireNotNull(frame(-760)).ticket,
        shape,reader.surface,store.catalog(),registration) { now }

    fun probe(visit: TableRevisit, side: Int, seed: Int, fixed: Set<RailSite> = RailSite.all): TableRevisit.Finding {
        val frame = requireNotNull(frame(side,120))
        return requireNotNull(visit.inspect(frame,texture(frame,seed),fixed))
    }

    fun review(seed: Int): TableRevisit.Review {
        val visit = visit()
        probe(visit,820,seed)
        return requireNotNull(visit.review(probe(visit,-820,seed)))
    }
}
