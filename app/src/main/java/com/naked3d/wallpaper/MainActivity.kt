package com.naked3d.wallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.FileOutputStream

/**
 * 主界面：选择图片 → 生成深度图 → 预览3D效果 → 设置为壁纸。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var glSurfaceView: GLSurfaceView
    private lateinit var renderer: WallpaperRenderer
    private lateinit var sensorController: SensorController
    private lateinit var prefs: SharedPreferences

    private lateinit var statusText: TextView
    private lateinit var strengthBar: SeekBar
    private lateinit var modeGroup: RadioGroup
    private lateinit var setWallpaperBtn: Button
    private lateinit var chooseBtn: Button

    private var currentImage: Bitmap? = null
    private var currentDepth: Bitmap? = null
    private var currentMode = DepthMapGenerator.Mode.AUTO
    private var currentStrength = 0.7f

    private val PICK_IMAGE = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("naked3d", Context.MODE_PRIVATE)

        sensorController = SensorController(this)
        renderer = WallpaperRenderer(sensorController)

        buildUI()

        // 如果之前设置过图片，加载出来预览
        loadSavedImage()
    }

    private fun buildUI() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0A0A1A.toInt())
            setPadding(32, 32, 32, 32)
        }

        // 标题
        val title = TextView(this).apply {
            text = "裸眼3D壁纸"
            textSize = 24f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 16)
        }
        root.addView(title)

        // GL预览区域
        glSurfaceView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(glSurfaceView)

        // 状态文字
        statusText = TextView(this).apply {
            text = "请选择一张图片"
            textSize = 14f
            setTextColor(0xFFB0B0D0.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 8)
        }
        root.addView(statusText)

        // 选择图片按钮
        chooseBtn = Button(this).apply {
            text = "选择图片"
            textSize = 16f
            setOnClickListener { pickImage() }
        }
        root.addView(chooseBtn)

        // 深度模式选择
        val modeLabel = TextView(this).apply {
            text = "深度模式："
            textSize = 14f
            setTextColor(0xFFCCCCEE.toInt())
            setPadding(0, 16, 0, 4)
        }
        root.addView(modeLabel)

        modeGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val modes = arrayOf("自动", "人像", "风景", "平面")
        val modeValues = arrayOf(
            DepthMapGenerator.Mode.AUTO,
            DepthMapGenerator.Mode.PORTRAIT,
            DepthMapGenerator.Mode.LANDSCAPE,
            DepthMapGenerator.Mode.FLAT
        )
        modes.forEachIndexed { index, name ->
            val rb = RadioButton(this).apply {
                text = name
                setTextColor(0xFFEEEEFF.toInt())
                textSize = 13f
                if (index == 0) isChecked = true
                setOnClickListener {
                    currentMode = modeValues[index]
                    regenerateDepth()
                }
            }
            modeGroup.addView(rb)
        }
        root.addView(modeGroup)

        // 视差强度
        val strengthLabel = TextView(this).apply {
            text = "3D强度："
            textSize = 14f
            setTextColor(0xFFCCCCEE.toInt())
            setPadding(0, 12, 0, 4)
        }
        root.addView(strengthLabel)

        strengthBar = SeekBar(this).apply {
            max = 100
            progress = 70
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentStrength = progress / 100f
                    renderer.parallaxStrength = 0.03f + currentStrength * 0.12f
                    regenerateDepth()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        root.addView(strengthBar)

        // 设置壁纸按钮
        setWallpaperBtn = Button(this).apply {
            text = "设置为壁纸"
            textSize = 18f
            isEnabled = false
            setOnClickListener { saveAndSetWallpaper() }
        }
        root.addView(setWallpaperBtn)

        setContentView(root)
    }

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_PICK).apply {
            type = "image/*"
        }
        startActivityForResult(intent, PICK_IMAGE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_IMAGE && resultCode == RESULT_OK && data != null) {
            val uri = data.data ?: return
            loadImageFromUri(uri)
        }
    }

    private fun loadImageFromUri(uri: Uri) {
        statusText.text = "正在处理图片..."
        Thread {
            try {
                // 读取图片并限制最大尺寸，避免内存溢出
                val inputStream = contentResolver.openInputStream(uri)
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(inputStream, null, options)
                inputStream?.close()

                var sampleSize = 1
                val maxDim = 2048
                while (options.outWidth / sampleSize > maxDim || options.outHeight / sampleSize > maxDim) {
                    sampleSize *= 2
                }

                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val stream = contentResolver.openInputStream(uri)
                val bitmap = BitmapFactory.decodeStream(stream, null, decodeOptions)
                stream?.close()

                if (bitmap == null) {
                    runOnUiThread { statusText.text = "图片加载失败" }
                    return@Thread
                }

                currentImage = bitmap
                regenerateDepthInternal()

                runOnUiThread {
                    statusText.text = "晃动手机预览3D效果，调节参数后设置壁纸"
                    setWallpaperBtn.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread { statusText.text = "处理出错: ${e.message}" }
                e.printStackTrace()
            }
        }.start()
    }

    private fun regenerateDepth() {
        if (currentImage == null) return
        Thread {
            regenerateDepthInternal()
        }.start()
    }

    private fun regenerateDepthInternal() {
        val img = currentImage ?: return
        val depth = DepthMapGenerator.generate(img, currentMode, currentStrength)
        currentDepth = depth
        renderer.setImage(img, depth)
    }

    private fun saveAndSetWallpaper() {
        val img = currentImage ?: return
        val depth = currentDepth ?: return

        statusText.text = "正在保存..."

        Thread {
            try {
                // 保存到应用内部存储
                val imgFile = File(filesDir, "wallpaper_image.png")
                val depthFile = File(filesDir, "wallpaper_depth.png")

                FileOutputStream(imgFile).use {
                    img.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                FileOutputStream(depthFile).use {
                    depth.compress(Bitmap.CompressFormat.PNG, 100, it)
                }

                prefs.edit()
                    .putString("image_path", imgFile.absolutePath)
                    .putString("depth_path", depthFile.absolutePath)
                    .putFloat("strength", renderer.parallaxStrength)
                    .apply()

                runOnUiThread {
                    statusText.text = "已保存，请在系统壁纸选择器中设置"
                    launchWallpaperPicker()
                }
            } catch (e: Exception) {
                runOnUiThread { statusText.text = "保存失败: ${e.message}" }
            }
        }.start()
    }

    private fun launchWallpaperPicker() {
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this, Naked3DWallpaperService::class.java)
            )
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            val fallback = Intent(Intent.ACTION_SET_WALLPAPER)
            startActivity(Intent.createChooser(fallback, "选择壁纸"))
        }
    }

    private fun loadSavedImage() {
        val imgPath = prefs.getString("image_path", null)
        val depthPath = prefs.getString("depth_path", null)
        val strength = prefs.getFloat("strength", 0.08f)

        if (imgPath != null && depthPath != null) {
            val imgFile = File(imgPath)
            val depthFile = File(depthPath)
            if (imgFile.exists() && depthFile.exists()) {
                Thread {
                    val img = BitmapFactory.decodeFile(imgPath)
                    val depth = BitmapFactory.decodeFile(depthPath)
                    if (img != null && depth != null) {
                        currentImage = img
                        currentDepth = depth
                        renderer.parallaxStrength = strength
                        renderer.setImage(img, depth)
                        runOnUiThread {
                            statusText.text = "已加载上次的图片，可重新选择或直接设置壁纸"
                            setWallpaperBtn.isEnabled = true
                        }
                    }
                }.start()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        glSurfaceView.onResume()
        sensorController.start()
    }

    override fun onPause() {
        super.onPause()
        glSurfaceView.onPause()
        sensorController.stop()
    }
}
