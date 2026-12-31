package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 受控回访先以独立纹理验明身份，再用解析标尺生成图像点。核验始终用另一方向。 */
internal class ShoulderRig(
    val shape: TableShape = surveyedShape(), texture: Int = 87, val width: Int = 1024, val height: Int = 1200,
) {
    val site = ShoulderSite(RailId.RIGHT_TOP,false)
    val memory = VisitFixture(shape).save("T20-$texture",texture)
    val match = with(VisitFixture(shape)) {
        search.compare(listOf(memory),observe(texture,-720),observe(texture,780),now)
    }
    val key = requireNotNull(match.key)
    val table = requireNotNull(shape.calibrationSpec(memory.revision))
    private var serial = 0L
    private val w = shape.width.mm
    private val h = shape.length.mm

    fun frame(
        degrees: Int, hidden: Boolean = false, other: Boolean = false,
        scan: ScanKey = key,
    ): TrackedFrame {
        val radians = degrees*PI/180
        val eye = ModelPoint(w/2+680*cos(radians),h/2+680*sin(radians),3100.0)
        val info = FrameInfo(++serial,width,height)
        val k = CameraIntrinsics(info,836.0,836.0,width/2.0,height/2.0)
        val pose = PoseCamera.known(k,eye,Vec3(1.0,.0,.0),Vec3(.0,1.0,.0))
        val display = PreviewTransform(info,FrameCrop(0,0,width,height,0),width,height)
        val mask = TableMask.polygon(info,listOf(ImagePoint(.0,.0),ImagePoint(width.toDouble(),.0),
            ImagePoint(width.toDouble(),height.toDouble()),ImagePoint(.0,height.toDouble())))
        return TrackedFrame(scan,if (other) TableProfiles.STUDY.table else table,pose,display,
            if (hidden) mask.retaining { _,_ -> false } else mask) { it == info.timestampNs && serial == info.timestampNs }
    }

    fun source(f: TrackedFrame) = TraceSource(key,f.camera.info,w,h,.1,.95)
    fun open(s: ShoulderSite = site, prior: Int = 0): ShoulderRefinement {
        val frame = frame(0)
        return requireNotNull(ShoulderRefinement.open(match,frame,serial,s,ShoulderCoverage(s,prior)))
    }

    /** 以单独的正俯视相机生成像点，不走待测角度站反投影。 */
    private fun project(f: TrackedFrame, p: TablePoint, z: Double) =
        ImagePoint(width/2.0+836*(p.xMm-f.camera.eye.x)/(3100-z),
            height/2.0+836*(p.yMm-f.camera.eye.y)/(3100-z))

    fun trace(
        f: TrackedFrame, s: ShoulderSite = site, tangent: Double = .8, radius: Double = -.3,
        source: TraceSource = source(f), bad: Boolean = false, jitter: Double = .0,
    ): JawSurvey {
        val original = requireNotNull(s.jaw(shape))
        val from = table.pockets.getValue(if (s.start) s.rail.from else s.rail.to).entry
        val end = table.pockets.getValue(if (s.start) s.rail.to else s.rail.from).entry
        val inward = (TablePoint(w/2,h/2)-from)
        val along = (end-from).unit
        val outside = along.right * if (along.right.dot(inward) < 0) 1.0 else -1.0
        val r = original.radius.mm+radius
        val t = original.tangent.mm+tangent
        val z = shape.rails.getValue(s.rail).height.mm
        return JawSurvey(source,s,(0..20).map { i ->
            val a = i*PI/40
            val point = from + along*(t-r*sin(a)+if (bad && i == 6) 5.0 else jitter*cos(i*2.0)) +
                outside*(r-r*cos(a))
            ShoulderDot(a,project(f,point,z))
        })
    }

    fun hold(
        f: TrackedFrame, s: ShoulderSite = site, tangent: Double = .8, radius: Double = -.3,
        neighbour: Double = .0, railShiftPx: Double = .0, ballShiftMm: Double = .0,
        jitter: Double = .0,
    ): ShoulderHoldout {
        val edges = RailId.entries.associateWith { id ->
            val a = table.pockets.getValue(id.from).entry
            val b = table.pockets.getValue(id.to).entry
            val p = project(f,a+(b-a)*.27,.0)
            RailCheck(.27,p.copy(xPx=p.xPx+railShiftPx))
        }
        val center = TablePoint(590.0,1720.0)
        return ShoulderHoldout(trace(f,s,tangent,radius,jitter=jitter),trace(f,s.neighbour,neighbour,.0),
            edges,listOf(BallCheck(center,project(f,center+Vec(ballShiftMm,.0),table.ballDiameterMm/2))))
    }
}
