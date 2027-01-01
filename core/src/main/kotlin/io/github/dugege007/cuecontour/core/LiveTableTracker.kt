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

class AlignmentResult internal constructor(
    val state: AlignmentState, val alignment: TableAlignment? = null,
    /** 仅有一组几何解，但还看到了其他同色库段。此时同样禁止显示和使用整桌解。 */
    internal val extraCloth: Boolean = false,
)

/** 每次取景单独持有，在分析线程串行调用。只保留相机位姿，不持有图像。 */
class LiveTableTracker(
    private val table: TableSpec, band: RailBand = RailBand(50.0,42.0),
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
    private var scaleTrial: ScaleTrial? = null
    private var provisional = false
    private var verifiedPartial: PoseCamera? = null
    private var partialTone = -1
    private val focalChecks = ArrayDeque<Pair<Long,Double>>()

    /** 只为无标定输入保留四边实测的备用值。不要逐帧改变能通过验证的原焦距。 */
    private fun alternativeLens(k: CameraIntrinsics?): CameraIntrinsics? {
        if (k == null) return null
        while (focalChecks.isNotEmpty() && k.info.timestampNs-focalChecks.first().first > 800_000_000L) {
            focalChecks.removeFirst()
        }
        if (focalChecks.size < 4) return null
        val f = focalChecks.map { it.second }.median()
        if (abs(f/k.fxPx-1) !in 0.001..0.025 || focalChecks.count { abs(it.second/f-1) < .01 } < 3) return null
        return k.copy(fxPx=f,fyPx=f)
    }

    /** 只收近期同一三边假设的焦距与短库方向，不持有图像、球位或身份。 */
    private class ScaleTrial(val first: PoseCamera, val tone: Int, edge: LiveRails.Edge) {
        private val focal = ArrayDeque<Double>()
        // 正对短库纯横移时，远库和中袋可能一直落在相同的像素行，不能消除纵深量化误差。
        // 用拟合线上的点比较，单个边缘像素自身的残差不能当作相机运动。
        private fun LiveRails.Edge.foot(p: Vec) = p-normal*distance(p)
        private val center = edge.foot(edge.hits[edge.hits.size/2])
        private val tip = edge.foot(edge.hits.maxBy { (it-center).length })
        private var shifted = false
        private var lastSeen = first.info.timestampNs

        fun agrees(next: PoseCamera, color: Int): Boolean =
            next.info.timestampNs-first.info.timestampNs in 1..800_000_000L &&
                next.info.timestampNs-lastSeen in 1..250_000_000L &&
                next.info.widthPx == first.info.widthPx && next.info.heightPx == first.info.heightPx &&
                abs(tone-color) <= 5 && abs(next.optics.fxPx/first.optics.fxPx-1) < .045 &&
                next.orientationError(first) < .19 && (next.eye-first.eye).length < 430

        fun add(camera: PoseCamera, edge: LiveRails.Edge): Double? {
            lastSeen = camera.info.timestampNs
            focal += camera.optics.fxPx
            if (focal.size > 7) focal.removeFirst()
            if (max(abs(edge.distance(center)),abs(edge.distance(tip))) >= 1.2) shifted = true
            return if (shifted && focal.size >= 5) focal.toList().median() else null
        }
    }

    private fun checkScale(photo: TablePhoto, input: TableObservation): TableObservation? {
        val edge = input.measurements[0] ?: return null
        val camera = input.camera
        val trial = scaleTrial?.takeIf { it.agrees(camera,input.tone) }
            ?: ScaleTrial(camera,input.tone,edge).also { scaleTrial = it }
        val f = trial.add(camera,edge) ?: return null
        return locator.recheck(photo,input,f)
    }

    /** 三边移动取景短时缺少袋口证据。仅用先前机位复核尺度，不沿用投影或段号。 */
    private fun noMeasurement(): AlignmentResult {
        val trial = scaleTrial
        val prev = verifiedPartial
        val tone = partialTone
        val result = lost(AlignmentState.FIND_TABLE)
        scaleTrial = trial
        if (prev != null && lastTime-prev.info.timestampNs in 1..250_000_000L) {
            verifiedPartial = prev
            partialTone = tone
        }
        return result
    }

    private fun lost(state: AlignmentState, extraCloth: Boolean = false): AlignmentResult {
        if (state != AlignmentState.FIND_TABLE) observedLens = null
        verifiedPartial = null
        partialTone = -1
        scaleTrial = null
        focalChecks.clear()
        provisional = false
        fullSince = -1L
        if (consecutive > 0) segment = Any()
        history.clear()
        consecutive = 0
        lastTone = -1
        return AlignmentResult(state,extraCloth=extraCloth)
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
        val old = history.lastOrNull()?.info ?: observedLens?.info ?: verifiedPartial?.info ?: scaleTrial?.first?.info
        if (stamp-lastTime > 250_000_000L || nominal != nominalLens ||
            old != null && (info.widthPx != old.widthPx || info.heightPx != old.heightPx) ||
            suppliedLens?.copy(info=info) != lens) {
            observedLens = null
            lost(AlignmentState.FIND_TABLE)
        }
        suppliedLens = lens
        nominal = nominalLens
        lastTime = stamp
        var previous = history.lastOrNull()
        val sensors = motion?.read(previous?.info?.timestampNs,stamp,sensorToImageDegrees)
        if (sensors?.fast == true) return lost(AlignmentState.TOO_FAST)
        val k = lens?.takeUnless { nominalLens } ?: previous?.optics?.copy(info=info)
        // 只短时借用同一连续取景曾经验证的焦距。短暂缺边后从当前三边重解，
        // 不保留上一桌的方向、光心、段号或球位。四边可见时独立重估。
        val recent = observedLens?.takeIf { k == null && stamp-it.info.timestampNs <= scaleWindowNs }
        val turn = sensors?.turn
        var predicted = if (previous != null && turn != null && k != null) previous.predict(k,turn) else null
        val hint = (predicted ?: previous)?.let { locator.hint(it,lastTone) }
        val result = locator.locate(photo,k,lens?.takeIf { nominalLens },recent?.copy(info=info),hint,
            provisional,alternativeLens(k))
        if (result.multiple) return lost(AlignmentState.MULTIPLE,result.extraCloth)
        var measured = result.observation ?: return noMeasurement()
        if (recent != null && stamp-recent.info.timestampNs > 1_200_000_000L &&
            measured.edges == 3 && measured.pockets < 3) return lost(AlignmentState.FIND_TABLE)
        val up = sensors?.up
        if (up != null && measured.camera.tilt().dot(up) < cos(Math.toRadians(12.0))) return lost(AlignmentState.INCONSISTENT)
        if (provisional && measured.edges == 4) {
            // 首次补全四边必须从完整几何重新开始，不能把临时尺度传播到定格。
            lost(AlignmentState.FIND_TABLE)
            previous = null
            predicted = null
        }
        if (k == null && recent == null && measured.edges == 3) {
            // 重新独立量到的焦距、位姿和台布都一致才可借用前一段已验证的三边尺度。
            // 丢失的图像不参与估计。仍需当前三袋复核及后续多帧稳定，不能触发定格。
            val valid = verifiedPartial?.takeIf {
                stamp-it.info.timestampNs in 1..250_000_000L && abs(measured.tone-partialTone) <= 3 &&
                    abs(it.optics.fxPx/measured.camera.optics.fxPx-1) < .025 &&
                    measured.camera.orientationError(it) < .13 && (measured.camera.eye-it.eye).length < 300
            }
            verifiedPartial = null
            measured = valid?.let { locator.recheck(photo,measured,it.optics.fxPx) }
                ?: checkScale(photo,measured) ?: return AlignmentResult(AlignmentState.FIND_TABLE)
            provisional = true
        }
        scaleTrial = null
        verifiedPartial = null
        val raw = measured.camera
        val reference = predicted ?: previous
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
        if (lens == null || nominalLens) {
            val f = locator.estimateFocal(observation)
            if (f != null && abs(f/camera.optics.fxPx-1) <= .045) {
                focalChecks += stamp to f
                if (focalChecks.size > 7) focalChecks.removeFirst()
            }
        }
        lastTone = observation.tone
        history.addLast(camera)
        while (history.size > 32 || stamp-history.first().info.timestampNs > 440_000_000L) history.removeFirst()
        if (observation.edges != 4) fullSince = -1L else if (fullSince < 0) fullSince = stamp
        if (consecutive < 3) consecutive++
        if (consecutive < 3) return AlignmentResult(AlignmentState.STABILIZING)
        if (provisional && observation.edges == 3 && observation.pockets >= 3) {
            verifiedPartial = observation.camera
            partialTone = observation.tone
        }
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
