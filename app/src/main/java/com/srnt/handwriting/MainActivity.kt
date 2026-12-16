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
    private var template: IntArray? = null
    private var templateW = 15
    private var templateH = 15
    private var frameW = 0
    private var frameH = 0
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
        val select = Button(this).apply { text = "Выбрать точку"; isAllCaps = false; setOnClickListener { mode = Mode.MANUAL; status.text = "Коснись кончика ручки на изображении. Точка будет отслеживаться по шаблону." } }
        val reset = Button(this).apply { text = "Сбросить точку"; isAllCaps = false; setOnClickListener { template = null; selectedX = -1f; this@MainActivity.overlay.invalidate(); status.text = "Точка сброшена." } }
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
            Mode.HIDDEN -> status.text = "HIDDEN: автоматический поиск контрастного кончика объекта."
            Mode.MANUAL -> status.text = "РУЧНОЙ: коснись нужной точки ручки. Цвет не используется как критерий."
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
        val buffer = plane.buffer
        val w = image.width; val h = image.height
        val data = ByteArray(buffer.remaining()); buffer.get(data)
        frameW = w; frameH = h
        val sx = selectedX
        if (mode == Mode.MANUAL && sx >= 0f) {
            val cx = (sx*w).toInt().coerceIn(8,w-9)
            val cy = (selectedY*h).toInt().coerceIn(8,h-9)
            val t = template
            if (t == null) {
                template = crop(data,w,plane.rowStride,plane.pixelStride,cx,cy)
                runOnUiThread { status.text = "Шаблон точки сохранён. Идёт поиск похожего участка." }
            } else {
                val found = findTemplate(data,w,h,plane.rowStride,plane.pixelStride,t,cx,cy)
                if (found != null) {
                    selectedX = found.first.toFloat()/w; selectedY=found.second.toFloat()/h
                    runOnUiThread { this@MainActivity.overlay.invalidate() }
                } else runOnUiThread { status.text = "Точка потеряна — выбери её снова." }
            }
        } else if (mode == Mode.HIDDEN && template == null) {
            // Conservative contrast-based candidate; user can switch to manual for reliable initialization.
            var best = 255; var bx = -1; var by = -1
            for (y in h/5 until h*4/5 step 5) for (x in w/5 until w*4/5 step 5) {
                val i=y*plane.rowStride+x*plane.pixelStride
                if (i in data.indices) { val v=data[i].toInt() and 255; if (v<best) { best=v; bx=x; by=y } }
            }
            if (bx>=0 && best<100) {
                selectedX=bx.toFloat()/w; selectedY=by.toFloat()/h
                runOnUiThread { this@MainActivity.overlay.invalidate() }
            }
        }
    }

    private fun crop(a: ByteArray,w:Int,row:Int,pixel:Int,cx:Int,cy:Int):IntArray {
        val out=IntArray(225); var k=0
        for (dy in -7..7) for (dx in -7..7) { val i=(cy+dy)*row+(cx+dx)*pixel; out[k++]=if(i in a.indices) a[i].toInt() and 255 else 128 }
        return out
    }

    private fun findTemplate(a:ByteArray,w:Int,h:Int,row:Int,pixel:Int,t:IntArray,cx:Int,cy:Int):Pair<Int,Int>? {
        var best=Long.MAX_VALUE; var bx=-1; var by=-1
        for (y in (cy-35).coerceAtLeast(8)..(cy+35).coerceAtMost(h-9) step 3)
            for (x in (cx-35).coerceAtLeast(8)..(cx+35).coerceAtMost(w-9) step 3) {
                var score=0L; var k=0
                for (dy in -7..7 step 2) for (dx in -7..7 step 2) {
                    val i=(y+dy)*row+(x+dx)*pixel
                    score += abs((a[i].toInt() and 255)-t[(dy+7)/2*8+(dx+7)/2]).toLong(); k++
                }
                if(score<best) { best=score; bx=x; by=y }
            }
        return if(bx>=0 && best<kotlin.math.max(1,t.sumOf { it.toLong() }/5)) bx to by else null
    }

    private inner class TrackingOverlay : View(this@MainActivity) {
        private val paint=Paint(3).apply { color=Color.YELLOW; style=Paint.Style.STROKE; strokeWidth=4f }
        override fun onDraw(c:Canvas) { super.onDraw(c); if(selectedX>=0f) { val x=selectedX*width; val y=selectedY*height; c.drawCircle(x,y,18f,paint); c.drawLine(x-25,y,x+25,y,paint); c.drawLine(x,y-25,x,y+25,paint) } }
        override fun onTouchEvent(e:MotionEvent):Boolean {
            if(e.action==MotionEvent.ACTION_UP && (mode==Mode.MANUAL || mode==Mode.HIDDEN)) {
                selectedX=(e.x/width).coerceIn(0f,1f); selectedY=(e.y/height).coerceIn(0f,1f)
                template=null; mode=Mode.MANUAL; invalidate()
                status.text="Точка выбрана. Захватываю визуальный шаблон…"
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
