package com.naked3d.wallpaper

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * 深度图生成器：从2D图片自动估算深度图。
 *
 * 深度图是一张灰度图，越白表示越近（前景），越黑表示越远（背景）。
 * 组合多种视觉线索估算深度：
 * 1. 局部细节量（方差）——细节多的区域通常是前景主体
 * 2. 边缘密度——边缘多的地方离观察者近
 * 3. 亮度——亮的区域倾向于近（不一定准，但有参考价值）
 * 4. 径向渐变——中心近、边缘远（模拟人像/主体居中的构图）
 * 5. 高斯模糊——平滑深度过渡，避免锯齿
 */
object DepthMapGenerator {

    enum class Mode {
        AUTO,       // 自动（综合所有线索）
        PORTRAIT,   // 人像（中心主体近，背景远）
        LANDSCAPE,  // 风景（上远下近，天空远地面近）
        FLAT        // 平面（轻微深度，适合文字/图标类图片）
    }

    /**
     * 生成深度图。
     * @param bitmap 原图
     * @param mode 深度模式
     * @param strength 深度强度 0~1，越大层次感越强
     * @return 深度图（灰度Bitmap，与原图同尺寸）
     */
    fun generate(bitmap: Bitmap, mode: Mode = Mode.AUTO, strength: Float = 0.7f): Bitmap {
        val w = bitmap.width
        val h = bitmap.height

        // 缩小处理以提升性能，最后再放大回原尺寸
        val scale = if (w * h > 500000) 0.5f else 1f
        val sw = (w * scale).toInt().coerceAtLeast(1)
        val sh = (h * scale).toInt().coerceAtLeast(1)

        val small = Bitmap.createScaledBitmap(bitmap, sw, sh, true)

        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)

        // 灰度数组
        val gray = FloatArray(sw * sh)
        for (i in pixels.indices) {
            val p = pixels[i]
            gray[i] = (Color.red(p) * 0.299f + Color.green(p) * 0.587f + Color.blue(p) * 0.114f) / 255f
        }

        // 计算各线索
        val detail = computeDetailLevel(gray, sw, sh)
        val edges = computeEdgeDensity(gray, sw, sh)
        val radial = computeRadialGradient(sw, sh, mode)

        // 组合深度
        val depth = FloatArray(sw * sh)
        for (i in depth.indices) {
            var d = when (mode) {
                Mode.AUTO -> detail[i] * 0.4f + edges[i] * 0.3f + radial[i] * 0.3f
                Mode.PORTRAIT -> radial[i] * 0.6f + detail[i] * 0.25f + edges[i] * 0.15f
                Mode.LANDSCAPE -> {
                    val y = i / sw
                    val vertical = 1f - y.toFloat() / sh  // 上远下近
                    vertical * 0.5f + detail[i] * 0.25f + edges[i] * 0.25f
                }
                Mode.FLAT -> 0.5f + detail[i] * 0.3f + edges[i] * 0.2f
            }
            // 应用强度
            d = 0.5f + (d - 0.5f) * strength
            depth[i] = d.coerceIn(0f, 1f)
        }

        // 高斯模糊平滑
        val smoothed = gaussianBlur(depth, sw, sh, radius = 3)

        // 归一化
        normalize(smoothed)

        // 转为灰度Bitmap
        val depthPixels = IntArray(sw * sh)
        for (i in smoothed.indices) {
            val v = (smoothed[i] * 255).toInt().coerceIn(0, 255)
            depthPixels[i] = Color.rgb(v, v, v)
        }

        val smallDepth = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        smallDepth.setPixels(depthPixels, 0, sw, 0, 0, sw, sh)

        // 放大回原尺寸
        return Bitmap.createScaledBitmap(smallDepth, w, h, true)
    }

    /**
     * 局部细节量：用每个像素周围的方差衡量。
     */
    private fun computeDetailLevel(gray: FloatArray, w: Int, h: Int): FloatArray {
        val result = FloatArray(w * h)
        val radius = 2
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                var sumSq = 0f
                var count = 0
                for (dy in -radius..radius) {
                    for (dx in -radius..radius) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx in 0 until w && ny in 0 until h) {
                            val v = gray[ny * w + nx]
                            sum += v
                            sumSq += v * v
                            count++
                        }
                    }
                }
                val mean = sum / count
                val variance = sumSq / count - mean * mean
                result[y * w + x] = sqrt(variance.coerceAtLeast(0f)) * 5f  // 放大差异
            }
        }
        normalize(result)
        return result
    }

    /**
     * 边缘密度：Sobel边缘检测。
     */
    private fun computeEdgeDensity(gray: FloatArray, w: Int, h: Int): FloatArray {
        val result = FloatArray(w * h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val idx = y * w + x
                val gx = -gray[idx - w - 1] - 2 * gray[idx - 1] - gray[idx + w - 1] +
                        gray[idx - w + 1] + 2 * gray[idx + 1] + gray[idx + w + 1]
                val gy = -gray[idx - w - 1] - 2 * gray[idx - w] - gray[idx - w + 1] +
                        gray[idx + w - 1] + 2 * gray[idx + w] + gray[idx + w + 1]
                result[idx] = sqrt(gx * gx + gy * gy)
            }
        }
        normalize(result)
        return result
    }

    /**
     * 径向渐变：中心亮（近），边缘暗（远）。
     */
    private fun computeRadialGradient(w: Int, h: Int, mode: Mode): FloatArray {
        val result = FloatArray(w * h)
        val cx = w / 2f
        val cy = h / 2f
        val maxDist = sqrt(cx * cx + cy * cy)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = x - cx
                val dy = y - cy
                val dist = sqrt(dx * dx + dy * dy) / maxDist
                // 中心近(1)，边缘远(0)，用幂曲线让中心区域更大
                result[y * w + x] = exp(-dist * dist * 2.5).toFloat()
            }
        }
        return result
    }

    /**
     * 高斯模糊。
     */
    private fun gaussianBlur(input: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val kernel = FloatArray(radius * 2 + 1)
        val sigma = radius / 2f
        var sum = 0f
        for (i in kernel.indices) {
            val x = (i - radius).toFloat()
            kernel[i] = exp(-(x * x) / (2 * sigma * sigma)).toFloat()
            sum += kernel[i]
        }
        for (i in kernel.indices) kernel[i] /= sum

        // 水平模糊
        val temp = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var v = 0f
                for (k in -radius..radius) {
                    val nx = (x + k).coerceIn(0, w - 1)
                    v += input[y * w + nx] * kernel[k + radius]
                }
                temp[y * w + x] = v
            }
        }

        // 垂直模糊
        val output = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var v = 0f
                for (k in -radius..radius) {
                    val ny = (y + k).coerceIn(0, h - 1)
                    v += temp[ny * w + x] * kernel[k + radius]
                }
                output[y * w + x] = v
            }
        }
        return output
    }

    private fun normalize(arr: FloatArray) {
        var min = Float.MAX_VALUE
        var max = Float.MIN_VALUE
        for (v in arr) {
            if (v < min) min = v
            if (v > max) max = v
        }
        val range = max - min
        if (range > 0.0001f) {
            for (i in arr.indices) {
                arr[i] = (arr[i] - min) / range
            }
        }
    }
}
