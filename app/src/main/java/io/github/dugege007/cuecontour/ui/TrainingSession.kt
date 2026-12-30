package io.github.dugege007.cuecontour.ui

import androidx.compose.runtime.saveable.Saver
import io.github.dugege007.cuecontour.core.*
import org.json.JSONArray
import org.json.JSONObject

/** seed 只用来描述初始来源，恢复和保存必须保留实际编辑后的球位。 */
internal data class TrainingSession(
    val draft: LayoutDraft,
    val seed: Int?,
    val confirmed: Boolean,
    val group: BallGroup = BallGroup.SOLID,
) {
    init {
        if (confirmed) draft.confirm()
    }

    fun withEdit(next: LayoutDraft) = copy(draft = next, confirmed = false)

    companion object {
        fun random(seed: Int, table: TableSpec = Practice.table): Result<TrainingSession> =
            Practice.generate(seed, table).map {
                TrainingSession(LayoutDraft(table, it.balls), seed, confirmed = true)
            }

        val saver = Saver<TrainingSession, String>(
            save = { session ->
                JSONObject().apply {
                    put("table", session.draft.table.revision)
                    put("balls", session.draft.balls.toJson())
                    put("undo", JSONArray().apply { session.draft.previous.forEach { put(it.toJson()) } })
                    put("seed", session.seed)
                    put("confirmed", session.confirmed)
                    put("group", session.group.name)
                }.toString()
            },
            restore = { data ->
                val json = JSONObject(data)
                val table = Practice.table
                require(json.getString("table") == table.revision)
                val previous = json.getJSONArray("undo")
                TrainingSession(
                    LayoutDraft(table, json.getJSONArray("balls").readBalls(),
                        List(previous.length()) { previous.getJSONArray(it).readBalls() }),
                    if (json.has("seed")) json.getInt("seed") else null,
                    json.getBoolean("confirmed"),
                    BallGroup.valueOf(json.getString("group")),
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
