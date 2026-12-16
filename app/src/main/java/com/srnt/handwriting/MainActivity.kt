package com.srnt.handwriting

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class MainActivity : ComponentActivity() {
    private enum class Mode { HIDDEN, VISIBLE }
    private var mode = Mode.HIDDEN
    private lateinit var previewView: PreviewView
    private lateinit var drawingView: DrawingView
    private lateinit var status: TextView
    private lateinit var recognized: TextView
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private val recognizerDelegate = lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val recognizer by recognizerDelegate
    private val processingText = AtomicBoolean(false)

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.text = "Разреши доступ к камере в настройках Android"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else permission.launch(Manifest.permission.CAMERA)
    }

    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 24, 18, 16)
            setBackgroundColor(Color.rgb(10, 17, 25))
        }
        val heading = TextView(this).apply {
            text = "SRNT  /  HANDWRITING LAB"
            setTextColor(Color.rgb(91, 231, 205))
            textSize = 18f
            gravity = Gravity.CENTER_VERTICAL
        }
        status = TextView(this).apply {
            text = "Ожидание камеры…"
            setTextColor(Color.LTGRAY)
            textSize = 13f
            setPadding(0, 8, 0, 12)
        }
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val hidden = makeButton("HIDDEN · траектория")
        val visible = makeButton("VISIBLE · текст")
        hidden.setOnClickListener { setMode(Mode.HIDDEN) }
        visible.setOnClickListener { setMode(Mode.VISIBLE) }
        modes.addView(hidden, LinearLayout.LayoutParams(0, 48, 1f).apply { rightMargin = 6 })
        modes.addView(visible, LinearLayout.LayoutParams(0, 48, 1f).apply { leftMargin = 6 })

        val cameraFrame = android.widget.FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        drawingView = DrawingView(this)
        cameraFrame.addView(previewView, android.widget.FrameLayout.LayoutParams(-1, -1))
        cameraFrame.addView(drawingView, android.widget.FrameLayout.LayoutParams(-1, -1))

        recognized = TextView(this).apply {
            text = "Результат распознавания появится здесь."
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(12, 14, 12, 14)
            setBackgroundColor(Color.rgb(22, 34, 45))
        }
        val clear = makeButton("Очистить траекторию")
        clear.setOnClickListener { drawingView.clear() }

        page.addView(heading)
        page.addView(status)
        page.addView(modes)
        page.addView(cameraFrame, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = 12 })
        page.addView(recognized, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10 })
        page.addView(clear, LinearLayout.LayoutParams(-1, 46).apply { topMargin = 8 })
        setContentView(page)
        setMode(Mode.HIDDEN)
    }

    private fun makeButton(label: String) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.rgb(25, 75, 78))
    }

    private fun setMode(next: Mode) {
        mode = next
        drawingView.visibility = if (next == Mode.HIDDEN) View.VISIBLE else View.GONE
        status.text = if (next == Mode.HIDDEN)
            "HIDDEN: поиск контрастной точки. Используй яркий маркер для теста."
        else "VISIBLE: распознавание текста на листе через камеру."
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(cameraExecutor) { image ->
                if (mode == Mode.HIDDEN) trackDarkPoint(image) else recognizeText(image)
            }
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                runOnUiThread { status.text = "Не удалось запустить камеру: ${e.localizedMessage}" }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun trackDarkPoint(proxy: ImageProxy) {
        try {
            val plane = proxy.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val width = proxy.width
            val height = proxy.height
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val left = width / 5
            val right = width * 4 / 5
            val top = height / 5
            val bottom = height * 4 / 5
            var bestX = -1
            var bestY = -1
            var bestValue = 256
            var y = top
            while (y < bottom) {
                var x = left
                while (x < right) {
                    val index = y * rowStride + x * pixelStride
                    if (index < buffer.limit()) {
                        val value = buffer.get(index).toInt() and 0xff
                        if (value < bestValue) {
                            bestValue = value
                            bestX = x
                            bestY = y
                        }
                    }
                    x += 3
                }
                y += 3
            }
            if (bestX >= 0 && bestValue < 95) {
                val nx = bestX.toFloat() / width
                val ny = bestY.toFloat() / height
                runOnUiThread { drawingView.addPoint(nx, ny) }
            }
        } catch (_: Exception) {
        } finally {
            proxy.close()
        }
    }

    private fun recognizeText(proxy: ImageProxy) {
        val media = proxy.image
        if (media == null || !processingText.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        recognizer.process(input)
            .addOnSuccessListener { result ->
                val text = result.text.ifBlank { "Текст пока не обнаружен. Наведи камеру на написанное." }
                runOnUiThread { recognized.text = text }
            }
            .addOnFailureListener { error ->
                runOnUiThread { recognized.text = "Ошибка OCR: ${error.localizedMessage}" }
            }
            .addOnCompleteListener {
                processingText.set(false)
                proxy.close()
            }
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        if (recognizerDelegate.isInitialized()) recognizer.close()
    }

    private class DrawingView(context: android.content.Context) : View(context) {
        private val points = ArrayList<Pair<Float, Float>>()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(77, 245, 207)
            style = Paint.Style.STROKE
            strokeWidth = 5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 190, 70) }
        @Synchronized fun addPoint(x: Float, y: Float) {
            if (points.isEmpty() || distance(points.last(), x, y) > 0.0025f) {
                points.add(x to y)
                if (points.size > 2500) points.removeAt(0)
                postInvalidate()
            }
        }
        @Synchronized fun clear() { points.clear(); invalidate() }
        private fun distance(p: Pair<Float, Float>, x: Float, y: Float) =
            sqrt((p.first - x) * (p.first - x) + (p.second - y) * (p.second - y))
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val snapshot = synchronized(this) { points.toList() }
            if (snapshot.size < 2) return
            val path = Path()
            path.moveTo(snapshot[0].first * width, snapshot[0].second * height)
            for (i in 1 until snapshot.size) path.lineTo(snapshot[i].first * width, snapshot[i].second * height)
            canvas.drawPath(path, paint)
            val last = snapshot.last()
            canvas.drawCircle(last.first * width, last.second * height, 9f, dot)
        }
    }
}
