package io.github.dugege007.cuecontour.core

import kotlin.math.*

/**
 * 后摄与传感器均为同一单调时基时才提供此缓冲。设备右、上、朝用户，
 * 转为图像右、下、向前，再补从设备自然方向到分析图像的顺时针旋转。
 */
class CameraMotion {
    private data class Sample(val time: Long, val vector: Vec3)
    private val rates = ArrayDeque<Sample>()
    private val gravity = ArrayDeque<Sample>()

    @Synchronized
    fun gyroscope(timeNs: Long, radiansPerSecond: Vec3) = add(rates,timeNs,radiansPerSecond)

    @Synchronized
    fun gravity(timeNs: Long, metresPerSecondSquared: Vec3) = add(gravity,timeNs,metresPerSecondSquared)

    @Synchronized
    fun clear() {
        rates.clear()
        gravity.clear()
    }

    private fun add(list: ArrayDeque<Sample>, time: Long, v: Vec3) {
        if (time < 0 || time <= (list.lastOrNull()?.time ?: -1L)) return
        while (list.size >= 128 || list.isNotEmpty() && time-list.first().time > 700_000_000L) list.removeFirst()
        list.addLast(Sample(time,v))
    }

    internal class Reading(val up: Vec3?, val turn: Vec3?, val fast: Boolean)

    @Synchronized
    internal fun read(from: Long?, stamp: Long, clockwise: Int): Reading {
        fun camera(v: Vec3) = when (clockwise) {
            0 -> Vec3(v.x,-v.y,-v.z)
            90 -> Vec3(v.y,v.x,-v.z)
            180 -> Vec3(-v.x,v.y,-v.z)
            270 -> Vec3(-v.y,-v.x,-v.z)
            else -> throw IllegalArgumentException("相机旋转必须为直角")
        }
        val up = gravity.minByOrNull { abs(it.time-stamp) }
            ?.takeIf { abs(it.time-stamp) <= 60_000_000L && it.vector.length in 8.5..11.0 }
            ?.let { camera(it.vector).unit }
        val fast = rates.any { abs(it.time-stamp) <= 25_000_000L && it.vector.length > 2.2 }
        if (from == null || stamp-from !in 1..250_000_000L) return Reading(up,null,fast)
        // 仅积分曝光起点之间的有覆盖区间。两端插值，禁止拿回调抵达时间补缺样本。
        val first = rates.indexOfLast { it.time <= from }
        if (first < 0 || rates.last().time < stamp) return Reading(up,null,fast)
        var turn = Vec3(.0,.0,.0)
        for (i in first until rates.lastIndex) {
            val a = rates[i]
            val b = rates[i+1]
            if (a.time >= stamp) break
            if (b.time-a.time > 45_000_000L) return Reading(up,null,fast)
            val lo = max(from,a.time)
            val hi = min(stamp,b.time)
            val t = ((lo - a.time) + (hi - lo)*.5)/(b.time-a.time)
            val rate = camera(a.vector*(1-t) + b.vector*t)
            if (rate.length > 2.2) return Reading(up,null,true)
            turn += rate*((hi-lo)*1e-9)
        }
        return Reading(up,turn,fast)
    }
}

/** 镜头旋转后，同一世界方向在新相机系中反向旋转。纯转动不会移动光心。 */
internal fun PoseCamera.predict(k: CameraIntrinsics, turn: Vec3): PoseCamera {
    val angle = turn.length
    if (angle < 1e-9) return PoseCamera.known(k,eye,right,down)
    val axis = turn * (-1/angle)
    fun rotate(v: Vec3) = v + axis.cross(v)*sin(angle) + axis.cross(axis.cross(v))*(1-cos(angle))
    val x = rotate(Vec3(right.x,down.x,forward.x))
    val y = rotate(Vec3(right.y,down.y,forward.y))
    val z = rotate(Vec3(right.z,down.z,forward.z))
    return PoseCamera.known(k,eye,Vec3(x.x,y.x,z.x),Vec3(x.y,y.y,z.y))
}

internal fun PoseCamera.tilt() = Vec3(right.z,down.z,forward.z)

internal fun PoseCamera.orientationError(other: PoseCamera): Double =
    acos(((right.dot(other.right)+down.dot(other.down)+forward.dot(other.forward)-1)*.5).coerceIn(-1.0,1.0))

internal fun PoseCamera.toward(other: PoseCamera): Vec3 {
    val a = Vec3(right.x,down.x,forward.x)
    val b = Vec3(right.y,down.y,forward.y)
    val x = Vec3(other.right.x,other.down.x,other.forward.x)
    val y = Vec3(other.right.y,other.down.y,other.forward.y)
    return (a.cross(x) + b.cross(y) + tilt().cross(other.tilt()))*.5
}
