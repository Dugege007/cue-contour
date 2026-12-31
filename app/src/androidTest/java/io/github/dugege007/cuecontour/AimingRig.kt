package io.github.dugege007.cuecontour

import io.github.dugege007.cuecontour.capture.AimingSession
import io.github.dugege007.cuecontour.core.*

/** 球心由独立相机公式生成，试验不申请相机权限，也不向生产环境提供替代位姿。 */
internal class AimingRig(empty: Boolean = false, val scene: MeasuredPreview = MeasuredPreview()) {
    val lease = scene.start()
    val white = Ball("w",BallKind.CUE,TablePoint(360.0,1190.0))
    val red = Ball("3",BallKind.SOLID,TablePoint(250.0,540.0))
    val blue = Ball("10",BallKind.STRIPE,TablePoint(400.0,540.0))
    val eight = Ball("8",BallKind.EIGHT,TablePoint(950.0,1550.0))
    val layout = ConfirmedLayout(scene.table,listOf(white,red,blue,eight).filter { !empty || it != red })
    var offset = 0L
    val session = AimingSession(lease,layout,{ scene.now+offset })
    var width = 640
    var height = 720
    var turn = 0

    private fun raw(ball: Ball): ImagePoint {
        val x = ball.center.xMm-630
        val y = ball.center.yMm-1270
        val z = 28.575
        val d = 2600-.8*y-.6*z
        return ImagePoint(320+660*x/d,360+660*(.6*y-.8*z)/d)
    }

    fun screen(ball: Ball) = requireNotNull(transform().screen(raw(ball)))
    fun witness(move: Boolean = false) = BallWitness(scene.key,scene.info,
        layout.balls.associate { it.id to raw(it) },move)
    private fun transform() = PreviewTransform(scene.info,FrameCrop(0,0,640,720,turn),width,height)

    fun next(sample: Boolean = true, aligned: Boolean = true): RegisteredBalls? {
        scene.advance()
        lease.display(scene.ticket,scene.solve(lease),transform(),scene.now,oriented=aligned)
        return if (sample) session.observe(witness()) else null
    }

    fun ready(solve: Boolean = true): RegisteredBalls {
        check(next() == null)
        check(next() == null)
        val result = requireNotNull(next())
        if (solve) check(session.submit(session.request,session.request.solve()))
        return result
    }
}
