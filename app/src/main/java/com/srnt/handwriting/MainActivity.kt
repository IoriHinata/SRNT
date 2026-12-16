package com.srnt.handmotion

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.*
import android.os.Bundle
import android.os.SystemClock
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
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * SRNT Hand Motion Lab.
 * Consent-based, on-device hand-pose and keyboard-geometry demonstrator.
 * It displays current fingertip-to-key proximity only. It never records, reconstructs,
 * stores, or transmits typed text or a sequence of key presses.
 */
class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var overlay: HandOverlay
    private lateinit var status: TextView
    private lateinit var consent: CheckBox
    private lateinit var startButton: Button
    private var analyzer: ImageAnalysis? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var handLandmarker: HandLandmarker? = null
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var lastFrameTimestamp = 0L
    private var running = false
    private var calibrationStep = 0
    private var keyRect: RectF? = null
    private var currentHands: List<List<PointF>> = emptyList()
    private var currentCandidate = "—"
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) status.text = "Камера доступна. Подтверди согласие и нажми «Начать демонстрацию»."
        else status.text = "Без разрешения камеры анализ руки невозможен."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.rgb(12, 19, 27))
        }
        val title = TextView(this).apply {
            text = "SRNT / HAND MOTION LAB"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(90, 230, 202))
            setPadding(0, 8, 0, 12)
        }
        val intro = TextView(this).apply {
            text = "Локальный анализ положения кисти и пальцев. Текст, нажатия и их последовательность не записываются."
            textSize = 14f
            setTextColor(Color.LTGRAY)
            setPadding(4, 4, 4, 10)
        }
        consent = CheckBox(this).apply {
            text = "Я согласен на анализ изображения моей руки в этой демонстрации"
            setTextColor(Color.WHITE)
            buttonTintList = android.content.res.ColorStateList.valueOf(Color.rgb(90, 230, 202))
        }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        overlay = HandOverlay()
        val cameraFrame = FrameLayout(this)
        cameraFrame.addView(preview, FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        status = TextView(this).apply {
            text = "Предоставь доступ к камере, отметь согласие и запусти демонстрацию."
            textSize = 14f
            setTextColor(Color.WHITE)
            setPadding(4, 10, 4, 10)
        }
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        startButton = Button(this).apply {
            text = "Начать демонстрацию"
            isAllCaps = false
            setOnClickListener { if (running) stopCamera() else startWithConsent() }
        }
        val calibrate = Button(this).apply {
            text = "Калибровать клавиатуру"
            isAllCaps = false
            setOnClickListener {
                if (!running) {
                    status.text = "Сначала запусти демонстрацию."
                } else {
                    calibrationStep = 1
                    keyRect = null
                    this@MainActivity.overlay.postInvalidate()
                    status.text = "Коснись верхнего левого угла области клавиатуры на изображении."
                }
            }
        }
        controls.addView(startButton, LinearLayout.LayoutParams(0, 48, 1f))
        controls.addView(calibrate, LinearLayout.LayoutParams(0, 48, 1f))
        val privacy = TextView(this).apply {
            text = "Приватность: кадры обрабатываются на устройстве. Нет истории клавиш, сохранения видео, OCR или отправки данных."
            textSize = 12f
            setTextColor(Color.rgb(160, 180, 190))
            setPadding(4, 8, 4, 4)
        }
        root.addView(title)
        root.addView(intro)
        root.addView(consent)
        root.addView(cameraFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(controls)
        root.addView(status)
        root.addView(privacy)
        setContentView(root)
    }

    private fun startWithConsent() {
        if (!consent.isChecked) {
            status.text = "Для запуска необходимо явно подтвердить согласие."
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.CAMERA)
            return
        }
        try {
            val base = BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build()
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(2)
                .setMinHandDetectionConfidence(0.55f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setErrorListener { error -> runOnUiThread { status.text = "Hand tracking: ${error.message}" } }
                .build()
            handLandmarker = HandLandmarker.createFromOptions(this, options)
            bindCamera()
        } catch (e: Exception) {
            status.text = "Не удалось загрузить модель кисти: ${e.localizedMessage}. Проверь загрузку hand_landmarker.task при сборке."
        }
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val previewUseCase = Preview.Builder().build().also {
                    it.setSurfaceProvider(preview.surfaceProvider)
                }
                val analysisUseCase = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysisUseCase.setAnalyzer(cameraExecutor) { image ->
                    if (!running) {
                        image.close()
                    } else {
                        var bitmap: Bitmap? = null
                        var mpImage: com.google.mediapipe.framework.image.MPImage? = null
                        try {
                            bitmap = imageProxyToBitmap(image)
                            if (bitmap != null) {
                                mpImage = BitmapImageBuilder(bitmap).build()
                                val now = SystemClock.uptimeMillis()
                                val timestamp = if (now > lastFrameTimestamp) now else lastFrameTimestamp + 1L
                                lastFrameTimestamp = timestamp
                                // VIDEO mode processes frames synchronously and sequentially on cameraExecutor.
                                val result = handLandmarker?.detectForVideo(mpImage, timestamp)
                                if (result != null) onHandResult(result)
                            }
                        } catch (e: Exception) {
                            runOnUiThread {
                                status.text = "Ошибка анализа кадра: ${e.localizedMessage ?: e.javaClass.simpleName}"
                            }
                        } finally {
                            try { mpImage?.close() } catch (_: Exception) { }
                            if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                            image.close()
                        }
                    }
                }
                analyzer = analysisUseCase
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, analysisUseCase)
                running = true
                startButton.text = "Остановить"
                status.text = "Анализ включён. Покажи руку камере; для раскладки отметь область клавиатуры."
            } catch (e: Exception) {
                status.text = "Не удалось запустить камеру: ${e.localizedMessage}"
                cameraExecutor.execute {
                    try { handLandmarker?.close() } catch (_: Exception) { }
                    handLandmarker = null
                }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer.duplicate()
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()
        val nv21 = ByteArray(width * height * 3 / 2)
        var output = 0

        for (row in 0 until height) {
            val rowStart = row * yPlane.rowStride
            for (col in 0 until width) {
                val index = rowStart + col * yPlane.pixelStride
                nv21[output++] = if (index < yBuffer.limit()) yBuffer.get(index) else 0
            }
        }
        for (row in 0 until height / 2) {
            for (col in 0 until width / 2) {
                val uIndex = row * uPlane.rowStride + col * uPlane.pixelStride
                val vIndex = row * vPlane.rowStride + col * vPlane.pixelStride
                if (vIndex < vBuffer.limit() && uIndex < uBuffer.limit() && output + 1 < nv21.size) {
                    nv21[output++] = vBuffer.get(vIndex)
                    nv21[output++] = uBuffer.get(uIndex)
                }
            }
        }
        val yuv = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val out = ByteArrayOutputStream()
        if (!yuv.compressToJpeg(Rect(0, 0, width, height), 82, out)) return null
        val raw = BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size()) ?: return null
        val rotation = image.imageInfo.rotationDegrees
        if (rotation == 0) return raw
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
    }

    private fun onHandResult(result: HandLandmarkerResult) {
        val hands = result.landmarks().map { landmarks ->
            landmarks.map { PointF(it.x(), it.y()) }
        }
        val keyRectSnapshot = keyRect
        var candidate = "—"
        if (keyRectSnapshot != null && hands.isNotEmpty()) {
            val indexTip = hands.first().getOrNull(8)
            if (indexTip != null) candidate = estimateKey(indexTip, keyRectSnapshot)
        }
        runOnUiThread {
            currentHands = hands
            currentCandidate = candidate
            this@MainActivity.overlay.postInvalidate()
            status.text = if (hands.isEmpty()) {
                "Рука не обнаружена. Поднеси кисть целиком к камере."
            } else {
                "Обнаружено рук: ${hands.size}. Суставов: ${hands.sumOf { it.size }}. Текущая зона под указательным пальцем: $candidate. История не сохраняется."
            }
        }
    }

    private fun estimateKey(point: PointF, rect: RectF): String {
        val x = (point.x - rect.left) / rect.width()
        val y = (point.y - rect.top) / rect.height()
        if (x !in 0f..1f || y !in 0f..1f) return "вне клавиатуры"
        val rows = listOf("ЙЦУКЕНГШЩЗХЪ", "ФЫВАПРОЛДЖЭ", "ЯЧСМИТЬБЮ")
        val row = (y * 3f).toInt().coerceIn(0, 2)
        val shift = if (row == 1) 0.035f else if (row == 2) 0.085f else 0f
        val col = ((x - shift) / (1f - shift * 2f) * rows[row].length).toInt().coerceIn(0, rows[row].lastIndex)
        return "зона «${rows[row][col]}»"
    }

    private fun stopCamera() {
        running = false
        cameraProvider?.unbindAll()
        // Close the MediaPipe graph on the same executor that processes frames,
        // preventing a close/detect race during stop or activity destruction.
        cameraExecutor.execute {
            try { handLandmarker?.close() } catch (_: Exception) { }
            handLandmarker = null
        }
        currentHands = emptyList()
        currentCandidate = "—"
        overlay.invalidate()
        startButton.text = "Начать демонстрацию"
        status.text = "Демонстрация остановлена. Кадры и история клавиш не сохранялись."
    }

    override fun onDestroy() {
        stopCamera()
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    private inner class HandOverlay : View(this@MainActivity) {
        private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(80, 235, 190); style = Paint.Style.FILL
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 210, 60); style = Paint.Style.STROKE; strokeWidth = 3f
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 30f; typeface = Typeface.DEFAULT_BOLD
        }
        private val connections = listOf(
            0 to 1, 1 to 2, 2 to 3, 3 to 4, 0 to 5, 5 to 6, 6 to 7, 7 to 8,
            5 to 9, 9 to 10, 10 to 11, 11 to 12, 9 to 13, 13 to 14, 14 to 15, 15 to 16,
            13 to 17, 17 to 18, 18 to 19, 19 to 20, 0 to 17
        )

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val hands = currentHands
            for (hand in hands) {
                for ((a, b) in connections) {
                    if (a < hand.size && b < hand.size) {
                        canvas.drawLine(hand[a].x * width, hand[a].y * height,
                            hand[b].x * width, hand[b].y * height, linePaint)
                    }
                }
                hand.forEachIndexed { index, p ->
                    canvas.drawCircle(p.x * width, p.y * height, if (index == 8) 11f else 6f, jointPaint)
                }
            }
            keyRect?.let { r ->
                val scaled = RectF(r.left * width, r.top * height, r.right * width, r.bottom * height)
                canvas.drawRect(scaled, linePaint)
                canvas.drawText("Калибровка раскладки", scaled.left, (scaled.top - 12f).coerceAtLeast(28f), textPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP && calibrationStep > 0) {
                val nx = (event.x / width).coerceIn(0f, 1f)
                val ny = (event.y / height).coerceIn(0f, 1f)
                if (calibrationStep == 1) {
                    calibrationFirst = PointF(nx, ny)
                    calibrationStep = 2
                    status.text = "Теперь коснись нижнего правого угла области клавиатуры."
                } else {
                    val first = calibrationFirst ?: PointF(0f, 0f)
                    keyRect = RectF(min(first.x, nx), min(first.y, ny), maxOf(first.x, nx), maxOf(first.y, ny))
                    calibrationStep = 0
                    status.text = "Раскладка откалибрована. Отображается только текущая зона под указательным пальцем; нажатия и текст не сохраняются."
                }
                invalidate()
                return true
            }
            return true
        }
    }

    private var calibrationFirst: PointF? = null
}
