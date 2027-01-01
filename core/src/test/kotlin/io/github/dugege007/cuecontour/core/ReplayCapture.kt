package io.github.dugege007.cuecontour.core

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.PrintStream
import kotlin.math.*

/**
 * 只在电脑上运行。输入为逐帧转正 RGB24 和由检查器生成的时间表。
 * 每次启动仅分析一条原片，从空状态开始。输出不写回当时画面或标签。
 */
object ReplayCapture {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 9)
        val table = TableProfiles.valueOf(args[2]).table
        val run = Run(args[0].toInt(),args[1].toInt(),table,args[3].toInt(),args[4].toInt(),
            args[5].toBooleanStrict(),args[6].toBooleanStrict(),args[7].toBooleanStrict())
        File(args[8]).bufferedReader().useLines { run.process(it,System.`in`,System.out) }
    }

    internal class Run(
        private val width: Int, private val height: Int, table: TableSpec,
        private val clockwise: Int, private val deviceRotation: Int, private val refine: Boolean,
        private val numbers: Boolean, private val follow: Boolean,
    ) {
        init {
            require(width in 16..4096 && height in 16..4096 && width*height <= 4096*2160)
            require(clockwise in listOf(0,90,180,270) && deviceRotation in listOf(-1,0,90,180,270))
        }
        private val scale = min(1.0,800.0/max(width,height))
        val w = (width*scale).roundToInt()
        val h = (height*scale).roundToInt()
        private val rgb = ByteArray(3*width*height)
        private val full = if (numbers) IntArray(width*height) else null
        private val tracker = LiveTableTracker(table)
        private val near = ScanContinuity(table,applyRelations=refine)
        private val whole = LiveBallTracker(table)
        private val motion = if (deviceRotation < 0) null else CameraMotion()
        private val light = TableLight()
        private val groups = if (!numbers) emptyMap() else ('A'..'D').associateWith { mode ->
            NumberBook(NumberOptions(true,mode >= 'B',mode >= 'C',mode >= 'D'))
        }
        private var nextRead = 0L
        private var last = -1L

        fun process(lines: Sequence<String>, source: InputStream, output: PrintStream) {
            val pipe = DataInputStream(source.buffered(256*1024))
            var index = 0
            for (line in lines) {
                val row = line.split(',')
                val stamp = row[1].toLong()
                require(stamp >= 0L)
                if (row[0] != "F") {
                    val v = Vec3(row[2].toDouble(),row[3].toDouble(),row[4].toDouble())
                    require(v.length.isFinite() && row.size == 5)
                    when (row[0]) {
                        "gyro" -> requireNotNull(motion).gyroscope(stamp,v)
                        "gravity" -> requireNotNull(motion).gravity(stamp,v)
                        else -> throw IllegalArgumentException("unknown channel")
                    }
                    continue
                }
                require(stamp > last && (row.size == 2 || row.size == 6))
                pipe.readFully(rgb)
                val info = FrameInfo(stamp,w,h)
                val k = if (row.size == 2) null else CameraIntrinsics(info,row[2].toDouble(),
                    row[3].toDouble(),row[4].toDouble(),row[5].toDouble())
                val small = IntArray(w*h)
                for (y in 0 until h) {
                    val r = ((y+.5)*height/h).toInt()*width
                    for (x in 0 until w) small[y*w+x] = pixel(r+((x+.5)*width/w).toInt())
                }
                val photo = TablePhoto(info,small)
                val deg = max(0,deviceRotation)
                val result = tracker.observe(photo,k,motion,deg)
                val seen = if (follow) near.update(photo,result,motion,deg) else whole.update(photo,result.alignment)
                val local = seen?.continuity?.local == true
                val lock = result.alignment.takeUnless { local || follow && !near.alignmentAccepted }
                val balls = seen?.takeIf { lock != null || local }
                val dots = balls?.visible.orEmpty()
                val id = if (numbers) identities(photo,dots,seen?.moved == true || result.state in setOf(
                    AlignmentState.TOO_FAST,AlignmentState.MULTIPLE,AlignmentState.INCONSISTENT)) else "[]"
                val mark = graphics(lock,balls)
                val effective = if (follow && !near.alignmentAccepted) AlignmentState.STABILIZING else result.state
                val usedGyro = lock?.gyro == true || balls?.continuity?.usedTurn == true
                output.println("""{"sample":${index++},"stamp":$stamp,"state":"$effective","local":$local,"edges":${lock?.edges ?: 0},"gyro":$usedGyro,"gravity":${lock?.gravity == true},"lens":${k != null},"mark":$mark,"subjects":$id}""")
                check(!output.checkError())
                last = stamp
            }
            require(index > 0 && pipe.read() == -1) { "frame count mismatch" }
        }

        private fun pixel(i: Int): Int {
            val k = i*3
            return -0x1000000 or ((rgb[k].toInt() and 255) shl 16) or
                ((rgb[k+1].toInt() and 255) shl 8) or (rgb[k+2].toInt() and 255)
        }

        private fun q(value: Double) = (value*16).roundToInt()
        private fun ImagePoint.xy() = "${q(xPx)},${q(yPx)}"
        private fun graphics(lock: TableAlignment?, balls: LiveBallFrame?): String {
            val lines = lock?.strokes.orEmpty()
            val circles = balls?.visible.orEmpty()
            val rack = balls?.rackHints.orEmpty()
            if (lines.isEmpty() && circles.isEmpty() && rack.isEmpty()) return "null"
            val rails = lines.joinToString(",") { (a,b) -> "[${a.xy()},${b.xy()}]" }
            val hints = rack.joinToString(",") { it.xy() }
            val dots = circles.joinToString(",") {
                "[${it.image.xy()},${q(it.radiusPx)},${if (it.evidence.views >= 2) 1 else 0}]"
            }
            return """{"width":$w,"height":$h,"rotation":$clockwise,"rails16":[$rails],"rack16":[$hints],"circles16":[$dots]}"""
        }

        // 电脑重算单独比较 A～D。允许对当帧所有目标同步取样，不模拟手机线程调度、窗口轮询或丢帧。
        private fun identities(photo: TablePhoto, dots: List<LiveBall>, reset: Boolean): String {
            val stamp = photo.info.timestampNs
            if (reset || last >= 0 && stamp-last > 250_000_000L) {
                groups.values.forEach { it.reset() }
                nextRead = stamp
            }
            val rows = dots.mapNotNull { d -> d.track?.let { it.key to d } }.toMap()
            val kinds = rows.mapValues { it.value.evidence.ball.kind }
            val reads = mutableMapOf<Long,NumberEvidence>()
            if (!reset && rows.isNotEmpty() && stamp >= nextRead) {
                val buffer = requireNotNull(full)
                for (i in buffer.indices) buffer[i] = pixel(i)
                val pic = TablePhoto(FrameInfo(stamp,width,height),buffer)
                for ((key,d) in rows) {
                    val t = requireNotNull(d.track)
                    val p = ImagePoint(d.image.xPx*width/w,d.image.yPx*height/h)
                    val r = d.radiusPx*width/w
                    if (t.quality < .43 || r !in 6.0..102.0 || p.xPx < r || p.yPx < r ||
                        p.xPx+r > width || p.yPx+r > height) continue
                    val surface = BallSurface.measure(pic,p,r)
                    val glyph = if (kinds[key] == BallKind.CUE) null else BallDigits.read(pic,p,r)
                    reads[key] = NumberEvidence(key,stamp,r,t.direction,surface,glyph,t.quality)
                }
                nextRead = stamp+170_000_000L
            }
            val tint = if (rows.isEmpty()) null else light.measure(photo)
            val choices = groups.mapValues { requireNotNull(it.value.update(stamp,kinds,reads.values.toList(),tint)) }
            return rows.entries.joinToString(",","[","]") { (key,dot) ->
                val states = choices.entries.joinToString(",") { (mode,snapshot) ->
                    val c = snapshot.choices.getValue(key)
                    """"$mode":{"state":"${c.state}","number":${c.number},"source":"${c.source}","reason":"${c.reason}"}"""
                }
                val position = dot.evidence.ball.center
                val sample = reads[key]
                val features = sample?.paint?.let {
                    """[${it.hue},${it.saturation},${it.brightness},"${it.band}",${it.quality},${it.colorFraction},${it.whiteFraction}]"""
                }
                """{"track":$key,"x":${dot.image.xPx},"y":${dot.image.yPx},"radius":${dot.radiusPx},"xMm":${position.xMm},"yMm":${position.yMm},"read":${sample?.glyph?.number},"paint":$features,$states}"""
            }
        }
    }
}
