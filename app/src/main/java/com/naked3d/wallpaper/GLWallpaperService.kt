package com.naked3d.wallpaper

import android.opengl.GLSurfaceView
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import javax.microedition.khronos.opengles.GL10

/**
 * 基类：将 GLSurfaceView 的渲染能力注入 WallpaperService。
 * 参考 Android 官方 GLWallpaperService 示例，Kotlin 重写版。
 */
abstract class GLWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = GLEngine()

    inner class GLEngine : Engine() {
        private var glSurfaceView: GLWallpaperSurfaceView? = null

        private inner class GLWallpaperSurfaceView : GLSurfaceView(applicationContext) {
            override fun getHolder(): SurfaceHolder = surfaceHolder
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            glSurfaceView = GLWallpaperSurfaceView().apply {
                setEGLContextFactory(ContextFactory())
                setEGLConfigChooser(ConfigChooser())
                setRenderer(this@GLWallpaperService.getRenderer())
                renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                preserveEGLContextOnPause = true
            }
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            glSurfaceView?.surfaceCreated(holder)
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            glSurfaceView?.surfaceChanged(holder, format, width, height)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            glSurfaceView?.surfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            if (visible) glSurfaceView?.onResume() else glSurfaceView?.onPause()
        }

        override fun onDestroy() {
            glSurfaceView?.queueEvent { glSurfaceView?.onPause() }
            super.onDestroy()
        }
    }

    abstract fun getRenderer(): GLSurfaceView.Renderer

    // ---- EGL 辅助类 ----

    private class ContextFactory : GLSurfaceView.EGLContextFactory {
        companion object {
            private const val EGL_CONTEXT_CLIENT_VERSION = 0x3098
        }

        override fun createContext(egl: EGL10, display: EGLDisplay, eglConfig: EGLConfig): EGLContext {
            val attribList = intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 2, EGL10.EGL_NONE)
            return egl.eglCreateContext(display, eglConfig, EGL10.EGL_NO_CONTEXT, attribList)
        }

        override fun destroyContext(egl: EGL10, display: EGLDisplay, context: EGLContext) {
            egl.eglDestroyContext(display, context)
        }
    }

    private class ConfigChooser : GLSurfaceView.EGLConfigChooser {
        companion object {
            private const val EGL_OPENGL_ES2_BIT = 4
        }

        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfig = IntArray(1)
            val attribList = intArrayOf(
                EGL10.EGL_RED_SIZE, 8,
                EGL10.EGL_GREEN_SIZE, 8,
                EGL10.EGL_BLUE_SIZE, 8,
                EGL10.EGL_ALPHA_SIZE, 8,
                EGL10.EGL_DEPTH_SIZE, 16,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                EGL10.EGL_NONE
            )
            if (!egl.eglChooseConfig(display, attribList, configs, configs.size, numConfig)) {
                throw IllegalArgumentException("eglChooseConfig failed")
            }
            return configs[0] ?: throw IllegalArgumentException("No config found")
        }
    }
}
