package io.github.dugege007.cuecontour.history

import io.github.dugege007.cuecontour.core.*
import org.json.JSONArray
import org.json.JSONObject

internal data class TableVersion(
    val id: String, val parent: String?, val number: Int, val name: String, val shape: TableShape,
) {
    init {
        require(id.validId() && number > 0 && (number == 1) == (parent == null))
        require(parent == null || (parent.validId() && parent != id))
        require(name.isNotBlank() && name == name.trim() && name.length <= 32 && name.none { it.isISOControl() })
    }

    fun forCalibration() = shape.calibrationSpec(id)
}

/** 版本格式只允许模型和来源摘要。没有照片、球位、相机参数或推断所得的实桌身份。 */
internal fun TableVersion.toJson(table: String) = JSONObject().apply {
    put("v", 1)
    put("generator", 1)
    put("space", ModelSpace.TABLE_MM.name)
    put("table", table)
    put("version", id)
    put("number", number)
    put("parent", parent)
    put("name", name)
    put("width", shape.width.encode())
    put("length", shape.length.encode())
    put("ball", shape.ball?.encode())
    put("rails", JSONObject().also { all ->
        shape.rails.forEach { (id, rail) ->
            val encoded = JSONObject().put("height", rail.height.encode())
            encoded.put("start", rail.start?.encode())
            encoded.put("end", rail.end?.encode())
            all.put(id.name, encoded)
        }
    })
    shape.slate?.let { plate ->
        put("slate", JSONArray().apply {
            for (part in listOf(plate.width, plate.length, plate.thickness, plate.sideChord, plate.sideDepth,
                plate.cornerRadius, plate.cornerDiagonal)) put(part.encode())
        })
    }
}

private fun Dimension.encode() = JSONObject().put("mm", mm).put("source", source.name)
    .put("ref", reference).put("error", errorMm).put("views", views).put("locked", locked).put("rev", revision)

private fun Shoulder.encode() = JSONObject().put("tangent", tangent.encode()).put("radius", radius.encode())

private fun JSONObject.dimension() = Dimension(
    getDouble("mm"), Evidence.valueOf(getString("source")), getString("ref"),
    if (has("error")) getDouble("error") else null, getInt("views"), getBoolean("locked"), getInt("rev"),
)

private fun JSONObject.jaw(name: String): Shoulder? {
    if (!has(name)) return null
    val obj = getJSONObject(name)
    return Shoulder(obj.getJSONObject("tangent").dimension(), obj.getJSONObject("radius").dimension())
}

internal fun JSONObject.readVersion(table: String, id: String): TableVersion {
    require(get("v") == 1 && get("generator") == 1 && getString("space") == ModelSpace.TABLE_MM.name)
    require(getString("table") == table && getString("version") == id)
    val data = getJSONObject("rails")
    val rails = data.keys().asSequence().associate { key ->
        val rail = data.getJSONObject(key)
        RailId.valueOf(key) to RailShape(rail.getJSONObject("height").dimension(), rail.jaw("start"), rail.jaw("end"))
    }
    val slate = if (!has("slate")) null else {
        val list = getJSONArray("slate")
        require(list.length() == 7)
        fun field(i: Int) = list.getJSONObject(i).dimension()
        SlateShape(field(0), field(1), field(2), field(3), field(4), field(5), field(6))
    }
    val shape = TableShape(
        getJSONObject("width").dimension(), getJSONObject("length").dimension(),
        if (has("ball")) getJSONObject("ball").dimension() else null, rails, slate,
    )
    return TableVersion(id, if (has("parent")) getString("parent") else null, getInt("number"), getString("name"), shape)
}
