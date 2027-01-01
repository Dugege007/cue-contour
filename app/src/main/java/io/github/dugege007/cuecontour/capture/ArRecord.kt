package io.github.dugege007.cuecontour.capture

import io.github.dugege007.cuecontour.core.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** 轻量同帧快照，不持有相机缓冲或显示位图。以 1/16 分析像素保存实际图元。 */
internal class ArRecord(
    private val state: AlignmentState?, private val alignment: TableAlignment?,
    private val balls: LiveBallFrame?, private val readyNs: Long, private val publishedNs: Long,
    private val numbers: NumberSnapshot? = null, private val label: NumberInk? = null,
    private val trace: AnalysisTrace? = null,
) {
    private val info = alignment?.camera?.info ?: balls?.info
    val marked get() = info != null && (!alignment?.strokes.isNullOrEmpty() ||
        !balls?.visible.isNullOrEmpty() || !balls?.rackHints.isNullOrEmpty())

    fun encode(id: Long, full: Boolean, crop: FrameCrop): JSONObject {
        val result = JSONObject().put("sourceId",id).put("style",1)
        val size = info
        if (full) result.put("state",state?.name ?: "NO_ANALYSIS").put("readyNs",readyNs)
            .put("publishedNs",publishedNs).put("analysis",trace?.encode())
        if (size == null) return result
        VideoTransform(crop,size.widthPx,size.heightPx)
        result.put("width",size.widthPx).put("height",size.heightPx).put("rotation",crop.clockwise)
        fun q(value: Double) = (value*16.0).roundToInt()
        val lines = JSONArray()
        var previous: ImagePoint? = null
        var line = JSONArray()
        for ((a,b) in alignment?.strokes.orEmpty()) {
            if (previous != a) {
                line = JSONArray().put(q(a.xPx)).put(q(a.yPx))
                lines.put(line)
            }
            line.put(q(b.xPx)).put(q(b.yPx))
            previous = b
        }
        result.put("rails16",lines)
        val rack = JSONArray()
        for (p in balls?.rackHints.orEmpty()) rack.put(q(p.xPx)).put(q(p.yPx))
        result.put("rack16",rack)
        val circles = JSONArray()
        val detail = JSONArray()
        for (dot in balls?.visible.orEmpty()) {
            val evidence = dot.evidence
            circles.put(JSONArray().put(q(dot.image.xPx)).put(q(dot.image.yPx)).put(q(dot.radiusPx))
                .put(if (evidence.views >= 2) 1 else 0))
            if (full) detail.put(JSONObject().put("id",evidence.ball.id).apply {
                dot.track?.let { track ->
                    put("track",track.key).put("observedNs",track.observedNs).put("anchorNs",track.anchorNs)
                        .put("edgeQuality",track.quality).put("recovered",track.recovered)
                    track.clearance?.let { gap ->
                        put("priorGap",JSONObject().put("side",gap.side).put("mm",gap.gapMm)
                            .put("allowanceMm",gap.allowanceMm).put("measuredNs",gap.measuredNs))
                    }
                }
            }.put("views",evidence.views)
                .put("spreadMm",evidence.spreadMm).put("class",evidence.ball.kind.name)
                .put("xMm",evidence.ball.center.xMm).put("yMm",evidence.ball.center.yMm))
        }
        result.put("circles16",circles)
        if (numbers != null && numbers.timeNs == size.timestampNs) {
            label?.let { result.put("label",it.json()) }
            if (full) result.put("identities",numbers.diagnostics()).put("labelTrack",label?.track)
        }
        if (full) {
            result.put("balls",detail).put("moved",balls?.moved).put("sampled",balls?.sampled)
                .put("views",balls?.views)
            balls?.continuity?.let { frame ->
                val pairs = JSONArray()
                for (pair in frame.relations) pairs.put(JSONObject().put("a",pair.first).put("b",pair.second)
                    .put("distanceMm",pair.distanceMm).put("weight",pair.weight).put("evidenceNs",JSONArray(pair.sources)))
                result.put("local",frame.local).put("reason",frame.reason).put("turn",frame.usedTurn)
                    .put("mapVersion",frame.version).put("rejected",frame.rejected)
                    .put("adjusted",frame.applied).put("relations",pairs)
            }
            alignment?.let { lock ->
                val c = lock.camera
                val k = c.optics
                fun axis(v: Vec3) = JSONArray().put(v.x).put(v.y).put(v.z)
                result.put("edges",lock.edges).put("pockets",lock.pockets).put("movement",lock.movement.name)
                    .put("gravity",lock.gravity).put("gyro",lock.gyro)
                    .put("eyeMm",JSONArray().put(c.eye.x).put(c.eye.y).put(c.eye.z))
                    .put("right",axis(c.right)).put("down",axis(c.down)).put("forward",axis(c.forward))
                    .put("lensPx",JSONArray().put(k.fxPx).put(k.fyPx).put(k.cxPx).put(k.cyPx))
            }
        }
        return result
    }
}

/** 普通回放不保存这部分数值诊断。来源时刻早于开录只代表沿用，不能补造早先画面。 */
internal fun NumberOptions.manifest() = JSONObject().put("digits",digits).put("colors",colors)
    .put("adapt",adapt).put("allocate",allocate)
    .put("glyphVersion",BallDigits.VERSION).put("surfaceVersion",BallSurface.VERSION)
    .put("policyVersion",1)

internal fun NumberSnapshot.diagnostics(): JSONObject {
    val rows = JSONArray()
    for ((key,item) in choices) {
        val ranks = JSONArray()
        for ((n,score) in item.candidates) ranks.put(JSONArray().put(n).put(score))
        val sources = JSONArray()
        for (value in readings[key].orEmpty()) {
            val sample = JSONObject().put("timeNs",value.stamp).put("radiusPx",value.radiusPx)
                .put("association",value.association)
            value.glyph?.let { g ->
                sample.put("read",g.number).put("reason",g.reason).put("score",g.score)
                    .put("margin",g.margin).put("angle",g.rotation).put("heightPx",g.heightPx)
            }
            value.paint?.let { p ->
                sample.put("paint",JSONArray().put(p.hue).put(p.saturation).put(p.brightness))
                    .put("band",p.band.name).put("colorFraction",p.colorFraction)
                    .put("whiteFraction",p.whiteFraction).put("quality",p.quality)
            }
            sources.put(sample)
        }
        rows.put(JSONObject().put("track",key).put("state",item.state.name).put("number",item.number)
            .put("source",item.source.name).put("reason",item.reason).put("candidates",ranks)
            .put("supportNs",JSONArray(item.evidenceNs)).put("donors",JSONArray(item.learnedFrom))
            .put("observations",sources))
    }
    return JSONObject().put("revision",revision).put("references",references)
        .put("config",options.manifest()).put("rows",rows)
}
