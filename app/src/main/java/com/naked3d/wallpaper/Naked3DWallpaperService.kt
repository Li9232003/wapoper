package com.naked3d.wallpaper

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.opengl.GLSurfaceView
import java.io.File

/**
 * 裸眼3D动态壁纸服务。
 * 读取用户在主界面中选择并保存的自定义图片+深度图，渲染为裸眼3D壁纸。
 */
class Naked3DWallpaperService : GLWallpaperService() {

    private lateinit var sensorController: SensorController
    private lateinit var renderer: WallpaperRenderer
    private lateinit var prefs: SharedPreferences

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("naked3d", Context.MODE_PRIVATE)
        sensorController = SensorController(this)
        renderer = WallpaperRenderer(sensorController)

        // 读取用户保存的强度设置
        val strength = prefs.getFloat("strength", 0.08f)
        renderer.parallaxStrength = strength

        // 加载用户保存的图片（在后台线程加载，避免阻塞主线程）
        loadSavedImage()
    }

    private fun loadSavedImage() {
        val imgPath = prefs.getString("image_path", null)
        val depthPath = prefs.getString("depth_path", null)

        if (imgPath == null || depthPath == null) return

        val imgFile = File(imgPath)
        val depthFile = File(depthPath)
        if (!imgFile.exists() || !depthFile.exists()) return

        Thread {
            try {
                val img = BitmapFactory.decodeFile(imgPath)
                val depth = BitmapFactory.decodeFile(depthPath)
                if (img != null && depth != null) {
                    renderer.setImage(img, depth)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    override fun getRenderer(): GLSurfaceView.Renderer = renderer

    override fun onCreateEngine(): Engine {
        sensorController.start()
        return super.onCreateEngine()
    }

    override fun onDestroy() {
        sensorController.stop()
        super.onDestroy()
    }
}
