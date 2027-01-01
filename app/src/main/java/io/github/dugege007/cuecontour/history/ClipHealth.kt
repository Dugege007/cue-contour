package io.github.dugege007.cuecontour.history

import org.json.JSONObject
import java.io.File
import java.util.Locale

/** 只在可见行读取小清单。摘要不代替导出时的文件摘要复核，也不控制播放。 */
internal data class ClipHealth(
    val coverage: String, val sensors: String?, val issues: List<String>,
) {
    companion object {
        fun read(archive: ClipArchive, clip: Clip): ClipHealth? {
            if (clip.spec == null || clip.options?.ar != true || clip.summary == null) return null
            return try {
                val data = synchronized(TrainingLibrary.lock) {
                    TrainingLibrary.readJson(File(archive.data(clip.id),"manifest.json"))
                }
                require(data.getString("clipId") == clip.id && data.getInt("schemaMajor") == 1)
                require(ClipOptions.read(data.getJSONObject("options")) == clip.options)
                require(ClipSummary.read(data.getJSONObject("summary")) == clip.summary)
                from(clip,data)
            } catch (_: Exception) {
                ClipHealth("采集摘要不可用",null,emptyList())
            }
        }

        private fun seconds(us: Long) = String.format(Locale.ROOT,"%.2f",us/1e6)

        private fun intervals(data: JSONObject, marks: Int, durationMs: Long): String {
            val runs = data.optInt("markRuns",0)
            val windows = data.optJSONArray("markRangesUs") ?: return ""
            if (runs !in 1..marks || windows.length() != minOf(3,runs)) return ""
            val values = mutableListOf<String>()
            var previous = -1L
            for (i in 0 until windows.length()) {
                val pair = windows.optJSONArray(i) ?: return ""
                val a = pair.optLong(0,-1L)
                val b = pair.optLong(1,-1L)
                if (a <= previous || b < a || b > durationMs*1000L+1000L) return ""
                values += if (a == b) seconds(a) else seconds(a)+"–"+seconds(b)
                previous = b
            }
            return "（"+values.joinToString("、")+" 秒"+(if (runs > 3) "等 $runs 段" else "")+"）"
        }

        private fun from(clip: Clip, data: JSONObject): ClipHealth {
            val spec = requireNotNull(clip.spec)
            val options = requireNotNull(clip.options)
            val s = requireNotNull(clip.summary)
            val warnings = mutableListOf<String>()
            val coverage = "已配对 ${s.paired}/${s.samples} 帧 · AR ${s.marks} 帧"+
                intervals(data,s.marks,spec.durationMs)
            if (spec.channels > 0 && data.has("audioSignalObserved") && !data.getBoolean("audioSignalObserved"))
                warnings += "音轨未检出信号"
            if (spec.channels == 0 && options.requestedAudio) warnings += "本段未收音"
            if (!options.full) return ClipHealth(coverage,null,warnings)

            // 只显示实际写入的校准通道。陀螺仪和加速度计有样本也不能说明时间已校准。
            val counts = data.optJSONObject("counts")
            val gyro = counts?.optInt("gyro",0) ?: 0
            val accel = counts?.optInt("accelerometer",0) ?: 0
            val sync = when {
                gyro <= 0 || accel <= 0 -> "惯性数据缺项"
                data.optString("imuSync") == "realtime_not_verified" -> "同一时基待验证"
                else -> "惯性时间未对齐"
            }
            val depth = data.optJSONObject("depth")?.optInt("stored",0) ?: 0
            val extra = buildList {
                add("陀螺仪 $gyro · 加速计 $accel · $sync")
                val cameras = data.optInt("cameraSamples",-1)
                if (cameras in 0..s.paired) add("相机匹配 $cameras/${s.samples}")
                add(if (depth > 0) "深度 $depth 帧，未配准" else "无深度帧")
            }.joinToString(" · ")
            if (data.optInt("queueLost",0) > 0) warnings += "有采集数据丢失"
            if (data.optInt("futureExposures",0) > 0) warnings += "相机时间异常"
            return ClipHealth(coverage,extra,warnings)
        }
    }
}
