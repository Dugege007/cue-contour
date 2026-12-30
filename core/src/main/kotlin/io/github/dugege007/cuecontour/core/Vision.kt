package io.github.dugege007.cuecontour.core

/** 已转正的图像，左上角为原点。像素坐标必须经标定与球心高度校正后才能进入台面模型。 */
data class ImagePoint(val xPx: Double, val yPx: Double) {
    init {
        require(xPx.isFinite() && yPx.isFinite())
    }
}

data class FrameInfo(val timestampNs: Long, val widthPx: Int, val heightPx: Int) {
    init {
        require(widthPx > 0 && heightPx > 0)
    }
}

/** 逐行紧密排列的 RGBA8888。检测器在同步调用期间只读借用缓冲区，返回后不得持有。 */
class RgbaFrame(val info: FrameInfo, val bytes: ByteArray) {
    init {
        require(bytes.size % 4 == 0 && bytes.size / 4L == info.widthPx.toLong() * info.heightPx)
    }
}

enum class TableCorner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

data class BallObservation(val center: ImagePoint, val kind: BallKind, val confidence: Double) {
    init {
        require(confidence in 0.0..1.0)
    }
}

/** 允许遮挡导致的缺项。四角按台面方位标记，支持手工补入标定点。 */
data class FrameDetections(
    val info: FrameInfo,
    val corners: Map<TableCorner, ImagePoint>,
    val pockets: Map<PocketId, ImagePoint>,
    val balls: List<BallObservation>,
)

fun interface FrameDetector {
    fun detect(frame: RgbaFrame): FrameDetections
}

/** 仅是候选球局，可存在漏检或未知类别。覆盖率和置信度独立记录。 */
data class LayoutEstimate(
    val balls: List<Ball>,
    val coverage: Double,
    val confidence: Double,
    val needsRescan: Boolean,
) {
    init {
        require(coverage in 0.0..1.0 && confidence in 0.0..1.0)
    }
}

fun interface LayoutEstimator {
    /** 使用同一静止球局的单帧标定或多帧观测，返回毫米坐标下的候选结果。 */
    fun estimate(table: TableSpec, frames: List<FrameDetections>): LayoutEstimate
}
