package io.github.dugege007.cuecontour.core

import java.io.File
import javax.imageio.ImageIO

/**
 * 离线工具。直接复用实际识别器，避免在另一种语言中近似颜色特征。
 * 参数只有图像目录和桌型。每行输入为帧号及可选人工四角，绝不读取类别标签。
 */
object StripeStudy {
    @JvmStatic
    fun main(args: Array<String>) {
        val folder = File(args[0])
        val table = TableProfiles.valueOf(args[1]).table
        val range = StripeCalibration.range
        println("thresholds\t" + range.joinToString(","))
        for (line in System.`in`.bufferedReader().lineSequence()) {
            val fields = line.split(' ')
            val id = fields.first()
            require(id.matches(Regex("[0-9]{6}")) && fields.size in setOf(1, 9))
            val image = requireNotNull(ImageIO.read(File(folder, "$id.png")))
            val info = FrameInfo(1, image.width, image.height)
            val argb = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            val photo = TablePhoto(info, argb)
            val corners = if (fields.size == 1) ClothAssist.corners(photo, table) else
                fields.drop(1).chunked(2).map { ImagePoint(it[0].toDouble(), it[1].toDouble()) }
            val camera = try {
                CameraCalibration.fit(table, info, corners)
            } catch (_: IllegalArgumentException) {
                println("$id\tcorners")
                continue
            }
            val candidates = try {
                ClothAssist.locate(photo, camera)
            } catch (_: AmbiguousCrop) {
                println("$id\tmultiple")
                continue
            }
            val decisions = candidates.map { StringBuilder() }
            // 同一张照片、同一标定。分类参数不得改变位置、数量及母球/黑八/未定。
            for (threshold in range) {
                val profile = requireNotNull(StripeCalibration.parse("cuecontour-stripe-v1 $threshold"))
                val revised = ClothAssist.locate(TablePhoto(info, argb, profile), camera)
                check(revised.size == candidates.size)
                for ((index, ball) in revised.withIndex()) {
                    val original = candidates[index]
                    val kind = ball.observation.kind
                    check(ball.center == original.center && ball.observation.center == original.observation.center)
                    if (profile.whitePercent == StripeCalibration.DEFAULT.whitePercent) check(ball == original)
                    val colors = listOf(BallKind.SOLID, BallKind.STRIPE)
                    if (original.observation.kind !in colors) check(original == ball) else {
                        check(kind in colors)
                        decisions[index].append(if (kind == BallKind.SOLID) 'S' else 'T')
                    }
                }
            }
            println("$id\tok\t${candidates.size}")
            for ((i, ball) in candidates.withIndex()) if (decisions[i].isNotEmpty()) {
                val (x, y) = ball.observation.center
                println("$id\tball\t$x\t$y\t${decisions[i]}")
            }
        }
    }
}
