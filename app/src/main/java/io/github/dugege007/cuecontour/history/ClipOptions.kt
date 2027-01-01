package io.github.dugege007.cuecontour.history

import org.json.JSONObject

/** 只允许局部随机批次与固定拍法代号。文件路径决不从标签、场地名等外部输入生成。 */
internal enum class TakeType(val label: String) {
    WALK("全桌往返"), PAN("原地转动"), SLIDE("侧向移动"), STILL("固定机位"), SHOT("击球"), OTHER("其他"),
}

internal data class CaptureBatch(
    val id: String = newId(), val venue: Int = 1, val game: Int = 1, val take: TakeType = TakeType.WALK,
) {
    init { require(id.validId() && venue in 1..9999 && game in 1..9999) }
    val label get() = "批次 ${id.take(6)} · 场地 $venue · 第 $game 局 · ${take.label}"
    fun json() = JSONObject().put("id",id).put("venue",venue).put("game",game).put("take",take.name)

    companion object {
        fun read(data: JSONObject) = CaptureBatch(data.getString("id"),data.getInt("venue"),data.getInt("game"),
            TakeType.valueOf(data.getString("take")))
    }
}

/** 分开保存声音偏好与本次是否授权录音。声道数量、图形数等实际结果在封装完成后确定。 */
internal data class ClipOptions(
    val audio: Boolean, val ar: Boolean, val batch: CaptureBatch? = null,
    val requestedAudio: Boolean = audio, val stereo: Boolean = false,
) {
    val full get() = batch != null
    init {
        require(!full || ar)
        require(!audio || requestedAudio)
        require(!stereo || full && audio)
    }
    fun silent() = copy(audio=false,stereo=false)
    fun json() = JSONObject().put("audio",audio).put("ar",ar).put("audioPreference",requestedAudio)
        .put("stereo",stereo).put("batch",batch?.json())

    companion object {
        fun read(json: JSONObject) = ClipOptions(
            json.getBoolean("audio"),json.getBoolean("ar"),
            if (json.has("batch")) CaptureBatch.read(json.getJSONObject("batch")) else null,
            json.getBoolean("audioPreference"),json.getBoolean("stereo"),
        )
    }
}

internal data class ClipSummary(val samples: Int, val paired: Int, val marks: Int, val events: Int) {
    init { require(samples > 0 && paired in 0..samples && marks in 0..paired && events >= 0) }
    fun json() = JSONObject().put("samples",samples).put("paired",paired).put("marks",marks).put("events",events)
    companion object {
        fun read(json: JSONObject) = ClipSummary(json.getInt("samples"),json.getInt("paired"),
            json.getInt("marks"),json.getInt("events"))
    }
}
