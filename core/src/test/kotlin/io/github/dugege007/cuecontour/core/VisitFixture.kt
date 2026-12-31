package io.github.dugege007.cuecontour.core

import kotlin.math.*
import kotlin.random.Random

/** 纯合成的毫米量具和固定扶手纹理。刻意把一般模板和带独立量测的模型分开。 */
internal fun surveyedShape(width: Double = 1260.0, rightExtra: Double = .0): TableShape {
    fun measured(mm: Double) = Dimension(mm,Evidence.MEASURED,"fixture",.4,2)
    val template = TableShape.template(TableProfiles.STUDY.table)
    fun jaw(s: Shoulder?, id: PocketId) = Shoulder(
        measured(s!!.tangent.mm + if (id == PocketId.MIDDLE_RIGHT) rightExtra/2 else .0), measured(s.radius.mm),
    )
    val rails = template.rails.mapValues { (id,r) ->
        RailShape(measured(r.height.mm),jaw(r.start,id.from),jaw(r.end,id.to))
    }
    return TableShape(measured(width),measured(2540.0),measured(57.15),rails)
}

internal class VisitFixture(val shape: TableShape = surveyedShape()) {
    val key = ScanKey("visit",1,3)
    val nearest = NearestTable(2,100,.0)
    val reader = LandmarkReader(key,nearest,shape,RailStrip(85.0,42.0))
    val search = TableRecognizer(reader)
    var now = 0L
        private set
    private val w = shape.width.mm
    private val h = shape.length.mm

    fun frame(
        texture: Int, eyeX: Int, rotation: TableDirection = TableDirection.SAME,
        sites: Set<RailSite> = RailSite.all, plain: Boolean = false,
        glare: Boolean = false, badCheck: Boolean = false, cover: Boolean = false,
        symmetric: Boolean = false, dim: Int = 0, neighbour: Boolean = false,
    ): LandmarkReader.View? {
        val info = FrameInfo(++now,1080,1120)
        val mask = TableMask.polygon(info,listOf(
            ImagePoint(.0,.0),ImagePoint(1080.0,.0),ImagePoint(1080.0,1120.0),ImagePoint(.0,1120.0)))
        val visible = if (cover) mask.retaining { x,_ -> x < 420 } else mask
        val sight = TableSight(5,"mm",DistanceBand(2980.0,3000.0),true,mask,visible)
        val all = if (neighbour) listOf(sight,sight.copy(track = 7,distance = DistanceBand(1900.0,2000.0))) else listOf(sight)
        val ticket = nearest.observe(info,all,now) as? TableDecision.Selected ?: return null
        val k = CameraIntrinsics(info,920.0,920.0,540.0,560.0)
        fun at(x: Double, y: Double, z: Double = .0) =
            ImagePoint(540 + (x-w/2-eyeX)*920/(3000-z), 560 + (y-h/2)*920/(3000-z))
        val points = listOf(.0 to 340.0,.0 to 2200.0,w to 380.0,w to 1980.0,w/2 to .0,w/2 to h)
        val anchors = points.map { (x,y) -> PoseAnchor(info,ModelPoint(x,y,.0),at(x,y)) }
        val checks = listOf(.0 to .0, w to .0, .0 to h,w to h).map { (x,y) ->
            PoseAnchor(info,ModelPoint(x,y,.0),at(x + if (badCheck) 80 else 0,y))
        }
        val pixels = IntArray(info.widthPx*info.heightPx) { 0xff287758.toInt() }
        // 不同机位故意换一批台面点，纹理的真值只由扶手位置和独立种子确定。
        val ball = at(w/2 + 7*now,h/2)
        for (dx in -8..8) for (dy in -8..8) {
            pixels[(ball.yPx.toInt()+dy)*info.widthPx + ball.xPx.toInt()+dx] = -1
        }
        if (!plain) for ((index,site) in RailSite.all.withIndex()) {
            val pattern = (0..31).shuffled(Random(texture*71 + if (symmetric) 0 else index)).take(16).toSet()
            for (i in 0..31) {
                val d = 85 + (i/8-1.5)*14
                val u = (i%8-3.5)*20
                val t = site.quarter/4.0
                val (x,y) = when (site.rail) {
                    RailId.TOP -> w*t+u to -d
                    RailId.RIGHT_TOP -> w+d to h/2*t+u
                    RailId.RIGHT_BOTTOM -> w+d to h/2*(1+t)+u
                    RailId.BOTTOM -> w*(1-t)-u to h+d
                    RailId.LEFT_BOTTOM -> -d to h-h/2*t-u
                    RailId.LEFT_TOP -> -d to h/2*(1-t)-u
                }
                val p = at(if (rotation.flipX) w-x else x,if (rotation.flipY) h-y else y,42.0)
                val v = if (glare) 255 else (if (i in pattern) 178 else 65) + dim
                for (dx in -1..1) for (dy in -1..1) {
                    pixels[(p.yPx.toInt()+dy)*info.widthPx + p.xPx.toInt()+dx] = 0xff000000.toInt() or (v*65793)
                }
            }
        }
        return reader.read(ticket,now,TablePhoto(info,pixels),k,anchors,checks,sites)
    }

    fun observe(texture: Int, side: Int, order: TableDirection = TableDirection.SAME): LandmarkReader.View {
        if (now == 0L) frame(texture,side,order)
        return requireNotNull(frame(texture,side,order))
    }

    fun save(id: String, texture: Int, symmetric: Boolean = false): TableMemory {
        if (now == 0L) frame(texture,800)
        val a = requireNotNull(frame(texture,800,symmetric=symmetric))
        val b = requireNotNull(frame(texture,-800,symmetric=symmetric,dim = -12))
        return TableMemory(id,"version-$id",shape,requireNotNull(reader.combine(a,b,now)))
    }
}
