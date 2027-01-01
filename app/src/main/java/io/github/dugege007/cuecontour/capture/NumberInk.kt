package io.github.dugege007.cuecontour.capture

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import io.github.dugege007.cuecontour.core.*
import org.json.JSONObject
import kotlin.math.*

/** 只画一个靠近取景中心、有可靠现时对应的标签。不盖住其他球。坐标为转正分析像素。 */
internal data class NumberInk(
    val text: String, val inferred: Boolean, val x: Float, val y: Float, val size: Float,
    val track: Long? = null,
) {
    fun json() = JSONObject().put("style",1).put("text",text).put("inferred",inferred)
        .put("x",x).put("y",y).put("size",size)

    fun draw(canvas: Canvas) {
        val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        ink.color = 0xeb07181d.toInt()
        canvas.drawRoundRect(x-size*3.1f,y-size*.82f,x+size*3.1f,y+size*.82f,
            size*.44f,size*.44f,ink)
        ink.typeface = Typeface.DEFAULT_BOLD
        ink.textSize = size
        ink.textAlign = Paint.Align.CENTER
        ink.color = if (inferred) 0xffffdb83.toInt() else 0xffa8fff4.toInt()
        canvas.drawText(text,x,y-(ink.ascent()+ink.descent())/2,ink)
    }

    companion object {
        fun read(json: JSONObject): NumberInk {
            val word = json.getString("text")
            val inferred = json.getBoolean("inferred")
            val tag = NumberInk(word,inferred,json.getDouble("x").toFloat(),json.getDouble("y").toFloat(),
                json.getDouble("size").toFloat())
            require(json.getInt("style") == 1 && word.matches(Regex("(推断|读到|沿用) ([1-9]|1[0-5]) 号")) &&
                inferred == word.startsWith("推断") && tag.size in 5f..60f && tag.x in 0f..8192f && tag.y in 0f..8192f)
            return tag
        }

        fun choose(balls: LiveBallFrame?, snapshot: NumberSnapshot): NumberInk? {
            if (balls == null || balls.moved || balls.info.timestampNs != snapshot.timeNs) return null
            val w = balls.info.widthPx
            val h = balls.info.heightPx
            val size = (max(w,h)/47f).coerceIn(12f,23f)
            val nearest = balls.visible.filter {
                (it.track?.quality ?: .0) >= .43 && snapshot.choices[it.track?.key]?.show == true
            }
                .minByOrNull { hypot(it.image.xPx-w*.5,it.image.yPx-h*.5) } ?: return null
            val owner = nearest.track?.key ?: return null
            val result = snapshot.choices.getValue(owner)
            val infer = result.state == NumberState.INFERRED
            val lead = when {
                infer -> "推断"
                snapshot.timeNs in result.evidenceNs -> "读到"
                else -> "沿用"
            }
            val x = nearest.image.xPx.toFloat()
            if (x < size*3.2f || x > w-size*3.2f) return null
            for (sign in listOf(-1,1)) {
                val y = nearest.image.yPx.toFloat()+sign*(nearest.radiusPx.toFloat()+size*1.35f)
                if (y < size || y > h-size) continue
                if (balls.visible.any {
                    abs(x-it.image.xPx) < it.radiusPx+size*3.2 && abs(y-it.image.yPx) < it.radiusPx+size*.96
                }) continue
                return NumberInk("$lead ${result.number} 号",infer,x,y,size,owner)
            }
            return null
        }
    }
}
