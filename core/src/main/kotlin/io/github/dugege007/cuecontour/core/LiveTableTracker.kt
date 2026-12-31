package io.github.dugege007.cuecontour.core

import kotlin.math.*

enum class AlignmentState { FIND_TABLE, MULTIPLE, STABILIZING, TOO_FAST, INCONSISTENT, TRACKING }
enum class CameraMove { STILL, LEFT, RIGHT, FORWARD, BACK, UP, DOWN }

/** 只针对当前取景的临时桌坐标，不提供历史身份、球位、瞄准或存档权限。 */
class TableAlignment internal constructor(
    val camera: PoseCamera,
    val strokes: List<InkSegment>,
    val edges: Int,
    val pockets: Int,
    val gyro: Boolean,
    val gravity: Boolean,
    val movement: CameraMove,
    val displacementMm: Vec3?,
    val bedCorners: List<ImagePoint>,
    internal val segment: Any,
    internal val tone: Int,
    internal val table: TableSpec,
) {
    /** 调用方已核对同一裁剪和旋转。完整快门先复核四角，再保留原相机的主点与双轴焦距。 */
    fun calibrationFor(spec: TableSpec, output: FrameInfo): CameraCalibration? {
        val input = camera.info
        if (!table.sameGeometry(spec) || input.timestampNs != output.timestampNs || bedCorners.size != 4) return null
        val sx = output.widthPx.toDouble()/input.widthPx
        val sy = output.heightPx.toDouble()/input.heightPx
        if (abs(sx-sy)*min(input.widthPx,input.heightPx) > max(sx,sy)) return null
        val corners = bedCorners.map { ImagePoint(it.xPx*sx,it.yPx*sy) }
        val check = try {
            CameraCalibration.fit(spec,output,corners)
        } catch (_: IllegalArgumentException) { return null }
        if (check.metricResidual > .15) return null
        val k = camera.optics
        val scaled = CameraIntrinsics(output,sx*k.fxPx,sy*k.fyPx,sx*k.cxPx,sy*k.cyPx)
        val full = PoseCamera.known(scaled,camera.eye,camera.right,camera.down)
        return CameraCalibration.fromPose(spec,full,check.metricResidual)
    }
}

class AlignmentResult internal constructor(val state: AlignmentState, val alignment: TableAlignment? = null)

/** 每次取景单独持有，在分析线程串行调用。只保留相机位姿，不持有图像。 */
class LiveTableTracker(
    private val table: TableSpec, band: RailBand = RailBand(44.0,42.0),
) {
    private val locator = LiveTableLocator(table,band)
    private val stabilizer = PoseStabilizer(table)
    private val history = ArrayDeque<PoseCamera>()
    private var lastTime = -1L
    private var lastTone = -1
    private var consecutive = 0
    private var segment = Any()
    private var observedLens: CameraIntrinsics? = null
    private var fullSince = -1L
    private var scaleWindowNs = 0L
    private var suppliedLens: CameraIntrinsics? = null
    private var nominal = false

    private fun lost(state: AlignmentState): AlignmentResult {
        if (state != AlignmentState.FIND_TABLE) observedLens = null
        fullSince = -1L
        if (consecutive > 0) segment = Any()
        history.clear()
        consecutive = 0
        lastTone = -1
        return AlignmentResult(state)
    }

    /** lens 与图像在同一坐标系。时钟来源未知时 motion 必须为空。标称焦距只作完整入镜时的后备值。 */
    @JvmOverloads
    fun observe(
        photo: TablePhoto, lens: CameraIntrinsics? = null, motion: CameraMotion? = null,
        sensorToImageDegrees: Int = 0, nominalLens: Boolean = false,
    ): AlignmentResult {
        val info = photo.info
        val stamp = info.timestampNs
        if (stamp <= lastTime || lens != null && lens.info != info) return lost(AlignmentState.INCONSISTENT)
        val old = history.lastOrNull()?.info ?: observedLens?.info
        if (stamp-lastTime > 250_000_000L || nominal != nominalLens ||
            old != null && (info.widthPx != old.widthPx || info.heightPx != old.heightPx) ||
            suppliedLens?.copy(info=info) != lens) {
            observedLens = null
            lost(AlignmentState.FIND_TABLE)
        }
        suppliedLens = lens
        nominal = nominalLens
        lastTime = stamp
        val previous = history.lastOrNull()
        val sensors = motion?.read(previous?.info?.timestampNs,stamp,sensorToImageDegrees)
        if (sensors?.fast == true) return lost(AlignmentState.TOO_FAST)
        val k = lens?.takeUnless { nominalLens } ?: previous?.optics?.copy(info=info)
        // 只短时借用同一连续取景曾经验证的焦距。短暂缺边后从当前三边重解，
        // 不保留上一桌的方向、光心、段号或球位。四边可见时独立重估。
        val recent = observedLens?.takeIf { k == null && stamp-it.info.timestampNs <= scaleWindowNs }
        val turn = sensors?.turn
        val predicted = if (previous != null && turn != null && k != null) previous.predict(k,turn) else null
        val reference = predicted ?: previous
        val hint = reference?.let { locator.hint(it,lastTone) }
        val result = locator.locate(photo,k,lens?.takeIf { nominalLens },recent?.copy(info=info),hint)
        if (result.multiple) return lost(AlignmentState.MULTIPLE)
        val measured = result.observation ?: return lost(AlignmentState.FIND_TABLE)
        if (recent != null && stamp-recent.info.timestampNs > 1_200_000_000L &&
            measured.edges == 3 && measured.pockets < 3) return lost(AlignmentState.FIND_TABLE)
        val raw = measured.camera
        val up = sensors?.up
        if (up != null && raw.tilt().dot(up) < cos(Math.toRadians(12.0))) return lost(AlignmentState.INCONSISTENT)
        val reverse = if (reference == null) raw.eye.y < table.heightMm/2
            else raw.orientationError(reference) > flip(raw).orientationError(reference)
        val expected = if (reverse && predicted != null) flip(predicted) else predicted
        if (expected != null && raw.orientationError(expected) > .075) return lost(AlignmentState.INCONSISTENT)
        val observation = locator.fuse(photo,measured,expected,up) ?: return lost(AlignmentState.INCONSISTENT)
        val aligned = if (reverse) flip(observation.camera) else observation.camera
        if (previous != null) {
            val dt = (stamp - previous.info.timestampNs)*1e-9
            if (abs(observation.tone-lastTone) > 5 || aligned.orientationError(previous) > .075 + dt*2.2 ||
                (aligned.eye-previous.eye).length > 95 + dt*2700) return lost(AlignmentState.INCONSISTENT)
        }
        val camera = if (previous == null) aligned else stabilizer.follow(previous,predicted,aligned)
        val strokes = locator.strokes(photo,observation.copy(camera=if (reverse) flip(camera) else camera))
        if (strokes.size < 25) return lost(AlignmentState.FIND_TABLE)
        lastTone = observation.tone
        history.addLast(camera)
        while (history.size > 32 || stamp-history.first().info.timestampNs > 440_000_000L) history.removeFirst()
        if (observation.edges != 4) fullSince = -1L else if (fullSince < 0) fullSince = stamp
        if (consecutive < 3) consecutive++
        if (consecutive < 3) return AlignmentResult(AlignmentState.STABILIZING)
        if (fullSince >= 0) {
            observedLens = camera.optics
            // 同一镜头连续看清四边至少半秒，绕到桌对面时才可延长尺度复核窗口。
            scaleWindowNs = if (stamp-fullSince >= 500_000_000L) 8_000_000_000L else 1_200_000_000L
        }
        val base = history.first()
        val delta = (camera.eye-base.eye).takeIf { stamp-base.info.timestampNs >= 140_000_000L }
        val corners = listOf(PocketId.TOP_LEFT,PocketId.TOP_RIGHT,PocketId.BOTTOM_RIGHT,PocketId.BOTTOM_LEFT)
            .mapNotNull { camera.project(it.anchor(table.widthMm,table.heightMm).atHeight(.0)) }
            .takeIf { observation.edges == 4 && it.size == 4 && it.all(info::includes) }.orEmpty()
        return AlignmentResult(AlignmentState.TRACKING,TableAlignment(
            camera,strokes,observation.edges,observation.pockets,predicted != null,up != null,
            movement(camera,delta),delta,corners,segment,observation.tone,table,
        ))
    }

    private fun flip(c: PoseCamera): PoseCamera {
        fun mirror(v: Vec3) = Vec3(-v.x,-v.y,v.z)
        val eye = ModelPoint(table.widthMm-c.eye.x,table.heightMm-c.eye.y,c.eye.z)
        return PoseCamera.known(c.optics,eye,mirror(c.right),mirror(c.down))
    }

    /** 相机在桌上方的位移。转屏和原地转向本身不会产生任何方向。 */
    private fun movement(camera: PoseCamera, delta: Vec3?): CameraMove {
        if (delta == null || delta.length < 60) return CameraMove.STILL
        val horizontal = Vec(camera.forward.x,camera.forward.y)
        val forward = if (horizontal.length > .16) horizontal.unit else {
            val right = Vec(camera.right.x,camera.right.y)
            right.unit.right * -1.0
        }
        val v = Vec(delta.x,delta.y)
        val lateral = v.dot(forward.right)
        val longitudinal = v.dot(forward)
        return when {
            abs(delta.z) > max(abs(lateral),abs(longitudinal)) -> if (delta.z > 0) CameraMove.UP else CameraMove.DOWN
            abs(lateral) > abs(longitudinal) -> if (lateral > 0) CameraMove.RIGHT else CameraMove.LEFT
            longitudinal > 0 -> CameraMove.FORWARD
            else -> CameraMove.BACK
        }
    }
}
