package io.github.dugege007.cuecontour.capture

import android.os.SystemClock
import org.json.JSONObject

/** 仅开发者侧录。各阶段使用接收端单调时钟，不能将完成计算当作已绘制。 */
internal class AnalysisTrace {
    var result = "INACTIVE"
    var longEdge: Int? = null
    var preparedNs: Long? = null
    var workNs: Long? = null
    var tableNs: Long? = null
    var followNs: Long? = null
    var measured: String? = null

    fun encode() = JSONObject().put("result",result).put("longEdge",longEdge)
        .put("preparedNs",preparedNs).put("workNs",workNs)
        .put("tableNs",tableNs).put("followNs",followNs).put("measured",measured)

    companion object {
        fun now(): Long = SystemClock.elapsedRealtimeNanos()
    }
}
