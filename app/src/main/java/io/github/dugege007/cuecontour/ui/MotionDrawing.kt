package io.github.dugege007.cuecontour.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import io.github.dugege007.cuecontour.core.MotionPhase
import kotlin.math.*

/** 每一团仅在自己的桌面锚点内膨胀与消散。图案的最大外沿不超过 1.65 倍当前烟团半径。 */
internal fun DrawScope.drawCloud(puff: CastCloud) {
    val ink = Color(0xFFFFF8E3).copy(alpha = .68f * (1f - puff.age))
    val r = puff.radius
    val p = puff.at
    val split = .27f + puff.age * .55f
    fun soft(center: Offset, size: Float) {
        drawCircle(ink.copy(alpha = ink.alpha * .23f), size * 1.16f, center)
        drawCircle(ink, size * .84f, center)
    }
    when (puff.role) {
        1, 10, 12, 13 -> {
            drawCircle(ink, r * .86f, p, style = Stroke(.33f * r))
            if (puff.role == 10 || puff.role == 13) drawCircle(ink, r * .36f, p, style = Stroke(.14f * r))
            if (puff.role == 12) soft(p + Offset(.82f, -.78f) * r, r * .28f)
        }
        4, 7, 14 -> {
            val n = if (puff.role == 14) 3 else 5
            for (i in 0 until n) {
                val a = 2.0 * PI * i / n
                soft(p + Offset(cos(a).toFloat(), sin(a).toFloat()) * r * split, r * .41f)
            }
        }
        8 -> drawRoundRect(ink, p - Offset(.7f, .7f) * r, Size(1.4f * r, 1.4f * r))
        else -> {
            val lean = (puff.role % 5 - 2) * .14f
            val side = Offset(split, lean) * r
            soft(p - side, r * .59f)
            soft(p + side, r * .52f)
            if (puff.role == 0 || puff.role == 15) soft(p - Offset(0f, r * .57f), r * .54f)
        }
    }
}

internal fun DrawScope.drawRunner(face: RunningFace, mode: CastMode) {
    val moving = face.phase == MotionPhase.STARTED || face.phase == MotionPhase.MOVING
    val braking = face.phase == MotionPhase.STOPPING || (face.brakeMs ?: Long.MAX_VALUE) < 300
    val p = face.at
    val r = face.radius
    val forward = face.heading
    val externalLegs = face.roomy && forward != Offset.Zero && (moving || braking)
    if (externalLegs) {
        val across = Offset(-forward.y, forward.x)
        val step = sin((face.elapsedMs % 220) * PI / 110.0).toFloat()
        val accent = when (face.role) {
            0, 1, 5, 15 -> Color(0xFFFFCD46)
            9, 10, 11, 14 -> Color(0xFF79F3FA)
            else -> Color(0xFFFFF5DA)
        }
        for (s in intArrayOf(-1, 1)) {
            val side = across * s.toFloat()
            val stretch = if (moving) -1.34f + step * s * .24f else .86f
            val heel = p + (side * .62f + forward * stretch) * r
            val toe = heel + side * (.19f * r)
            drawLine(Color.Black, p + side * (.73f * r), heel, r * .16f, StrokeCap.Round)
            drawLine(Color.Black, heel, toe, r * .37f, StrokeCap.Round)
            drawLine(accent, heel, toe, r * .23f, StrokeCap.Round)
            if (face.role == 9) {
                for (i in 1..2) drawLine(accent, toe, toe + side * (.16f * i * r) - forward * (.12f * r),
                    r * .09f, StrokeCap.Round)
            }
        }
    }
    drawCastFace(face.role, p, r, face.elapsedMs, forward, Offset.Zero, if (moving || braking) CastMode.FUN else mode,
        lead = false, relieved = false, handover = false, roomy = face.roomy, still = braking,
        externalLegs = externalLegs)
}
