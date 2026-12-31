package io.github.dugege007.cuecontour.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import io.github.dugege007.cuecontour.core.*
import kotlin.math.hypot

internal data class CastCloud(val source: SmokePoint, val role: Int, val at: Offset, val radius: Float, val age: Float)
internal data class RunningFace(
    val role: Int, val at: Offset, val radius: Float, val phase: MotionPhase,
    val heading: Offset, val elapsedMs: Long, val brakeMs: Long?, val roomy: Boolean,
)

/**
 * 仅用于受控回放。独立连续观测的发布方逐帧调用 accept，重绘只读本帧，不续期。
 * keepClear 必须核对整块区域，排除当帧手、杆、控件和未知遮挡；null 角色表示只能画在可见台呢上。
 * 相机来源、桌或朝向改变时销毁本实例，重新绑定经过核验的角色表。
 */
internal class MotionCast(
    private val key: ScanKey, private val table: TableSpec, actors: Map<String, Int>,
) {
    private val roles = actors.filterValues { role -> role in 0..15 && actors.values.count { it == role } == 1 }
    private val trail = MotionTrail(key, table, roles.keys)
    private var frame: TrackedFrame? = null
    private var current = emptyList<BallMotion>()
    private var clearRegion: ((String?, ImagePoint, Double) -> Boolean)? = null
    private var lastStamp = -1L
    private var closed = false
    private val radius = table.ballDiameterMm / 2

    /** 关闭、退后台、减少动态效果、失去连续配准时不再保留可复活的帧和粒子。 */
    fun close() {
        closed = true
        frame = null
        current = emptyList()
        clearRegion = null
        trail.clear()
    }

    fun accept(
        next: TrackedFrame?, observations: List<BallMotion>, nowNs: Long,
        keepClear: (id: String?, center: ImagePoint, marginPx: Double) -> Boolean,
    ): List<SmokePoint> {
        if (closed) return emptyList()
        if (next == null || next.key != key || next.table.revision != table.revision ||
            next.table.widthMm != table.widthMm || next.table.heightMm != table.heightMm ||
            next.table.ballDiameterMm != table.ballDiameterMm || next.table.pockets != table.pockets ||
            !next.valid(nowNs)) {
            close()
            return emptyList()
        }
        if (next.stampNs <= lastStamp) return emptyList()
        frame?.let { old ->
            if (old.preview.crop.clockwise != next.preview.crop.clockwise || old.preview.mirror != next.preview.mirror) {
                close()
                return emptyList()
            }
        }
        lastStamp = next.stampNs
        frame = next
        clearRegion = keepClear
        val visible = observations.groupBy { it.id }.values.mapNotNull { duplicates ->
            val observation = duplicates.singleOrNull() ?: return@mapNotNull null
            val p = observation.points.lastOrNull() ?: return@mapNotNull null
            val mark = next.project(p.center.atHeight(radius), nowNs) ?: return@mapNotNull null
            if (!keepClear(observation.id, mark, 1.0)) return@mapNotNull null
            observation
        }
        val born = trail.sample(lastStamp, visible)
        current = visible.filter { trail.present(it.id) }
        return born
    }

    private fun active(nowNs: Long): TrackedFrame? {
        val view = frame ?: return null
        if (!view.valid(nowNs)) {
            close()
            return null
        }
        return view
    }

    private fun ImagePoint.offset() = Offset(xPx.toFloat(), yPx.toFloat())

    /** 从当前相机与预览比例求同深度球的局部尺度。台面锚点和球心高度分开计算。 */
    private fun TrackedFrame.sizeAt(point: ModelPoint): Double {
        val depth = camera.forward.dot(point - camera.eye)
        if (depth <= radius) return .0
        return radius * minOf(camera.optics.fxPx, camera.optics.fyPx) * preview.scale / depth
    }

    // 用不到半像素的短横线，复用整幅可见区和抗锯齿边界检验。未知或过大的足迹宁可不画。
    private fun FrameInk.fits(point: ImagePoint, margin: Double, nowNs: Long): Boolean {
        val end = ImagePoint(point.xPx + .25, point.yPx)
        val pass = cut(point, end, margin * 2.0, nowNs).singleOrNull() ?: return false
        return pass.from == point && pass.to == end
    }

    fun clouds(nowNs: Long): List<CastCloud> {
        val view = active(nowNs) ?: return emptyList()
        val cloth = FrameInk(view, current.map { it.points.last().center })
        val clear = clearRegion ?: return emptyList()
        return trail.remaining(nowNs).mapNotNull { puff ->
            val age = (nowNs - puff.bornNs).toFloat() / SmokePoint.LIFE_NS
            val point = puff.center.atHeight(0.0)
            val at = view.project(point, nowNs) ?: return@mapNotNull null
            val size = view.sizeAt(point) * (.17 + age * .34)
            val extent = size * 1.65 + 1.0
            if (size < .5 || !clear(null, at, extent) || !cloth.fits(at, extent, nowNs)) return@mapNotNull null
            CastCloud(puff, roles.getValue(puff.id), at.offset(), size.toFloat(), age)
        }
    }

    fun faces(nowNs: Long): List<RunningFace> {
        val view = active(nowNs) ?: return emptyList()
        val clear = clearRegion ?: return emptyList()
        return current.mapNotNull { motion ->
            val point = motion.points.last().center
            val center = point.atHeight(radius)
            val at = view.project(center, nowNs) ?: return@mapNotNull null
            val size = view.sizeAt(center)
            val ink = FrameInk(view, current.filter { it.id != motion.id }.map { it.points.last().center })
            if (size < 3 || !clear(motion.id, at, size) || !ink.fits(at, size, nowNs)) return@mapNotNull null
            val roomy = clear(motion.id, at, size * 2.2) && ink.fits(at, size * 2.2, nowNs)
            // 方向取已走过的球心连线。用本帧位姿同时投影两端，跟拍时不看屏幕帧差。
            val heading = trail.direction(motion.id)?.let { direction ->
                view.project((point - direction * radius).atHeight(radius), nowNs)?.let { back ->
                    val dx = at.xPx - back.xPx
                    val dy = at.yPx - back.yPx
                    val norm = hypot(dx, dy).coerceAtLeast(.01)
                    Offset((dx / norm).toFloat(), (dy / norm).toFloat())
                }
            } ?: Offset.Zero
            RunningFace(
                roles.getValue(motion.id), at.offset(), size.toFloat(), motion.phase, heading,
                (nowNs - (trail.since(motion.id) ?: nowNs)) / 1_000_000L,
                trail.stoppedAt(motion.id)?.let { (nowNs - it) / 1_000_000L }, roomy,
            )
        }
    }

    fun draw(scope: DrawScope, nowNs: Long, mode: CastMode, reducedMotion: Boolean) {
        if (mode == CastMode.OFF || reducedMotion) {
            close()
            return
        }
        val view = active(nowNs) ?: return
        if (scope.size.width != view.preview.width.toFloat() || scope.size.height != view.preview.height.toFloat()) {
            close()
            return
        }
        clouds(nowNs).forEach { scope.drawCloud(it) }
        faces(nowNs).forEach { scope.drawRunner(it, mode) }
    }
}
