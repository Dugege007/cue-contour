package io.github.dugege007.cuecontour.core

import java.io.File
import kotlin.math.ceil
import kotlin.math.hypot

/** 只读 HallStudy 保存的整批预测。不调用识别器或读入相机路径，真值只在这里参与复算。 */
object HallAudit {
    private val fields = listOf("sample","path","frame","stamp","ticket","selection","identity",
        "archived","direction","residual","pose","view","ready","event","missing","balls","foreign","processingNs")

    // 三颗球的允许邻域不相交，类别另验。同一点多报或相距恰好半颗球也不算命中。
    internal fun errors(sample: Int, balls: String): List<Double> {
        val truth = mutableMapOf("SOLID" to (62.0 + 3*(sample-101) to 1110.0),
            "CUE" to (645.0 to 1490.0),"EIGHT" to (1102.0 to 149.0))
        val distances = balls.split(';').map { ball ->
            val parts = ball.split(',')
            require(parts.size == 3)
            val (x,y) = requireNotNull(truth.remove(parts[0])) { "duplicate or wrong ball" }
            hypot(parts[1].toDouble()-x,parts[2].toDouble()-y).also { require(it < 28.575) }
        }
        require(truth.isEmpty()) { "incomplete layout" }
        return distances
    }

    private fun stats(values: List<Double>): String {
        val v = values.sorted()
        return listOf((v[(v.size-1)/2]+v[v.size/2])/2,v[ceil(.95*v.size).toInt()-1],v.last()).joinToString("/")
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val rows = File(args.single()).readLines()
        require(rows.size == 433 && rows[0].removePrefix("\uFEFF").split('\t') == fields)
        val groups = rows.drop(1).map { line ->
            val tokens = line.split('\t')
            require(tokens.size == fields.size)
            fields.zip(tokens).toMap()
        }.groupBy { it.getValue("path") to it.getValue("sample").toInt() }
        require(groups.size == 36)
        for (mode in listOf("new","return","unknown")) {
            val readyTimes = mutableListOf<Double>()
            val positions = mutableListOf<Double>()
            val processing = mutableListOf<Double>()
            var matched = 0
            for (sample in if (mode == "unknown") 201..212 else 101..112) {
                val frames = groups.getValue(mode to sample)
                require(frames.size == 12)
                var announced = false
                var identified = false
                var duration = 0.0
                frames.forEachIndexed { n,row ->
                    require(row["frame"] == "$n" && row["stamp"] == (n*33_333_333L).toString())
                    require(row["foreign"] == "0" && row["selection"] == if (n < 2) "NONE" else "NEAR") {
                        "foreign pixel or wrong target at $mode/$sample/$n"
                    }
                    require(row["ticket"] == if (n < 2) "-" else "1")
                    duration += row.getValue("processingNs").toLong().also { require(it >= 0) } / 1e6
                    val bound = row["identity"] == "DISTINCT"
                    if (bound) {
                        require(!identified && n >= 3 && mode == "return" &&
                            row["archived"] == "saved-$sample" && row["direction"] == "SAME")
                        identified = true
                        matched++
                    } else require(row["archived"] == "-" && row["direction"] == "-")
                    val pose = row.getValue("pose").toBooleanStrict()
                    val ready = row.getValue("ready").toBooleanStrict()
                    val event = row.getValue("event").toBooleanStrict()
                    if (pose) {
                        require(n >= 3 && (mode == "new" || identified))
                        require(row.getValue("residual").toDouble() in .0..3.0)
                    } else require(!ready && row["balls"] == "" && row["view"] == "-")
                    require(event == (ready && !announced)) { "invalid completion at $mode/$sample/$n" }
                    if (ready) {
                        require(row["missing"] == "0" && (row["view"] == "ACCEPTED" ||
                            announced && row["view"] == "REPEATED"))
                        val deviations = errors(sample,row.getValue("balls"))
                        if (event) {
                            positions += deviations
                            readyTimes += row.getValue("stamp").toLong() / 1e6
                            announced = true
                        }
                    }
                }
                require(announced == (mode == "new" || identified)) { "unexpected ready count at $mode/$sample" }
                processing += duration
            }
            println("$mode scenes=12 matched=$matched ready=${readyTimes.size} processingMs=" + stats(processing))
            if (mode == "return") require(matched >= 11) { "insufficient correct returns ($matched/12)" }
            if (mode != "unknown") println("readyMs=" + stats(readyTimes) + " errorMm=" + stats(positions))
        }
    }
}
