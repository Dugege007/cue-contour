package io.github.dugege007.cuecontour.core

import kotlin.math.*

/** 独立针孔造图，不调用检测端的投影、求交或定距。运动来源不提供桌平面标高。 */
internal object ParallaxScene {
    data class Desk(val x: Double, val y: Double, val color: Int, val width: Double = 1260.0) {
        fun distance(eyeX: Double, height: Double) = hypot(height,
            hypot(maxOf(.0, x - eyeX, eyeX - x - width), maxOf(.0, y, -y - 2540)))
    }

    val a = Desk(-1460.0, 300.0, 0xff176a53.toInt())
    val b = Desk(320.0, 2200.0, 0xff237b69.toInt(), 1270.0)
    val c = Desk(-3090.0, 3100.0, 0xff195691.toInt())
    val path = listOf(-480.0,-260.0,-40.0,105.0,225.0)
    private const val width = 1080
    private const val height = 720
    private const val f = 480.0

    data class Input(
        val rgb: TablePhoto, val motion: SurveyMotion, val clear: TableMask,
        val nearestMm: Double, val nearPixel: ImagePoint, val farPixel: ImagePoint,
    )

    fun render(
        stamp: Long, x: Double, z: Double = 1900.0, desks: List<Desk> = listOf(a,b),
        yaw: Double = .0, reportedX: Double = x, scale: String = "indoor", offset: Double = 825.0,
    ): Input {
        val info = FrameInfo(stamp,width,height)
        val pixels = IntArray(width * height) { 0xff423831.toInt() }
        val cos = cos(yaw)
        val sin = sin(yaw)
        for (j in 0 until height) {
            val v = (j + .5 - height * .5) / f
            val depth = z / (.8 - .6 * v)
            val dy = depth * (.6 + .8 * v)
            for (i in 0 until width) {
                val dx = depth * (i + .5 - width * .5) / f
                val xx = x + cos * dx - sin * dy
                val yy = sin * dx + cos * dy
                for (desk in desks) {
                    if (xx >= desk.x && xx <= desk.x + desk.width && yy >= desk.y && yy <= desk.y + 2540) {
                        pixels[j * width + i] = desk.color
                        break
                    }
                }
            }
        }
        fun center(desk: Desk): ImagePoint {
            val u = desk.x + desk.width * .5 - x
            val v = desk.y + 1270
            val dy = v * cos - u * sin
            val depth = .6 * dy + .8 * z
            return ImagePoint(width * .5 + f * (u * cos + v * sin) / depth,
                height * .5 + f * (.8 * dy - .6 * z) / depth)
        }
        // 外部读数含位置、角度小偏差，局部坐标原点也可以垂移。
        val bias = if (stamp % 2L == 0L) 1.0 else -1.0
        val camera = PoseCamera.known(
            CameraIntrinsics(info,f,f,width*.5,height*.5), ModelPoint(reportedX + bias, -bias, offset + z + bias),
            Vec3(cos(yaw + bias*.0003),sin(yaw + bias*.0003),.0),
            Vec3(-.8 * sin(yaw + bias*.0003),.8 * cos(yaw + bias*.0003),.6),
        )
        val mask = TableMask.polygon(info, listOf(ImagePoint(.0,.0),ImagePoint(width.toDouble(),.0),
            ImagePoint(width.toDouble(),height.toDouble()), ImagePoint(.0,height.toDouble())))
        val order = desks.sortedBy { it.distance(x,z) }
        return Input(TablePhoto(info,pixels),SurveyMotion(camera,scale,2.0,.0004),mask,
            order.first().distance(x,z),center(order.first()),center(order.last()))
    }
}
