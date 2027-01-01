package io.github.dugege007.cuecontour.core

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.PrintStream
import kotlin.math.*

/** 仅离线开发用。输入只有像素、检查时刻及手标圆，不提供实物球号或跟踪结果。 */
object ReplayPatches {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 3)
        File(args[2]).bufferedReader().useLines { lines ->
            measure(args[0].toInt(),args[1].toInt(),lines,System.`in`,System.out)
        }
    }

    internal fun measure(width: Int,height: Int,lines: Sequence<String>,stream: InputStream,out: PrintStream) {
        require(width in 1..8192 && height in 1..8192 && width*height <= 4096*2160)
        val pipe = DataInputStream(stream.buffered(256*1024))
        val data = ByteArray(width*height*3)
        val pixels = IntArray(width*height)
        var last = -1
        for (line in lines) {
            val fields = line.split('\t')
            val frame = fields[0].toInt()
            require(frame > last && fields.size in 4..97 && fields.size%3 == 1)
            last = frame
            pipe.readFully(data)
            for (i in pixels.indices) {
                val offset = 3*i
                pixels[i] = -0x1000000 or ((data[offset].toInt() and 255) shl 16) or
                    ((data[offset+1].toInt() and 255) shl 8) or (data[offset+2].toInt() and 255)
            }
            val image = TablePhoto(FrameInfo(frame.toLong(),width,height),pixels)
            val results = (1 until fields.size step 3).joinToString(",", "[","]") { i ->
                val center = ImagePoint(fields[i].toDouble(),fields[i+1].toDouble())
                val r = fields[i+2].toDouble()
                require(image.info.includes(center) && r.isFinite() && r > 0)
                val surface = BallSurface.measure(image,center,r)
                val reading = BallDigits.read(image,center,r)
                val paint = surface?.let {
                    """[${it.hue},${it.saturation},${it.brightness},"${it.band}",${it.quality},${it.colorFraction},${it.whiteFraction}]"""
                }
                """{"paint":$paint,"digit":${reading?.number}}"""
            }
            out.println("""{"sample":$frame,"patches":$results}""")
            check(!out.checkError())
        }
        require(last >= 0 && pipe.read() == -1)
    }
}
