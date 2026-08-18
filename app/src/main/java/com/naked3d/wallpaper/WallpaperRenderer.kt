package com.naked3d.wallpaper

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * 裸眼3D壁纸渲染器 —— 基于图片+深度图的视差映射。
 *
 * 原理：
 * 1. 用户提供一张原图 + 一张对应的深度图（灰度图，越白越近）
 * 2. 手机陀螺仪驱动相机偏移 (uOffset)
 * 3. 片元着色器中，每个像素根据自身深度值做不同幅度的纹理坐标偏移
 * 4. 近景（深度大）偏移多，远景偏移少 → 真实视差 = 裸眼3D
 * 5. 配合边缘填充和轻微放大，避免位移后露出黑边
 */
class WallpaperRenderer(
    private val sensorController: SensorController
) : GLSurfaceView.Renderer {

    // 全屏四边形顶点 (x,y) + 纹理坐标 (u,v)
    private val vertexData = floatArrayOf(
        // x,    y,    u, v
        -1f, -1f,  0f, 1f,  // 左下
         1f, -1f,  1f, 1f,  // 右下
        -1f,  1f,  0f, 0f,  // 左上
         1f,  1f,  1f, 0f   // 右上
    )
    private lateinit var vertexBuffer: FloatBuffer

    private var program = 0
    private var imageTexture = 0
    private var depthTexture = 0

    // 视差强度（越大3D感越强，但太大会变形）
    var parallaxStrength = 0.08f

    // 图片纵横比适配
    private var imageAspectRatio = 1f
    private var screenAspectRatio = 1f

    // 待加载的图片（由外部设置）
    @Volatile private var pendingImage: Bitmap? = null
    @Volatile private var pendingDepth: Bitmap? = null
    private var hasImage = false

    fun setImage(image: Bitmap, depth: Bitmap) {
        pendingImage = image
        pendingDepth = depth
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)

        vertexBuffer = ByteBuffer.allocateDirect(vertexData.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(vertexData)
        vertexBuffer.position(0)

        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        screenAspectRatio = width.toFloat() / height.toFloat()
    }

    override fun onDrawFrame(gl: GL10?) {
        // 检查是否有新图片需要加载
        pendingImage?.let { img ->
            pendingDepth?.let { dep ->
                loadTextures(img, dep)
                imageAspectRatio = img.width.toFloat() / img.height.toFloat()
                pendingImage = null
                pendingDepth = null
                hasImage = true
            }
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (!hasImage) {
            // 没有图片时画一个渐变占位
            drawPlaceholder()
            return
        }

        GLES20.glUseProgram(program)

        // 顶点属性
        val aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        val aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        // 纹理
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uImage"), 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uDepth"), 1)

        // 相机偏移（陀螺仪驱动）
        val offsetX = sensorController.cameraOffsetX
        val offsetY = sensorController.cameraOffsetY
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "uOffset"),
            offsetX, offsetY
        )

        // 视差强度
        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "uStrength"),
            parallaxStrength
        )

        // 图片适配（cover模式，保持比例裁剪）
        val scale = calculateCoverScale()
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "uTexScale"),
            scale.first, scale.second
        )

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
    }

    /**
     * 计算cover模式的纹理缩放：让图片铺满屏幕，保持比例，超出部分裁剪。
     * 返回 (uScale, vScale)，1.0表示不缩放，>1表示放大裁剪。
     */
    private fun calculateCoverScale(): Pair<Float, Float> {
        return if (imageAspectRatio > screenAspectRatio) {
            // 图片更宽，按高度适配，宽度裁剪
            Pair(screenAspectRatio / imageAspectRatio, 1f)
        } else {
            // 图片更高，按宽度适配，高度裁剪
            Pair(1f, imageAspectRatio / screenAspectRatio)
        }
    }

    private fun drawPlaceholder() {
        // 简单的深蓝色渐变占位
        GLES20.glClearColor(0.05f, 0.05f, 0.15f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    private fun loadTextures(image: Bitmap, depth: Bitmap) {
        // 清理旧纹理
        if (imageTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(imageTexture), 0)
        }
        if (depthTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(depthTexture), 0)
        }

        // 加载原图
        val textures = IntArray(2)
        GLES20.glGenTextures(2, textures, 0)
        imageTexture = textures[0]
        depthTexture = textures[1]

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, image, 0)

        // 加载深度图
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTexture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, depth, 0)
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vs = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fs = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            throw RuntimeException("Link failed: ${GLES20.glGetProgramInfoLog(p)}")
        }
        return p
    }

    private fun loadShader(type: Int, source: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, source)
        GLES20.glCompileShader(s)
        val status = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] != GLES20.GL_TRUE) {
            throw RuntimeException("Shader compile failed: ${GLES20.glGetShaderInfoLog(s)}")
        }
        return s
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec2 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """

        // 视差映射片元着色器：核心3D效果来源
        private const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uImage;
            uniform sampler2D uDepth;
            uniform vec2 uOffset;       // 相机偏移 (-1 ~ 1)
            uniform float uStrength;    // 视差强度
            uniform vec2 uTexScale;     // cover模式缩放

            void main() {
                // cover模式：居中裁剪
                vec2 uv = (vTexCoord - 0.5) * uTexScale + 0.5;

                // 读取深度 (0=远, 1=近)
                float depth = texture2D(uDepth, uv).r;

                // 视差偏移：近景偏移多，远景偏移少
                // 反向偏移（相机向右移，画面内容向左移）
                vec2 parallax = -uOffset * depth * uStrength;

                // 加上基础偏移（让整张图微动，增强空间感）
                vec2 baseShift = -uOffset * uStrength * 0.3;

                vec2 sampleUV = uv + parallax + baseShift;

                // 边界检测：超出范围用边缘颜色扩展（避免黑边）
                if (sampleUV.x < 0.0 || sampleUV.x > 1.0 ||
                    sampleUV.y < 0.0 || sampleUV.y > 1.0) {
                    // 用最近边缘采样
                    sampleUV = clamp(sampleUV, 0.001, 0.999);
                    vec4 edgeColor = texture2D(uImage, sampleUV);
                    gl_FragColor = edgeColor * 0.7;
                    return;
                }

                vec4 color = texture2D(uImage, sampleUV);

                // 近景轻微提亮，远景轻微压暗，增强景深感知
                float depthShade = 0.85 + depth * 0.3;
                color.rgb *= depthShade;

                gl_FragColor = color;
            }
        """
    }
}
