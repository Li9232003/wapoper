package com.naked3d.wallpaper

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 裸眼3D壁纸渲染器。
 *
 * 景深裸3D实现原理：
 * 1. 场景中分布多层不同 Z 深度的粒子（远景/中景/近景/前景）
 * 2. 手机陀螺仪驱动相机在 XY 平面偏移（模拟头部移动）
 * 3. 透视投影下，不同深度的物体产生不同幅度的视差位移
 * 4. 近景位移大、远景位移小 → 真实立体感
 * 5. 深度决定粒子大小、亮度、运动速度，强化景深感知
 */
class WallpaperRenderer(private val sensorController: SensorController) : GLSurfaceView.Renderer {

    // ---- 矩阵 ----
    private val projectionMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    // ---- 着色器程序 ----
    private var particleProgram = 0
    private var wireframeProgram = 0

    // ---- 粒子层 ----
    private lateinit var farStars: ParticleLayer
    private lateinit var midStars: ParticleLayer
    private lateinit var nearStars: ParticleLayer
    private lateinit var foregroundDust: ParticleLayer

    // ---- 中心3D物体（二十面体线框）----
    private var wireframeVertexBuffer: FloatBuffer? = null
    private var wireframeVertexCount = 0

    // ---- 时间/动画 ----
    private var startTime = 0L
    private var width = 1
    private var height = 1

    // ---- 相机参数 ----
    private val eyeZ = 6.0f
    private val fovY = 60.0f // 透视视野

    // ==================== 生命周期 ====================

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.02f, 0.02f, 0.06f, 1.0f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        particleProgram = createProgram(VERTEX_SHADER_PARTICLE, FRAGMENT_SHADER_PARTICLE)
        wireframeProgram = createProgram(VERTEX_SHADER_WIREFRAME, FRAGMENT_SHADER_WIREFRAME)

        initParticleLayers()
        initWireframeIcosahedron()

        startTime = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width
        this.height = height
        GLES20.glViewport(0, 0, width, height)

        val ratio = width.toFloat() / height.toFloat()
        Matrix.setIdentityM(projectionMatrix, 0)
        Matrix.perspectiveM(projectionMatrix, 0, fovY, ratio, 0.1f, 100f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val time = (System.nanoTime() - startTime) / 1_000_000_000f

        // 传感器驱动的相机偏移（核心：裸眼3D视差来源）
        val camX = sensorController.cameraOffsetX
        val camY = sensorController.cameraOffsetY

        // 构建视图矩阵：相机位置随手机倾斜偏移，看向原点
        Matrix.setLookAtM(
            viewMatrix, 0,
            camX, camY, eyeZ,       // 相机位置（偏移 = 头部追踪）
            0f, 0f, 0f,             // 观察目标
            0f, 1f, 0f              // 上方向
        )

        // 绘制各层（从远到近）
        drawParticleLayer(farStars, time, 0.15f)
        drawParticleLayer(midStars, time, 0.35f)
        drawWireframe(time, camX, camY)
        drawParticleLayer(nearStars, time, 0.7f)
        drawParticleLayer(foregroundDust, time, 1.2f)
    }

    // ==================== 粒子系统 ====================

    private fun initParticleLayers() {
        farStars = ParticleLayer(count = 180, zMin = -14f, zMax = -8f, sizeBase = 8f, brightness = 0.4f)
        midStars = ParticleLayer(count = 320, zMin = -8f, zMax = -3.5f, sizeBase = 14f, brightness = 0.7f)
        nearStars = ParticleLayer(count = 200, zMin = -3.5f, zMax = 0.5f, sizeBase = 22f, brightness = 1.0f)
        foregroundDust = ParticleLayer(count = 120, zMin = 0.5f, zMax = 3f, sizeBase = 30f, brightness = 0.5f, dust = true)
    }

    private fun drawParticleLayer(layer: ParticleLayer, time: Float, parallaxWeight: Float) {
        GLES20.glUseProgram(particleProgram)

        // 模型矩阵：整体缓慢漂浮 + 视差强化（近层移动更多）
        Matrix.setIdentityM(modelMatrix, 0)
        val driftX = sin(time * 0.1f * parallaxWeight) * 0.3f * parallaxWeight
        val driftY = cos(time * 0.08f * parallaxWeight) * 0.2f * parallaxWeight
        Matrix.translateM(modelMatrix, 0, driftX, driftY, 0f)

        Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvpMatrix, 0)

        val uMVPMatrix = GLES20.glGetUniformLocation(particleProgram, "uMVPMatrix")
        GLES20.glUniformMatrix4fv(uMVPMatrix, 1, false, mvpMatrix, 0)

        val uTime = GLES20.glGetUniformLocation(particleProgram, "uTime")
        GLES20.glUniform1f(uTime, time)

        val uBrightness = GLES20.glGetUniformLocation(particleProgram, "uBrightness")
        GLES20.glUniform1f(uBrightness, layer.brightness)

        val aPosition = GLES20.glGetAttribLocation(particleProgram, "aPosition")
        val aSize = GLES20.glGetAttribLocation(particleProgram, "aSize")
        val aColor = GLES20.glGetAttribLocation(particleProgram, "aColor")
        val aPhase = GLES20.glGetAttribLocation(particleProgram, "aPhase")

        layer.buffer.position(0)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition, 3, GLES20.GL_FLOAT, false, layer.stride, layer.buffer)

        layer.buffer.position(3)
        GLES20.glEnableVertexAttribArray(aSize)
        GLES20.glVertexAttribPointer(aSize, 1, GLES20.GL_FLOAT, false, layer.stride, layer.buffer)

        layer.buffer.position(4)
        GLES20.glEnableVertexAttribArray(aColor)
        GLES20.glVertexAttribPointer(aColor, 3, GLES20.GL_FLOAT, false, layer.stride, layer.buffer)

        layer.buffer.position(7)
        GLES20.glEnableVertexAttribArray(aPhase)
        GLES20.glVertexAttribPointer(aPhase, 1, GLES20.GL_FLOAT, false, layer.stride, layer.buffer)

        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, layer.count)

        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aSize)
        GLES20.glDisableVertexAttribArray(aColor)
        GLES20.glDisableVertexAttribArray(aPhase)
    }

    // ==================== 中心线框二十面体 ====================

    private fun initWireframeIcosahedron() {
        // 正二十面体顶点
        val phi = (1.0 + Math.sqrt(5.0)) / 2.0
        val rawVerts = doubleArrayOf(
            -1.0, phi, 0.0,   1.0, phi, 0.0,  -1.0, -phi, 0.0,   1.0, -phi, 0.0,
            0.0, -1.0, phi,   0.0, 1.0, phi,   0.0, -1.0, -phi,  0.0, 1.0, -phi,
            phi, 0.0, -1.0,   phi, 0.0, 1.0,  -phi, 0.0, -1.0,  -phi, 0.0, 1.0
        )
        // 归一化到半径 1.5
        val scale = 1.5 / Math.sqrt(1.0 + phi * phi)
        val verts = FloatArray(rawVerts.size) { (rawVerts[it] * scale).toFloat() }

        // 二十面体的边（30条）
        val edges = intArrayOf(
            0,1, 0,5, 0,7, 0,10, 0,11,
            1,5, 1,7, 1,8, 1,9,
            2,3, 2,4, 2,6, 2,10, 2,11,
            3,4, 3,6, 3,8, 3,9,
            4,5, 4,9, 4,11,
            5,9, 5,11,
            6,7, 6,8, 6,10,
            7,8, 7,10,
            8,9,
            10,11
        )

        val lineVerts = FloatArray(edges.size * 3)
        for (i in edges.indices) {
            val vi = edges[i] * 3
            lineVerts[i * 3] = verts[vi]
            lineVerts[i * 3 + 1] = verts[vi + 1]
            lineVerts[i * 3 + 2] = verts[vi + 2]
        }

        wireframeVertexCount = edges.size
        wireframeVertexBuffer = ByteBuffer.allocateDirect(lineVerts.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(lineVerts)
        wireframeVertexBuffer?.position(0)
    }

    private fun drawWireframe(time: Float, camX: Float, camY: Float) {
        val buffer = wireframeVertexBuffer ?: return
        GLES20.glUseProgram(wireframeProgram)
        GLES20.glLineWidth(1.5f)

        // 模型矩阵：自转 + 轻微浮动 + 传感器微旋转（增强3D感）
        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(modelMatrix, 0, 0f, sin(time * 0.3f) * 0.15f, 0f)
        Matrix.rotateM(modelMatrix, 0, time * 12f, 0.3f, 1f, 0.2f)
        // 传感器驱动的微旋转（手机倾斜时物体也微微转动，强化立体感知）
        Matrix.rotateM(modelMatrix, 0, camX * 8f, 0f, 1f, 0f)
        Matrix.rotateM(modelMatrix, 0, -camY * 8f, 1f, 0f, 0f)

        Matrix.multiplyMM(mvpMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvpMatrix, 0)

        val uMVPMatrix = GLES20.glGetUniformLocation(wireframeProgram, "uMVPMatrix")
        GLES20.glUniformMatrix4fv(uMVPMatrix, 1, false, mvpMatrix, 0)

        val uColor = GLES20.glGetUniformLocation(wireframeProgram, "uColor")
        GLES20.glUniform3f(uColor, 0.4f, 0.8f, 1.0f)

        val uAlpha = GLES20.glGetUniformLocation(wireframeProgram, "uAlpha")
        GLES20.glUniform1f(uAlpha, 0.7f)

        val aPosition = GLES20.glGetAttribLocation(wireframeProgram, "aPosition")
        buffer.position(0)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition, 3, GLES20.GL_FLOAT, false, 0, buffer)

        GLES20.glDrawArrays(GLES20.GL_LINES, 0, wireframeVertexCount)
        GLES20.glDisableVertexAttribArray(aPosition)
    }

    // ==================== 着色器编译 ====================

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        val vertexShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragmentShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertexShader)
        GLES20.glAttachShader(program, fragmentShader)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] != GLES20.GL_TRUE) {
            GLES20.glDeleteProgram(program)
            throw RuntimeException("Program link failed: ${GLES20.glGetProgramInfoLog(program)}")
        }
        return program
    }

    private fun loadShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compileStatus = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compileStatus, 0)
        if (compileStatus[0] != GLES20.GL_TRUE) {
            GLES20.glDeleteShader(shader)
            throw RuntimeException("Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
        }
        return shader
    }

    // ==================== 粒子层数据类 ====================

    private class ParticleLayer(
        val count: Int,
        zMin: Float,
        zMax: Float,
        sizeBase: Float,
        val brightness: Float,
        dust: Boolean = false
    ) {
        // 每个粒子: x,y,z, size, r,g,b, phase = 8 floats
        val stride = 8 * 4
        val buffer: FloatBuffer

        init {
            val data = FloatArray(count * 8)
            val rnd = Random((zMin * 1000).toInt() + count)
            for (i in 0 until count) {
                val idx = i * 8
                // 在视锥内随机分布（x,y 范围随深度增大）
                val z = zMin + rnd.nextFloat() * (zMax - zMin)
                val spread = abs(z) * 0.7f + 2f
                data[idx] = (rnd.nextFloat() - 0.5f) * spread * 2.5f
                data[idx + 1] = (rnd.nextFloat() - 0.5f) * spread * 1.8f
                data[idx + 2] = z
                // 大小：基础尺寸 + 随机变化（深度缩放由着色器透视计算）
                data[idx + 3] = sizeBase * (0.6f + rnd.nextFloat() * 0.8f)
                // 颜色：蓝白紫渐变，尘埃偏暖
                if (dust) {
                    data[idx + 4] = 0.8f + rnd.nextFloat() * 0.2f
                    data[idx + 5] = 0.6f + rnd.nextFloat() * 0.3f
                    data[idx + 6] = 0.4f + rnd.nextFloat() * 0.3f
                } else {
                    val hue = rnd.nextFloat()
                    when {
                        hue < 0.5f -> { data[idx + 4] = 0.7f; data[idx + 5] = 0.85f; data[idx + 6] = 1.0f }
                        hue < 0.8f -> { data[idx + 4] = 1.0f; data[idx + 5] = 1.0f; data[idx + 6] = 1.0f }
                        else -> { data[idx + 4] = 0.8f; data[idx + 5] = 0.6f; data[idx + 6] = 1.0f }
                    }
                }
                // 闪烁相位
                data[idx + 7] = rnd.nextFloat() * 6.28318f
            }
            buffer = ByteBuffer.allocateDirect(data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .put(data)
            buffer.position(0)
        }
    }

    // ==================== GLSL 着色器 ====================

    companion object {
        // 粒子顶点着色器：透视投影 + 点大小随深度 + 闪烁
        private const val VERTEX_SHADER_PARTICLE = """
            attribute vec3 aPosition;
            attribute float aSize;
            attribute vec3 aColor;
            attribute float aPhase;
            uniform mat4 uMVPMatrix;
            uniform float uTime;
            uniform float uBrightness;
            varying vec3 vColor;
            varying float vAlpha;
            void main() {
                vec4 pos = uMVPMatrix * vec4(aPosition, 1.0);
                gl_Position = pos;
                // 点大小：透视缩小 + 闪烁脉动
                float twinkle = 0.7 + 0.3 * sin(uTime * 2.0 + aPhase);
                gl_PointSize = aSize * twinkle * (10.0 / max(pos.w, 0.1));
                vColor = aColor;
                vAlpha = uBrightness * twinkle;
            }
        """

        // 粒子片元着色器：圆形柔光粒子
        private const val FRAGMENT_SHADER_PARTICLE = """
            precision mediump float;
            varying vec3 vColor;
            varying float vAlpha;
            void main() {
                vec2 center = gl_PointCoord - vec2(0.5);
                float dist = length(center);
                if (dist > 0.5) discard;
                // 柔光衰减
                float alpha = smoothstep(0.5, 0.0, dist) * vAlpha;
                // 中心更亮
                vec3 color = vColor * (1.0 + smoothstep(0.3, 0.0, dist) * 0.8);
                gl_FragColor = vec4(color, alpha);
            }
        """

        // 线框顶点着色器
        private const val VERTEX_SHADER_WIREFRAME = """
            attribute vec3 aPosition;
            uniform mat4 uMVPMatrix;
            void main() {
                gl_Position = uMVPMatrix * vec4(aPosition, 1.0);
            }
        """

        // 线框片元着色器：发光线条
        private const val FRAGMENT_SHADER_WIREFRAME = """
            precision mediump float;
            uniform vec3 uColor;
            uniform float uAlpha;
            void main() {
                gl_FragColor = vec4(uColor, uAlpha);
            }
        """
    }
}
