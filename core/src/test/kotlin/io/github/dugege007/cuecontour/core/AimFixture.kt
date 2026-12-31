package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 相机从左或右中袋看向桌面。传感器像点和单独给出的投影公式不调用被测投影。 */
internal class AimFixture(
    val balls: List<Ball> = practice, val lateral: Double = .6, val sign: Int = 1,
    val turn: Int = 0, val mirror: Boolean = false, val zoom: Boolean = false,
    val hide: (Int,Int) -> Boolean = { _,_ -> false },
) {
    val table = TableProfiles.STUDY.table
    val layout = ConfirmedLayout(table,balls)
    val key = ScanKey("aim",1,1)
    val matcher = BallRegistration(key,layout,2.0)
    val result = DirectPlanner.analyze(layout,BallGroup.SOLID,requestId=1)
    val planIndex = result.plans.indexOfFirst { it.pocketId == PocketId.MIDDLE_RIGHT }
    val r = table.ballDiameterMm/2
    private val along = sqrt(1-lateral*lateral)
    var time = 0L
        private set
    var live = true

    fun raw(p: TablePoint,z: Double = r): ImagePoint {
        val d = 2000+sign*along*(p.xMm-630)-lateral*z
        return ImagePoint(500+sign*915*(p.yMm-1270)/d,380-870*(sign*lateral*(p.xMm-630)+along*z)/d)
    }

    fun frame(): TrackedFrame {
        val info = FrameInfo(++time,1000,760)
        val k = CameraIntrinsics(info,915.0,870.0,500.0,380.0)
        val pose = PoseCamera.known(k,ModelPoint(630-sign*2000*along,1270.0,2000*lateral),
            Vec3(.0,sign.toDouble(),.0),Vec3(-sign*lateral,.0,-along))
        val viewport = PreviewTransform(info,FrameCrop(40,20,920,720,turn),
            if (turn%180 == 0) 920 else 720,if (turn%180 == 0) 770 else 970,fill=zoom,mirror=mirror)
        val full = TableMask.polygon(info,listOf(ImagePoint(.0,.0),ImagePoint(1000.0,.0),
            ImagePoint(1000.0,760.0),ImagePoint(.0,760.0)))
        return TrackedFrame(key,table,pose,viewport,full.retaining { x,y -> !hide(x,y) }) {
            live && time == info.timestampNs && it >= time && it-time < 100
        }
    }

    fun observe(
        f: TrackedFrame, shift: Double = .0, move: Boolean = false, skip: String? = null,
    ): RegisteredBalls? {
        val centers = balls.filterNot { it.id == skip }.associate { b ->
            val p = raw(b.center)
            b.id to p.copy(xPx=p.xPx+shift)
        }
        return matcher.observe(f,BallWitness(key,f.camera.info,centers,move),time)
    }

    fun ready(): RegisteredBalls {
        check(observe(frame()) == null)
        return requireNotNull(observe(frame()))
    }

    fun screen(f: TrackedFrame, p: TablePoint, z: Double = r) = requireNotNull(f.preview.screen(raw(p,z)))
    fun draw(
        current: RegisteredBalls, mode: HudMode, strip: Boolean = false, contact: Boolean = true,
        index: Int = max(planIndex,0), width: Double = 2.0,
    ) = requireNotNull(current.projectShot(result,index,HudStyle(mode,contact,strip,width),time))

    companion object {
        val practice = listOf(
            Ball("c",BallKind.CUE,TablePoint(215.0,1270.0)),
            Ball("t",BallKind.SOLID,TablePoint(850.0,1270.0)),
            Ball("s",BallKind.STRIPE,TablePoint(640.0,966.0)),
            Ball("8",BallKind.EIGHT,TablePoint(760.0,1670.0)),
        )
    }
}
