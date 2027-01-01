package io.github.dugege007.cuecontour

import android.content.Context
import android.graphics.*
import androidx.test.core.app.ApplicationProvider
import io.github.dugege007.cuecontour.history.*
import org.json.JSONObject
import java.io.File
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.dugege007.cuecontour.capture.*
import io.github.dugege007.cuecontour.core.*
import io.github.dugege007.cuecontour.ui.TrackingOverlay
import io.github.dugege007.cuecontour.ui.trackingMessage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import kotlin.math.*

@RunWith(AndroidJUnit4::class)
class TrackingPreviewTest {
    @Test
    fun onlyPersistentPressureBeforeFirstLockCanReduceAnalysisResolution() {
        val budget = TrackingBudget()
        val slow = 320_000_000L
        repeat(4) { budget.finished(slow,false) }
        repeat(2) { budget.finished(70_000_000L,false) }
        repeat(4) { budget.finished(slow,false) }
        assertEquals(800,budget.edge)
        budget.finished(slow,false)
        assertEquals(640,budget.edge)
        repeat(6) { budget.finished(205_000_000L,false) }
        assertEquals(640,budget.edge)
        budget.finished(slow,true)
        repeat(20) { budget.finished(slow,false) }
        assertEquals(640,budget.edge)
        val next = TrackingBudget()
        assertEquals(800,next.edge)
        repeat(18) { next.finished(slow,false) }
        assertEquals(416,next.edge)
    }

    @Test
    fun trackingLoadNeverResizesTheCapturedCropOrChangesRotation() {
        val crop = FrameCrop(0,0,1280,720,90)
        val y = TrackingPixels.Plane(ByteBuffer.allocate(1280*720),1280,1)
        val uv = TrackingPixels.Plane(ByteBuffer.allocate(640*360),640,1)
        for (edge in listOf(800,640,416)) {
            val pixels = TrackingPixels.convert(108,crop,y,uv,uv,edge=edge)
            assertEquals(FrameInfo(108,edge*9/16,edge),pixels.info)
            assertEquals(crop,pixels.crop)
        }
        val raw = TrackingPixels.convert(108,crop,y,uv,uv,original=true,edge=416)
        assertEquals(FrameInfo(108,720,1280),raw.info)
    }

    @get:Rule val ui = createComposeRule()
    private val profile = TableProfiles.STUDY

    @Test
    fun stridedCroppedYuvKeepsUprightPixelCentresWithoutChangingBufferPositions() {
        val grey = ByteBuffer.allocate(8*6+1).put(3)
        for (j in 0..5) for (i in 0..7) grey.put((16+j*24+i*2).toByte())
        grey.position(1)
        val uv = ByteBuffer.wrap(ByteArray(3*8) { 128.toByte() })
        for (degrees in listOf(0,90,180,270)) {
            val crop = FrameCrop(1,1,5,4,degrees)
            val a = TrackingPixels.convert(104,crop,TrackingPixels.Plane(grey,8,1),
                TrackingPixels.Plane(uv,8,2),TrackingPixels.Plane(uv,8,2))
            assertEquals(FrameInfo(104,crop.uprightWidth,crop.uprightHeight),a.info)
            for (j in 1..4) for (i in 1..5) {
                val q = crop.rotate(ImagePoint(i+.5,j+.5))
                val lum = (298*(j*24+i*2)+128) shr 8
                assertEquals(Color.rgb(lum,lum,lum),a.photo.pixel(q.xPx.toInt(),q.yPx.toInt()))
            }
        }
        assertEquals(1,grey.position())
        assertEquals(0,uv.position())
    }

    @Test
    fun conversionClampsEachColourChannelAtTheSameVideoRangeBoundaries() {
        val values = listOf(0,1,16,87,127,128,190,235,254,255)
        val side = values.size
        val y = ByteBuffer.allocate(side*side*4)
        val u = ByteBuffer.allocate(side*side)
        val v = ByteBuffer.allocate(side*side)
        for (j in values.indices) for (i in values.indices) {
            u.put(values[i].toByte())
            v.put(values[j].toByte())
        }
        u.rewind()
        v.rewind()
        for (luma in values) {
            y.array().fill(luma.toByte())
            val copy = TrackingPixels.convert(10,FrameCrop(0,0,2*side,2*side,0),
                TrackingPixels.Plane(y,2*side,1),TrackingPixels.Plane(u,side,1),TrackingPixels.Plane(v,side,1))
            for (j in values.indices) for (i in values.indices) {
                val b = values[i]-128
                val r = values[j]-128
                fun channel(delta: Int) = ((298*(luma-16)+delta+128) shr 8).coerceIn(0,255)
                val expected = Color.rgb(channel(409*r),channel(-100*b-208*r),channel(516*b))
                assertEquals(expected,copy.photo.pixel(2*i+1,2*j))
            }
        }
    }

    @Test
    fun trackingShutterOwnsTheFullStridedInputAndDecodesOnlyOnce() {
        val bytes = ByteArray(832*10) { (16+(it%832)%215).toByte() }
        val uv = ByteArray(832*5) { 128.toByte() }
        val gray = TrackingPixels.Plane(ByteBuffer.wrap(bytes),832,1)
        val chroma = TrackingPixels.Plane(ByteBuffer.wrap(uv),832,2)
        val crop = FrameCrop(3,1,817,7,270)
        val copy = TrackingPixels.capture(71,crop,gray,chroma,chroma)
        assertEquals(FrameInfo(71,7,817),copy.info)
        assertEquals(crop,copy.crop)
        assertEquals(Origin.STILL,copy.origin)
        bytes.fill(0)
        uv.fill(0)
        val bitmap = copy.bitmap
        assertSame(bitmap,copy.bitmap)
        val photo = copy.photo()
        for (x in listOf(3,5,808,819)) {
            val pixel = crop.rotate(ImagePoint(x+.5,2.5))
            val channel = (298*(x%215)+128) shr 8
            assertEquals(Color.rgb(channel,channel,channel),photo.pixel(pixel.xPx.toInt(),pixel.yPx.toInt()))
        }
    }

    @Test
    fun sensorAxesApplyTheAnalysisTransformCropAndRotationOnce() {
        val lens = TrackingLens(90,true,floatArrayOf(1000f,1020f,960f,540f))
        val transform = Matrix().apply { setScale(.5f,.5f) }
        val crop = FrameCrop(20,10,880,500,90)
        val info = FrameInfo(3,250,440)
        assertEquals(0,lens.degrees(crop))
        assertEquals(CameraIntrinsics(info,255.0,250.0,120.0,230.0),lens.map(transform,crop,info))
        assertEquals(270,lens.degrees(crop.copy(clockwise=0)))
        assertNull(TrackingLens(null,false,null).map(transform,crop,info))
        assertNull(lens.map(Matrix().apply { setRotate(90f) },crop,info))
    }

    /** 独立投影到像素，整桌、六个缺口和两颗球，不使用相机权限。 */
    private fun tableImage(cameraX: Double): Bitmap {
        val bmp = Bitmap.createBitmap(800,600,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xff7b4f2d.toInt())
        val paint = Paint()
        fun point(x: Double, y: Double, z: Double = 42.0): PointF {
            val k = 640/((3700-y)*cos(.42)+(1000-z)*sin(.42))
            return PointF((400+(x-cameraX)*k).toFloat(),(300+((y-3700)*sin(.42)+(1000-z)*cos(.42))*k).toFloat())
        }
        fun box(left: Double,top: Double,right: Double,bottom: Double,color: Int) {
            val corners = listOf(point(left,top),point(right,top),point(right,bottom),point(left,bottom))
            val path = Path()
            path.moveTo(corners[0].x,corners[0].y)
            for (q in corners.drop(1)) path.lineTo(q.x,q.y)
            path.close()
            paint.color = color
            canvas.drawPath(path,paint)
        }
        box(-44.0,-44.0,1304.0,2584.0,0xff52b758.toInt())
        for (x in listOf(-44.0,1245.0)) for (y in listOf(-44.0,1226.0,2525.0))
            box(x,y,x+59,y+if (y==1226.0) 88 else 59,Color.BLACK)
        for ((x,color) in listOf(320.0 to Color.WHITE,827.0 to Color.RED)) {
            val q = point(x,1700.0,28.575)
            paint.color = color
            canvas.drawCircle(q.x,q.y,8f,paint)
        }
        return bmp
    }

    @Test fun lossOfRailsCanShowObservedBallEdgesButNeverFreezeOrRecordOldRails() {
        val tracker = LiveTableTracker(profile.table)
        val map = ScanContinuity(profile.table)
        val crop = FrameCrop(0,0,800,600,0)
        val epoch = Any()
        val bmp = tableImage(630.0)
        val data = IntArray(800*600)
        bmp.getPixels(data,0,800,0,0,800,600)
        for (i in 1..6) {
            val info = FrameInfo(i*100_000_000L,800,600)
            val photo = TablePhoto(info,data)
            val result = tracker.observe(photo,CameraIntrinsics(info,640.0,640.0,400.0,300.0))
            map.update(photo,result)
        }
        // 同一颗球与周边台呢保留，四周库线、袋口全部出画。
        val color = 0xff52b758.toInt()
        for (index in data.indices) if (data[index] != Color.WHITE && data[index] != Color.RED) data[index] = color
        val stamp = 700_000_000L
        val info = FrameInfo(stamp,800,600)
        val image = Bitmap.createBitmap(data,800,600,Bitmap.Config.ARGB_8888)
        val photo = TablePhoto(info,data)
        val result = tracker.observe(photo,CameraIntrinsics(info,640.0,640.0,400.0,300.0))
        assertNull(result.alignment)
        val balls = requireNotNull(map.update(photo,result))
        val view = TrackingPreview(epoch,SystemClock.elapsedRealtimeNanos()+TrackingPreview.LIFETIME_NS,crop,
            result.state,null,image,balls)
        assertTrue(view.showing)
        assertTrue(view.local)
        assertFalse(view.canFreeze)
        assertNull(view.freeze(FrozenFrame(image,info,Origin.STILL,crop)))
        val record = ArRecord(result.state,null,view.balls,stamp,stamp+10L)
        assertTrue(record.marked)
        val dev = record.encode(7L,true,crop)
        assertTrue(dev.getBoolean("local"))
        assertFalse(dev.has("eyeMm"))
        assertEquals(0,dev.getJSONArray("rails16").length())
        assertEquals(2,dev.getJSONArray("balls").length())
        val ordinary = record.encode(7L,false,crop)
        assertFalse(ordinary.has("balls"))
        assertEquals(2,ordinary.getJSONArray("circles16").length())
        assertFalse(TrackingPreview(epoch,stamp,crop,result.state,null,null,balls).showing)
        val empty = TablePhoto(info.copy(timestampNs=800_000_000L),IntArray(800*600) { color })
        assertNull(map.update(empty,tracker.observe(empty)))
    }

    @Test fun fullRecordingAuthorizesOnlyDrawnMarksOnTheirExactSource() = renderFixture(false)
    @Test fun stereoAudioSurvivesArExportAndCanBeRemovedOnBothCopies() = renderFixture(true)

    private fun renderFixture(sound: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tmp = File(context.cacheDir,newId())
        try {
            val archive = ClipArchive(TrainingLibrary(tmp))
            val ticket = archive.prepare(ScanRound(newId(),1),ClipOptions(sound,true,CaptureBatch(),stereo=sound))
            val dir = archive.data(ticket.clip.id)
            val journal = CaptureJournal(dir,ticket.clip,JSONObject(),profile.table,"test",true)
            val (shot,lock) = scene()
            val view = if (sound) numberedPreview(shot,lock) else preview(shot,lock)
            val buffer = Yuv420(800,600)
            val pixels = IntArray(800*600)
            shot.bitmap.getPixels(pixels,0,800,0,0,800,600)
            for ((i,pixel) in pixels.withIndex()) buffer.y[i] = Color.green(pixel).toByte()
            buffer.u.fill(128.toByte())
            buffer.v.fill(128.toByte())
            val mux = ClipMux(ticket.file,0,sound)
            mux.use {
                if (sound) {
                    val format = android.media.MediaFormat.createAudioFormat("audio/mp4a-latm",48000,2)
                    format.setInteger(android.media.MediaFormat.KEY_AAC_PROFILE,2)
                    format.setInteger(android.media.MediaFormat.KEY_BIT_RATE,128000)
                    ControlledEncoder(mux,format,sound=true).use { enc ->
                        val silence = ByteArray(4096)
                        repeat(28) { i ->
                            enc.pcm(silence,silence.size,i*1024_000_000L/48000)
                            journal.sound(JSONObject().put("frames",1024).put("rate",48000).put("channels",2),
                                1024,false)
                        }
                        enc.finish()
                    }
                }
                ControlledEncoder(mux,ControlledEncoder.videoFormat(800,600)).use { enc ->
                    var inFlight: Exposure? = null
                    for (i in 1L..6L) {
                        val e = Exposure(i,i*100_000_000L,SystemClock.elapsedRealtimeNanos(),requireNotNull(shot.crop),
                            null,journal)
                        journal.source(e)
                        e.targetUs = (i-1L)*100_000L
                        enc.video(buffer,requireNotNull(e.targetUs))
                        // 第 4 帧故意迟到，送上同一张图也不能复用第 3 帧的标记。
                        if (i == 3L && sound) {
                            inFlight = e
                            continue
                        }
                        if (i == 4L && sound) {
                            e.publish(null,AnalysisTrace.now(),AnalysisTrace().apply { result = "BUSY" })
                            requireNotNull(inFlight).publish(view,AnalysisTrace.now())
                        } else e.publish(view,SystemClock.elapsedRealtimeNanos())
                        if (i == 3L || (i == 4L && sound)) {
                            ui.setContent { TrackingOverlay { view } }
                            ui.waitForIdle()
                            (inFlight ?: e).draw(800f,600f,2f)
                        }
                        if (i == 4L) e.draw(800f,600f,2f)
                    }
                    enc.finish()
                }
            }
            assertTrue(journal.finish(ticket.file,mux.videoTimes,0,if (sound) 2 else 0,false))
            val clip = requireNotNull(archive.finish(ticket.clip.id,false))
            assertEquals(1,clip.summary?.marks)
            assertTrue(clip.arAvailable)
            val frames = File(dir,"frames.jsonl").readLines().map(::JSONObject)
            val only = frames.single { it.getBoolean("draw") }
            assertEquals(3L,only.getLong("sourceId"))
            val meta = JSONObject(File(dir,"manifest.json").readText())
            assertEquals(1,meta.getInt("markRuns"))
            val first = meta.getJSONArray("markRangesUs").getJSONArray(0)
            assertEquals(only.getLong("ptsUs"),first.getLong(0))
            assertEquals(first.getLong(0),first.getLong(1))
            assertTrue(requireNotNull(ClipHealth.read(archive,clip)).coverage.contains("AR 1 帧（"))
            assertEquals(6,frames.size)
            val published = File(dir,"ar.jsonl").readLines().map(::JSONObject)
            if (sound) assertEquals(listOf(1L,2L,4L,3L,5L,6L),published.map { it.getLong("sourceId") })
            val records = published.sortedBy { it.getLong("sourceId") }
            assertTrue(records[2].getJSONArray("rails16").length() > 0)
            assertFalse(records[3].has("rails16"))
            assertFalse(records[3].has("label"))
            if (sound) {
                assertTrue(records[2].has("identities"))
                assertTrue(records[2].getLong("labelTrack") > 0)
                assertFalse(records[3].has("labelTrack"))
                assertTrue(records[2].getJSONObject("label").getBoolean("inferred"))
            }
            val copy = File(tmp,"review.mp4")
            ClipRender.render(archive,clip,copy,false)
            assertEquals(if (sound) 2 else 0,ClipArchive.inspect(copy,sound).channels)
            val painted = mutableListOf<Int>()
            // 青色线的 Cr 约 73，距离灰度原画 128 比 Cb 的差异更明显。另查墨迹是否靠近实投线。
            var onLine = 0
            VideoFrames.decode(copy) { frame,_ ->
                if (painted.size == 2) for ((a,_) in lock.strokes) {
                    val x = (a.xPx/2).toInt()
                    val y = (a.yPx/2).toInt()
                    if ((-1..1).any { dy -> (-1..1).any { dx ->
                            val p = (y+dy)*400+x+dx
                            p in frame.v.indices && (frame.v[p].toInt() and 255) < 110
                        } }) onLine++
                }
                painted += frame.v.count { (it.toInt() and 255) < 110 }
            }
            assertEquals(6,painted.size)
            assertTrue("per frame $painted, on line $onLine",painted[2] > 150 && onLine > lock.strokes.size/2)
            assertTrue("per frame $painted",painted.filterIndexed { i,_ -> i != 2 }.all { it < 12 })
            assertEquals(mux.videoTimes,ClipMux.timestamps(copy))
            val zip = File(tmp,"sidecar.zip")
            val request = ExportSelection(listOf(clip),mute=true,includeAr=true)
            zip.outputStream().use { ClipExport(archive,tmp).write(request,it) }
            java.util.zip.ZipFile(zip).use {
                assertNotNull(it.getEntry("clips/${clip.id}/preview-ar.mp4"))
                assertNotNull(it.getEntry("clips/${clip.id}/ar.jsonl"))
                assertNull(it.getEntry("clips/${clip.id}/audio.jsonl"))
                if (sound) for (name in listOf("original.mp4","preview-ar.mp4")) {
                    val muted = File(tmp,"silent-$name")
                    it.getInputStream(it.getEntry("clips/${clip.id}/$name")).use { input ->
                        muted.outputStream().use { out -> input.copyTo(out) }
                    }
                    assertEquals(0,ClipArchive.inspect(muted,false).channels)
                    assertEquals(mux.videoTimes,ClipMux.timestamps(muted))
                }
            }
            // 仅显式指定参数的仪器运行才保留合成包，供跨端逐样本复核。
            if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("keepSynthetic") == "1")
                zip.copyTo(File(context.cacheDir,"synthetic-${request.exportId}.zip"))
            val original = File(dir,"ar.jsonl")
            original.writeText(original.readText().replaceFirst("rails16","rauls16"))
            val rejected = File(tmp,"rejected.mp4")
            assertTrue(runCatching { ClipRender.render(archive,clip,rejected,false) }.isFailure)
            assertFalse(rejected.exists())
        } finally { tmp.deleteRecursively() }
    }

    private fun numberedPreview(shot: FrozenFrame, lock: TableAlignment): TrackingPreview {
        val image = shot.bitmap
        val tracker = LiveTableTracker(profile.table)
        val scan = ScanContinuity(profile.table)
        val pixels = IntArray(800*600)
        image.getPixels(pixels,0,800,0,0,800,600)
        var current: LiveBallFrame? = null
        for (t in listOf(10L,55L,120L,210L,300L)) {
            val info = FrameInfo(t*1_000_000L,800,600)
            val photo = TablePhoto(info,pixels)
            val result = tracker.observe(photo,CameraIntrinsics(info,640.0,640.0,400.0,300.0))
            current = scan.update(photo,result)
        }
        val balls = requireNotNull(current)
        val dot = balls.visible.maxBy { it.image.xPx }
        val key = requireNotNull(dot.track).key
        // 绘制链路夹具输入两个方向的颜色。字形和实际识别覆盖在另一组测试。
        val book = NumberBook(NumberOptions())
        var numbers: NumberSnapshot? = null
        for (i in listOf(1,3)) {
            val time = i*100_000_000L
            val color = BallSurface(.0,.8,.90,PaintBand.SOLID,.91,.74,.18)
            val direction = Vec3(cos(i*.25),sin(i*.25),.0)
            numbers = book.update(time,mapOf(key to BallKind.SOLID),listOf(
                NumberEvidence(key,time,28.0,direction,color,null,.94)))
        }
        val view = TrackingPreview(Any(),SystemClock.elapsedRealtimeNanos()+TrackingPreview.LIFETIME_NS,
            requireNotNull(shot.crop),AlignmentState.TRACKING,lock,image,balls,numbers)
        assertNotNull(view.label)
        val ordinary = ArRecord(view.state,view.alignment,balls,1L,2L,numbers,view.label).encode(1,false,view.crop)
        assertTrue(ordinary.has("label"))
        assertFalse(ordinary.has("identities"))
        assertFalse(ordinary.has("labelTrack"))
        assertFalse(ordinary.has("balls"))
        val draft = Ball("found-1",BallKind.SOLID,dot.evidence.ball.center)
        val review = requireNotNull(numbers?.review(listOf(draft),balls,profile.table.ballDiameterMm))
        assertEquals(3,review.choice(draft.id)?.number)
        assertEquals(5,review.correct(draft.id,5).choice(draft.id)?.number)
        assertEquals(3,review.choice(draft.id)?.number)
        assertNull(numbers.review(listOf(draft,draft.copy(id="duplicate")),balls,profile.table.ballDiameterMm))
        for (deg in listOf(0,90,180,270)) {
            val rotated = deg%180 != 0
            val crop = FrameCrop(5,9,if (rotated) 1200 else 1600,if (rotated) 1600 else 1200,deg)
            val frame = TrackingPixels(balls.info,crop,pixels)
            val window = requireNotNull(NumberSampler.window(frame,dot))
            val stamp = balls.info.timestampNs
            val local = FrameInfo(stamp,window.uprightWidth,window.uprightHeight)
            val red = IntArray(local.widthPx*local.heightPx) { Color.RED }
            val patch = TrackingPixels(local,window,red)
            val read = requireNotNull(NumberSampler.sample(frame,dot,patch,NumberOptions()))
            assertEquals(key,read.key)
            assertEquals(dot.radiusPx*2,read.radiusPx,.1)
            assertEquals(PaintBand.SOLID,read.paint?.band)
            val stale = TrackingPixels(local.copy(timestampNs=stamp-1),window,red)
            assertNull(NumberSampler.sample(frame,dot,stale,NumberOptions()))
        }
        return view
    }

    private fun scene(): Pair<FrozenFrame,TableAlignment> {
        val bmp = tableImage(630.0)
        val tracker = LiveTableTracker(profile.table)
        val crop = FrameCrop(0,0,800,600,0)
        val shot = FrozenFrame(bmp,FrameInfo(300_000_000L,800,600),Origin.STILL,crop)
        val data = IntArray(800*600)
        bmp.getPixels(data,0,800,0,0,800,600)
        val lock = (1..3).map {
            val info = shot.info.copy(timestampNs=it*100_000_000L)
            tracker.observe(TablePhoto(info,data),CameraIntrinsics(info,640.0,640.0,400.0,300.0))
        }.last()
        return shot to requireNotNull(lock.alignment) { lock.state.toString() }
    }

    private fun preview(shot: FrozenFrame, lock: TableAlignment, end: Long = SystemClock.elapsedRealtimeNanos()+TrackingPreview.LIFETIME_NS) =
        TrackingPreview(Any(),end,requireNotNull(shot.crop),AlignmentState.TRACKING,lock,shot.bitmap)

    @Test
    fun movingSidewaysAddsEvidenceAndOnlyTheMatchingExposureCanReachTheShutter() {
        val tracker = LiveTableTracker(profile.table)
        val map = LiveBallTracker(profile.table)
        val crop = FrameCrop(0,0,800,600,0)
        val epoch = Any()
        var previous: LiveBallFrame? = null
        for (i in 1..7) {
            val bmp = tableImage(if (i <= 4) 480.0 else 780.0)
            val info = FrameInfo(i*100_000_000L,800,600)
            val data = IntArray(800*600)
            bmp.getPixels(data,0,800,0,0,800,600)
            val photo = TablePhoto(info,data)
            val lens = CameraIntrinsics(info,640.0,640.0,400.0,300.0)
            val result = tracker.observe(photo,lens)
            val balls = map.update(photo,result.alignment)
            if (i == 4) {
                assertEquals(1,requireNotNull(balls).views)
                val single = TrackingPreview(epoch,SystemClock.elapsedRealtimeNanos()+TrackingPreview.LIFETIME_NS,
                    crop,result.state,result.alignment,bmp,balls)
                assertTrue(single.trackingMessage().contains("白弧"))
                assertFalse(single.trackingMessage().contains("金弧"))
            }
            if (i == 7) {
                val lock = requireNotNull(result.alignment)
                val frame = FrozenFrame(bmp,info,Origin.STILL,crop)
                fun preview(dots: LiveBallFrame?) = TrackingPreview(epoch,SystemClock.elapsedRealtimeNanos()+
                    TrackingPreview.LIFETIME_NS,crop,result.state,lock,bmp,dots)
                assertNull(preview(previous).balls)
                assertNull(requireNotNull(preview(previous).freeze(frame)).balls)
                val rendered = preview(balls)
                assertEquals(2,requireNotNull(balls).views)
                assertEquals(2,balls.repeated)
                assertTrue(rendered.trackingMessage().contains("2 个视角"))
                assertTrue(rendered.trackingMessage().contains("金弧"))
                assertSame(balls,requireNotNull(rendered.freeze(frame)).balls)
            }
            previous = balls
        }
    }

    @Test
    fun onlyTheExactExposureCanMoveStraightToAnUnconfirmedDraft() {
        val (shot,lock) = scene()
        val scan = ScanState()
        val stream = PreviewStream()
        ui.runOnIdle {
            val ticket = scan.askForFrame(stream,true)
            assertTrue(requireNotNull(scan.takeRequest(stream)).withTracking)
            val reading = preview(shot,lock)
            assertTrue(reading.canFreeze)
            assertTrue(reading.trackingMessage().contains("已对齐"))
            scan.accept(ticket,shot,profile,PreviewStream(),tracked=reading)
            assertNull(scan.frame)
            scan.accept(ticket,shot,profile,stream,tracked=reading)
        }
        ui.waitUntil(15_000) { scan.status == null }
        ui.runOnIdle {
            assertTrue(scan.problem,scan.trackedStill)
            assertSame(shot,scan.frame)
            assertEquals(4,scan.points.size)
            val session = requireNotNull(scan.session)
            assertFalse(session.confirmed)
            assertEquals(2,session.draft.balls.size)
            assertNull(scan.aiming)
            scan.nextRound()
            assertFalse(scan.trackedStill)
        }
    }

    @Test
    fun staleCropImportWrongTimePausedOrExpiredNeverFallThroughToCalibration() {
        val (shot,lock) = scene()
        val scan = ScanState()
        val stream = PreviewStream()
        ui.runOnIdle {
            val reading = preview(shot,lock)
            assertFalse(reading.visible(reading.deadlineNs+1))
            assertFalse(reading.visible(reading.deadlineNs-TrackingPreview.LIFETIME_NS-1))
            assertNull(reading.freeze(FrozenFrame(shot.bitmap,shot.info,Origin.IMPORT,shot.crop)))
            assertNull(reading.freeze(FrozenFrame(shot.bitmap,shot.info,Origin.STILL,FrameCrop(2,0,800,600,0))))
            assertNull(reading.freeze(FrozenFrame(shot.bitmap,shot.info.copy(timestampNs=1),Origin.STILL,shot.crop)))
            val lazy = FrozenFrame.tracked(1,requireNotNull(shot.crop)) { error("过期快门不得解码") }
            assertNull(reading.freeze(lazy))
            for (expired in listOf(null,preview(shot,lock,0))) {
                val ticket = scan.askForFrame(stream,true)
                scan.accept(ticket,shot,profile,stream,tracked=expired)
                assertNotNull(scan.problem)
                assertNull(scan.frame)
                assertNull(scan.session)
            }
            val ticket = scan.askForFrame(stream,true)
            scan.pause()
            scan.accept(ticket,shot,profile,stream,tracked=preview(shot,lock))
            assertNull(scan.frame)
            assertNull(scan.status)
        }
    }

    @Test
    fun missingObservationHasNoOverlay() {
        val (shot,lock) = scene()
        val observed = androidx.compose.runtime.mutableStateOf(preview(shot,lock))
        ui.setContent { TrackingOverlay { observed.value } }
        ui.onNodeWithTag("tableAlignment").assertExists()
        ui.runOnIdle {
            observed.value = TrackingPreview(Any(),0,requireNotNull(shot.crop),AlignmentState.MULTIPLE,null,null)
            assertFalse(observed.value.canFreeze)
        }
        ui.onNodeWithTag("tableAlignment").assertDoesNotExist()
    }
}
