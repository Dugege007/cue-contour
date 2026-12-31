package io.github.dugege007.cuecontour.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import io.github.dugege007.cuecontour.core.*
import kotlin.math.roundToInt

/** 取景画面只叠加细线。透明度图保留投影像素网格，不随后续窗口缩放。 */
internal class AimDrawing(val shot: ProjectedShot) {
    private fun ShotStroke.outgoingDash() = mark == ShotMark.TRAVEL || mark == ShotMark.SCRATCH
    private val dashes = shot.strokes.filter { it.outgoingDash() }.asReversed()
    private val outgoing = shot.travelRibbons.map {
        val color = if (shot.travel?.scratch != null) 0xFF525D else 0x98FFDA
        val image = Bitmap.createBitmap(it.pixels(color),it.width,it.height,Bitmap.Config.ARGB_8888)
        image.asImageBitmap() to Offset(it.left.toFloat(),it.top.toFloat())
    }
    private val strip = shot.ribbon?.let {
        Bitmap.createBitmap(it.pixels(0xA8F7FF),it.width,it.height,Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    fun draw(scope: DrawScope, top: Float, bottom: Float, now: Long) = with(scope) {
        val transform = shot.observed.frame.preview
        if (!shot.valid(now) || size.width != transform.width.toFloat() ||
            size.height != transform.height.toFloat() || top >= bottom) return@with
        val width = shot.style.strokePx.toFloat()
        val cool = Color(0xFFBEF5FF)
        val gold = Color(0xFFFFD37A)
        val dark = Color.Black.copy(.68f)
        fun ImagePoint.p() = Offset(xPx.toFloat(),yPx.toFloat())
        clipRect(top=top,bottom=bottom) {
            val ribbon = shot.ribbon
            if (ribbon != null && strip != null) drawImage(strip,Offset(ribbon.left.toFloat(),ribbon.top.toFloat()))
            for ((image, origin) in outgoing) drawImage(image,origin)
            if (dashes.isNotEmpty()) {
                drawContext.canvas.withSaveLayer(Rect(Offset.Zero, size), Paint()) {
                    for ((mark, line, a, b) in dashes) {
                        val ink = if (mark == ShotMark.SCRATCH) Color(0xFFFF525D) else Color(0xFF98FFDA)
                        val from = line.from.p()
                        val to = line.to.p()
                        if (from == to) continue
                        val brush = Brush.linearGradient(
                            listOf(ink.copy(alpha = a.toFloat()), ink.copy(alpha = b.toFloat())),
                            start = from, end = to,
                        )
                        drawLine(brush, from, to, width * .58f, StrokeCap.Round, blendMode = BlendMode.Src)
                    }
                }
            }
            for (outline in listOf(true,false)) for ((mark,line) in shot.strokes) {
                val ink = when (mark) {
                    ShotMark.TRAVEL,ShotMark.SCRATCH -> continue
                    ShotMark.BLOCKED -> Color(0xFFFF8078)
                    ShotMark.CUE,ShotMark.GHOST,ShotMark.DASH -> cool
                    ShotMark.BOUNDARY -> gold.copy(.65f)
                    else -> gold
                }
                drawLine(if (outline) dark else ink,line.from.p(),line.to.p(),
                    if (outline) width else width*.58f,StrokeCap.Round)
            }
            for ((kind,point,radius) in shot.dots) {
                val at = point.p()
                val r = radius.toFloat()
                if (kind == ShotMark.END) {
                    drawCircle(dark,r*.69f,at,style=Stroke(r*.62f))
                    drawCircle(cool,r*.69f,at,style=Stroke(r*.32f))
                } else {
                    drawCircle(dark,r,at)
                    drawCircle(gold,r*.70f,at)
                }
            }
        }
    }
}

/** 只接收安全上半屏的可用矩形。图与文字共用一个透明层。 */
@Composable
internal fun AimOverlap(shot: ProjectedShot, opacity: Float, valid: () -> Boolean, modifier: Modifier) {
    val target = shot.target ?: return
    val aim = shot.aim ?: return
    val density = LocalDensity.current
    BoxWithConstraints(modifier.clipToBounds().graphicsLayer { alpha = if (valid()) opacity else 0f }.testTag("aimOverlap"),
        contentAlignment=Alignment.TopCenter) {
        val caption = with(density) { 20.sp.toDp() }
        val radius = minOf(45.dp,maxWidth*.12f,(maxHeight-caption)/3.2f)
        if (radius < 6.dp) return@BoxWithConstraints
        Column(horizontalAlignment=Alignment.CenterHorizontally) {
            Canvas(Modifier.width(radius*4.3f).height(radius*3)) {
                drawAim(aim,target,shot.style.contact,radius.toPx())
            }
            val fraction = (100*aim.thickness).roundToInt()
            Text("${aim.direction.label} ${degrees(aim.cutAngleDeg)} · 厚度 $fraction%",maxLines=1,
                color=Color.White,fontWeight=FontWeight.Bold,
                style=MaterialTheme.typography.labelMedium.copy(
                    shadow=Shadow(Color.Black,Offset(.5f,1.5f),4f)))
        }
    }
}
