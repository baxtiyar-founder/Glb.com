package com.karoq.vehicle

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.random.Random

/**
 * OpenGL ES 3.0 zarrachalar tizimi:
 * 1. Drift paytida shinalar tagidan chiqadigan oq tutun (Tire Smoke)
 * 2. Gaz bosilganda glushiteldan chiqadigan oq shaffofroq tutun (Exhaust Smoke)
 * 3. Tezlanish va uzatma almashganda glushiteldan chiqadigan olovli chaqnash (Backfire Flame)
 */
class ParticleEffectsRenderer {

    enum class Kind(val code: Float) {
        TIRE_SMOKE(0f),
        EXHAUST_SMOKE(1f),
        BACKFIRE_FLAME(2f)
    }

    private data class Particle(
        var active: Boolean = false,
        var kind: Kind = Kind.EXHAUST_SMOKE,
        var x: Float = 0f,
        var y: Float = 0f,
        var z: Float = 0f,
        var vx: Float = 0f,
        var vy: Float = 0f,
        var vz: Float = 0f,
        var age: Float = 0f,
        var maxLife: Float = 1f,
        var startSize: Float = 0.2f,
        var endSize: Float = 1.0f,
        var startAlpha: Float = 0.5f
    )

    private val maxParticles = 420
    private val particles = Array(maxParticles) { Particle() }
    private var cursor = 0

    // Har bir zarracha uchun: x, y, z, size, alpha, kind (6 float)
    private val floatsPerParticle = 6
    private val vertexArray = FloatArray(maxParticles * floatsPerParticle)
    private val vertexBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(vertexArray.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

    private var programId = 0
    private var uViewProjLoc = -1
    private var uScreenHeightLoc = -1
    private var vboId = 0
    private var vaoId = 0

    fun initGl() {
        val vs = """
            #version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in float aSize;
            layout(location = 2) in float aAlpha;
            layout(location = 3) in float aKind;
            uniform mat4 uViewProj;
            uniform float uScreenHeight;
            out float vAlpha;
            out float vKind;
            void main() {
                vec4 clip = uViewProj * vec4(aPos, 1.0);
                gl_Position = clip;
                float dist = max(0.6, clip.w);
                gl_PointSize = clamp((aSize * uScreenHeight) / dist, 3.0, 220.0);
                vAlpha = aAlpha;
                vKind = aKind;
            }
        """.trimIndent()

        val fs = """
            #version 300 es
            precision mediump float;
            in float vAlpha;
            in float vKind;
            out vec4 fragColor;
            void main() {
                vec2 p = gl_PointCoord * 2.0 - 1.0;
                float r2 = dot(p, p);
                if (r2 > 1.0) discard;
                float soft = exp(-r2 * 2.8);
                if (vKind > 1.5) {
                    // Backfire olovli chaqnash (ko'k-oq o'zak va to'q sariq olov)
                    vec3 core = vec3(0.75, 0.90, 1.0);
                    vec3 flame = vec3(1.0, 0.42, 0.08);
                    vec3 col = mix(flame, core, exp(-r2 * 5.0));
                    fragColor = vec4(col, soft * vAlpha);
                } else if (vKind > 0.5) {
                    // Glushitel oq shaffofroq tutun
                    vec3 smoke = vec3(0.92, 0.94, 0.97);
                    fragColor = vec4(smoke, soft * vAlpha * 0.65);
                } else {
                    // Drift shina oq quyuq tutun
                    vec3 tireSmoke = vec3(0.95, 0.96, 0.98);
                    fragColor = vec4(tireSmoke, soft * vAlpha);
                }
            }
        """.trimIndent()

        programId = compileProgram(vs, fs)
        uViewProjLoc = GLES30.glGetUniformLocation(programId, "uViewProj")
        uScreenHeightLoc = GLES30.glGetUniformLocation(programId, "uScreenHeight")

        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        vaoId = vaos[0]
        vboId = vbos[0]

        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertexArray.size * 4, null, GLES30.GL_DYNAMIC_DRAW)

        val stride = floatsPerParticle * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, stride, 16)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 20)
        GLES30.glBindVertexArray(0)
    }

    fun emitTireSmoke(x: Float, y: Float, z: Float, intensity: Float) {
        if (intensity < 0.25f) return
        val count = if (intensity > 0.7f) 2 else 1
        repeat(count) {
            spawn(
                kind = Kind.TIRE_SMOKE,
                x = x + randRange(-0.14f, 0.14f),
                y = y + 0.08f,
                z = z + randRange(-0.14f, 0.14f),
                vx = randRange(-0.6f, 0.6f),
                vy = randRange(0.45f, 1.25f),
                vz = randRange(-0.6f, 0.6f),
                maxLife = randRange(0.75f, 1.35f),
                startSize = 0.35f,
                endSize = 1.45f + intensity * 0.9f,
                startAlpha = (0.28f + intensity * 0.42f).coerceIn(0.1f, 0.72f)
            )
        }
    }

    fun emitExhaustSmoke(x: Float, y: Float, z: Float, dirX: Float, dirZ: Float, intensity: Float) {
        if (Random.nextFloat() > (0.35f + intensity * 0.65f)) return
        val speed = 1.4f + intensity * 2.8f
        spawn(
            kind = Kind.EXHAUST_SMOKE,
            x = x + randRange(-0.03f, 0.03f),
            y = y + randRange(-0.02f, 0.02f),
            z = z + randRange(-0.03f, 0.03f),
            vx = dirX * speed + randRange(-0.22f, 0.22f),
            vy = randRange(0.18f, 0.55f),
            vz = dirZ * speed + randRange(-0.22f, 0.22f),
            maxLife = randRange(0.55f, 1.05f),
            startSize = 0.14f,
            endSize = 0.55f + intensity * 0.45f,
            startAlpha = (0.14f + intensity * 0.26f).coerceIn(0.08f, 0.42f)
        )
    }

    fun emitBackfireFlame(x: Float, y: Float, z: Float, dirX: Float, dirZ: Float, intensity: Float) {
        if (intensity < 0.15f) return
        repeat(4) {
            val speed = 4.5f + intensity * 5.0f
            spawn(
                kind = Kind.BACKFIRE_FLAME,
                x = x + randRange(-0.025f, 0.025f),
                y = y + randRange(-0.02f, 0.02f),
                z = z + randRange(-0.025f, 0.025f),
                vx = dirX * speed + randRange(-0.35f, 0.35f),
                vy = randRange(-0.15f, 0.25f),
                vz = dirZ * speed + randRange(-0.35f, 0.35f),
                maxLife = randRange(0.07f, 0.14f),
                startSize = 0.28f * intensity,
                endSize = 0.06f,
                startAlpha = 0.95f * intensity
            )
        }
    }

    private fun spawn(
        kind: Kind,
        x: Float, y: Float, z: Float,
        vx: Float, vy: Float, vz: Float,
        maxLife: Float,
        startSize: Float,
        endSize: Float,
        startAlpha: Float
    ) {
        val p = particles[cursor]
        cursor = (cursor + 1) % maxParticles
        p.active = true
        p.kind = kind
        p.x = x
        p.y = y
        p.z = z
        p.vx = vx
        p.vy = vy
        p.vz = vz
        p.age = 0f
        p.maxLife = maxLife
        p.startSize = startSize
        p.endSize = endSize
        p.startAlpha = startAlpha
    }

    fun updateAndDraw(dt: Float, viewProjMatrix: FloatArray, screenHeightPx: Float) {
        var smokeCount = 0
        var flameCount = 0

        for (p in particles) {
            if (!p.active) continue
            p.age += dt
            if (p.age >= p.maxLife) {
                p.active = false
                continue
            }
            val drag = if (p.kind == Kind.BACKFIRE_FLAME) 0.85f else 0.95f
            p.vx *= drag
            p.vz *= drag
            if (p.kind != Kind.BACKFIRE_FLAME) {
                p.vy += 0.28f * dt
            }
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.z += p.vz * dt
        }

        // 1-pass: Tutun (Normal Alpha Blending)
        var offset = 0
        for (p in particles) {
            if (!p.active || p.kind == Kind.BACKFIRE_FLAME) continue
            val t = (p.age / p.maxLife).coerceIn(0f, 1f)
            val size = p.startSize + (p.endSize - p.startSize) * t
            val alpha = p.startAlpha * (1f - t) * (1f - t * 0.35f)
            vertexArray[offset++] = p.x
            vertexArray[offset++] = p.y
            vertexArray[offset++] = p.z
            vertexArray[offset++] = size
            vertexArray[offset++] = alpha
            vertexArray[offset++] = p.kind.code
            smokeCount++
        }

        val flameStartIdx = smokeCount
        for (p in particles) {
            if (!p.active || p.kind != Kind.BACKFIRE_FLAME) continue
            val t = (p.age / p.maxLife).coerceIn(0f, 1f)
            val size = p.startSize + (p.endSize - p.startSize) * t
            val alpha = p.startAlpha * (1f - t)
            vertexArray[offset++] = p.x
            vertexArray[offset++] = p.y
            vertexArray[offset++] = p.z
            vertexArray[offset++] = size
            vertexArray[offset++] = alpha
            vertexArray[offset++] = p.kind.code
            flameCount++
        }

        val total = smokeCount + flameCount
        if (total == 0) return

        vertexBuffer.clear()
        vertexBuffer.put(vertexArray, 0, total * floatsPerParticle)
        vertexBuffer.position(0)

        GLES30.glUseProgram(programId)
        GLES30.glUniformMatrix4fv(uViewProjLoc, 1, false, viewProjMatrix, 0)
        GLES30.glUniform1f(uScreenHeightLoc, screenHeightPx)

        GLES30.glBindVertexArray(vaoId)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboId)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, total * floatsPerParticle * 4, vertexBuffer)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)

        if (smokeCount > 0) {
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, smokeCount)
        }
        if (flameCount > 0) {
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
            GLES30.glDrawArrays(GLES30.GL_POINTS, flameStartIdx, flameCount)
        }

        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
    }

    private fun randRange(minV: Float, maxV: Float): Float =
        minV + Random.nextFloat() * (maxV - minV)

    private fun compileProgram(vsSrc: String, fsSrc: String): Int {
        val vs = GLES30.glCreateShader(GLES30.GL_VERTEX_SHADER).also {
            GLES30.glShaderSource(it, vsSrc)
            GLES30.glCompileShader(it)
        }
        val fs = GLES30.glCreateShader(GLES30.GL_FRAGMENT_SHADER).also {
            GLES30.glShaderSource(it, fsSrc)
            GLES30.glCompileShader(it)
        }
        return GLES30.glCreateProgram().also {
            GLES30.glAttachShader(it, vs)
            GLES30.glAttachShader(it, fs)
            GLES30.glLinkProgram(it)
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
        }
    }
}
