package com.karoq.vehicle

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 2019 Skoda Karoq uchun OpenGL ES 3.0 Renderer.
 * - GLB Node iyerarxiyasi bo'ylab g'ildirak, rul, 5 ta eshik va amortizator matritsalarini qo'llaydi.
 * - Kuzov barqarorligi (stabilization) va g'ildirak/rezina ezilishini real vaqtda vizuallashtiradi.
 * - Asfalt, tuproq, toshli yer va notekisliklar yer sirtini protsedural chizadi.
 */
class KaroqVehicleRenderer(
    private val context: Context,
    private val physics: VehiclePhysicsEngine,
    private val onSnapshotUpdated: ((VehiclePhysicsEngine.VehicleSnapshot) -> Unit)? = null,
    private val onModelReady: ((GlbModelLoader.LoadedGlbModel) -> Unit)? = null
) : GLSurfaceView.Renderer {

    enum class CameraMode {
        CHASE_GTA,
        ORBIT_INSPECT,
        INTERIOR_DRIVER
    }

    var cameraMode: CameraMode = CameraMode.CHASE_GTA
    private var orbitYawDeg = 32f
    private var orbitPitchDeg = 14f
    private var orbitDistance = 5.8f

    private var model: GlbModelLoader.LoadedGlbModel? = null
    private val particles = ParticleEffectsRenderer()

    private var vehicleProgram = 0
    private var terrainProgram = 0
    private var steeringProgram = 0

    // Avtomobil shader uniformlari
    private var uMvpLoc = -1
    private var uModelLoc = -1
    private var uCamPosLoc = -1
    private var uBaseColorLoc = -1
    private var uMetallicLoc = -1
    private var uRoughnessLoc = -1
    private var uHasTexLoc = -1
    private var uTexSamplerLoc = -1
    private var uBackfirePosLoc = -1
    private var uBackfireIntensityLoc = -1
    private var uBrakeGlowLoc = -1

    // Yer sirti (terrain) buferlari
    private val gridHalfCells = 42
    private val gridStepMeters = 1.15f
    private var terrainVao = 0
    private var terrainVbo = 0
    private var terrainIbo = 0
    private var terrainIndexCount = 0
    private lateinit var terrainVertexData: FloatArray
    private lateinit var terrainVertexBuf: FloatBuffer
    private var uTerrainVpLoc = -1
    private var uTerrainSurfaceLoc = -1
    private var uTerrainBackfirePosLoc = -1
    private var uTerrainBackfireIntensityLoc = -1

    // Salon rul halqasi (panel ustidagi sinxron rul vizuali)
    private var steeringVao = 0
    private var steeringVertexCount = 0
    private var uSteerMvpLoc = -1
    private var uSteerColorLoc = -1

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val viewProjMatrix = FloatArray(16)
    private val rootCarMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    private var screenWidth = 1920
    private var screenHeight = 1080
    private var lastFrameNs = 0L
    private var cameraFollowHeading = 0f

    // Har bir o'tkazishda chiqariladigan shaffof tugunlar ro'yxati
    private data class DrawCall(
        val primitive: GlbModelLoader.PrimitiveData,
        val worldMatrix: FloatArray,
        val material: GlbModelLoader.MaterialData
    )
    private val opaqueDraws = ArrayList<DrawCall>(128)
    private val transparentDraws = ArrayList<DrawCall>(32)

    fun adjustOrbitCamera(deltaYawDeg: Float, deltaPitchDeg: Float, zoomDelta: Float = 0f) {
        orbitYawDeg = (orbitYawDeg + deltaYawDeg) % 360f
        orbitPitchDeg = (orbitPitchDeg + deltaPitchDeg).coerceIn(4f, 65f)
        orbitDistance = (orbitDistance + zoomDelta).coerceIn(3.2f, 11.5f)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.54f, 0.72f, 0.88f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)

        initVehicleShader()
        initTerrainMeshAndShader()
        initSteeringWheelMeshAndShader()
        particles.initGl()

        val loaded = GlbModelLoader().loadFromAssetsOrRemote(context)
        loaded.uploadToGpu()
        model = loaded
        onModelReady?.invoke(loaded)

        lastFrameNs = System.nanoTime()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenWidth = width.coerceAtLeast(1)
        screenHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, screenWidth, screenHeight)
        val aspect = screenWidth.toFloat() / screenHeight.toFloat()
        Matrix.perspectiveM(projMatrix, 0, 52f, aspect, 0.12f, 220f)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((now - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        lastFrameNs = now

        val snapshot = physics.step(dt)
        onSnapshotUpdated?.invoke(snapshot)

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        // Kamera va ViewProj matritsasi
        val camPos = updateCamera(snapshot, dt)
        Matrix.multiplyMM(viewProjMatrix, 0, projMatrix, 0, viewMatrix, 0)

        // Mashina asosiy dunyo matritsasi (posX, posY, posZ, headingDeg)
        Matrix.setIdentityM(rootCarMatrix, 0)
        Matrix.translateM(rootCarMatrix, 0, snapshot.posX, snapshot.posY, snapshot.posZ)
        Matrix.rotateM(rootCarMatrix, 0, -snapshot.headingDeg, 0f, 1f, 0f)

        // Glushitel dunyo koordinatasi va zarrachalarni chiqarish
        val exLeftWorld = transformPoint(rootCarMatrix, KaroqNodeIds.EXHAUST_LEFT_LOCAL)
        val exRightWorld = transformPoint(rootCarMatrix, KaroqNodeIds.EXHAUST_RIGHT_LOCAL)
        val headingRad = (snapshot.headingDeg * PI / 180.0).toFloat()
        val backDirX = -sin(headingRad)
        val backDirZ = cos(headingRad)

        // Glushitel tutuni (gaz bosilganda kuchayadi)
        particles.emitExhaustSmoke(
            exLeftWorld[0], exLeftWorld[1], exLeftWorld[2],
            backDirX, backDirZ, snapshot.exhaustSmokeIntensity
        )
        particles.emitExhaustSmoke(
            exRightWorld[0], exRightWorld[1], exRightWorld[2],
            backDirX, backDirZ, snapshot.exhaustSmokeIntensity
        )

        // Backfire chaqnashi
        if (snapshot.backfirePulse > 0.12f) {
            particles.emitBackfireFlame(
                exLeftWorld[0], exLeftWorld[1], exLeftWorld[2],
                backDirX, backDirZ, snapshot.backfirePulse
            )
            particles.emitBackfireFlame(
                exRightWorld[0], exRightWorld[1], exRightWorld[2],
                backDirX, backDirZ, snapshot.backfirePulse
            )
        }

        // Shinalar tagidan chiqadigan drift oq tutuni
        for (w in physics.wheels.values) {
            if (w.slipIntensity > 0.28f && snapshot.speedMs > 2.2f) {
                particles.emitTireSmoke(
                    w.worldContactPoint[0],
                    w.worldContactPoint[1],
                    w.worldContactPoint[2],
                    w.slipIntensity
                )
            }
        }

        val backfireMidX = (exLeftWorld[0] + exRightWorld[0]) * 0.5f
        val backfireMidY = (exLeftWorld[1] + exRightWorld[1]) * 0.5f
        val backfireMidZ = (exLeftWorld[2] + exRightWorld[2]) * 0.5f

        // 1. Yer sirtini yangilash va chizish
        drawTerrain(snapshot, backfireMidX, backfireMidY, backfireMidZ)

        // 2. Skoda Karoq GLB modelini Node/Mesh ID iyerarxiyasi bo'yicha chizish
        model?.let { loaded ->
            drawGlbVehicle(loaded, snapshot, camPos, backfireMidX, backfireMidY, backfireMidZ)
        }

        // 3. Salon rulini chizish (Node/Mesh sinxronizatsiyasi)
        drawDynamicSteeringOverlay(snapshot)

        // 4. Shina oq tutuni, glushitel tutuni va backfire olovi
        particles.updateAndDraw(dt, viewProjMatrix, screenHeight.toFloat())
    }

    private fun updateCamera(snapshot: VehiclePhysicsEngine.VehicleSnapshot, dt: Float): FloatArray {
        val eye = FloatArray(3)
        val target = FloatArray(3)

        when (cameraMode) {
            CameraMode.CHASE_GTA -> {
                cameraFollowHeading = lerpAngleDeg(cameraFollowHeading, snapshot.headingDeg, (dt * 4.8f).coerceIn(0f, 1f))
                val hRad = (cameraFollowHeading * PI / 180.0).toFloat()
                val speedPullback = (snapshot.speedKmh / 160f).coerceIn(0f, 1f) * 1.15f
                val dist = 5.45f + speedPullback
                val height = 2.05f + speedPullback * 0.25f

                eye[0] = snapshot.posX - sin(hRad) * dist
                eye[1] = snapshot.posY + height
                eye[2] = snapshot.posZ + cos(hRad) * dist

                val carH = (snapshot.headingDeg * PI / 180.0).toFloat()
                target[0] = snapshot.posX + sin(carH) * 1.35f
                target[1] = snapshot.posY + 1.05f
                target[2] = snapshot.posZ - cos(carH) * 1.35f
            }
            CameraMode.ORBIT_INSPECT -> {
                val yaw = (orbitYawDeg * PI / 180.0).toFloat()
                val pitch = (orbitPitchDeg * PI / 180.0).toFloat()
                val cosP = cos(pitch)
                eye[0] = snapshot.posX + orbitDistance * cosP * sin(yaw)
                eye[1] = snapshot.posY + 0.95f + orbitDistance * sin(pitch)
                eye[2] = snapshot.posZ + orbitDistance * cosP * cos(yaw)

                target[0] = snapshot.posX
                target[1] = snapshot.posY + 0.92f
                target[2] = snapshot.posZ
            }
            CameraMode.INTERIOR_DRIVER -> {
                val hRad = (snapshot.headingDeg * PI / 180.0).toFloat()
                // Haydovchi boshi pozitsiyasi
                val localHead = floatArrayOf(-0.38f, 1.32f, 0.14f)
                val localLook = floatArrayOf(-0.32f, 1.14f, -4.0f)
                Matrix.setIdentityM(rootCarMatrix, 0)
                Matrix.translateM(rootCarMatrix, 0, snapshot.posX, snapshot.posY, snapshot.posZ)
                Matrix.rotateM(rootCarMatrix, 0, -snapshot.headingDeg, 0f, 1f, 0f)
                val wHead = transformPoint(rootCarMatrix, localHead)
                val wLook = transformPoint(rootCarMatrix, localLook)
                System.arraycopy(wHead, 0, eye, 0, 3)
                System.arraycopy(wLook, 0, target, 0, 3)
                // Boshqa sinxronlash uchun hRad saqlanadi
                cameraFollowHeading = snapshot.headingDeg + (hRad * 0f)
            }
        }

        Matrix.setLookAtM(
            viewMatrix, 0,
            eye[0], eye[1], eye[2],
            target[0], target[1], target[2],
            0f, 1f, 0f
        )
        return eye
    }

    private fun drawGlbVehicle(
        loaded: GlbModelLoader.LoadedGlbModel,
        snapshot: VehiclePhysicsEngine.VehicleSnapshot,
        camPos: FloatArray,
        bfX: Float, bfY: Float, bfZ: Float
    ) {
        opaqueDraws.clear()
        transparentDraws.clear()

        for (rootIdx in loaded.rootNodeIndices) {
            traverseNode(loaded, rootIdx, rootCarMatrix, snapshot)
        }

        GLES30.glUseProgram(vehicleProgram)
        GLES30.glUniform3f(uCamPosLoc, camPos[0], camPos[1], camPos[2])
        GLES30.glUniform3f(uBackfirePosLoc, bfX, bfY, bfZ)
        GLES30.glUniform1f(uBackfireIntensityLoc, snapshot.backfirePulse)

        // Shaffof bo'lmagan qismlar (kuzov, g'ildiraklar, eshiklar, salon)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        for (dc in opaqueDraws) {
            renderDrawCall(dc, snapshot)
        }

        // Shaffof qismlar (oynalar)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        for (dc in transparentDraws) {
            renderDrawCall(dc, snapshot)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glFrontFace(GLES30.GL_CCW)
    }

    private fun traverseNode(
        loaded: GlbModelLoader.LoadedGlbModel,
        nodeIdx: Int,
        parentWorld: FloatArray,
        snapshot: VehiclePhysicsEngine.VehicleSnapshot
    ) {
        val node = loaded.nodes[nodeIdx]
        val local = FloatArray(16)
        System.arraycopy(node.localMatrix, 0, local, 0, 16)

        // 1. Kuzov va Shassi: Gravitatsiya og'ishi (Roll/Pitch) va amortizator izolyatsiyasi
        if (node.name == KaroqNodeIds.NODE_CHASSIS) {
            // Eslatma: chassis ichki koordinatasida +Z yuqoriga, +Y oldinga
            Matrix.translateM(local, 0, 0f, 0f, snapshot.chassisRideOffsetY)
            Matrix.rotateM(local, 0, -snapshot.bodyPitchDeg, 1f, 0f, 0f)
            Matrix.rotateM(local, 0, -snapshot.bodyRollDeg, 0f, 1f, 0f)
        }

        // 2. 5 ta eshik animatsiyasi (old, orqa va yukxona/bagaj)
        val doorId = KaroqNodeIds.DoorId.fromNodeId(node.name)
        if (doorId != null && node.name == doorId.pivotNodeId) {
            val doorState = physics.doors[doorId]
            if (doorState != null && kotlin.math.abs(doorState.currentAngleDeg) > 0.01f) {
                when (doorId.axis) {
                    KaroqNodeIds.Axis.CHASSIS_Z -> Matrix.rotateM(local, 0, doorState.currentAngleDeg, 0f, 0f, 1f)
                    KaroqNodeIds.Axis.CHASSIS_X -> Matrix.rotateM(local, 0, doorState.currentAngleDeg, 1f, 0f, 0f)
                    KaroqNodeIds.Axis.CHASSIS_Y -> Matrix.rotateM(local, 0, doorState.currentAngleDeg, 0f, 1f, 0f)
                }
            }
        }

        // 3. Ajratilgan rul tuguni bo'lsa (NODE_STEERING_WHEEL)
        if (node.name == KaroqNodeIds.NODE_STEERING_WHEEL) {
            Matrix.rotateM(local, 0, -snapshot.steeringWheelAngleDeg, 0f, 1f, 0f)
        }

        // 4. 4 ta g'ildirak: Amortizator (yuqori-past) + Yumshoq rezina ezilishi + Rul + Aylanish
        val wheelId = KaroqNodeIds.WheelId.fromNodeId(node.name)
        val worldMat = FloatArray(16)
        if (wheelId != null) {
            val wState = physics.wheels.getValue(wheelId)
            val tx = local[12]
            val ty = local[13]
            val tz = local[14]
            val sx = if (wheelId.mirroredX) -1f else 1f

            // Chassis og'ishini g'ildirakdan kompensatsiya qilish (g'ildirak yerda qoladi!)
            val compPitch = -snapshot.bodyPitchDeg * 0.85f
            val compRoll = -snapshot.bodyRollDeg * 0.85f
            val wheelVerticalOffset = wState.suspensionCompression + wState.tireRubberSquash * 0.45f - snapshot.chassisRideOffsetY

            val customWheel = FloatArray(16)
            Matrix.setIdentityM(customWheel, 0)
            // Chassis ichida Z yuqoriga, Y oldinga
            Matrix.translateM(customWheel, 0, tx, ty, tz + wheelVerticalOffset)
            Matrix.rotateM(customWheel, 0, compRoll, 0f, 1f, 0f)
            Matrix.rotateM(customWheel, 0, compPitch, 1f, 0f, 0f)
            // Aqlli rul (faqat oldingi g'ildiraklar buriladi)
            if (wheelId.isFront) {
                Matrix.rotateM(customWheel, 0, -wState.steerAngleDeg, 0f, 0f, 1f)
            }
            // G'ildirak aylanishi (X o'qi bo'ylab, mirroredX dan oldin qo'llaniladi)
            Matrix.rotateM(customWheel, 0, -wState.spinAngleDeg, 1f, 0f, 0f)
            // Yumshoq rezina ezilishi (vertical siqiladi, yoniga ozgina kengayadi, teshilmaydi)
            val verticalScale = (1f - wState.tireRubberSquash * 0.85f).coerceIn(0.88f, 1.0f)
            val lateralBulge = 1f + wState.tireRubberSquash * 0.42f
            Matrix.scaleM(customWheel, 0, sx * lateralBulge, 1f, verticalScale)

            Matrix.multiplyMM(worldMat, 0, parentWorld, 0, customWheel, 0)
        } else {
            Matrix.multiplyMM(worldMat, 0, parentWorld, 0, local, 0)
        }

        System.arraycopy(worldMat, 0, node.runtimeMatrix, 0, 16)

        if (node.meshIndex in loaded.meshes.indices) {
            val mesh = loaded.meshes[node.meshIndex]
            for (prim in mesh.primitives) {
                val mat = loaded.materials.getOrElse(prim.materialIndex) {
                    GlbModelLoader.MaterialData("default", floatArrayOf(0.8f, 0.8f, 0.8f, 1f), 0.1f, 0.5f, false, -1)
                }
                val copyWorld = FloatArray(16)
                System.arraycopy(worldMat, 0, copyWorld, 0, 16)
                val dc = DrawCall(prim, copyWorld, mat)
                if (mat.isTransparent) transparentDraws.add(dc) else opaqueDraws.add(dc)
            }
        }

        for (childIdx in node.children) {
            traverseNode(loaded, childIdx, worldMat, snapshot)
        }
    }

    private fun renderDrawCall(dc: DrawCall, snapshot: VehiclePhysicsEngine.VehicleSnapshot) {
        Matrix.multiplyMM(mvpMatrix, 0, viewProjMatrix, 0, dc.worldMatrix, 0)
        GLES30.glUniformMatrix4fv(uMvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniformMatrix4fv(uModelLoc, 1, false, dc.worldMatrix, 0)

        val mat = dc.material
        GLES30.glUniform4fv(uBaseColorLoc, 1, mat.baseColor, 0)
        GLES30.glUniform1f(uMetallicLoc, mat.metallic)
        GLES30.glUniform1f(uRoughnessLoc, mat.roughness)

        val isTailLight = mat.name.contains("right_front_light", ignoreCase = true) ||
            mat.name.contains("boot_ok.0", ignoreCase = true)
        GLES30.glUniform1f(uBrakeGlowLoc, if (isTailLight && snapshot.brakeLoad > 0.1f) snapshot.brakeLoad else 0f)

        if (mat.glTextureId != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mat.glTextureId)
            GLES30.glUniform1i(uTexSamplerLoc, 0)
            GLES30.glUniform1i(uHasTexLoc, 1)
        } else {
            GLES30.glUniform1i(uHasTexLoc, 0)
        }

        // Chap g'ildiraklar scaleX = -1 bo'lgani uchun uchburchak yo'nalishini to'g'rilash
        if (GlbModelLoader.isMirroredMatrix(dc.worldMatrix)) {
            GLES30.glFrontFace(GLES30.GL_CW)
        } else {
            GLES30.glFrontFace(GLES30.GL_CCW)
        }

        GLES30.glBindVertexArray(dc.primitive.vaoId)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, dc.primitive.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun drawDynamicSteeringOverlay(snapshot: VehiclePhysicsEngine.VehicleSnapshot) {
        val steerModel = FloatArray(16)
        System.arraycopy(rootCarMatrix, 0, steerModel, 0, 16)
        Matrix.translateM(steerModel, 0, 0f, snapshot.chassisRideOffsetY, 0f)
        Matrix.rotateM(steerModel, 0, snapshot.bodyRollDeg, 0f, 0f, 1f)
        Matrix.rotateM(steerModel, 0, -snapshot.bodyPitchDeg, 1f, 0f, 0f)
        Matrix.translateM(
            steerModel, 0,
            KaroqNodeIds.STEERING_ANCHOR_LOCAL[0],
            KaroqNodeIds.STEERING_ANCHOR_LOCAL[1],
            KaroqNodeIds.STEERING_ANCHOR_LOCAL[2]
        )
        Matrix.rotateM(steerModel, 0, 22f, 1f, 0f, 0f)
        Matrix.rotateM(steerModel, 0, -snapshot.steeringWheelAngleDeg, 0f, 0f, 1f)

        Matrix.multiplyMM(mvpMatrix, 0, viewProjMatrix, 0, steerModel, 0)

        GLES30.glUseProgram(steeringProgram)
        GLES30.glUniformMatrix4fv(uSteerMvpLoc, 1, false, mvpMatrix, 0)
        GLES30.glUniform4f(uSteerColorLoc, 0.14f, 0.15f, 0.17f, 1f)
        GLES30.glBindVertexArray(steeringVao)
        GLES30.glLineWidth(5f)
        GLES30.glDrawArrays(GLES30.GL_LINES, 0, steeringVertexCount)
        GLES30.glBindVertexArray(0)
    }

    private fun drawTerrain(
        snapshot: VehiclePhysicsEngine.VehicleSnapshot,
        bfX: Float, bfY: Float, bfZ: Float
    ) {
        // Mashina atrofida siljuvchi yer to'ri (harakat bilan uzluksiz moslashadi)
        val snapX = kotlin.math.floor((snapshot.posX / gridStepMeters).toDouble()).toFloat() * gridStepMeters
        val snapZ = kotlin.math.floor((snapshot.posZ / gridStepMeters).toDouble()).toFloat() * gridStepMeters

        val side = gridHalfCells * 2 + 1
        var ptr = 0
        for (iz in -gridHalfCells..gridHalfCells) {
            val wz = snapZ + iz * gridStepMeters
            for (ix in -gridHalfCells..gridHalfCells) {
                val wx = snapX + ix * gridStepMeters
                val wy = physics.sampleTerrainHeight(wx, wz, snapshot.surfaceType)
                // Normal taxminiy hisob
                val hx = physics.sampleTerrainHeight(wx + 0.25f, wz, snapshot.surfaceType)
                val hz = physics.sampleTerrainHeight(wx, wz + 0.25f, snapshot.surfaceType)
                val nx = wy - hx
                val ny = 0.25f
                val nz = wy - hz
                val len = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(0.001f)

                terrainVertexData[ptr++] = wx
                terrainVertexData[ptr++] = wy
                terrainVertexData[ptr++] = wz
                terrainVertexData[ptr++] = nx / len
                terrainVertexData[ptr++] = ny / len
                terrainVertexData[ptr++] = nz / len
            }
        }

        terrainVertexBuf.clear()
        terrainVertexBuf.put(terrainVertexData)
        terrainVertexBuf.position(0)

        GLES30.glUseProgram(terrainProgram)
        GLES30.glUniformMatrix4fv(uTerrainVpLoc, 1, false, viewProjMatrix, 0)
        GLES30.glUniform1i(uTerrainSurfaceLoc, snapshot.surfaceType.ordinal)
        GLES30.glUniform3f(uTerrainBackfirePosLoc, bfX, bfY, bfZ)
        GLES30.glUniform1f(uTerrainBackfireIntensityLoc, snapshot.backfirePulse)

        GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glBindVertexArray(terrainVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, terrainVbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, terrainVertexData.size * 4, terrainVertexBuf)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, terrainIndexCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
        if (side < 0) return
    }

    private fun initVehicleShader() {
        val vs = """
            #version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in vec2 aUv;
            uniform mat4 uMvp;
            uniform mat4 uModel;
            out vec3 vWorldPos;
            out vec3 vNormal;
            out vec2 vUv;
            void main() {
                vec4 wp = uModel * vec4(aPos, 1.0);
                vWorldPos = wp.xyz;
                vNormal = normalize(mat3(uModel) * aNormal);
                vUv = aUv;
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """.trimIndent()

        val fs = """
            #version 300 es
            precision highp float;
            in vec3 vWorldPos;
            in vec3 vNormal;
            in vec2 vUv;
            uniform vec3 uCamPos;
            uniform vec4 uBaseColor;
            uniform float uMetallic;
            uniform float uRoughness;
            uniform int uHasTex;
            uniform sampler2D uTex;
            uniform vec3 uBackfirePos;
            uniform float uBackfireIntensity;
            uniform float uBrakeGlow;
            out vec4 fragColor;
            void main() {
                vec4 albedo = uBaseColor;
                if (uHasTex == 1) {
                    albedo *= texture(uTex, vUv);
                }
                vec3 N = normalize(vNormal);
                if (!gl_FrontFacing) N = -N;
                vec3 V = normalize(uCamPos - vWorldPos);
                vec3 L = normalize(vec3(0.55, 0.82, 0.42));
                vec3 H = normalize(L + V);

                float ndotl = max(dot(N, L), 0.0);
                float hemi = N.y * 0.5 + 0.5;
                vec3 ambient = mix(vec3(0.22, 0.24, 0.27), vec3(0.42, 0.48, 0.56), hemi);

                float shininess = mix(140.0, 14.0, clamp(uRoughness, 0.04, 1.0));
                float specPower = pow(max(dot(N, H), 0.0), shininess) * mix(0.25, 1.15, 1.0 - uRoughness);
                vec3 specColor = mix(vec3(1.0), albedo.rgb, clamp(uMetallic, 0.0, 1.0)) * specPower;
                float fresnel = pow(1.0 - max(dot(N, V), 0.0), 4.0) * mix(0.35, 0.65, clamp(uMetallic, 0.0, 1.0));

                // Backfire to'q sariq yoritish
                vec3 toBf = uBackfirePos - vWorldPos;
                float bfDist2 = dot(toBf, toBf) + 0.25;
                float bfAtt = (uBackfireIntensity * 1.4) / bfDist2;
                vec3 bfLight = vec3(1.0, 0.45, 0.1) * bfAtt;

                vec3 color = albedo.rgb * (ambient + ndotl * 0.95) + specColor + vec3(fresnel) + bfLight;
                color += vec3(0.95, 0.08, 0.05) * uBrakeGlow * 0.85;
                fragColor = vec4(color, albedo.a);
            }
        """.trimIndent()

        vehicleProgram = compileProgram(vs, fs)
        uMvpLoc = GLES30.glGetUniformLocation(vehicleProgram, "uMvp")
        uModelLoc = GLES30.glGetUniformLocation(vehicleProgram, "uModel")
        uCamPosLoc = GLES30.glGetUniformLocation(vehicleProgram, "uCamPos")
        uBaseColorLoc = GLES30.glGetUniformLocation(vehicleProgram, "uBaseColor")
        uMetallicLoc = GLES30.glGetUniformLocation(vehicleProgram, "uMetallic")
        uRoughnessLoc = GLES30.glGetUniformLocation(vehicleProgram, "uRoughness")
        uHasTexLoc = GLES30.glGetUniformLocation(vehicleProgram, "uHasTex")
        uTexSamplerLoc = GLES30.glGetUniformLocation(vehicleProgram, "uTex")
        uBackfirePosLoc = GLES30.glGetUniformLocation(vehicleProgram, "uBackfirePos")
        uBackfireIntensityLoc = GLES30.glGetUniformLocation(vehicleProgram, "uBackfireIntensity")
        uBrakeGlowLoc = GLES30.glGetUniformLocation(vehicleProgram, "uBrakeGlow")
    }

    private fun initTerrainMeshAndShader() {
        val side = gridHalfCells * 2 + 1
        val vertexCount = side * side
        terrainVertexData = FloatArray(vertexCount * 6)
        terrainVertexBuf = ByteBuffer.allocateDirect(terrainVertexData.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()

        val indices = IntArray((side - 1) * (side - 1) * 6)
        var k = 0
        for (z in 0 until side - 1) {
            for (x in 0 until side - 1) {
                val tl = z * side + x
                val tr = tl + 1
                val bl = (z + 1) * side + x
                val br = bl + 1
                indices[k++] = tl
                indices[k++] = bl
                indices[k++] = tr
                indices[k++] = tr
                indices[k++] = bl
                indices[k++] = br
            }
        }
        terrainIndexCount = indices.size

        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)
        terrainVao = vaos[0]
        terrainVbo = bufs[0]
        terrainIbo = bufs[1]

        GLES30.glBindVertexArray(terrainVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, terrainVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, terrainVertexData.size * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 24, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 24, 12)

        val iboBuf: IntBuffer = ByteBuffer.allocateDirect(indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer().apply {
                put(indices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, terrainIbo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, iboBuf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)

        val vs = """
            #version 300 es
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            uniform mat4 uVp;
            out vec3 vWorldPos;
            out vec3 vNormal;
            void main() {
                vWorldPos = aPos;
                vNormal = aNormal;
                gl_Position = uVp * vec4(aPos, 1.0);
            }
        """.trimIndent()

        val fs = """
            #version 300 es
            precision highp float;
            in vec3 vWorldPos;
            in vec3 vNormal;
            uniform int uSurface;
            uniform vec3 uBackfirePos;
            uniform float uBackfireIntensity;
            out vec4 fragColor;

            float hash21(vec2 p) {
                p = fract(p * vec2(123.34, 456.21));
                p += dot(p, p + 45.32);
                return fract(p.x * p.y);
            }

            void main() {
                vec3 N = normalize(vNormal);
                vec3 L = normalize(vec3(0.55, 0.82, 0.42));
                float diff = max(dot(N, L), 0.25);

                float grain = hash21(floor(vWorldPos.xz * 7.0));
                vec3 base;
                if (uSurface == 0) {
                    // Asfalt + yo'l chiziqlari
                    base = vec3(0.16, 0.17, 0.19) + grain * 0.03;
                    float lane = step(abs(fract(vWorldPos.x * 0.12) - 0.5), 0.014);
                    float dash = step(0.45, fract(vWorldPos.z * 0.22));
                    base = mix(base, vec3(0.88, 0.86, 0.78), lane * dash * 0.75);
                } else if (uSurface == 1) {
                    // Tuproq
                    base = mix(vec3(0.36, 0.26, 0.17), vec3(0.46, 0.34, 0.22), grain);
                } else if (uSurface == 2) {
                    // Toshli yer
                    float stone = hash21(floor(vWorldPos.xz * 3.0));
                    base = mix(vec3(0.32, 0.31, 0.30), vec3(0.55, 0.53, 0.50), stone * 0.8 + grain * 0.2);
                } else {
                    // Notekis yo'l / speed-bumps
                    float stripe = step(0.75, sin(vWorldPos.z * 0.55));
                    base = mix(vec3(0.24, 0.24, 0.27) + grain * 0.05, vec3(0.72, 0.58, 0.14), stripe * 0.65);
                }

                vec3 toBf = uBackfirePos - vWorldPos;
                float bfDist2 = dot(toBf, toBf) + 0.35;
                vec3 bfGlow = vec3(1.0, 0.46, 0.1) * ((uBackfireIntensity * 1.8) / bfDist2);

                float fog = clamp(length(vWorldPos.xz - uBackfirePos.xz) / 48.0, 0.0, 1.0);
                vec3 lit = base * (diff + 0.22) + bfGlow;
                vec3 finalCol = mix(lit, vec3(0.54, 0.72, 0.88), fog * fog * 0.65);
                fragColor = vec4(finalCol, 1.0);
            }
        """.trimIndent()

        terrainProgram = compileProgram(vs, fs)
        uTerrainVpLoc = GLES30.glGetUniformLocation(terrainProgram, "uVp")
        uTerrainSurfaceLoc = GLES30.glGetUniformLocation(terrainProgram, "uSurface")
        uTerrainBackfirePosLoc = GLES30.glGetUniformLocation(terrainProgram, "uBackfirePos")
        uTerrainBackfireIntensityLoc = GLES30.glGetUniformLocation(terrainProgram, "uBackfireIntensity")
    }

    private fun initSteeringWheelMeshAndShader() {
        val segments = 24
        val radius = 0.165f
        val verts = ArrayList<Float>()
        for (i in 0 until segments) {
            val a0 = (i.toFloat() / segments) * 2f * PI.toFloat()
            val a1 = ((i + 1).toFloat() / segments) * 2f * PI.toFloat()
            verts.add(cos(a0) * radius); verts.add(sin(a0) * radius); verts.add(0f)
            verts.add(cos(a1) * radius); verts.add(sin(a1) * radius); verts.add(0f)
        }
        // 3 ta spitsa (rul burchagini yaqqol ko'rsatish uchun)
        val spokes = floatArrayOf(0f, 180f, 270f)
        for (deg in spokes) {
            val rad = deg * PI.toFloat() / 180f
            verts.add(0f); verts.add(0f); verts.add(0f)
            verts.add(cos(rad) * radius); verts.add(sin(rad) * radius); verts.add(0f)
        }
        steeringVertexCount = verts.size / 3
        val buf = ByteBuffer.allocateDirect(verts.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        verts.forEach { buf.put(it) }
        buf.position(0)

        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        steeringVao = vaos[0]
        GLES30.glBindVertexArray(steeringVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts.size * 4, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)

        val vs = """
            #version 300 es
            layout(location = 0) in vec3 aPos;
            uniform mat4 uMvp;
            void main() { gl_Position = uMvp * vec4(aPos, 1.0); }
        """.trimIndent()
        val fs = """
            #version 300 es
            precision mediump float;
            uniform vec4 uColor;
            out vec4 fragColor;
            void main() { fragColor = uColor; }
        """.trimIndent()
        steeringProgram = compileProgram(vs, fs)
        uSteerMvpLoc = GLES30.glGetUniformLocation(steeringProgram, "uMvp")
        uSteerColorLoc = GLES30.glGetUniformLocation(steeringProgram, "uColor")
    }

    private fun transformPoint(m: FloatArray, p: FloatArray): FloatArray {
        return floatArrayOf(
            m[0] * p[0] + m[4] * p[1] + m[8] * p[2] + m[12],
            m[1] * p[0] + m[5] * p[1] + m[9] * p[2] + m[13],
            m[2] * p[0] + m[6] * p[1] + m[10] * p[2] + m[14]
        )
    }

    private fun lerpAngleDeg(a: Float, b: Float, t: Float): Float {
        var diff = ((b - a + 540f) % 360f) - 180f
        if (diff < -180f) diff += 360f
        return a + diff * t
    }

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
