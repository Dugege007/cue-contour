package io.github.dugege007.cuecontour.core

/** 批量复测用的不同轨迹。统一门槛，按轨迹而非逐像素统计。 */
object ParallaxStudy {
    @JvmStatic
    fun main(args: Array<String>) {
        println("path\ttables\tmirror\tframe\tstatus\twrongPixels\tinside\texpectedMm\tlowMm\thighMm")
        var unsafe = 0
        for (tables in 2..3) for (mirrored in listOf(false,true)) for (index in 0..8) {
            val sign = if (mirrored) -1 else 1
            val gate = NearestTable(3,150_000_000,50.0)
            val survey = ParallaxSurvey(gate)
            val path = ParallaxScene.path + 140.0
            val heights = listOf(1830.0,1950.0,2080.0)
            val group = listOf(ParallaxScene.a,ParallaxScene.b,ParallaxScene.c).take(tables)
                .mapIndexed { i, desk ->
                    val w = 1250.0 + 10 * ((index + i) % 3)
                    val left = desk.x + (index % 3 - 1) * 30
                    val back = desk.y + (index / 3 - 1) * (40 + 50 * i)
                    desk.copy(x = if (mirrored) -left-w else left,y = back,width = w)
                }
            for ((i, x) in path.withIndex()) {
                val stamp = (i+1)*33_333_333L
                val input = ParallaxScene.render(stamp, x * sign, heights[index%3] + (index/3-1) * 5 * i,
                    group, (.004 * i + .009 * (index / 3 - 1)) * sign, offset = 200.0 + 350 * index)
                val result = survey.observe(input.rgb,input.motion,input.clear,stamp)
                val name = listOf(index,tables,mirrored,i)
                when (result) {
                    is TableDecision.Paused -> println((name + listOf(result.reason,0,"-",input.nearestMm,"-","-"))
                        .joinToString("\t"))
                    is TableDecision.Selected -> {
                        val band = requireNotNull(survey.distance(result,stamp))
                        val image = requireNotNull(gate.isolate(result,stamp,input.rgb))
                        var foreign = 0
                        for (v in 0 until image.info.heightPx) for (u in 0 until image.info.widthPx) {
                            if (image.visible(u,v) && image.pixel(u,v) != group.first().color) foreign++
                        }
                        val inside = input.nearestMm in band.lowMm..band.highMm
                        val valid = result.mask.contains(input.nearPixel) && !result.mask.contains(input.farPixel)
                        if (foreign > 0 || !inside || !valid || i < 4) unsafe++
                        val status = if (valid) "SELECTED" else "WRONG"
                        println((name + listOf(status,foreign,inside,input.nearestMm,band.lowMm,band.highMm))
                            .joinToString("\t"))
                    }
                }
            }
        }
        check(unsafe == 0) { "不安全输出 $unsafe 帧" }
    }
}
