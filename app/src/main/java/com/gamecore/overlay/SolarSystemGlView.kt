package com.gamecore.overlay

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLUtils
import com.gamecore.R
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

    private val sceneRenderer = SceneRenderer(context.applicationContext)
    init {
        setEGLContextClientVersion(2)
        setRenderer(sceneRenderer)
        renderMode = RENDERMODE_CONTINUOUSLY
        preserveEGLContextOnPause = true
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    fun updateCamera(yaw: Float, pitch: Float, zoom: Float, focus: SolarBody?, progress: Float, focusMoon: String? = null, rotationPaused: Boolean = false, rotationSpeed: Float = 1f, travelFrom: SolarBody? = null, travelTo: SolarBody? = null, travelProgress: Float = 0f, bodyRotation: Float = 0f) {
        sceneRenderer.update(yaw, pitch, zoom, focus, progress, focusMoon, rotationPaused, rotationSpeed, travelFrom, travelTo, travelProgress, bodyRotation)
    }

    fun hitTestMoon(x: Float, y: Float): SolarSceneMoonHit? = sceneRenderer.hitTestMoon(x, y)

    fun projectedBodyPositions(): List<Pair<Float, Float>> = sceneRenderer.projectedBodyPositions()

    fun projectedStarLabels(): List<Pair<String, Pair<Float, Float>>> = sceneRenderer.projectedStarLabels()

    private class SceneRenderer(private val appContext: Context) : Renderer {
        @Volatile private var yaw = 0f
        @Volatile private var pitch = 0.82f
        @Volatile private var zoom = 1f
        @Volatile private var focusOrdinal = -1
        @Volatile private var focusProgress = 0f
        @Volatile private var focusMoonName: String? = null
        @Volatile private var rotationPaused = false
        @Volatile private var rotationSpeed = 1f
        @Volatile private var travelFromOrdinal = -1
        @Volatile private var travelToOrdinal = -1
        @Volatile private var travelProgress = 0f
        @Volatile private var focusedBodyRotation = 0f
        @Volatile private var moonTargets: List<Triple<Float, Float, SolarSceneMoonHit>> = emptyList()
        @Volatile private var bodyTargets: List<Pair<Float, Float>> = emptyList()
        @Volatile private var starTargets: List<Pair<String, Pair<Float, Float>>> = emptyList()
        private val namedStars = listOf(
            Triple("Betelgeuse", 88.79f, 7.41f),
            Triple("Bellatrix", 81.28f, 6.35f),
            Triple("Mintaka", 83.00f, -0.30f),
            Triple("Alnilam", 84.05f, -1.20f),
            Triple("Alnitak", 85.19f, -1.94f),
            Triple("Saiph", 86.94f, -9.67f),
            Triple("Rigel", 78.63f, -8.20f)
        )
        private var viewportWidth = 1
        private var viewportHeight = 1

        private var program = 0
        private var positionHandle = 0
        private var mvpHandle = 0
        private var colorHandle = 0
        private var lightHandle = 0
        private var uvHandle = 0
        private var textureHandle = 0
        private var useTextureHandle = 0
        private var emissiveHandle = 0
        private var pointSizeHandle = 0
        private val starLightHandles = IntArray(3)
        private lateinit var sphere: FloatBuffer
        private lateinit var sphereUv: FloatBuffer
        private val planetTextures = IntArray(SolarBody.entries.size)
        private val moonTextureCache = HashMap<String, Int>()
        private var selectedMoonTextureName: String? = null
        private var selectedMoonTextureId = 0
        private var saturnRingTexture = 0
        private var vertexCount = 0
        private val projection = FloatArray(16)
        private val view = FloatArray(16)
        private val model = FloatArray(16)
        private val vp = FloatArray(16)
        private val mvp = FloatArray(16)
        private val target = FloatArray(3)
        private val barycenterOffset = FloatArray(3)
        private val sunWorldPosition = FloatArray(3)
        private val angles = FloatArray(SolarBody.entries.size) { it * 0.9f }
        private var lastNs = 0L

        fun update(y: Float, p: Float, z: Float, body: SolarBody?, progress: Float, moon: String?, paused: Boolean, speed: Float, travelFrom: SolarBody?, travelTo: SolarBody?, travelT: Float, bodyRotation: Float) {
            yaw = y
            pitch = p
            zoom = z
            focusOrdinal = body?.ordinal ?: -1
            focusProgress = progress.coerceIn(0f, 1f)
            focusMoonName = moon
            rotationPaused = paused
            rotationSpeed = speed.coerceIn(0.25f, 8f)
            travelFromOrdinal = travelFrom?.ordinal ?: -1
            travelToOrdinal = travelTo?.ordinal ?: -1
            travelProgress = travelT.coerceIn(0f, 1f)
            focusedBodyRotation = bodyRotation
        }

        fun projectedBodyPositions(): List<Pair<Float, Float>> = bodyTargets

        fun projectedStarLabels(): List<Pair<String, Pair<Float, Float>>> = starTargets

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
                precision mediump float;
                uniform mat4 uMvp;
                uniform float uPointSize;
                attribute vec3 aPosition;
                attribute vec2 aTexCoord;
                varying vec3 vNormal;
                varying vec2 vUv;
                void main() {
                    vNormal = normalize(aPosition);
                    vUv = aTexCoord;
                    gl_Position = uMvp * vec4(aPosition, 1.0);
                    gl_PointSize = uPointSize;
                }
            """.trimIndent()
            val fragment = """
                precision mediump float;
                uniform vec4 uColor;
                uniform vec3 uLight;
                uniform sampler2D uTexture;
                uniform float uUseTexture;
                uniform float uEmissive;
                uniform float uPointSize;
                uniform vec3 uStarLight0;
                uniform vec3 uStarLight1;
                uniform vec3 uStarLight2;
                varying vec3 vNormal;
                varying vec2 vUv;
                void main() {
                    vec4 texel = texture2D(uTexture, vUv);
                    vec3 base = mix(uColor.rgb, texel.rgb, uUseTexture);
                    float alpha = mix(uColor.a, texel.a, uUseTexture);
                    float diffuse = max(dot(normalize(vNormal), normalize(uLight)), 0.0);
                    // Sun is the only directional light: the unlit hemisphere stays in shadow.
                    vec3 n = normalize(vNormal);
                    float starlight = max(dot(n, normalize(uStarLight0)), 0.0) * 0.035
                                    + max(dot(n, normalize(uStarLight1)), 0.0) * 0.025
                                    + max(dot(n, normalize(uStarLight2)), 0.0) * 0.020;
                    float shade = mix(0.12 + diffuse * 0.95 + starlight, 1.0, uEmissive);
                    if (uPointSize > 1.0 && distance(gl_PointCoord, vec2(0.5)) > 0.5) discard;
                    gl_FragColor = vec4(base * shade, alpha);
                }
            """.trimIndent()
            program = linkProgram(vertex, fragment)
            positionHandle = GLES20.glGetAttribLocation(program, "aPosition")
            uvHandle = GLES20.glGetAttribLocation(program, "aTexCoord")
            mvpHandle = GLES20.glGetUniformLocation(program, "uMvp")
            colorHandle = GLES20.glGetUniformLocation(program, "uColor")
            lightHandle = GLES20.glGetUniformLocation(program, "uLight")
            textureHandle = GLES20.glGetUniformLocation(program, "uTexture")
            useTextureHandle = GLES20.glGetUniformLocation(program, "uUseTexture")
            emissiveHandle = GLES20.glGetUniformLocation(program, "uEmissive")
            pointSizeHandle = GLES20.glGetUniformLocation(program, "uPointSize")
            for (i in 0..2) starLightHandles[i] = GLES20.glGetUniformLocation(program, "uStarLight$i")
            val mesh = makeSphere(48, 32)
            vertexCount = mesh.first.size / 3
            sphere = ByteBuffer.allocateDirect(mesh.first.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            sphere.put(mesh.first).position(0)
            sphereUv = ByteBuffer.allocateDirect(mesh.second.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            sphereUv.put(mesh.second).position(0)
            loadPlanetTextures()
            saturnRingTexture = loadTexture(R.raw.tex_saturn_ring, 2)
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
            if (!rotationPaused) {
                SolarBody.entries.forEach { body ->
                    if (body != SolarBody.SUN) angles[body.ordinal] += body.orbitSpeed * dt * rotationSpeed
                }
            }

            val yawRad = Math.toRadians(yaw.toDouble()).toFloat()
            val pitchRad = Math.toRadians(pitch.toDouble()).toFloat()
            updateBarycenter(yawRad)
            val selected = SolarBody.entries.getOrNull(focusOrdinal)
            val selectedPos = selected?.let { bodyPosition(it, yawRad) } ?: floatArrayOf(0f, 0f, 0f)
            val travelFrom = SolarBody.entries.getOrNull(travelFromOrdinal)
            val travelTo = SolarBody.entries.getOrNull(travelToOrdinal)
            val travelPos = if (travelFrom != null && travelTo != null) {
                val fromPos = bodyPosition(travelFrom, yawRad)
                val toPos = bodyPosition(travelTo, yawRad)
                floatArrayOf(
                    fromPos[0] + (toPos[0] - fromPos[0]) * travelProgress,
                    fromPos[1] + (toPos[1] - fromPos[1]) * travelProgress,
                    fromPos[2] + (toPos[2] - fromPos[2]) * travelProgress
                )
            } else null
            val moonIndex = selected?.moons?.indexOf(focusMoonName) ?: -1
            val focusPos = travelPos ?: if (selected != null && moonIndex >= 0) moonPosition(selected, moonIndex, selectedPos) else selectedPos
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
            val activeMoonTexture = moonTextureFor(focusMoonName)

            GLES20.glUseProgram(program)
            GLES20.glEnableVertexAttribArray(positionHandle)
            GLES20.glEnableVertexAttribArray(uvHandle)
            sphere.position(0)
            sphereUv.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, sphere)
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 8, sphereUv)

            val maxOrbit = 1.55f
            drawStarField()
            drawConstellationLines(yawRad)
            starTargets = namedStars.map { star -> star.first to projectPoint(starWorldPosition(star.second, star.third)) }
            // Decorative, non-interactive belts use the same overview-to-AU camera scaling as planets.
            val focusedRadius = kotlin.math.sqrt(focusPos[0] * focusPos[0] + focusPos[2] * focusPos[2])
            val mainInner = 0.84f + (2.1f * 0.15f - 0.84f) * focusProgress
            val mainOuter = 1.00f + (3.3f * 0.15f - 1.00f) * focusProgress
            val kuiperInner = 1.78f + (30f * 0.15f - 1.78f) * focusProgress
            val kuiperOuter = 2.18f + (50f * 0.15f - 2.18f) * focusProgress
            val mainAlpha = if (focusProgress < 0.05f) 0.95f else
                (0.95f * kotlin.math.exp(-kotlin.math.abs(focusedRadius - (mainInner + mainOuter) * 0.5f) * 0.55f)).coerceIn(0.16f, 0.95f)
            val kuiperAlpha = if (focusProgress < 0.05f) 0.72f else
                (0.72f * kotlin.math.exp(-kotlin.math.abs(focusedRadius - (kuiperInner + kuiperOuter) * 0.5f) * 0.22f)).coerceIn(0.12f, 0.72f)
            drawAsteroidBelt(mainInner, mainOuter, 420, yawRad, mainAlpha)
            drawAsteroidBelt(kuiperInner, kuiperOuter, 560, yawRad, kuiperAlpha)
            // Orbital paths are real 3D ellipses.
            SolarBody.entries.filter { it != SolarBody.SUN }.forEach { body ->
                drawOrbit(renderedOrbitRadius(body), body.orbitalEccentricity, yawRad)
            }
            SolarBody.entries.forEach { body ->
                val pos = bodyPosition(body, yawRad)
                visibleBodyTargets.add(projectPoint(pos))
                // Compressed real-diameter scale keeps all bodies visible in the scene.
                val radius = body.size
                drawSphere(pos[0], pos[1], pos[2], radius, body.color, planetTextures[body.ordinal], body == SolarBody.SUN, if (body.ordinal == focusOrdinal && focusProgress > 0.7f) focusedBodyRotation else 0f)
                if (body == SolarBody.SATURN) drawSaturnRing(pos[0], pos[1], pos[2], radius)
                body.moons.forEachIndexed { index, moonName ->
                    val moonPos = moonPosition(body, index, pos)
                    val moonRadius = maxOf(0.012f, radius * 0.105f)
                    val moonTexture = if (focusMoonName == moonName) activeMoonTexture else 0
                    drawSphere(moonPos[0], moonPos[1], moonPos[2], moonRadius, android.graphics.Color.rgb(185, 195, 210), moonTexture)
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

        private fun renderedOrbitRadius(body: SolarBody): Float {
            val overviewRadius = body.orbitRadius * 1.55f
            val distanceScaledForCloseView = body.semiMajorAxisAu * 0.15f
            return overviewRadius + (distanceScaledForCloseView - overviewRadius) * focusProgress
        }

        private fun updateBarycenter(yawRad: Float) {
            var weightedX = 0.0
            var weightedY = 0.0
            var weightedZ = 0.0
            var totalMass = SolarBody.SUN.massKg
            SolarBody.entries.forEach { body ->
                if (body == SolarBody.SUN) return@forEach
                val position = heliocentricPosition(body, yawRad)
                val mass = body.massKg
                weightedX += position[0] * mass
                weightedY += position[1] * mass
                weightedZ += position[2] * mass
                totalMass += mass
            }
            barycenterOffset[0] = (-weightedX / totalMass).toFloat()
            barycenterOffset[1] = (-weightedY / totalMass).toFloat()
            barycenterOffset[2] = (-weightedZ / totalMass).toFloat()
            barycenterOffset.copyInto(sunWorldPosition)
        }

        private fun heliocentricPosition(body: SolarBody, yawRad: Float): FloatArray {
            if (body == SolarBody.SUN) return floatArrayOf(0f, 0f, 0f)
            val a = angles[body.ordinal]
            val eccentricity = body.orbitalEccentricity
            val orbit = renderedOrbitRadius(body) * (1f - eccentricity * eccentricity) /
                (1f + eccentricity * cos(a))
            val x = cos(a) * orbit
            val z = sin(a) * orbit
            val rx = x * cos(yawRad) - z * sin(yawRad)
            val rz = x * sin(yawRad) + z * cos(yawRad)
            return floatArrayOf(rx, sin(a * 0.7f) * 0.035f, rz)
        }

        private fun bodyPosition(body: SolarBody, yawRad: Float): FloatArray {
            val heliocentric = heliocentricPosition(body, yawRad)
            return floatArrayOf(
                heliocentric[0] + barycenterOffset[0],
                heliocentric[1] + barycenterOffset[1],
                heliocentric[2] + barycenterOffset[2]
            )
        }

        private fun drawSphere(x: Float, y: Float, z: Float, radius: Float, color: Int, textureId: Int = 0, emissive: Boolean = false, rotationDegrees: Float = 0f) {
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, x, y, z)
            if (rotationDegrees != 0f) Matrix.rotateM(model, 0, rotationDegrees, 0f, 1f, 0f)
            Matrix.scaleM(model, 0, radius, radius, radius)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
            // Direction from this body's surface toward the Sun at the origin.
            val lightX = sunWorldPosition[0] - x
            val lightY = sunWorldPosition[1] - y
            val lightZ = sunWorldPosition[2] - z
            val lightLength = kotlin.math.sqrt(lightX * lightX + lightY * lightY + lightZ * lightZ).coerceAtLeast(0.0001f)
            GLES20.glUniform3f(lightHandle, lightX / lightLength, lightY / lightLength, lightZ / lightLength)
            val starPositions = arrayOf(
                floatArrayOf(-5.2f, 3.1f, -4.4f),
                floatArrayOf(4.8f, 2.7f, 5.0f),
                floatArrayOf(3.6f, -4.2f, -5.1f)
            )
            starPositions.forEachIndexed { index, star ->
                val sx = star[0] - x; val sy = star[1] - y; val sz = star[2] - z
                val len = kotlin.math.sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(0.0001f)
                GLES20.glUniform3f(starLightHandles[index], sx / len, sy / len, sz / len)
            }
            GLES20.glUniform1f(pointSizeHandle, 1f)
            GLES20.glUniform4f(colorHandle, android.graphics.Color.red(color) / 255f, android.graphics.Color.green(color) / 255f, android.graphics.Color.blue(color) / 255f, 1f)
            GLES20.glUniform1f(useTextureHandle, if (textureId != 0) 1f else 0f)
            GLES20.glUniform1f(emissiveHandle, if (emissive) 1f else 0f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)
        }

        private fun loadPlanetTextures() {
            val resources = intArrayOf(
                R.raw.tex_sun, R.raw.tex_mercury, R.raw.tex_venus, R.raw.tex_earth,
                R.raw.tex_mars, R.raw.tex_jupiter, R.raw.tex_saturn, R.raw.tex_uranus,
                R.raw.tex_neptune, R.raw.tex_pluto, R.raw.tex_eris, R.raw.tex_haumea,
                R.raw.tex_makemake
            )
            resources.forEachIndexed { index, resourceId ->
                planetTextures[index] = loadTexture(resourceId, 2)
            }
        }

        private fun moonTextureFor(name: String?): Int {
            if (name == null) {
                if (selectedMoonTextureId != 0) GLES20.glDeleteTextures(1, intArrayOf(selectedMoonTextureId), 0)
                selectedMoonTextureId = 0
                selectedMoonTextureName = null
                return 0
            }
            if (selectedMoonTextureName == name) return selectedMoonTextureId
            if (selectedMoonTextureId != 0) GLES20.glDeleteTextures(1, intArrayOf(selectedMoonTextureId), 0)
            selectedMoonTextureName = name
            val resourceId = when (name.lowercase()) {
                "moon" -> R.raw.tex_moon
                "phobos" -> R.raw.tex_phobos
                "deimos" -> R.raw.tex_deimos
                "io" -> R.raw.tex_io
                "europa" -> R.raw.tex_europa
                "ganymede" -> R.raw.tex_ganymede
                "callisto" -> R.raw.tex_callisto
                "titan" -> R.raw.tex_titan
                "triton" -> R.raw.tex_triton
                else -> 0
            }
            selectedMoonTextureId = if (resourceId != 0) loadTexture(resourceId, 4) else 0
            return selectedMoonTextureId
        }

        private fun loadTexture(resourceId: Int, sampleSize: Int): Int {
            val options = BitmapFactory.Options().apply {
                inScaled = false
                inSampleSize = sampleSize
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            val bitmap = runCatching { BitmapFactory.decodeResource(appContext.resources, resourceId, options) }.getOrNull() ?: return 0
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            if (ids[0] == 0) {
                bitmap.recycle()
                return 0
            }
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            bitmap.recycle()
            return ids[0]
        }

        private fun drawStarField() {
            val count = 220
            val vertices = FloatArray(count * 3)
            val golden = Math.PI * (3.0 - kotlin.math.sqrt(5.0))
            for (i in 0 until count) {
                val y = 1f - 2f * (i + 0.5f) / count
                val ring = kotlin.math.sqrt(1f - y * y)
                val angle = golden * i
                val distance = 7.0f + (i % 9) * 0.42f
                vertices[i * 3] = (kotlin.math.cos(angle) * ring * distance).toFloat()
                vertices[i * 3 + 1] = y * distance
                vertices[i * 3 + 2] = (kotlin.math.sin(angle) * ring * distance).toFloat()
            }
            drawPointCloud(vertices, android.graphics.Color.rgb(205, 220, 255), 2.0f, 1f)
            val bright = FloatArray(namedStars.size * 3)
            namedStars.forEachIndexed { index, star ->
                val pos = starWorldPosition(star.second, star.third)
                bright[index * 3] = pos[0]
                bright[index * 3 + 1] = pos[1]
                bright[index * 3 + 2] = pos[2]
            }
            drawPointCloud(bright, android.graphics.Color.rgb(205, 230, 255), 3.6f, 1f)
        }

        private fun starWorldPosition(raDegrees: Float, decDegrees: Float): FloatArray {
            val ra = Math.toRadians(raDegrees.toDouble())
            val dec = Math.toRadians(decDegrees.toDouble())
            val radius = 7.55f
            val cosDec = kotlin.math.cos(dec).toFloat()
            return floatArrayOf(
                (kotlin.math.cos(ra) * cosDec * radius).toFloat(),
                (kotlin.math.sin(dec) * radius).toFloat(),
                (-kotlin.math.sin(ra) * cosDec * radius).toFloat()
            )
        }

        private fun drawConstellationLines(yawRad: Float) {
            // Orion's familiar outline and three-star belt; decorative lines stay separate from orbits.
            val links = arrayOf(0 to 1, 1 to 2, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 2, 2 to 4)
            val vertices = FloatArray(links.size * 6)
            links.forEachIndexed { index, link ->
                val a = starWorldPosition(namedStars[link.first].second, namedStars[link.first].third)
                val b = starWorldPosition(namedStars[link.second].second, namedStars[link.second].third)
                val offset = index * 6
                for (axis in 0..2) {
                    vertices[offset + axis] = a[axis]
                    vertices[offset + 3 + axis] = b[axis]
                }
            }
            drawLineSegments(vertices, android.graphics.Color.rgb(115, 175, 235), 0.88f)
        }

        private fun drawLineSegments(vertices: FloatArray, color: Int, alpha: Float) {
            val buffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buffer.put(vertices).position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, buffer)
            GLES20.glDisableVertexAttribArray(uvHandle)
            GLES20.glUniform1f(useTextureHandle, 0f)
            GLES20.glUniform1f(emissiveHandle, 1f)
            GLES20.glUniform1f(pointSizeHandle, 1f)
            GLES20.glUniform4f(colorHandle, android.graphics.Color.red(color) / 255f, android.graphics.Color.green(color) / 255f, android.graphics.Color.blue(color) / 255f, alpha)
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
            GLES20.glLineWidth(1.7f)
            GLES20.glDrawArrays(GLES20.GL_LINES, 0, vertices.size / 3)
            sphere.position(0); sphereUv.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, sphere)
            GLES20.glEnableVertexAttribArray(uvHandle)
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 8, sphereUv)
        }

        /** Decorative debris only: these points are deliberately excluded from hit testing. */
        private fun drawAsteroidBelt(inner: Float, outer: Float, count: Int, yawRad: Float, alpha: Float) {
            val vertices = FloatArray(count * 3)
            for (i in 0 until count) {
                val angle = i * 2.3999632f
                val fraction = ((i * 73) % count).toFloat() / count
                val radius = inner + (outer - inner) * fraction
                val x = kotlin.math.cos(angle) * radius
                val z = kotlin.math.sin(angle) * radius
                vertices[i * 3] = x * kotlin.math.cos(yawRad) - z * kotlin.math.sin(yawRad)
                vertices[i * 3 + 1] = kotlin.math.sin(i * 1.71f) * 0.018f
                vertices[i * 3 + 2] = x * kotlin.math.sin(yawRad) + z * kotlin.math.cos(yawRad)
            }
            drawPointCloud(vertices, android.graphics.Color.rgb(145, 132, 118), 1.55f, alpha)
        }

        private fun drawPointCloud(vertices: FloatArray, color: Int, pointSize: Float, alpha: Float) {
            val buffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buffer.put(vertices).position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, buffer)
            GLES20.glDisableVertexAttribArray(uvHandle)
            GLES20.glUniform1f(useTextureHandle, 0f)
            GLES20.glUniform1f(emissiveHandle, 1f)
            GLES20.glUniform1f(pointSizeHandle, pointSize)
            GLES20.glUniform4f(colorHandle, android.graphics.Color.red(color) / 255f, android.graphics.Color.green(color) / 255f, android.graphics.Color.blue(color) / 255f, alpha)
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, vertices.size / 3)
            GLES20.glUniform1f(pointSizeHandle, 1f)
            sphere.position(0); sphereUv.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, sphere)
            GLES20.glEnableVertexAttribArray(uvHandle)
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 8, sphereUv)
        }

        private fun drawOrbit(semiMajorRenderRadius: Float, eccentricity: Float, yawRad: Float) {
            val vertices = FloatArray(96 * 3)
            for (i in 0 until 96) {
                val a = i * (Math.PI * 2.0 / 96.0).toFloat()
                val radius = semiMajorRenderRadius * (1f - eccentricity * eccentricity) /
                    (1f + eccentricity * cos(a))
                val x = cos(a) * radius
                val z = sin(a) * radius
                vertices[i * 3] = x * cos(yawRad) - z * sin(yawRad) + barycenterOffset[0]
                vertices[i * 3 + 1] = barycenterOffset[1]
                vertices[i * 3 + 2] = x * sin(yawRad) + z * cos(yawRad) + barycenterOffset[2]
            }
            drawLineLoop(vertices, android.graphics.Color.rgb(38, 62, 88), 0.58f)
        }

        private fun drawSaturnRing(x: Float, y: Float, z: Float, r: Float) {
            val segments = 120
            val vertices = FloatArray((segments + 1) * 2 * 3)
            val uvs = FloatArray((segments + 1) * 2 * 2)
            for (i in 0..segments) {
                val a = i * (Math.PI * 2.0 / segments).toFloat()
                for (layer in 0..1) {
                    val radial = if (layer == 0) 1.30f else 2.45f
                    val index = (i * 2 + layer)
                    vertices[index * 3] = x + cos(a) * r * radial
                    vertices[index * 3 + 1] = y + sin(a) * r * radial * 0.18f
                    vertices[index * 3 + 2] = z + sin(a) * r * radial * 0.72f
                    uvs[index * 2] = i.toFloat() / segments
                    uvs[index * 2 + 1] = layer.toFloat()
                }
            }
            val vertexBuffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            vertexBuffer.put(vertices).position(0)
            val uvBuffer = ByteBuffer.allocateDirect(uvs.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            uvBuffer.put(uvs).position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, vertexBuffer)
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 8, uvBuffer)
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
            GLES20.glUniform4f(colorHandle, 1f, 1f, 1f, 1f)
            GLES20.glUniform1f(useTextureHandle, if (saturnRingTexture != 0) 1f else 0f)
            GLES20.glUniform1f(emissiveHandle, 0f)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, saturnRingTexture)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, (segments + 1) * 2)
            sphere.position(0); sphereUv.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, sphere)
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 8, sphereUv)
        }

        private fun drawLineLoop(vertices: FloatArray, color: Int, alpha: Float) {
            val buffer = ByteBuffer.allocateDirect(vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buffer.put(vertices).position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, buffer)
            GLES20.glDisableVertexAttribArray(uvHandle)
            GLES20.glUniform1f(useTextureHandle, 0f)
            GLES20.glUniform1f(emissiveHandle, 0f)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvp, 0)
            GLES20.glUniform4f(colorHandle, android.graphics.Color.red(color) / 255f, android.graphics.Color.green(color) / 255f, android.graphics.Color.blue(color) / 255f, alpha)
            GLES20.glDrawArrays(GLES20.GL_LINE_LOOP, 0, vertices.size / 3)
            sphere.position(0); sphereUv.position(0)
            GLES20.glVertexAttribPointer(positionHandle, 3, GLES20.GL_FLOAT, false, 12, sphere)
            GLES20.glEnableVertexAttribArray(uvHandle)
            GLES20.glVertexAttribPointer(uvHandle, 2, GLES20.GL_FLOAT, false, 8, sphereUv)
        }

        private fun makeSphere(slices: Int, stacks: Int): Pair<FloatArray, FloatArray> {
            val out = ArrayList<Float>()
            val uvOut = ArrayList<Float>()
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
                    val vertices = listOf(
                        p0 to floatArrayOf(slice.toFloat() / slices, 1f - stack.toFloat() / stacks),
                        p1 to floatArrayOf(slice.toFloat() / slices, 1f - (stack + 1).toFloat() / stacks),
                        p2 to floatArrayOf((slice + 1).toFloat() / slices, 1f - (stack + 1).toFloat() / stacks),
                        p0 to floatArrayOf(slice.toFloat() / slices, 1f - stack.toFloat() / stacks),
                        p2 to floatArrayOf((slice + 1).toFloat() / slices, 1f - (stack + 1).toFloat() / stacks),
                        p3 to floatArrayOf((slice + 1).toFloat() / slices, 1f - stack.toFloat() / stacks)
                    )
                    vertices.forEach { (position, uv) ->
                        out.addAll(position.toList())
                        uvOut.addAll(uv.toList())
                    }
                }
            }
            return out.toFloatArray() to uvOut.toFloatArray()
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
