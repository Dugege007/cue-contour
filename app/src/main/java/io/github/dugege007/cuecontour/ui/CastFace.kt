package io.github.dugege007.cuecontour.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.*
import kotlin.math.*

private val ink = Color(0xFF151626)
private val cream = Color(0xFFFFF9E8)
private val gold = Color(0xFFFFCD46)
private val red = Color(0xFFF54946)
private val aqua = Color(0xFF60E8FA)
private val pink = Color(0xFFFF86B7)

/** 画笔单位都是球半径。只改变五官、配饰与四肢，不移动球壳或修改命中范围。 */
internal fun DrawScope.drawCastFace(
    role: Int, position: Offset, radius: Float, ageMs: Long, look: Offset, pocket: Offset,
    mode: CastMode, lead: Boolean, relieved: Boolean, handover: Boolean,
    roomy: Boolean, still: Boolean, externalLegs: Boolean = false,
) {
    val phase = if (still) .12f else (ageMs % 3000L) / 3000f
    val beat = phase * 2 * PI.toFloat()
    val party = mode == CastMode.PARTY
    val accent = lead || relieved || role == 0
    val elaborate = roomy && radius >= (if (accent || party) 3.7f else 5.6f) * density
    val lively = elaborate && (accent || party)
    val energy = if (still) 0f else if (party) 1f else .72f
    val kick = if (phase in .133f.. .433f) sin(beat * 10f - 2f * PI.toFloat() / 3f) * energy else 0f
    val breathe = sin(beat) * energy
    val blink = !still && (phase + role * .063f) % 1f in .85f.. .89f
    val surprise = handover && lead && ageMs in 1400..2699
    val acting = lead && phase in .43f.. .64f
    val looking = if (accent || still || phase !in .64f.. .9f) 1f
        else 1f - sin((phase - .64f) / .26f * PI.toFloat())
    val side = look.x * .095f * looking
    withTransform({
        translate(position.x, position.y)
        scale(radius, radius, Offset.Zero)
    }) {
        fun dot(x: Float, y: Float, r: Float, c: Color = ink) = drawCircle(c, r, Offset(x, y))
        fun ring(x: Float, y: Float, r: Float, color: Color, width: Float = .09f) =
            drawCircle(color, r, Offset(x, y), style = Stroke(width))
        fun bar(x: Float, y: Float, u: Float, v: Float, w: Float = .11f, c: Color = ink) =
            drawLine(c, Offset(x, y), Offset(u, v), w, StrokeCap.Round)
        fun triangle(x: Float, y: Float, u: Float, v: Float, a: Float, b: Float, c: Color) =
            drawPath(Path().apply { moveTo(x,y); lineTo(u,v); lineTo(a,b); close() }, c)
        fun glove(x: Float, y: Float) {
            dot(x, y, .245f)
            dot(x, y, .17f, cream)
        }

        // 八爷保留中央的 8 字，镜片落在号码区上沿。
        val eyeY = when (role) {
            8 -> -.64f + .09f * breathe
            14 -> if (elaborate) -.58f else -.24f
            else -> -.15f
        }
        for (s in intArrayOf(-1, 1)) {
            val x = s * .335f
            val r = if (role == 8) .24f else if (role == 14 && elaborate) .38f else .315f
            dot(x, eyeY, r, ink)
            dot(x, eyeY, r * .8f, cream)
            if (blink || role == 6 || role == 2 && !surprise && phase < .7f) {
                bar(x - .18f, eyeY, x + .18f, eyeY + .025f * s)
            } else {
                dot(x + side, eyeY + look.y * .078f * looking, if (surprise) .072f else .136f)
                if (role == 10) ring(x, eyeY, .196f, ink, .045f)
                if (role == 13) dot(x + cos(beat * 2) * .11f, eyeY + sin(beat * 2) * .11f, .07f, pink)
                if (role == 4 && elaborate) {
                    bar(x - .16f, eyeY, x + .16f, eyeY, .065f, gold)
                    bar(x, eyeY - .16f, x, eyeY + .16f, .065f, gold)
                }
            }
            if (role == 8) {
                dot(x, eyeY, .21f, ink)
                bar(x - .12f, eyeY + .04f, x + .04f, eyeY - .12f, .065f, aqua)
            }
        }
        if (role != 8) {
            when {
                surprise || acting || role == 1 -> {
                    dot(0f, .38f, .20f)
                    dot(0f, .39f, .106f, pink)
                }
                role == 11 -> triangle(-.26f, .27f, .26f, .27f, 0f, .55f, ink)
                else -> {
                    bar(-.23f, .31f, .02f, .45f, .115f)
                    bar(.02f, .45f, .25f, .29f, .115f)
                }
            }
        }
        if (!elaborate) return@withTransform
        val tilt = .085f * breathe
        for (s in intArrayOf(-1, 1)) {
            val f = s.toFloat()
            when (role) {
                0 -> bar(.58f*f, -.66f, .12f*f, -.47f, .15f, red)
                1 -> {
                    dot(.52f*f, .23f, .16f + .07f*breathe, pink)
                    bar(0f, .47f, .23f*f, .62f, .13f, red)
                }
                3 -> {
                    bar(.15f*f, -.73f, .59f*f, -.54f, .13f)
                    dot(.61f*f, .17f, .125f, aqua)
                }
                4 -> {
                    bar(.56f*f, -.35f, .81f*f, -.5f)
                    bar(.46f*f, -.44f, .58f*f, -.68f)
                }
                6 -> {
                    bar(.09f*f, .28f, .52f*f, .36f + tilt, .19f)
                    bar(.52f*f, .36f + tilt, .73f*f, .19f + tilt, .126f)
                }
                7 -> {
                    bar(.1f*f, -.44f, .36f*f, -.77f, .16f)
                    bar(.36f*f, -.77f, .46f*f, -.56f, .16f)
                    bar(.46f*f, -.56f, .73f*f, -.7f, .16f)
                }
                8 -> triangle(0f, .78f, .47f*f, .58f, .5f*f, 1.02f, cream)
                9 -> ring(.335f*f, eyeY, .318f, aqua, .105f)
                10 -> {
                    val goal = if (s == -1) look else pocket
                    val end = Offset(.52f*f, -.98f) + goal * .48f
                    bar(.28f*f, -.69f, end.x, end.y, .115f)
                    dot(end.x, end.y, .154f, if (s == -1) cream else gold)
                }
                12 -> ring(.335f*f, eyeY, .337f, ink)
            }
            if (lively && !externalLegs) {
                val foot = when (role) {
                    8 -> .09f * kick
                    9 -> .36f * kick
                    14 -> 0f
                    else -> .25f * kick
                }
                val y = 1.23f + f * foot
                val x = f * .47f + foot
                bar(.27f*f, .87f, x, y, .15f)
                bar(x - .1f*f, y, x + .22f*f, y, .28f)
                bar(x - .1f*f, y, x + .22f*f, y, .15f, if (role == 9) aqua else cream)
                if (role == 9) triangle(x, y, x + .52f*f, y - .36f, x + .41f*f, y - .04f, cream)
            }
            if (lively) {
                val clap = handover && lead && ageMs < 1400
                val hand = when {
                    relieved && s == 1 -> Offset(.34f + .37f * kick, -.71f)
                    surprise && s == 1 -> Offset(.51f, .36f)
                    clap -> Offset((.31f + kick * .1f) * f, .76f)
                    (acting && role == 3) || role == 4 && s == -1 -> Offset(.42f*f, -.27f - tilt)
                    role == 7 && s == 1 || role == 15 && s == -1 -> Offset(.75f*f, -.85f)
                    role == 5 -> Offset(1.25f*f, .05f + .38f * kick * f)
                    role == 6 && s == 1 -> Offset(.75f + .19f * breathe, .32f)
                    role == 14 -> Offset(1.13f*f, .63f + .3f * kick * f)
                    role == 11 -> Offset(1.56f*f, -.1f + tilt)
                    role == 8 -> Offset(-.38f*f, .54f)
                    else -> Offset(1.22f*f, .05f + tilt + .39f * f * kick - if (acting) .67f else 0f)
                }
                bar(.85f*f, .25f, hand.x, hand.y, .165f)
                glove(hand.x, hand.y)
                if (role == 5) {
                    bar(hand.x, hand.y, hand.x*.82f, hand.y-.54f, .096f, gold)
                    dot(hand.x*.82f, hand.y-.54f, .14f, cream)
                }
                if (role == 14) for (toe in -1..1) dot(hand.x + toe*.18f, hand.y+.25f, .1f, aqua)
            }
        }
        when (role) {
            0 -> {
                bar(0f, -.88f, 0f, -1.23f, .15f, gold)
                val span = .21f * cos(beat * 2f)
                ring(-span, -1.3f, .19f, gold, .13f)
                ring(span, -1.3f, .19f, gold, .13f)
            }
            1 -> {
                ring(tilt, -.98f, .265f, gold, .16f)
                dot(tilt, -.98f, .087f, ink)
            }
            2 -> {
                triangle(-.81f, -.55f, .16f, -1.32f, .87f, -.67f + tilt, Color(0xFF88B8FF))
                bar(-.63f, -.6f, .54f, -.72f, .18f, cream)
                dot(.87f, -.67f + tilt, .2f, cream)
            }
            5 -> {
                bar(-.73f, -.58f, .73f, -.71f, .25f, red)
                triangle(.66f, -.69f, 1.23f, -.89f + tilt, 1.08f, -.4f + tilt, red)
            }
            7 -> {
                bar(0f, -.86f, .27f + tilt, -1.24f)
                dot(.27f + tilt, -1.24f, .16f, red)
                dot(.27f + tilt, -1.24f, .085f, gold)
            }
            11 -> {
                triangle(-.95f, -.61f, .18f, -1.38f, .84f, -.58f, cream)
                triangle(-.9f, -.61f, .18f, -1.38f, -.05f, -.6f, aqua)
            }
            12 -> {
                val bubble = .28f + .18f * breathe
                dot(.18f, .47f, bubble, pink)
                dot(.25f, .41f, bubble*.29f, cream)
            }
            13 -> {
                ring(0f, -.91f, .3f, red, .17f)
                dot(cos(beat) * .19f, -.91f + sin(beat) * .19f, .145f, gold)
            }
            15 -> {
                bar(-.49f, -.96f, .47f, -.97f, .63f, Color(0xFF98502D))
                bar(-1.18f, -.68f, 1.18f, -.68f + tilt, .22f, gold)
                bar(-.08f, .37f, .12f, .36f, .15f, cream)
            }
        }
        if (relieved) {
            triangle(-1.11f, -.88f, -.91f, -.51f, -1.3f, -.52f, aqua)
            dot(-1.1f, -.53f, .196f, aqua)
        }
    }
}
