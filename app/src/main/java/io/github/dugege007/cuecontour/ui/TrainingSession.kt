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
) {
    init {
        require((seed != null) == (origin == Origin.PRACTICE))
        require(editCount >= 0 && (initialCandidates == null || initialCandidates in 0..16))
        if (confirmed) draft.confirm()
    }

    fun withEdit(next: LayoutDraft) = copy(
        draft = next, confirmed = false, clearConfirmed = false, planIndex = 0,
        editCount = editCount + if (next.balls == draft.balls) 0 else 1,
    )

    fun choose(next: BallGroup) = if (next == group) this else
        copy(group = next, clearConfirmed = false, planIndex = 0)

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
            save = { session ->
                JSONObject().apply {
                    put("table", session.draft.table.revision)
                    put("origin", session.origin.name)
                    put("candidates", session.initialCandidates)
                    put("edits", session.editCount)
                    put("balls", session.draft.balls.toJson())
                    put("undo", JSONArray().apply { session.draft.previous.forEach { put(it.toJson()) } })
                    put("seed", session.seed)
                    put("count", session.ballsPerGroup)
                    put("confirmed", session.confirmed)
                    put("group", session.group.name)
                    put("clear", session.clearConfirmed)
                    put("plan", session.planIndex)
                }.toString()
            },
            restore = { data ->
                val json = JSONObject(data)
                val table = requireNotNull(TableProfiles.find(json.getString("table"))).table
                val previous = json.getJSONArray("undo")
                TrainingSession(
                    LayoutDraft(table, json.getJSONArray("balls").readBalls(),
                        List(previous.length()) { previous.getJSONArray(it).readBalls() }),
                    if (json.has("seed")) json.getInt("seed") else null,
                    json.getBoolean("confirmed"),
                    BallGroup.valueOf(json.getString("group")),
                    json.optBoolean("clear"), json.optInt("plan"), json.optInt("count", 3),
                    Origin.valueOf(json.getString("origin")),
                    if (json.has("candidates")) json.getInt("candidates") else null, json.optInt("edits"),
                )
            },
        )
    }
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
        Ball(row.getString(0), BallKind.valueOf(row.getString(1)), TablePoint(row.getDouble(2), row.getDouble(3)))
    }
}
