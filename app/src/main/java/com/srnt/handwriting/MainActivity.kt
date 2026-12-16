package com.srnt.handwriting

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
    private lateinit var sheet: HandwritingSheet
    private lateinit var status: TextView
    private lateinit var samplePreview: ImageView

    private val pangram = "Съешь же ещё этих мягких французских булок, да выпей чаю."

    private val galleryPicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bitmap = BitmapFactory.decodeStream(stream)
                    if (bitmap != null) saveCalibration(bitmap)
                }
            } catch (e: Exception) {
                status.text = "Не удалось открыть изображение: ${e.localizedMessage}"
            }
        }
    }

    private val cameraCapture = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap: Bitmap? ->
        if (bitmap != null) saveCalibration(bitmap)
        else status.text = "Фотография не получена."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        loadCalibration()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 18, 16, 14)
            setBackgroundColor(Color.rgb(13, 20, 28))
        }
        val title = TextView(this).apply {
            text = "SRNT  /  МОЙ ПОЧЕРК"
            textSize = 20f
            setTextColor(Color.rgb(90, 230, 202))
            gravity = Gravity.CENTER_VERTICAL
        }
        val subtitle = TextView(this).apply {
            text = "Пишите от руки на листе. Образец почерка можно загрузить ниже."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, 5, 0, 10)
        }

        sheet = HandwritingSheet(this)
        val sheetFrame = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            addView(sheet, android.widget.FrameLayout.LayoutParams(-1, -1))
        }

        val sheetButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val clearButton = button("Очистить лист")
        val saveButton = button("Сохранить лист")
        clearButton.setOnClickListener { sheet.clearSheet(); status.text = "Лист очищен." }
        saveButton.setOnClickListener { saveSheet() }
        sheetButtons.addView(clearButton, LinearLayout.LayoutParams(0, 46, 1f).apply { rightMargin = 5 })
        sheetButtons.addView(saveButton, LinearLayout.LayoutParams(0, 46, 1f).apply { leftMargin = 5 })

        val calibrationTitle = TextView(this).apply {
            text = "ОБУЧЕНИЕ ПОЧЕРКУ"
            textSize = 15f
            setTextColor(Color.rgb(90, 230, 202))
            setPadding(0, 12, 0, 4)
        }
        val phrase = TextView(this).apply {
            text = "Перепишите фразу полностью, сохраняя обычный почерк:\n\n$ pangram"
                .replace("$ ", "")
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        val sampleButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val cameraButton = button("Сфотографировать")
        val uploadButton = button("Загрузить фото")
        cameraButton.setOnClickListener { cameraCapture.launch(null) }
        uploadButton.setOnClickListener { galleryPicker.launch("image/*") }
        sampleButtons.addView(cameraButton, LinearLayout.LayoutParams(0, 46, 1f).apply { rightMargin = 5 })
        sampleButtons.addView(uploadButton, LinearLayout.LayoutParams(0, 46, 1f).apply { leftMargin = 5 })

        samplePreview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.rgb(30, 40, 50))
        }
        status = TextView(this).apply {
            text = "Профиль почерка ещё не создан."
            textSize = 13f
            setTextColor(Color.LTGRAY)
            setPadding(0, 8, 0, 4)
        }
        val explanation = TextView(this).apply {
            text = "Важно: фотография сохраняется как персональный образец. Одна фраза помогает собрать эталон, но сама по себе ещё не обучает надёжную модель распознавания связного русского почерка."
            textSize = 12f
            setTextColor(Color.rgb(190, 199, 208))
            setPadding(0, 4, 0, 8)
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(sheetFrame, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(sheetButtons)
        root.addView(calibrationTitle)
        root.addView(phrase)
        root.addView(sampleButtons)
        root.addView(samplePreview, LinearLayout.LayoutParams(-1, 110).apply { topMargin = 8 })
        root.addView(status)
        root.addView(explanation)

        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
    }

    private fun button(label: String) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 12f
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.rgb(27, 76, 78))
    }

    private fun saveCalibration(bitmap: Bitmap) {
        try {
            val file = File(filesDir, "handwriting_calibration.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            samplePreview.setImageBitmap(bitmap)
            status.text = "Образец сохранён (${bitmap.width} × ${bitmap.height})."
        } catch (e: Exception) {
            status.text = "Не удалось сохранить образец: ${e.localizedMessage}"
        }
    }

    private fun loadCalibration() {
        val file = File(filesDir, "handwriting_calibration.png")
        if (file.exists()) {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            if (bitmap != null) {
                samplePreview.setImageBitmap(bitmap)
                status.text = "Загружен сохранённый образец (${bitmap.width} × ${bitmap.height})."
            }
        }
    }

    private fun saveSheet() {
        try {
            val bitmap = sheet.exportBitmap()
            val file = File(filesDir, "handwriting_sheet_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            status.text = "Лист сохранён в памяти приложения: ${file.name}"
        } catch (e: Exception) {
            status.text = "Не удалось сохранить лист: ${e.localizedMessage}"
        }
    }

    private class HandwritingSheet(context: android.content.Context) : View(context) {
        private val paths = mutableListOf<Path>()
        private var activePath: Path? = null
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(20, 28, 38)
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val ruling = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(226, 234, 240)
            strokeWidth = 1f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paper)
            var y = 44f
            while (y < height) {
                canvas.drawLine(18f, y, width - 18f, y, ruling)
                y += 38f
            }
            synchronized(paths) {
                paths.forEach { canvas.drawPath(it, ink) }
                activePath?.let { canvas.drawPath(it, ink) }
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x.coerceIn(0f, width.toFloat())
            val y = event.y.coerceIn(0f, height.toFloat())
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activePath = Path().apply { moveTo(x, y) }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    activePath?.lineTo(x, y)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    synchronized(paths) { activePath?.let { paths.add(it) } }
                    activePath = null
                    invalidate()
                    return true
                }
            }
            return true
        }

        fun clearSheet() {
            synchronized(paths) { paths.clear(); activePath = null }
            invalidate()
        }

        fun exportBitmap(): Bitmap {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = Canvas(bitmap)
                draw(canvas)
            }
        }
    }
}
