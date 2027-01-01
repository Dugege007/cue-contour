package io.github.dugege007.cuecontour.ui

import androidx.compose.runtime.saveable.Saver
import io.github.dugege007.cuecontour.capture.Origin
import io.github.dugege007.cuecontour.core.*
import org.json.JSONArray
import org.json.JSONObject

/** seed 只用来描述初始来源，恢复和保存必须保留实际编辑后的球位。 */
internal data class TrainingSession(
    val draft: LayoutDraft,
    val seed: Int?,
    val confirmed: Boolean,
    val group: BallGroup = BallGroup.SOLID,
    val clearConfirmed: Boolean = false,
    val planIndex: Int = 0,
    val ballsPerGroup: Int = 3,
    val origin: Origin = if (seed != null) Origin.PRACTICE else Origin.STILL,
    val initialCandidates: Int? = null,
    val editCount: Int = 0,
    val groupChosen: Boolean = false,
    /** 仅本次未确认的现场核对，可选参考不进入历史球局和恢复数据。 */
    val numberReview: NumberReview? = null,
) {
    init {
        require((seed != null) == (origin == Origin.PRACTICE))
        require(editCount >= 0 && (initialCandidates == null || initialCandidates in 0..16))
        if (confirmed) draft.confirm()
    }

    fun withEdit(next: LayoutDraft) = copy(
        draft = next, confirmed = false, clearConfirmed = false, planIndex = 0,
        numberReview = numberReview?.takeIf { draft.table == next.table }?.retain(next.balls),
        editCount = editCount + if (next.balls == draft.balls) 0 else 1,
    )

    fun choose(next: BallGroup) = when {
        next != group -> copy(group = next, groupChosen = true, clearConfirmed = false, planIndex = 0)
        !groupChosen -> copy(groupChosen = true)
        else -> this
    }

    fun tap(kind: BallKind?) = when (kind) {
        BallKind.SOLID -> choose(BallGroup.SOLID)
        BallKind.STRIPE -> choose(BallGroup.STRIPE)
        else -> this
    }

    companion object {
        fun random(seed: Int, table: TableSpec = Practice.table, count: Int = 3): Result<TrainingSession> =
            Practice.generate(seed, table, count, count).map {
                TrainingSession(LayoutDraft(table, it.balls), seed, confirmed = true, ballsPerGroup = count)
            }

        val saver = Saver<TrainingSession, String>(
            save = { it.encode(includeTransient = true).toString() },
            restore = { runCatching { decode(JSONObject(it), includeTransient = true) }.getOrNull() },
        )

        fun decode(json: JSONObject, includeTransient: Boolean): TrainingSession {
            val table = json.getJSONObject("table").readTable()
            val undo = if (includeTransient) json.getJSONArray("undo") else JSONArray()
            require(undo.length() <= 20)
            return TrainingSession(
                draft = LayoutDraft(table, json.getJSONArray("balls").readBalls(),
                    List(undo.length()) { undo.getJSONArray(it).readBalls() }),
                seed = if (json.has("seed")) json.getInt("seed") else null,
                confirmed = json.getBoolean("confirmed"),
                group = BallGroup.valueOf(json.getString("group")),
                clearConfirmed = json.getBoolean("clear"),
                planIndex = if (includeTransient) json.getInt("plan") else 0,
                ballsPerGroup = json.getInt("count").also { require(it in 1..7) },
                origin = Origin.valueOf(json.getString("origin")),
                initialCandidates = if (json.has("candidates")) json.getInt("candidates") else null,
                editCount = json.getInt("edits"),
                groupChosen = json.getBoolean("groupChosen"),
            ).also { require(includeTransient || it.confirmed) }
        }
    }

    /** 真正保存的历史只含确认快照。建议与撤销栈仅供窗口重建。 */
    fun encode(includeTransient: Boolean): JSONObject = JSONObject().apply {
        require(includeTransient || confirmed)
        put("table", draft.table.toJson())
        put("origin", origin.name)
        put("candidates", initialCandidates)
        put("edits", editCount)
        put("balls", draft.balls.toJson())
        put("seed", seed)
        put("count", ballsPerGroup)
        put("confirmed", confirmed)
        put("group", group.name)
        put("groupChosen", groupChosen)
        put("clear", clearConfirmed)
        if (includeTransient) {
            put("undo", JSONArray().apply { draft.previous.forEach { put(it.toJson()) } })
            put("plan", planIndex)
        }
    }
}

private fun TableSpec.toJson() = JSONObject().apply {
    put("revision", revision)
    put("width", widthMm)
    put("height", heightMm)
    put("diameter", ballDiameterMm)
    put("pockets", JSONObject().also { data ->
        pockets.forEach { (id, p) ->
            data.put(id.name, JSONArray().put(p.entry.xMm).put(p.entry.yMm).put(p.openingMm))
        }
    })
}

private fun JSONObject.readTable(): TableSpec {
    val pockets = getJSONObject("pockets")
    require(pockets.length() == PocketId.entries.size)
    val spec = TableSpec(
        widthMm = getDouble("width").also { require(it in 100.0..10000.0) },
        heightMm = getDouble("height").also { require(it in 100.0..10000.0) },
        ballDiameterMm = getDouble("diameter").also { require(it in 1.0..500.0) },
        revision = getString("revision").also { require(it.length <= 100) },
        pockets = PocketId.entries.associateWith { id ->
            val p = pockets.getJSONArray(id.name)
            require(p.length() == 3)
            Pocket(TablePoint(p.getDouble(0), p.getDouble(1)), p.getDouble(2))
        },
    )
    return TableProfiles.forTable(spec)?.table ?: spec
}

internal fun List<Ball>.toJson(): JSONArray = JSONArray().also { array ->
    for (ball in this) {
        array.put(JSONArray().put(ball.id).put(ball.kind.name).put(ball.center.xMm).put(ball.center.yMm))
    }
}

internal fun JSONArray.readBalls(): List<Ball> {
    require(length() <= 16)
    return List(length()) { index ->
        val row = getJSONArray(index)
        require(row.length() == 4 && row.getString(0).length <= 100)
        Ball(row.getString(0), BallKind.valueOf(row.getString(1)), TablePoint(row.getDouble(2), row.getDouble(3)))
    }
}
