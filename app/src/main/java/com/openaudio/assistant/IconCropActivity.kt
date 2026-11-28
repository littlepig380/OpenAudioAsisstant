package com.openaudio.assistant

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 自定义图标裁剪页：
 *  - 相册选图（PhotoPicker/GET_CONTENT；EXIF 旋转由 ImageDecoder 自动处理）
 *  - CropView：拖动平移 + 双指缩放，圆形蒙版（自适应图标 66% 安全区）
 *  - 底部实时预览最终图标的圆形 / 圆角 / 小尺寸三态
 *  - 保存：app 私有目录 + 导出到 Download/OpenAudioAssistant/custom_icon.png
 *    （Android 不允许应用运行时替换桌面图标为任意图——导出图下次编译烘焙进 APK 即生效）
 */
class IconCropActivity : AppCompatActivity() {

    private lateinit var cropView: CropView
    private lateinit var ivPrevCircle: ImageView
    private lateinit var ivPrevRound: ImageView
    private lateinit var ivPrevSmall: ImageView

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { loadBitmap(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_icon_crop)
        ThemeEngine.apply(this)

        findViewById<TextView>(R.id.btnBack).setOnClickListener { finish() }

        cropView = findViewById(R.id.cropView)
        ivPrevCircle = findViewById(R.id.ivPrevCircle)
        ivPrevRound = findViewById(R.id.ivPrevRound)
        ivPrevSmall = findViewById(R.id.ivPrevSmall)
        cropView.onCropChanged = { refreshPreviews() }

        findViewById<View>(R.id.btnPick).setOnClickListener { pickImage.launch("image/*") }
        findViewById<View>(R.id.btnSaveIcon).setOnClickListener { save() }
    }

    /** 解码所选图片（限制最大边 2048，EXIF 旋转自动处理） */
    private fun loadBitmap(uri: Uri) {
        try {
            val bmp = if (Build.VERSION.SDK_INT >= 28) {
                val src = android.graphics.ImageDecoder.createSource(contentResolver, uri)
                android.graphics.ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    val sample = max(1, max(info.size.width, info.size.height) / 2048)
                    decoder.setTargetSampleSize(sample)
                    decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
            if (bmp == null || bmp.width == 0) {
                Toast.makeText(this, "无法读取该图片", Toast.LENGTH_SHORT).show()
                return
            }
            cropView.setBitmap(bmp)
        } catch (e: Exception) {
            Toast.makeText(this, "读取失败：${e.message?.take(80)}", Toast.LENGTH_SHORT).show()
        }
    }

    /** 实时刷新三种最终图标预览 */
    private fun refreshPreviews() {
        val square = cropView.cropBitmap(288) ?: return
        val circle = RoundedBitmapDrawableFactory.create(resources, square).apply {
            cornerRadius = square.width / 2f
        }
        ivPrevCircle.setImageDrawable(circle)
        ivPrevRound.setImageDrawable(
            RoundedBitmapDrawableFactory.create(resources, square).apply {
                cornerRadius = square.width * 0.22f
            }
        )
        ivPrevSmall.setImageDrawable(
            RoundedBitmapDrawableFactory.create(resources, square).apply {
                cornerRadius = square.width * 0.26f
            }
        )
    }

    /** 保存 432×432 前景图：app 私有 + 导出 Download 副本 */
    private fun save() {
        if (cropView.bitmap == null) {
            Toast.makeText(this, "请先选择图片", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在保存…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val out = cropView.cropBitmap(432)!!
                val png = ByteArrayOutputStream().use { baos ->
                    out.compress(Bitmap.CompressFormat.PNG, 100, baos)
                    baos.toByteArray()
                }

                // 1) app 私有目录（通用设置预览用）
                File(filesDir, GeneralSettingsActivity.CUSTOM_ICON_FILE).writeBytes(png)

                // 2) 导出 Download/OpenAudioAssistant/custom_icon.png（烘焙管线素材）
                val exportPath = exportToDownloads(png)

                runOnUiThread {
                    Toast.makeText(
                        this,
                        "已保存并导出：$exportPath\n桌面图标需下次编译烘焙进 APK 生效",
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "保存失败：${e.message?.take(80)}", Toast.LENGTH_SHORT).show()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** API 29+ 走 MediaStore Downloads（覆盖旧 custom_icon.png），28 直接写公共下载目录 */
    private fun exportToDownloads(png: ByteArray): String {
        val dirName = "OpenAudioAssistant"
        val fileName = "custom_icon.png"
        return if (Build.VERSION.SDK_INT >= 29) {
            // 删除旧的同名导出，避免 MediaStore 自动追加 (1)
            contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                arrayOf("${Environment.DIRECTORY_DOWNLOADS}/$dirName/", fileName), null
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    contentResolver.delete(
                        Uri.parse("${MediaStore.Downloads.EXTERNAL_CONTENT_URI}/$id"), null, null
                    )
                }
            }
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$dirName")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw IllegalStateException("无法写入系统下载目录")
            contentResolver.openOutputStream(uri)?.use { it.write(png) }
                ?: throw IllegalStateException("打开输出流失败")
            cv.clear()
            cv.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, cv, null, null)
            "Download/$dirName/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                dirName
            )
            dir.mkdirs()
            File(dir, fileName).writeBytes(png)
            dir.absolutePath
        }
    }

    override fun onResume() {
        super.onResume()
        // 屏幕方向/主题即时刷新（从通用设置改方向返回本页时生效）
        ThemeEngine.apply(this)
    }
}

/**
 * 图标裁剪控件：
 *  - 圆形蒙版直径 = 视图短边 × 66.7%（自适应图标安全区），蒙版内即最终图标内容
 *  - 单指拖动平移、双指捏合缩放；位图始终完整覆盖蒙版（自动钳位）
 *  - [cropBitmap] 导出当前蒙版区域的方形位图
 */
class CropView(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var bitmap: Bitmap? = null
        private set

    /** 裁剪状态变化回调（节流 ~80ms） */
    var onCropChanged: (() -> Unit)? = null

    private var baseScale = 1f     // 恰好覆盖蒙版的最小缩放
    private var scale = 1f
    private var tx = 0f
    private var ty = 0f

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint().apply { color = 0xB30D0E12.toInt() }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF5B8CFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8E94A0.toInt()
        textSize = 13f
        textAlign = Paint.Align.CENTER
    }
    private val maskPath = Path()
    private val tmpRect = RectF()

    private var lastX = 0f
    private var lastY = 0f
    private var pinchStartDist = 0f
    private var pinchStartScale = 1f
    private var lastNotify = 0L

    // ---------- 几何 ----------

    /** 圆形蒙版直径（自适应图标安全区 66.7%） */
    private fun maskD(): Float = min(width, height) * 0.667f

    // ---------- 位图 ----------

    fun setBitmap(b: Bitmap) {
        bitmap = b
        if (width > 0 && height > 0) resetTransform()
        invalidate()
        notifyChanged(true)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (bitmap != null) resetTransform()
    }

    private fun resetTransform() {
        val b = bitmap ?: return
        baseScale = maskD() / min(b.width, b.height).toFloat()
        scale = baseScale
        tx = width / 2f
        ty = height / 2f
        clampPan()
    }

    /** 保证蒙版区域始终被位图覆盖 */
    private fun clampPan() {
        val b = bitmap ?: return
        val half = maskD() / 2f
        val cx = width / 2f
        val cy = height / 2f
        val hw = b.width * scale / 2f
        val hh = b.height * scale / 2f
        val leftLim = cx - half + hw
        val rightLim = cx + half - hw
        tx = if (leftLim > rightLim) cx else tx.coerceIn(leftLim, rightLim)
        val topLim = cy - half + hh
        val botLim = cy + half - hh
        ty = if (topLim > botLim) cy else ty.coerceIn(topLim, botLim)
    }

    fun zoomBy(factor: Float) {
        scale = (scale * factor).coerceIn(baseScale, baseScale * 8f)
        clampPan()
        invalidate()
        notifyChanged(true)
    }

    // ---------- 触摸 ----------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    pinchStartDist = pointerDist(event)
                    pinchStartScale = scale
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && pinchStartDist > 0) {
                    scale = (pinchStartScale * pointerDist(event) / pinchStartDist)
                        .coerceIn(baseScale, baseScale * 8f)
                } else {
                    tx += event.x - lastX
                    ty += event.y - lastY
                }
                lastX = event.x
                lastY = event.y
                clampPan()
                invalidate()
                notifyChanged(false)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // 一指抬起后回到平移模式，重置基准
                pinchStartDist = 0f
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pinchStartDist = 0f
                notifyChanged(true)
            }
        }
        return true
    }

    private fun pointerDist(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return hypot(dx, dy)
    }

    private fun notifyChanged(force: Boolean) {
        val now = System.currentTimeMillis()
        if (force || now - lastNotify > 80) {
            lastNotify = now
            onCropChanged?.invoke()
        }
    }

    // ---------- 绘制 ----------

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        canvas.drawColor(0xFF16171D.toInt())

        val b = bitmap
        if (b == null) {
            canvas.drawText(
                "点下方「选择图片」开始", width / 2f, height / 2f, textPaint
            )
            return
        }

        // 位图（以 (tx,ty) 为中心缩放绘制）
        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        canvas.drawBitmap(b, -b.width / 2f, -b.height / 2f, bmpPaint)
        canvas.restore()

        // 蒙版外的暗纱 + 边环
        val d = maskD()
        val cx = width / 2f
        val cy = height / 2f
        tmpRect.set(cx - d / 2, cy - d / 2, cx + d / 2, cy + d / 2)
        maskPath.reset()
        maskPath.addCircle(cx, cy, d / 2, Path.Direction.CW)
        canvas.save()
        canvas.clipOutPath(maskPath)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        canvas.restore()
        canvas.drawPath(maskPath, ringPaint)

        // 圆角方形蒙版参考线（部分启动器使用圆角矩形蒙版）
        val corner = d * 0.22f
        canvas.drawRoundRect(tmpRect, corner, corner, hintPaint)
    }

    // ---------- 导出 ----------

    /** 导出当前蒙版区域的方形位图（size×size）；无图返回 null */
    fun cropBitmap(size: Int): Bitmap? {
        val b = bitmap ?: return null
        val half = maskD() / 2f
        val cx = width / 2f
        val cy = height / 2f
        // 蒙版方形 → 位图坐标
        val l = ((cx - half) - tx) / scale + b.width / 2f
        val t = ((cy - half) - ty) / scale + b.height / 2f
        val side = (half * 2) / scale
        val src = Rect(
            max(0, l.toInt()),
            max(0, t.toInt()),
            min(b.width, (l + side).toInt()),
            min(b.height, (t + side).toInt())
        )
        if (src.width() <= 0 || src.height() <= 0) return null
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(b, src, Rect(0, 0, size, size), bmpPaint)
        return out
    }

    
}
