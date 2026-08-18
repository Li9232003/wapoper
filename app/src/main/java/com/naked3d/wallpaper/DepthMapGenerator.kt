package com.naked3d.wallpaper

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * 深度图生成器：从2D图片自动估算深度图。
 */
object DepthMapGenerator {

    enum class Mode {
        AUTO, PORTRAIT, LANDSCAPE, FLAT
    }

    fun generate(bitmap: Bitmap, mode: Mode = Mode.AUTO, strength: Float = 0.7f): Bitmap {
        val w = bitmap.width
        val h = bitmap.height

        val scale = if (w * h > 500000) 0.5f else 1f
        val sw = (w * scale).toInt().coerceAtLeast(1)
        val sh = (h * scale).toInt().coerceAtLeast(1)

        val small = Bitmap.createScaledBitmap(bitmap, sw, sh, true)

        val pixels = IntArray(sw * sh)
        small.getPixels(pixels, 0, sw, 0, 0, sw, sh)

        val gray = FloatArray(sw * sh)
        for (i in pixels.indices) {
            val p = pixels[i]
            gray[i] = (Color.red(p) * 0.299f + Color.green(p) * 0.587f + Color.blue(p) * 0.114f) / 255f
        }

        val detail = computeDetailLevel(gray, sw, sh)
        val edges = computeEdgeDensity(gray, sw, sh)
        val radial = computeRadialGradient(sw, sh)

        // 先对边缘和细节做模糊，减少高频噪声
        val edgesSmooth = gaussianBlur(edges, sw, sh, radius = 4)
        val detailSmooth = gaussianBlur(detail, sw, sh, radius = 3)

        val depth = FloatArray(sw * sh)
        for (i in depth.indices) {
            var d = when (mode) {
                Mode.AUTO -> detailSmooth[i] * 0.35f + edgesSmooth[i] * 0.2f + radial[i] * 0.45f
                Mode.PORTRAIT -> radial[i] * 0.7f + detailSmooth[i] * 0.2f + edgesSmooth[i] * 0.1f
                Mode.LANDSCAPE -> {
                    val y = i / sw
                    val vertical = 1f - y.toFloat() / sh
                    vertical * 0.55f + detailSmooth[i] * 0.2f + edgesSmooth[i] * 0.25f
                }
                Mode.FLAT -> 0.5f + detailSmooth[i] * 0.25f + edgesSmooth[i] * 0.15f
            }
            d = 0.5f + (d - 0.5f) * strength
            depth[i] = d.coerceIn(0f, 1f)
        }

        // 两次高斯模糊，确保深度过渡平滑，避免水纹
        var smoothed = gaussianBlur(depth, sw, sh, radius = 5)
        smoothed = gaussianBlur(smoothed, sw, sh, radius = 4)
        normalize(smoothed)

        val depthPixels = IntArray(sw * sh)
        for (i in smoothed.indices) {
            val v = (smoothed[i] * 255).toInt().coerceIn(0, 255)
            depthPixels[i] = Color.rgb(v, v, v)
        }

        val smallDepth = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        smallDepth.setPixels(depthPixels, 0, sw, 0, 0, sw, sh)

        return Bitmap.createScaledBitmap(smallDepth, w, h, true)
    }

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
                result[y * w + x] = sqrt(variance.coerceAtLeast(0f)) * 5f
            }
        }
        normalize(result)
        return result
    }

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

    private fun computeRadialGradient(w: Int, h: Int): FloatArray {
        val result = FloatArray(w * h)
        val cx = w / 2f
        val cy = h / 2f
        val maxDist = sqrt(cx * cx + cy * cy)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = x - cx
                val dy = y - cy
                val dist = sqrt(dx * dx + dy * dy) / maxDist
                result[y * w + x] = exp(-dist * dist * 2.5).toFloat()
            }
        }
        return result
    }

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
