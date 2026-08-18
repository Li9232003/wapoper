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
 */
class WallpaperRenderer(
    private val sensorController: SensorController
) : GLSurfaceView.Renderer {

    private val vertexData = floatArrayOf(
        -1f, -1f,  0f, 1f,
         1f, -1f,  1f, 1f,
        -1f,  1f,  0f, 0f,
         1f,  1f,  1f, 0f
    )
    private lateinit var vertexBuffer: FloatBuffer

    private var program = 0
    private var imageTexture = 0
    private var depthTexture = 0

    var parallaxStrength = 0.05f

    private var imageAspectRatio = 1f
    private var screenAspectRatio = 1f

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
            GLES20.glClearColor(0.05f, 0.05f, 0.15f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            return
        }

        GLES20.glUseProgram(program)

        val aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        val aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")

        vertexBuffer.position(0)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        vertexBuffer.position(2)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, vertexBuffer)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uImage"), 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTexture)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uDepth"), 1)

        val offsetX = sensorController.cameraOffsetX
        val offsetY = sensorController.cameraOffsetY
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "uOffset"),
            offsetX, offsetY
        )

        GLES20.glUniform1f(
            GLES20.glGetUniformLocation(program, "uStrength"),
            parallaxStrength
        )

        val scale = calculateCoverScale()
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "uTexScale"),
            scale.first, scale.second
        )

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
    }

    private fun calculateCoverScale(): Pair<Float, Float> {
        return if (imageAspectRatio > screenAspectRatio) {
            Pair(screenAspectRatio / imageAspectRatio, 1f)
        } else {
            Pair(1f, imageAspectRatio / screenAspectRatio)
        }
    }

    private fun loadTextures(image: Bitmap, depth: Bitmap) {
        if (imageTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(imageTexture), 0)
        }
        if (depthTexture != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(depthTexture), 0)
        }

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

        private const val FRAGMENT_SHADER = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uImage;
            uniform sampler2D uDepth;
            uniform vec2 uOffset;
            uniform float uStrength;
            uniform vec2 uTexScale;

            // 软采样深度图：取周围9个点的平均，消除水纹
            float sampleDepth(vec2 uv) {
                vec2 texel = 1.0 / vec2(512.0, 512.0);
                float sum = 0.0;
                sum += texture2D(uDepth, uv + vec2(-texel.x, -texel.y)).r;
                sum += texture2D(uDepth, uv + vec2(0.0, -texel.y)).r;
                sum += texture2D(uDepth, uv + vec2(texel.x, -texel.y)).r;
                sum += texture2D(uDepth, uv + vec2(-texel.x, 0.0)).r;
                sum += texture2D(uDepth, uv).r * 2.0;
                sum += texture2D(uDepth, uv + vec2(texel.x, 0.0)).r;
                sum += texture2D(uDepth, uv + vec2(-texel.x, texel.y)).r;
                sum += texture2D(uDepth, uv + vec2(0.0, texel.y)).r;
                sum += texture2D(uDepth, uv + vec2(texel.x, texel.y)).r;
                return sum / 10.0;
            }

            void main() {
                vec2 uv = (vTexCoord - 0.5) * uTexScale + 0.5;
                float depth = sampleDepth(uv);
                vec2 parallax = -uOffset * depth * uStrength;
                vec2 baseShift = -uOffset * uStrength * 0.2;
                vec2 sampleUV = uv + parallax + baseShift;

                if (sampleUV.x < 0.0 || sampleUV.x > 1.0 ||
                    sampleUV.y < 0.0 || sampleUV.y > 1.0) {
                    sampleUV = clamp(sampleUV, 0.001, 0.999);
                    vec4 edgeColor = texture2D(uImage, sampleUV);
                    gl_FragColor = edgeColor * 0.7;
                    return;
                }

                vec4 color = texture2D(uImage, sampleUV);
                float depthShade = 0.9 + depth * 0.2;
                color.rgb *= depthShade;
                gl_FragColor = color;
            }
        """
    }
}
