package com.naked3d.wallpaper

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 主界面：引导用户设置壁纸，并提供预览说明。
 */
class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 简单的代码布局，避免额外XML依赖
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(64, 128, 64, 64)
            setBackgroundColor(0xFF0A0A1A.toInt())
        }

        val title = TextView(this).apply {
            text = "裸眼3D动态壁纸"
            textSize = 28f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, 0, 0, 32)
        }

        val desc = TextView(this).apply {
            text = buildString {
                append("通过手机陀螺仪驱动视角变化，配合多层景深视差实现真实的裸眼3D效果。\n\n")
                append("使用方法：\n")
                append("1. 点击下方按钮进入壁纸选择\n")
                append("2. 选择「裸眼3D景深壁纸」\n")
                append("3. 设置为桌面壁纸\n")
                append("4. 轻轻晃动手机，感受3D景深效果\n\n")
                append("提示：首次使用时请保持手机水平，系统会自动校准零点。")
            }
            textSize = 15f
            setTextColor(0xFFB0B0D0.toInt())
            setLineSpacing(8f, 1.2f)
            setPadding(0, 0, 0, 48)
        }

        val setBtn = Button(this).apply {
            text = "设置为壁纸"
            textSize = 18f
            setOnClickListener { launchWallpaperPicker() }
        }

        val calibrateBtn = Button(this).apply {
            text = "重新校准"
            textSize = 16f
            setOnClickListener {
                // 发送广播让壁纸服务重新校准（简化处理：重启服务）
                val intent = Intent(this@MainActivity, Naked3DWallpaperService::class.java)
                stopService(intent)
                android.widget.Toast.makeText(this@MainActivity, "已重置校准，下次启动壁纸时生效", android.widget.Toast.LENGTH_SHORT).show()
            }
        }

        root.addView(title)
        root.addView(desc)
        root.addView(setBtn)
        root.addView(calibrateBtn)
        setContentView(root)
    }

    private fun launchWallpaperPicker() {
        val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this@MainActivity, Naked3DWallpaperService::class.java)
            )
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            // 某些设备不支持直接跳转，回退到通用壁纸选择
            val fallback = Intent(Intent.ACTION_SET_WALLPAPER)
            startActivity(Intent.createChooser(fallback, "选择壁纸"))
        }
    }
}
