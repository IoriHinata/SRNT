package com.srnt.handwriting

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private enum class Mode { HIDDEN, MANUAL, VISIBLE, WRITING }
    private var mode = Mode.HIDDEN
    private lateinit var preview: PreviewView
    private lateinit var overlay: TrackingOverlay
    private lateinit var sheet: HandwritingSheet
    private lateinit var status: TextView
    private lateinit var result: TextView
    private lateinit var samplePreview: ImageView
    private val executor = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val recognizerDelegate = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val recognizer by recognizerDelegate
    private var selectedX = -1f
    private var selectedY = -1f
    private var previousGray: ByteArray? = null
    private var flowPoints: List<TrackPoint> = emptyList()
    private var frameW = 0
    private var frameH = 0
    private var trackingLostFrames = 0
    private data class TrackPoint(val x: Float, val y: Float)
    private var lastOcr = 0L
    private val pangram = "Съешь же ещё этих мягких французских булок, да выпей чаю."

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.text = "Для режимов камеры разреши доступ к камере."
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) try {
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it)?.let { b -> saveCalibration(b) } }
        } catch (e: Exception) { status.text = "Ошибка фото: ${e.localizedMessage}" }
    }
    private val capture = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { b: Bitmap? ->
        if (b != null) saveCalibration(b) else status.text = "Фотография не получена."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
        loadCalibration()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 12, 12, 10)
            setBackgroundColor(Color.rgb(13,20,28))
        }
        val title = TextView(this).apply {
            text = "SRNT  /  HANDWRITING LAB"; textSize = 19f
            setTextColor(Color.rgb(90,230,202)); gravity = Gravity.CENTER
        }
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun modeButton(label: String, m: Mode) = Button(this).apply {
            text = label; isAllCaps = false; textSize = 10f
            setOnClickListener { setMode(m) }
        }
        listOf("HIDDEN" to Mode.HIDDEN, "РУЧНОЙ" to Mode.MANUAL, "VISIBLE" to Mode.VISIBLE, "ПОЧЕРК" to Mode.WRITING).forEach {
            modes.addView(modeButton(it.first, it.second), LinearLayout.LayoutParams(0, 44, 1f))
        }
        val cameraFrame = FrameLayout(this)
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        overlay = TrackingOverlay()
        cameraFrame.addView(preview, FrameLayout.LayoutParams(-1,-1))
        cameraFrame.addView(overlay, FrameLayout.LayoutParams(-1,-1))
        status = TextView(this).apply { text = "HIDDEN: автоматический поиск кончика. РУЧНОЙ: нажми на кончик ручки."; setTextColor(Color.LTGRAY); textSize = 12f; setPadding(2,6,2,6) }
        result = TextView(this).apply { text = "Результат VISIBLE появится здесь."; setTextColor(Color.WHITE); textSize = 14f; setPadding(6,5,6,5) }
        val cameraActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val select = Button(this).apply { text = "Выбрать точку"; isAllCaps = false; setOnClickListener { mode = Mode.MANUAL; previousGray = null; flowPoints = emptyList(); status.text = "Коснись кончика ручки. Точка будет отслеживаться оптическим потоком." } }
        val reset = Button(this).apply { text = "Сбросить точку"; isAllCaps = false; setOnClickListener { previousGray = null; flowPoints = emptyList(); selectedX = -1f; trackingLostFrames = 0; this@MainActivity.overlay.invalidate(); status.text = "Точка сброшена." } }
        cameraActions.addView(select, LinearLayout.LayoutParams(0,42,1f)); cameraActions.addView(reset, LinearLayout.LayoutParams(0,42,1f))
        sheet = HandwritingSheet()
        val sheetActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val clear = Button(this).apply { text = "Очистить лист"; isAllCaps = false; setOnClickListener { sheet.clearSheet() } }
        val save = Button(this).apply { text = "Сохранить PNG"; isAllCaps = false; setOnClickListener { saveSheet() } }
        sheetActions.addView(clear, LinearLayout.LayoutParams(0,42,1f)); sheetActions.addView(save, LinearLayout.LayoutParams(0,42,1f))
        val profileTitle = TextView(this).apply { text = "ПЕРСОНАЛЬНЫЙ ПОЧЕРК"; setTextColor(Color.rgb(90,230,202)); textSize = 14f; setPadding(0,8,0,2) }
        val phrase = TextView(this).apply { text = "Перепиши фразу со всеми буквами русского алфавита:\n${pangram}"; setTextColor(Color.WHITE); textSize = 13f }
        val profileActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        profileActions.addView(Button(this).apply { text = "Сфотографировать"; isAllCaps=false; setOnClickListener { capture.launch(null) } }, LinearLayout.LayoutParams(0,42,1f))
        profileActions.addView(Button(this).apply { text = "Загрузить фото"; isAllCaps=false; setOnClickListener { gallery.launch("image/*") } }, LinearLayout.LayoutParams(0,42,1f))
        samplePreview = ImageView(this).apply { adjustViewBounds=true; scaleType=ImageView.ScaleType.FIT_CENTER }
        root.addView(title)
        root.addView(modes)
        root.addView(cameraFrame, LinearLayout.LayoutParams(-1,0,1.15f))
        root.addView(cameraActions)
        root.addView(status)
        root.addView(result)
        root.addView(sheetActions)
        root.addView(sheet, LinearLayout.LayoutParams(-1,0,0.8f))
        root.addView(profileTitle); root.addView(phrase); root.addView(profileActions)
        root.addView(samplePreview, LinearLayout.LayoutParams(-1,75))
        setContentView(root)
        setMode(Mode.HIDDEN)
    }

    private fun setMode(m: Mode) {
        mode = m
        when (m) {
            Mode.HIDDEN -> status.text = "HIDDEN: экспериментальный поиск вытянутого контрастного объекта; для точного старта используй РУЧНОЙ."
            Mode.MANUAL -> status.text = "РУЧНОЙ: выбери кончик ручки. Lucas–Kanade отслеживает движение деталей вокруг точки."
            Mode.VISIBLE -> status.text = "VISIBLE: наведи камеру на текст. Текущий OCR распознаёт печатные символы; русский курсив требует отдельной модели."
            Mode.WRITING -> status.text = "МОЙ ПОЧЕРК: пиши на листе и сохраняй персональные образцы."
        }
        this@MainActivity.overlay.invalidate()
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val p = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { image ->
                if (mode == Mode.VISIBLE) {
                    // ML Kit works asynchronously: runOcr owns and closes this frame.
                    runOcr(image)
                } else {
                    try {
                        if (mode == Mode.MANUAL || mode == Mode.HIDDEN) track(image)
                    } catch (_: Exception) {
                    } finally {
                        image.close()
                    }
                }
            }
            try { provider.unbindAll(); provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, p, analysis) }
            catch (e: Exception) { status.text = "Камера: ${e.localizedMessage}" }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun runOcr(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastOcr < 900 || !busy.compareAndSet(false, true)) {
            image.close()
            return
        }
        lastOcr = now
        try {
            val media = image.image
            if (media == null) {
                busy.set(false)
                image.close()
                return
            }
            val input = InputImage.fromMediaImage(media, image.imageInfo.rotationDegrees)
            recognizer.process(input)
                .addOnSuccessListener { r ->
                    runOnUiThread { result.text = r.text.ifBlank { "Текст не обнаружен." } }
                }
                .addOnFailureListener { e ->
                    runOnUiThread { result.text = "OCR: ${e.localizedMessage ?: "ошибка обработки изображения"}" }
                }
                .addOnCompleteListener {
                    busy.set(false)
                    image.close()
                }
        } catch (e: Exception) {
            busy.set(false)
            image.close()
            runOnUiThread { result.text = "OCR: ${e.localizedMessage ?: "не удалось обработать кадр"}" }
        }
    }

    private fun track(image: ImageProxy) {
        val plane = image.planes.firstOrNull() ?: return
        val w = image.width
        val h = image.height
        val buffer = plane.buffer
        val raw = ByteArray(buffer.remaining())
        buffer.get(raw)
        val gray = ByteArray(w * h)
        for (y in 0 until h) {
            val src = y * plane.rowStride
            val dst = y * w
            for (x in 0 until w) {
                val index = src + x * plane.pixelStride
                gray[dst + x] = if (index in raw.indices) raw[index] else 127
            }
        }
        frameW = w
        frameH = h

        if (mode == Mode.MANUAL && selectedX >= 0f) {
            val cx = (selectedX * (w - 1)).toInt().coerceIn(12, w - 13)
            val cy = (selectedY * (h - 1)).toInt().coerceIn(12, h - 13)
            val previous = previousGray
            if (previous == null || flowPoints.isEmpty()) {
                flowPoints = detectCorners(gray, w, h, cx, cy)
                previousGray = gray
                trackingLostFrames = 0
                runOnUiThread {
                    status.text = if (flowPoints.size >= 3)
                        "Захвачено ${flowPoints.size} деталей. Отслеживание Lucas–Kanade активно."
                    else "Мало деталей вокруг точки. Выбери участок ручки с текстурой/гранями."
                }
                return
            }

            val moved = ArrayList<TrackPoint>()
            for (point in flowPoints) {
                val next = lucasKanade(previous, gray, w, h, point)
                if (next != null) {
                    val back = lucasKanade(gray, previous, w, h, next)
                    if (back != null && distance(back, point) < 2.5f) moved.add(next)
                }
            }

            if (moved.size >= 3) {
                // Recompute paired displacements and reject outliers with forward-backward validation.
                val pairedDx = ArrayList<Float>()
                val pairedDy = ArrayList<Float>()
                for (point in flowPoints) {
                    val next = lucasKanade(previous, gray, w, h, point) ?: continue
                    val back = lucasKanade(gray, previous, w, h, next) ?: continue
                    if (distance(back, point) < 2.5f) {
                        pairedDx.add(next.x - point.x)
                        pairedDy.add(next.y - point.y)
                    }
                }
                if (pairedDx.size >= 3) {
                    val moveX = median(pairedDx)
                    val moveY = median(pairedDy)
                    val predictedX = cx + moveX
                    val predictedY = cy + moveY
                    if (abs(moveX) < 45f && abs(moveY) < 45f &&
                        predictedX in 8f..(w - 9).toFloat() && predictedY in 8f..(h - 9).toFloat()) {
                        selectedX = predictedX / w
                        selectedY = predictedY / h
                        flowPoints = moved
                        trackingLostFrames = 0
                        runOnUiThread { overlay.invalidate() }
                    } else {
                        trackingLostFrames++
                    }
                } else trackingLostFrames++
            } else trackingLostFrames++

            previousGray = gray
            if (trackingLostFrames > 2) {
                val reacquired = detectCorners(gray, w, h, cx, cy)
                if (reacquired.size >= 3) {
                    flowPoints = reacquired
                    trackingLostFrames = 0
                    runOnUiThread { status.text = "Точки повторно захвачены. Продолжаю отслеживание." }
                } else {
                    flowPoints = emptyList()
                    runOnUiThread { status.text = "Потеряно отслеживание. Выбери точку на ручке заново." }
                }
            }
        } else if (mode == Mode.HIDDEN) {
            // Automatic initialization is intentionally conservative: seek a compact,
            // elongated dark component instead of selecting the darkest pixel.
            val candidate = findElongatedCandidate(gray, w, h)
            if (candidate != null) {
                selectedX = candidate.x / w
                selectedY = candidate.y / h
                previousGray = null
                flowPoints = emptyList()
                runOnUiThread { overlay.invalidate(); status.text = "Найден вытянутый объект. Если маркер не на кончике — уточни точку в РУЧНОМ режиме." }
            }
        }
    }

    private fun detectCorners(a: ByteArray, w: Int, h: Int, cx: Int, cy: Int): List<TrackPoint> {
        val candidates = ArrayList<Pair<Float, TrackPoint>>()
        for (y in (cy - 24).coerceAtLeast(5)..(cy + 24).coerceAtMost(h - 6) step 2) {
            for (x in (cx - 24).coerceAtLeast(5)..(cx + 24).coerceAtMost(w - 6) step 2) {
                var xx = 0.0; var yy = 0.0; var xy = 0.0
                for (dy in -2..2) for (dx in -2..2) {
                    val px = x + dx; val py = y + dy
                    val gx = (a[py * w + px + 1].toInt() and 255) - (a[py * w + px - 1].toInt() and 255)
                    val gy = (a[(py + 1) * w + px].toInt() and 255) - (a[(py - 1) * w + px].toInt() and 255)
                    xx += gx.toDouble() * gx
                    yy += gy.toDouble() * gy
                    xy += gx.toDouble() * gy
                }
                val trace = xx + yy
                val det = xx * yy - xy * xy
                val score = ((trace - kotlin.math.sqrt(kotlin.math.max(0.0, trace * trace - 4.0 * det))) / 2.0).toFloat()
                if (score > 500f) candidates.add(score to TrackPoint(x.toFloat(), y.toFloat()))
            }
        }
        val selected = ArrayList<TrackPoint>()
        for ((_, p) in candidates.sortedByDescending { it.first }) {
            if (selected.none { distance(it, p) < 6f }) selected.add(p)
            if (selected.size == 12) break
        }
        return selected
    }

    private fun lucasKanade(
        previous: ByteArray, current: ByteArray, w: Int, h: Int, point: TrackPoint
    ): TrackPoint? {
        var dx = 0f
        var dy = 0f
        for (iteration in 0 until 5) {
            var gxx = 0.0; var gxy = 0.0; var gyy = 0.0
            var bx = 0.0; var by = 0.0
            var error = 0.0
            var count = 0
            val px = point.x.toInt()
            val py = point.y.toInt()
            for (oy in -4..4) for (ox in -4..4) {
                val x = px + ox
                val y = py + oy
                val nx = (x + dx).toInt()
                val ny = (y + dy).toInt()
                if (x < 2 || y < 2 || x >= w - 2 || y >= h - 2 ||
                    nx < 2 || ny < 2 || nx >= w - 2 || ny >= h - 2) continue
                val gx = ((previous[y * w + x + 1].toInt() and 255) -
                    (previous[y * w + x - 1].toInt() and 255)).toDouble()
                val gy = ((previous[(y + 1) * w + x].toInt() and 255) -
                    (previous[(y - 1) * w + x].toInt() and 255)).toDouble()
                val temporal = ((current[ny * w + nx].toInt() and 255) -
                    (previous[y * w + x].toInt() and 255)).toDouble()
                gxx += gx * gx; gxy += gx * gy; gyy += gy * gy
                bx += gx * temporal; by += gy * temporal
                error += abs(temporal); count++
            }
            val determinant = gxx * gyy - gxy * gxy
            if (count < 40 || determinant < 1e5) return null
            val stepX = ((gxy * by - gyy * bx) / determinant).toFloat()
            val stepY = ((gxy * bx - gxx * by) / determinant).toFloat()
            if (!stepX.isFinite() || !stepY.isFinite() || abs(stepX) > 8f || abs(stepY) > 8f) return null
            dx += stepX
            dy += stepY
            if (abs(stepX) + abs(stepY) < 0.03f) break
        }
        val out = TrackPoint(point.x + dx, point.y + dy)
        return if (out.x in 5f..(w - 6).toFloat() && out.y in 5f..(h - 6).toFloat()) out else null
    }

    private fun distance(a: TrackPoint, b: TrackPoint): Float {
        val dx = a.x - b.x; val dy = a.y - b.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun median(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    private fun findElongatedCandidate(a: ByteArray, w: Int, h: Int): TrackPoint? {
        // Contrast-independent of hue: use luminance segmentation, then reject compact regions.
        val sample = ArrayList<Int>()
        for (y in h / 5 until h * 4 / 5 step 8) for (x in w / 5 until w * 4 / 5 step 8)
            sample.add(a[y * w + x].toInt() and 255)
        if (sample.isEmpty()) return null
        val threshold = (median(sample.map { it.toFloat() }) * 0.62f).toInt().coerceIn(25, 145)
        val step = 3
        val sw = w / step
        val sh = h / step
        val seen = BooleanArray(sw * sh)
        var best: TrackPoint? = null
        var bestScore = 0f
        for (gy in 2 until sh - 2) for (gx in 2 until sw - 2) {
            val start = gy * sw + gx
            if (seen[start]) continue
            val px = gx * step; val py = gy * step
            if ((a[py * w + px].toInt() and 255) > threshold) { seen[start] = true; continue }
            val queue = ArrayList<Int>(); queue.add(start); seen[start] = true
            var minX = gx; var maxX = gx; var minY = gy; var maxY = gy
            var sumX = 0L; var sumY = 0L
            var n = 0
            var qi = 0
            while (qi < queue.size && queue.size < 1800) {
                val idx = queue[qi++]; val x = idx % sw; val y = idx / sw
                minX = minOf(minX, x); maxX = maxOf(maxX, x)
                minY = minOf(minY, y); maxY = maxOf(maxY, y)
                sumX += x; sumY += y; n++
                for (oy in -1..1) for (ox in -1..1) {
                    val nx = x + ox; val ny = y + oy
                    if (nx !in 1 until sw - 1 || ny !in 1 until sh - 1) continue
                    val ni = ny * sw + nx
                    if (!seen[ni] && (a[(ny * step) * w + nx * step].toInt() and 255) <= threshold) {
                        seen[ni] = true; queue.add(ni)
                    }
                }
            }
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            val longSide = maxOf(bw, bh).toFloat()
            val shortSide = minOf(bw, bh).toFloat()
            val aspect = longSide / shortSide.coerceAtLeast(1f)
            if (n in 12..500 && aspect > 3.2f && longSide > 12f) {
                // PCA axis and tapered-end test: the writing tip is often the narrower end.
                val centerX = sumX.toDouble() / n
                val centerY = sumY.toDouble() / n
                var cxx = 0.0; var cyy = 0.0; var cxy = 0.0
                for (idx in queue) {
                    val x = (idx % sw).toDouble() - centerX
                    val y = (idx / sw).toDouble() - centerY
                    cxx += x * x; cyy += y * y; cxy += x * y
                }
                val angle = 0.5 * kotlin.math.atan2(2.0 * cxy, cxx - cyy)
                val ax = kotlin.math.cos(angle); val ay = kotlin.math.sin(angle)
                val projections = DoubleArray(n)
                val widths = DoubleArray(n)
                var pMin = Double.POSITIVE_INFINITY
                var pMax = Double.NEGATIVE_INFINITY
                var k = 0
                for (idx in queue) {
                    val x = idx % sw - centerX
                    val y = idx / sw - centerY
                    val projection = x * ax + y * ay
                    val width = -x * ay + y * ax
                    projections[k] = projection; widths[k] = width
                    pMin = minOf(pMin, projection); pMax = maxOf(pMax, projection); k++
                }
                val span = (pMax - pMin).coerceAtLeast(1.0)
                val endBand = span * 0.22
                var lowWidth = 0.0; var highWidth = 0.0; var lowCount = 0; var highCount = 0
                var lowX = 0.0; var lowY = 0.0; var highX = 0.0; var highY = 0.0
                for (idx in queue) {
                    val x = idx % sw - centerX
                    val y = idx / sw - centerY
                    val projection = x * ax + y * ay
                    val width = -x * ay + y * ax
                    if (projection < pMin + endBand) {
                        lowWidth += width; lowCount++; lowX += idx % sw; lowY += idx / sw
                    }
                    if (projection > pMax - endBand) {
                        highWidth += width; highCount++; highX += idx % sw; highY += idx / sw
                    }
                }
                val lowMean = if (lowCount > 0) lowWidth / lowCount else 0.0
                val highMean = if (highCount > 0) highWidth / highCount else 0.0
                val lowVar = if (lowCount > 1) queue.indices.filter { projections[it] < pMin + endBand }.map { (widths[it] - lowMean) * (widths[it] - lowMean) }.average() else Double.POSITIVE_INFINITY
                val highVar = if (highCount > 1) queue.indices.filter { projections[it] > pMax - endBand }.map { (widths[it] - highMean) * (widths[it] - highMean) }.average() else Double.POSITIVE_INFINITY
                val tipX: Double
                val tipY: Double
                if (lowVar <= highVar) {
                    tipX = lowX / lowCount.coerceAtLeast(1); tipY = lowY / lowCount.coerceAtLeast(1)
                } else {
                    tipX = highX / highCount.coerceAtLeast(1); tipY = highY / highCount.coerceAtLeast(1)
                }
                val score = n * aspect
                if (score > bestScore) {
                    bestScore = score
                    best = TrackPoint((tipX * step).toFloat(), (tipY * step).toFloat())
                }
            }
        }
        return best
    }

    private inner class TrackingOverlay : View(this@MainActivity) {
        private val paint=Paint(3).apply { color=Color.YELLOW; style=Paint.Style.STROKE; strokeWidth=4f }
        override fun onDraw(c:Canvas) { super.onDraw(c); if(selectedX>=0f) { val x=selectedX*width; val y=selectedY*height; c.drawCircle(x,y,18f,paint); c.drawLine(x-25,y,x+25,y,paint); c.drawLine(x,y-25,x,y+25,paint) } }
        override fun onTouchEvent(e:MotionEvent):Boolean {
            if(e.action==MotionEvent.ACTION_UP && (mode==Mode.MANUAL || mode==Mode.HIDDEN)) {
                selectedX=(e.x/width).coerceIn(0f,1f); selectedY=(e.y/height).coerceIn(0f,1f)
                previousGray=null; flowPoints=emptyList(); trackingLostFrames=0; mode=Mode.MANUAL; invalidate()
                status.text="Точка выбрана. Ищу характерные детали для оптического отслеживания…"
                return true
            }
            return true
        }
    }

    private fun saveCalibration(b:Bitmap) {
        val f=File(filesDir,"handwriting_calibration.png")
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
        samplePreview.setImageBitmap(b); status.text="Образец сохранён: ${b.width} × ${b.height}. Он пока не обучает OCR-модель."
    }
    private fun loadCalibration() { val f=File(filesDir,"handwriting_calibration.png"); if(f.exists()) BitmapFactory.decodeFile(f.absolutePath)?.let { samplePreview.setImageBitmap(it) } }
    private fun saveSheet() {
        val b=sheet.exportBitmap(); val f=File(filesDir,"handwriting_sheet_${System.currentTimeMillis()}.png")
        FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG,100,it) }
        status.text="Лист сохранён: ${f.name}"
    }
    override fun onDestroy() { super.onDestroy(); executor.shutdown(); if(recognizerDelegate.isInitialized()) recognizer.close() }

    private inner class HandwritingSheet : View(this@MainActivity) {
        private val paths=mutableListOf<Path>(); private var active:Path?=null
        private val ink=Paint(3).apply { color=Color.BLACK; style=Paint.Style.STROKE; strokeWidth=5f; strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND }
        override fun onDraw(c:Canvas) { c.drawColor(Color.WHITE); val line=Paint().apply { color=Color.LTGRAY; strokeWidth=1f }; var y=35f; while(y<height) { c.drawLine(8f,y,width-8f,y,line); y+=34f }; paths.forEach { c.drawPath(it,ink) }; active?.let { c.drawPath(it,ink) } }
        override fun onTouchEvent(e:MotionEvent):Boolean { when(e.action) { MotionEvent.ACTION_DOWN -> { active=Path().apply { moveTo(e.x,e.y) }; invalidate(); return true }; MotionEvent.ACTION_MOVE -> { active?.lineTo(e.x,e.y); invalidate() }; MotionEvent.ACTION_UP -> { active?.let { paths.add(it) }; active=null; invalidate() } }; return true }
        fun clearSheet() { paths.clear(); active=null; invalidate() }
        fun exportBitmap():Bitmap { return Bitmap.createBitmap(width.coerceAtLeast(1),height.coerceAtLeast(1),Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) } }
    }
}
