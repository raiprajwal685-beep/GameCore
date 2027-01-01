package com.gamecore.overlay

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.AttributeSet
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/** Hardware-accelerated solar-system scene. All bodies are lit sphere meshes, not Canvas sprites. */
data class SolarSceneMoonHit(val body: SolarBody, val moonName: String)

class SolarSystemGlView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    private val sceneRenderer = SceneRenderer()
    init {
        setEGLContextClientVersion(2)
        setRenderer(sceneRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        preserveEGLContextOnPause = true
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    fun updateCamera(yaw: Float, pitch: Float, zoom: Float, focus: SolarBody?, progress: Float, focusMoon: String? = null) {
        sceneRenderer.update(yaw, pitch, zoom, focus, progress, focusMoon)
    }

    fun hitTestMoon(x: Float, y: Float): SolarSceneMoonHit? = sceneRenderer.hitTestMoon(x, y)

    fun projectedBodyPositions(): List<Pair<Float, Float>> = sceneRenderer.projectedBodyPositions()

    private class SceneRenderer : Renderer {
        @Volatile private var yaw = 0f
        @Volatile private var pitch = 0.82f
        @Volatile private var zoom = 1f
        @Volatile private var focusOrdinal = -1
        @Volatile private var focusProgress = 0f
        @Volatile private var focusMoonName: String? = null
        @Volatile private var moonTargets: List<Triple<Float, Float, SolarSceneMoonHit>> = emptyList()
        @Volatile private var bodyTargets: List<Pair<Float, Float>> = emptyList()
        private var viewportWidth = 1
        private var viewportHeight = 1

        private var program = 0
        private var positionHandle = 0
        private var mvpHandle = 0
        private var colorHandle = 0
        private var lightHandle = 0
        private lateinit var sphere: FloatBuffer
        private var vertexCount = 0
        private val projection = FloatArray(16)
        private val view = FloatArray(16)
        private val model = FloatArray(16)
        private val vp = FloatArray(16)
        private val mvp = FloatArray(16)
        private val target = FloatArray(3)
        private val angles = FloatArray(SolarBody.entries.size) { it * 0.9f }
        private var lastNs = 0L

        fun update(y: Float, p: Float, z: Float, body: SolarBody?, progress: Float, moon: String?) {
            yaw = y
            pitch = p
            zoom = z
            focusOrdinal = body?.ordinal ?: -1
            focusProgress = progress.coerceIn(0f, 1f)
            focusMoonName = moon
        }

        fun projectedBodyPositions(): List<Pair<Float, Float>> = bodyTargets

        fun hitTestMoon(x: Float, y: Float): SolarSceneMoonHit? {
            var nearest: SolarSceneMoonHit? = null
            var best = 30f * 30f
            for ((tx, ty, hit) in moonTargets) {
                val dx = x - tx; val dy = y - ty; val d2 = dx * dx + dy * dy
                if (d2 <= best) { best = d2; nearest = hit }
            }
            return nearest
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0f, 0f, 0f, 0.95f)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            val vertex = """
                uniform mat4 uMvp;
                attribute vec3 aPosition;
                varying vec3 vNormal;
                void main() {
                    vNormal = normalize(aPosition);
                    gl_Position = uMvp * vec4(aPosition, 1.0);
                }
            """.trimIndent()
            val fragment = """
                precision mediump float;
                uniform vec4 uColor;
                uniform vec3 uLight;
                varying vec3 vNormal;
                void main() {
                    float diffuse = max(dot(normalize(vNormal), normalize(uLight)), 0.0);
                    float shade = 0.20 + diffuse * 0.80;
                    gl_FragColor = vec4(uColor.rgb * shade, uColor.a);
                }
            """.trimIndent()
            program = linkProgram(vertex, fragment)
            positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
            mvpHandle = GLES20.glGetUniformLocation(program, "uMvp")
            colorHandle = GLES20.glGetUniformLocation(program, "uColor")
            lightHandle = GLES20.glGetUniformLocation(program, "uLight")
            val mesh = makeSphere(28, 20)
            vertexCount = mesh.size / 3
            sphere = ByteBuffer.allocateDirect(mesh.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            sphere.put(mesh).position(0)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            viewportWidth = width
            viewportHeight = height
            val ratio = width.toFloat() / height.coerceAtLeast(1)
            Matrix.perspectiveM(projection, 0, 48f, ratio, 0.1f, 80f)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            val now = System.nanoTime()
            val dt = if (lastNs == 0L) 0.016f else ((now - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            lastNs = now
            SolarBody.entries.forEach { body ->
                if (body != SolarBody.SUN) angles[body.ordinal] += body.orbitSpeed * dt
            }

            val yawRad = Math.toRadians(yaw.toDouble()).toFloat()
            val pitchRad = Math.toRadians(pitch.toDouble()).toFloat()
            val selected = SolarBody.entries.getOrNull(focusOrdinal)
            val selectedPos = selected?.let { bodyPosition(it, yawRad) } ?: floatArrayOf(0f, 0f, 0f)
            val moonIndex = selected?.moons?.indexOf(focusMoonName) ?: -1
            val focusPos = if (selected != null && moonIndex >= 0) moonPosition(selected, moonIndex, selectedPos) else selectedPos
            val t = focusProgress
            target[0] = focusPos[0] * t; target[1] = focusPos[1] * t; target[2] = focusPos[2] * t
            val distance = (5.8f + (1.25f - 5.8f) * t) / zoom
            val horizontal = kotlin.math.cos(pitchRad) * distance
            val cameraX = target[0] + sin(yawRad) * horizontal
            val cameraY = target[1] + sin(pitchRad) * distance
            val cameraZ = target[2] + kotlin.math.cos(yawRad) * horizontal
            val upX = -sin(yawRad) * sin(pitchRad)
            val upY = kotlin.math.cos(pitchRad)
            val upZ = -kotlin.math.cos(yawRad) * sin(pitchRad)
            Matrix.setLookAtM(view, 0, cameraX, cameraY, cameraZ, target[0], target[1], target[2], upX, upY, upZ)
            Matrix.multiplyMM(vp, 0, projection, 0, view, 0)
            val visibleMoonTargets = ArrayList<Triple<Float, Float, SolarSceneMoonHit>>()
            val visibleBodyTargets = ArrayList<Pair<Float, Float>>(SolarBody.entries.size)

            GLES20.glUseProgram(program)
            GLES20.glEnableVertexAttribArray(positionHandle)
            sphere.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, sphere)
            GLES20.glUniform3f(lightHandle, -0.6f, 0.8f, 1.0f)

            val maxOrbit = 1.55f
            // Orbital paths are real 3D ellipses.
            SolarBody.entries.filter { it != SolarBody.SUN }.forEach { body ->
                drawOrbit(body.orbitRadius * maxOrbit, yawRad)
            }
            SolarBody.entries.forEach { body ->
                val pos = bodyPosition(body, yawRad)
                visibleBodyTargets.add(projectPoint(pos))
                val radius = if (body == SolarBody.SUN) 0.17f else body.size * 2.5f
                drawSphere(pos[0], pos[1], pos[2], radius, body.color)
                if (body == SolarBody.SATURN) drawSaturnRing(pos[0], pos[1], pos[2], radius)
                body.moons.forEachIndexed { index, moonName ->
                    val moonPos = moonPosition(body, index, pos)
                    val moonRadius = maxOf(0.012f, radius * 0.105f)
                    drawSphere(moonPos[0], moonPos[1], moonPos[2], moonRadius, android.graphics.Color.rgb(185, 195, 210))
                    projectHit(moonPos, visibleMoonTargets, SolarSceneMoonHit(body, moonName))
                }
            }
            moonTargets = visibleMoonTargets
            bodyTargets = visibleBodyTargets
            GLES20.glDisableVertexAttribArray(positionHandle)
        }

        private fun moonPosition(body: SolarBody, index: Int, parentPos: FloatArray): FloatArray {
            val radius = if (body == SolarBody.SUN) 0.17f else body.size * 2.5f
            val orbit = radius * (2.5f + index * 0.48f)
            val phase = angles[body.ordinal] * (1.6f + index * 0.19f) + index * 1.7f
            return floatArrayOf(parentPos[0] + cos(phase) * orbit, parentPos[1] + sin(phase) * orbit * 0.35f, parentPos[2] + sin(phase * 0.7f) * orbit * 0.55f)
        }

        private fun projectPoint(pos: FloatArray): Pair<Float, Float> {
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, pos[0], pos[1], pos[2])
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            val clip = FloatArray(4)
            Matrix.multiplyMV(clip, 0, mvp, 0, floatArrayOf(0f, 0f, 0f, 1f), 0)
            if (clip[3] <= 0.05f) return Pair(Float.NaN, Float.NaN)
            return Pair((clip[0] / clip[3] * 0.5f + 0.5f) * viewportWidth, (1f - (clip[1] / clip[3] * 0.5f + 0.5f)) * viewportHeight)
        }

        private fun projectHit(pos: FloatArray, out: MutableList<Triple<Float, Float, SolarSceneMoonHit>>, hit: SolarSceneMoonHit) {
            val (sx, sy) = projectPoint(pos)
            if (sx.isFinite() && sy.isFinite()) out.add(Triple(sx, sy, hit))
        }

        private fun bodyPosition(body: SolarBody, yawRad: Float): FloatArray {
            if (body == SolarBody.SUN) return floatArrayOf(0f, 0f, 0f)
            val orbit = body.orbitRadius * 1.55f
            val a = angles[body.ordinal]
            val x = cos(a) * orbit
            val z = sin(a) * orbit
            val rx = x * cos(yawRad) - z * sin(yawRad)
            val rz = x * sin(yawRad) + z * cos(yawRad)
            return floatArrayOf(rx, sin(a * 0.7f) * 0.035f, rz)
        }

        private fun drawSphere(x: Float, y: Float, z: Float, radius: Float, color: Int) {
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, x, y, z)
            Matrix.scaleM(model, 0, radius, radius, radius)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
            GLES20.glUniform4f(colorHandle, android.graphics.Color.red(color) / 255f, android.graphics.Color.green(color) / 255f, android.graphics.Color.blue(color) / 255f, 1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)
        }

        private fun drawOrbit(radius: Float, yawRad: Float) {
            val vertices = FloatArray(96 * 3)
            for (i in 0 until 96) {
                val a = i * (Math.PI * 2.0 / 96.0).toFloat()
                val x = cos(a) * radius
                val z = sin(a) * radius
                vertices[i * 3] = x * cos(yawRad) - z * sin(yawRad)
                vertices[i * 3 + 1] = 0f
                vertices[i * 3 + 2] = x * sin(yawRad) + z * cos(yawRad)
            }
            drawLineLoop(vertices, android.graphics.Color.rgb(38, 62, 88), 0.58f)
        }

        private fun drawSaturnRing(x: Float, y: Float, z: Float, r: Float) {
            val vertices = FloatArray(120 * 3)
            for (i in 0 until 120) {
                val a = i * (Math.PI * 2.0 / 120.0).toFloat()
                vertices[i * 3] = x + cos(a) * r * 1.8f
                vertices[i * 3 + 1] = y + sin(a) * r * 0.30f
                vertices[i * 3 + 2] = z + sin(a) * r * 0.55f
            }
            drawLineLoop(vertices, android.graphics.Color.rgb(190, 165, 115), 0.95f)
        }

        private fun drawLineLoop(vertices: FloatArray, color: Int, alpha: Float) {
            val buffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buffer.put(vertices).position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, buffer)
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
            GLES20.glUniform4f(colorHandle, android.graphics.Color.red(color) / 255f, android.graphics.Color.green(color) / 255f, android.graphics.Color.blue(color) / 255f, alpha)
            GLES20.glDrawArrays(GLES20.GL_LINE_LOOP, 0, vertices.size / 3)
            sphere.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, sphere)
        }

        private fun makeSphere(slices: Int, stacks: Int): FloatArray {
            val out = ArrayList<Float>()
            for (stack in 0 until stacks) {
                val lat0 = Math.PI * (-0.5 + stack.toDouble() / stacks)
                val lat1 = Math.PI * (-0.5 + (stack + 1).toDouble() / stacks)
                for (slice in 0 until slices) {
                    val lon0 = 2.0 * Math.PI * slice / slices
                    val lon1 = 2.0 * Math.PI * (slice + 1) / slices
                    val p0 = spherePoint(lat0, lon0)
                    val p1 = spherePoint(lat1, lon0)
                    val p2 = spherePoint(lat1, lon1)
                    val p3 = spherePoint(lat0, lon1)
                    listOf(p0, p1, p2, p0, p2, p3).forEach { out.addAll(it.toList()) }
                }
            }
            return out.toFloatArray()
        }

        private fun spherePoint(lat: Double, lon: Double) = floatArrayOf(
            (cos(lat) * cos(lon)).toFloat(),
            sin(lat).toFloat(),
            (cos(lat) * sin(lon)).toFloat()
        )

        private fun linkProgram(vertex: String, fragment: String): Int {
            val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
            return GLES20.glCreateProgram().also {
                GLES20.glAttachShader(it, vs)
                GLES20.glAttachShader(it, fs)
                GLES20.glLinkProgram(it)
                val status = IntArray(1)
                GLES20.glGetProgramiv(it, GLES20.GL_LINK_STATUS, status, 0)
                check(status[0] == GLES20.GL_TRUE) { "Solar OpenGL program link failed: " + GLES20.glGetProgramInfoLog(it) }
                GLES20.glDeleteShader(vs)
                GLES20.glDeleteShader(fs)
            }
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) { "Solar OpenGL shader compile failed: " + GLES20.glGetShaderInfoLog(shader) }
            return shader
        }
    }
}
