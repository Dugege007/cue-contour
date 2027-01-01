package io.github.dugege007.cuecontour.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.dugege007.cuecontour.capture.TrackingPreview
import io.github.dugege007.cuecontour.core.*
import java.util.Locale

internal data class TrackingStatus(val title: String, val hint: String, val canFreeze: Boolean)

internal fun TrackingPreview?.status() =
    if (this?.local == true) TrackingStatus("局部跟随 · ${balls?.visible?.size} 颗",
        "球缘已核对 · 位置沿用上次估算，暂按静止",false)
    else TrackingStatus(this?.alignment.poseLabel(),trackingMessage(),this?.canFreeze == true)

/** 绘制时读取同一帧的底图和投影。持续跟随时只重绘，不按相机帧率重新组合界面。 */
@Composable
internal fun TrackingOverlay(latest: () -> TrackingPreview?) {
    val showing = remember(latest) {
        derivedStateOf(structuralEqualityPolicy()) { latest()?.showing == true }
    }
    if (!showing.value) return
    val path = remember { Path() }
    Canvas(Modifier.fillMaxSize().testTag("tableAlignment")) {
        val frame = latest() ?: return@Canvas
        if (!frame.visible(SystemClock.elapsedRealtimeNanos())) return@Canvas
        val lock = frame.alignment
        val image = frame.bitmap?.asImageBitmap() ?: return@Canvas
        path.reset()
        var previous: ImagePoint? = null
        for ((a,b) in lock?.strokes.orEmpty()) {
            if (a != previous) path.moveTo(a.xPx.toFloat(),a.yPx.toFloat())
            path.lineTo(b.xPx.toFloat(),b.yPx.toFloat())
            previous = b
        }
        val s = minOf(size.width/image.width,size.height/image.height)
        val width = 1.8.dp.toPx()/s
        frame.exposure?.draw(size.width,size.height,width)
        drawRect(Color.Black)
        withTransform({
            translate((size.width-image.width*s)/2,(size.height-image.height*s)/2)
            scale(s,s,Offset.Zero)
        }) {
            drawImage(image)
            drawPath(path,Color.Black.copy(alpha=.55f),style=Stroke(width*2,cap=StrokeCap.Round))
            drawPath(path,Color(0xff77f7f0),style=Stroke(width,cap=StrokeCap.Round))
            val border = Stroke(width*1.35f,cap=StrokeCap.Round)
            val mark = Stroke(width*.67f,cap=StrokeCap.Round)
            for (point in frame.balls?.rackHints.orEmpty()) {
                val center = Offset(point.xPx.toFloat(),point.yPx.toFloat())
                drawCircle(Color.Black.copy(alpha=.62f),width*1.36f,center,style=border)
                drawCircle(Color.White.copy(alpha=.93f),width*1.36f,center,style=mark)
            }
            for (dot in frame.balls?.visible.orEmpty()) {
                val repeat = dot.evidence.views >= 2
                val radius = dot.radiusPx.toFloat()+width
                val origin = Offset(dot.image.xPx.toFloat()-radius,dot.image.yPx.toFloat()-radius)
                val bounds = Size(radius*2,radius*2)
                val ink = if (repeat) Color(0xffffd675) else Color.White.copy(alpha=.86f)
                for (i in 0..1) {
                    val start = 20f+i*180f
                    val sweep = if (repeat) 100f else 55f
                    drawArc(Color.Black.copy(alpha=.6f),start,sweep,false,origin,bounds,
                        style=border)
                    drawArc(ink,start,sweep,false,origin,bounds,style=mark)
                }
            }
            frame.label?.let { tag -> drawIntoCanvas { tag.draw(it.nativeCanvas) } }
        }
    }
}

internal fun TrackingPreview?.trackingMessage(): String = when (this?.state) {
    null, AlignmentState.FIND_TABLE -> "对准一张桌，先拍全四角和中袋"
    AlignmentState.MULTIPLE -> "多张球桌入镜，请靠近一张"
    AlignmentState.STABILIZING -> "正在对齐，请稍停"
    AlignmentState.TOO_FAST -> "转动过快，请慢一些"
    AlignmentState.INCONSISTENT -> "正在重新定位，请对准台面"
    AlignmentState.TRACKING -> when {
        balls?.moved == true -> "球位变化，请等球停稳"
        !canFreeze -> "跟踪中 · 退后拍全四角可定格"
        !balls?.rackHints.isNullOrEmpty() -> "小圈为球堆估位 · 仅供参考"
        balls != null && balls.repeated > 0 -> "${balls.views} 个视角 · ${balls.repeated} 颗球已从多角度看到（金弧）"
        !balls?.visible.isNullOrEmpty() -> "已对齐 · 白弧为候选，请向侧面移动"
        else -> "已对齐 · 轻移手机换个角度"
    }
}

internal fun TableAlignment?.poseLabel(): String {
    if (this == null) return "自动找桌"
    val source = when {
        gyro -> "视觉 + 陀螺仪"
        gravity -> "视觉 + 重力"
        else -> "视觉"
    }
    val direction = when (movement) {
        CameraMove.LEFT -> "左移"
        CameraMove.RIGHT -> "右移"
        CameraMove.FORWARD -> "前移"
        CameraMove.BACK -> "后退"
        CameraMove.UP -> "抬高"
        CameraMove.DOWN -> "降低"
        CameraMove.STILL -> null
    }
    val height = String.format(Locale.ROOT,"高约 %.1f m",camera.eye.z/1000)
    return listOfNotNull(source,height,direction).joinToString(" · ")
}
