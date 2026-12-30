package io.github.dugege007.cuecontour.core

/** 一次拖动只提交一个检查点。确认、撤销、重建均不重新采样。 */
class LayoutDraft(
    val table: TableSpec,
    balls: List<Ball>,
    previous: List<List<Ball>> = emptyList(),
) {
    val balls = balls.toList()
    val previous = previous.takeLast(20).map { it.toList() }
    val issue get() = table.issue(balls)

    private fun change(next: List<Ball>) =
        if (next == balls) this else LayoutDraft(table, next, previous + listOf(balls))

    fun edit(id: String, center: TablePoint? = null, kind: BallKind? = null) = change(
        balls.map { if (it.id == id) it.copy(center = center ?: it.center, kind = kind ?: it.kind) else it },
    )

    fun remove(id: String) = change(balls.filterNot { it.id == id })

    fun add(center: TablePoint, kind: BallKind): LayoutDraft {
        require(balls.size < 16) { "最多放置 16 颗球" }
        val id = (1..16).map { "edit-$it" }.first { id -> balls.none { it.id == id } }
        return change(balls + Ball(id, kind, center))
    }

    fun undo(): LayoutDraft = if (previous.isEmpty()) this else
        LayoutDraft(table, previous.last(), previous.dropLast(1))

    fun confirm(): ConfirmedLayout = ConfirmedLayout(table, balls)
}
