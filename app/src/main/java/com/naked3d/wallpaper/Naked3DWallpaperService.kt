package com.naked3d.wallpaper

import android.opengl.GLSurfaceView
import android.service.wallpaper.WallpaperService

/**
 * 裸眼3D动态壁纸服务。
 * 继承 GLWallpaperService，将 OpenGL 渲染注入壁纸引擎，
 * 并通过 SensorController 监听手机姿态驱动3D视差。
 */
class Naked3DWallpaperService : GLWallpaperService() {

    private lateinit var sensorController: SensorController
    private lateinit var renderer: WallpaperRenderer

    override fun onCreate() {
        super.onCreate()
        sensorController = SensorController(this)
        renderer = WallpaperRenderer(sensorController)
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
