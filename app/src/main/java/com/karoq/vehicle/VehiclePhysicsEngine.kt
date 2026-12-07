package com.karoq.vehicle

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * GTA sifatidagi zamonaviy mashina fizikasi va animatsiya dvigateli (Sof Kotlin).
 * - Teshilmaydigan yumshoq rezina shinalar va drift mexanikasi
 * - Tezlikka qarab sezgirligi o'zgaruvchi aqlli rul va Ackermann burilishi
 * - Asfalt, tuproq, toshli yer va notekisliklarda kuzovni tekis ushlovchi amortizatorlar
 * - Gravitatsiya, markazdan qochma kuch (kuzov og'ishi) va inersiya (silkinish)
 * - 5 ta eshikning alohida animatsiyasi hamda uzatma almashishdagi backfire hodisalari
 */
class VehiclePhysicsEngine {

    enum class SurfaceType(
        val labelUz: String,
        val tireGripMultiplier: Float,
        val rollingDrag: Float,
        val bumpAmplitude: Float,
        val bumpFrequency: Float
    ) {
        ASPHALT("Asfalt", 1.08f, 0.014f, 0.004f, 0.45f),
        DIRT("Tuproq", 0.78f, 0.032f, 0.055f, 1.35f),
        GRAVEL_ROCK("Toshli yer", 0.72f, 0.044f, 0.105f, 2.55f),
        BUMP_COBBLESTONE("Notekis yo'l", 0.86f, 0.028f, 0.135f, 1.10f)
    }

    data class ControlInput(
        val throttle: Float = 0f,       // 0..1
        val brake: Float = 0f,          // 0..1
        val steer: Float = 0f,          // -1 (chap) .. +1 (o'ng)
        val handbrake: Boolean = false,
        val reverseRequested: Boolean = false
    )

    data class WheelPhysicsState(
        val id: KaroqNodeIds.WheelId,
        var steerAngleDeg: Float = 0f,
        var spinAngleDeg: Float = 0f,
        var angularVelocityRad: Float = 0f,
        var suspensionCompression: Float = 0f, // 0..maxTravel
        var suspensionVelocity: Float = 0f,
        var tireRubberSquash: Float = 0f,      // Yumshoq rezina ezilishi (0..0.055m)
        var slipIntensity: Float = 0f,         // 0..1 (tutun va chiyillash uchun)
        var grounded: Boolean = true,
        val punctureProof: Boolean = true,     // Shinalar hech qachon teshilmaydi
        val worldContactPoint: FloatArray = FloatArray(3)
    )

    data class DoorAnimState(
        val id: KaroqNodeIds.DoorId,
        var isOpen: Boolean = false,
        var openProgress: Float = 0f, // 0..1
        var openVelocity: Float = 0f,
        var currentAngleDeg: Float = 0f
    )

    data class VehicleSnapshot(
        val posX: Float = 0f,
        val posY: Float = 0f,
        val posZ: Float = 0f,
        val headingDeg: Float = 0f,       // 0 = -Z oldinga
        val speedMs: Float = 0f,
        val speedKmh: Float = 0f,
        val engineRpm: Float = 850f,
        val gear: Int = 1,                // -1 = R, 1..6 = oldinga
        val throttleLoad: Float = 0f,
        val brakeLoad: Float = 0f,
        val steeringWheelAngleDeg: Float = 0f, // -450 .. +450
        val frontWheelSteerDeg: Float = 0f,
        val bodyRollDeg: Float = 0f,      // Yon tomonga og'ish
        val bodyPitchDeg: Float = 0f,     // Old-orqaga silkinish
        val chassisRideOffsetY: Float = 0f,
        val driftAngleDeg: Float = 0f,
        val isDrifting: Boolean = false,
        val maxTireSlip: Float = 0f,
        val backfirePulse: Float = 0f,    // 0..1 uzatma/gaz olov chaqnashi
        val exhaustSmokeIntensity: Float = 0.15f,
        val surfaceType: SurfaceType = SurfaceType.ASPHALT
    )

    var surfaceType: SurfaceType = SurfaceType.ASPHALT
    var terrainHeightSampler: ((x: Float, z: Float, surface: SurfaceType) -> Float)? = null

    val wheels: Map<KaroqNodeIds.WheelId, WheelPhysicsState> =
        KaroqNodeIds.WheelId.entries.associateWith { WheelPhysicsState(id = it) }

    val doors: Map<KaroqNodeIds.DoorId, DoorAnimState> =
        KaroqNodeIds.DoorId.entries.associateWith { DoorAnimState(id = it) }

    // Mashina dinamik holati (dunyo koordinatasida Y yuqoriga, -Z oldinga)
    private var posX = 0f
    private var posY = 0f
    private var posZ = 0f
    private var headingRad = 0f

    private var velForward = 0f
    private var velLateral = 0f
    private var yawRateRad = 0f

    private var smoothedSteerInput = 0f
    private var steeringWheelAngleDeg = 0f
    private var frontSteerDeg = 0f

    private var bodyRollDeg = 0f
    private var bodyRollVel = 0f
    private var bodyPitchDeg = 0f
    private var bodyPitchVel = 0f
    private var chassisY = 0f
    private var chassisVelY = 0f

    private var engineRpm = 850f
    private var currentGear = 1
    private var shiftCooldown = 0f
    private var backfirePulse = 0f
    private var lastThrottle = 0f
    private var manualBackfireQueued = false

    private var currentInput = ControlInput()

    // Fizika konstantalari (Skoda Karoq ~1480 kg SUV)
    private val gravity = 9.81f
    private val vehicleMassKg = 1480f
    private val maxForwardSpeedMs = 54.0f // ~194 km/h
    private val maxReverseSpeedMs = 15.0f // ~54 km/h
    private val suspensionRestLength = 0.22f
    private val suspensionMaxTravel = 0.16f
    private val suspensionSpringK = 36000f
    private val suspensionBumpDamping = 4400f
    private val suspensionReboundDamping = 5600f

    fun setControlInput(input: ControlInput) {
        currentInput = input.copy(
            throttle = input.throttle.coerceIn(0f, 1f),
            brake = input.brake.coerceIn(0f, 1f),
            steer = input.steer.coerceIn(-1f, 1f)
        )
    }

    fun setDoorOpen(doorId: KaroqNodeIds.DoorId, open: Boolean) {
        doors[doorId]?.isOpen = open
    }

    fun toggleDoor(doorId: KaroqNodeIds.DoorId): Boolean {
        val state = doors[doorId] ?: return false
        state.isOpen = !state.isOpen
        return state.isOpen
    }

    fun setAllDoorsOpen(open: Boolean) {
        doors.values.forEach { it.isOpen = open }
    }

    fun triggerBackfire() {
        manualBackfireQueued = true
    }

    fun resetPosition(x: Float = 0f, z: Float = 0f, headingDeg: Float = 0f) {
        posX = x
        posZ = z
        posY = sampleTerrainHeight(x, z, surfaceType)
        headingRad = (headingDeg * PI / 180.0).toFloat()
        velForward = 0f
        velLateral = 0f
        yawRateRad = 0f
        chassisY = 0f
        chassisVelY = 0f
        bodyRollDeg = 0f
        bodyPitchDeg = 0f
        engineRpm = 850f
        currentGear = 1
    }

    fun step(rawDt: Float): VehicleSnapshot {
        val dt = rawDt.coerceIn(0.001f, 0.04f)
        val subSteps = 2
        val subDt = dt / subSteps
        repeat(subSteps) {
            stepPhysics(subDt)
        }
        stepDoors(dt)
        return buildSnapshot()
    }

    private fun stepPhysics(dt: Float) {
        val speedAbs = sqrt(velForward * velForward + velLateral * velLateral)
        val speedNorm = (speedAbs / 38f).coerceIn(0f, 1f)

        // 1. Aqlli rul: past tezlikda tez va keng (35°), yuqori tezlikda sekin va silliq (11°)
        val maxWheelSteerDeg = lerp(35f, 10.5f, speedNorm * speedNorm * 0.7f + speedNorm * 0.3f)
        val steerSpeedRate = lerp(6.8f, 2.1f, speedNorm)
        smoothedSteerInput = moveToward(smoothedSteerInput, currentInput.steer, steerSpeedRate * dt)

        // Yuqori tezlikda teskari og'ish/barqarorlik uchun ozgina counter-assist
        frontSteerDeg = smoothedSteerInput * maxWheelSteerDeg
        steeringWheelAngleDeg = (smoothedSteerInput * 450f)

        // Ackermann geometriyasi (ichki g'ildirak tashqisidan ko'proq buriladi)
        val steerRad = frontSteerDeg * (PI.toFloat() / 180f)
        val absSteerRad = abs(steerRad)
        val flWheel = wheels.getValue(KaroqNodeIds.WheelId.FRONT_LEFT)
        val frWheel = wheels.getValue(KaroqNodeIds.WheelId.FRONT_RIGHT)
        if (absSteerRad > 0.001f) {
            val turnRadius = KaroqNodeIds.WHEELBASE_METERS / kotlin.math.tan(absSteerRad)
            val halfTrack = KaroqNodeIds.TRACK_WIDTH_METERS * 0.5f
            val innerAngle = atan2(KaroqNodeIds.WHEELBASE_METERS, max(0.8f, turnRadius - halfTrack))
            val outerAngle = atan2(KaroqNodeIds.WHEELBASE_METERS, turnRadius + halfTrack)
            val signDir = sign(steerRad)
            if (signDir < 0f) { // Chapga burilish
                flWheel.steerAngleDeg = -innerAngle * (180f / PI.toFloat())
                frWheel.steerAngleDeg = -outerAngle * (180f / PI.toFloat())
            } else { // O'nga burilish
                flWheel.steerAngleDeg = outerAngle * (180f / PI.toFloat())
                frWheel.steerAngleDeg = innerAngle * (180f / PI.toFloat())
            }
        } else {
            flWheel.steerAngleDeg = 0f
            frWheel.steerAngleDeg = 0f
        }

        // 2. Uzatmalar qutisi va dvigatel aylanishi (RPM + Backfire)
        shiftCooldown = max(0f, shiftCooldown - dt)
        backfirePulse = max(0f, backfirePulse - dt * 4.5f)
        if (manualBackfireQueued) {
            backfirePulse = 1f
            manualBackfireQueued = false
        }

        val isReversing = currentInput.reverseRequested ||
            (currentInput.brake > 0.25f && velForward < 0.6f && currentInput.throttle < 0.05f)

        val targetGear = if (isReversing && velForward <= 1.2f) {
            -1
        } else {
            when {
                velForward < 9f -> 1
                velForward < 17f -> 2
                velForward < 26f -> 3
                velForward < 36f -> 4
                velForward < 46f -> 5
                else -> 6
            }
        }
        if (targetGear != currentGear && shiftCooldown <= 0f) {
            if (targetGear > currentGear && currentInput.throttle > 0.45f) {
                // Tezlanishda uzatma almashganda backfire chaqnashi
                backfirePulse = 1f
            } else if (targetGear < currentGear && speedAbs > 12f) {
                backfirePulse = max(backfirePulse, 0.78f)
            }
            currentGear = targetGear
            shiftCooldown = 0.28f
        }
        // Yuqori RPM da gaz birdan qo'yib yuborilganda backfire pop
        if (lastThrottle > 0.75f && currentInput.throttle < 0.15f && engineRpm > 4400f) {
            backfirePulse = max(backfirePulse, 0.85f)
        }
        lastThrottle = currentInput.throttle

        val gearRatio = when (currentGear) {
            -1 -> 3.35f
            1 -> 3.55f
            2 -> 2.15f
            3 -> 1.48f
            4 -> 1.12f
            5 -> 0.89f
            else -> 0.74f
        }
        val wheelRpm = (abs(velForward) / (2f * PI.toFloat() * KaroqNodeIds.WHEEL_RADIUS_METERS)) * 60f
        val targetRpm = (850f + wheelRpm * gearRatio * 3.85f + currentInput.throttle * 1450f)
            .coerceIn(820f, 6850f)
        engineRpm = lerp(engineRpm, targetRpm, min(1f, dt * 8.5f))

        // 3. Tortish, Tormoz va Drift fizikasi
        val surfaceGrip = surfaceType.tireGripMultiplier
        var longAccel = 0f

        if (isReversing && currentInput.brake > 0.05f && currentInput.throttle < 0.05f) {
            if (velForward > -maxReverseSpeedMs) {
                longAccel -= 7.2f * currentInput.brake * surfaceGrip
            }
        } else {
            if (currentInput.throttle > 0.01f && velForward < maxForwardSpeedMs) {
                val torqueCurve = 1.0f - (abs(velForward) / maxForwardSpeedMs) * 0.48f
                val driveAccel = 11.4f * currentInput.throttle * torqueCurve * surfaceGrip
                longAccel += driveAccel
            }
            if (currentInput.brake > 0.01f) {
                val brakeForce = 18.5f * currentInput.brake * surfaceGrip
                if (abs(velForward) > 0.25f) {
                    longAccel -= sign(velForward) * brakeForce
                } else {
                    velForward = 0f
                }
            }
        }

        // Aerodinamik va sirt qarshiligi
        val aeroDrag = 0.00042f * velForward * abs(velForward)
        val rollDrag = surfaceType.rollingDrag * gravity * sign(velForward)
        longAccel -= (aeroDrag + if (abs(velForward) > 0.1f) rollDrag else 0f)

        val prevVelForward = velForward
        velForward += longAccel * dt
        if (currentInput.throttle < 0.02f && currentInput.brake < 0.02f && abs(velForward) < 0.12f) {
            velForward = 0f
        }

        // Burilish va Drift (GTA-style lateral slip + handbrake oversteer)
        val effectiveSteerRad = (frontSteerDeg * PI.toFloat() / 180f)
        val directionSign = if (velForward >= -0.2f) 1f else -1f
        val targetYawRate = if (speedAbs > 0.4f) {
            (velForward / KaroqNodeIds.WHEELBASE_METERS) * kotlin.math.tan(effectiveSteerRad) * 1.18f
        } else {
            0f
        }

        val rearGrip = if (currentInput.handbrake) {
            0.22f * surfaceGrip
        } else {
            // Gaz bilan keskin burilishda yengil drift
            val powerOversteer = if (currentInput.throttle > 0.7f && abs(frontSteerDeg) > 16f) 0.68f else 0.96f
            powerOversteer * surfaceGrip
        }

        // Handbrake bosilganda qo'shimcha yaw impulsi
        val driftBoostYaw = if (currentInput.handbrake && speedAbs > 6f) {
            smoothedSteerInput * 1.85f * directionSign
        } else {
            0f
        }

        val yawResponse = lerp(8.5f, 4.2f, 1f - rearGrip.coerceIn(0.2f, 1f))
        yawRateRad = lerp(yawRateRad, targetYawRate + driftBoostYaw, min(1f, dt * yawResponse))
        headingRad += yawRateRad * dt

        // Markazdan qochma kuch lateral tezlikka aylanadi, shina yon ushlashi uni so'ndiradi
        val centrifugalLateral = -velForward * yawRateRad
        val lateralDamping = lerp(2.2f, 10.5f, rearGrip.coerceIn(0.15f, 1f))
        velLateral += centrifugalLateral * dt
        velLateral *= exp(-lateralDamping * dt)

        if (currentInput.handbrake && abs(velForward) > 0.4f) {
            velForward *= exp(-1.65f * dt)
        }

        // Dunyo koordinatasini yangilash (heading = 0 -> oldinga -Z, o'ngga +X)
        val sinH = sin(headingRad)
        val cosH = cos(headingRad)
        // Forward vector: (-sinH, -cosH) yoki (+sinH, -cosH) - OpenGL Y o'qi atrofida -headingDeg:
        // Y o'qi atrofida R(-headingRad): oldinga (-Z) -> (-sinH, 0, -cosH)? Tekshiramiz:
        // R_y(alpha): x' = x*cos + z*sin, z' = -x*sin + z*cos.
        // Agar alpha = -headingRad (soat strelkasi bo'yicha o'ngga):
        // forward(0, 0, -1) -> x' = -sin(-h) = +sin(h), z' = -cos(-h) = -cos(h).
        // right(1, 0, 0) -> x' = cos(-h) = cos(h), z' = -sin(-h) = sin(h).
        val worldVx = sinH * velForward + cosH * velLateral
        val worldVz = -cosH * velForward + sinH * velLateral
        posX += worldVx * dt
        posZ += worldVz * dt

        // 4. Sirt balandligi va Amortizatorlar + Kuzov barqarorligi (Body Stabilization)
        var wheelHeightSum = 0f
        var frontHeightSum = 0f
        var rearHeightSum = 0f
        var leftHeightSum = 0f
        var rightHeightSum = 0f

        val driftAngleRad = if (speedAbs > 2.2f) atan2(velLateral, max(1f, abs(velForward))) else 0f
        val driftNorm = (abs(driftAngleRad) / 0.55f).coerceIn(0f, 1f)

        for (wheelState in wheels.values) {
            val local = wheelState.id.restPosWorld
            // Dunyo koordinatasida g'ildirak nuqtasi
            val wx = posX + cosH * local[0] + sinH * (-local[2])
            val wz = posZ + sinH * local[0] + cosH * (local[2])
            val groundY = sampleTerrainHeight(wx, wz, surfaceType)

            wheelState.worldContactPoint[0] = wx
            wheelState.worldContactPoint[1] = groundY
            wheelState.worldContactPoint[2] = wz

            // G'ildirak aylanishi
            val wheelSpeed = velForward / KaroqNodeIds.WHEEL_RADIUS_METERS
            val spinRate = if (wheelState.id.isFront) {
                wheelSpeed
            } else {
                if (currentInput.handbrake) 0f else wheelSpeed + currentInput.throttle * 4.5f * driftNorm
            }
            wheelState.angularVelocityRad = spinRate
            wheelState.spinAngleDeg = (wheelState.spinAngleDeg + spinRate * (180f / PI.toFloat()) * dt) % 360f

            // Sirpanish (drift / burn-out / keskin tormoz) intensivligi
            val brakeLockSlip = if (currentInput.brake > 0.8f && abs(velForward) > 6f) 0.42f else 0f
            val wheelSlip = if (wheelState.id.isFront) {
                max(driftNorm * 0.55f, brakeLockSlip)
            } else {
                val hbSlip = if (currentInput.handbrake && speedAbs > 3f) 0.95f else 0f
                max(max(driftNorm * 1.15f, hbSlip), brakeLockSlip)
            }.coerceIn(0f, 1f)
            wheelState.slipIntensity = lerp(wheelState.slipIntensity, wheelSlip, min(1f, dt * 12f))

            // Amortizator siqilishi (pastki qism tez o'ynaydi, tepa qismni barqaror ushlaydi)
            val nominalBodyBottom = posY + chassisY
            val targetCompression = (groundY - nominalBodyBottom)
                .coerceIn(-suspensionMaxTravel * 0.55f, suspensionMaxTravel)

            // Asimmetrik amortizator (siqilish yumshoq, qaytish boshqarilgan)
            val diff = targetCompression - wheelState.suspensionCompression
            val dampingRate = if (diff > 0f) 28f else 18f
            val springForce = diff * (suspensionSpringK / vehicleMassKg)
            val dampForce = wheelState.suspensionVelocity * (if (diff > 0f) suspensionBumpDamping else suspensionReboundDamping) / vehicleMassKg
            wheelState.suspensionVelocity += (springForce - dampForce) * dt
            wheelState.suspensionCompression = (wheelState.suspensionCompression + wheelState.suspensionVelocity * dt)
                .coerceIn(-suspensionMaxTravel * 0.55f, suspensionMaxTravel)
            wheelState.suspensionCompression = lerp(wheelState.suspensionCompression, targetCompression, min(1f, dt * dampingRate * 0.45f))

            // Yumshoq rezina shina ezilishi (teshilmaydi, zarba yutadi)
            val impactLoad = abs(wheelState.suspensionVelocity) * 0.018f + max(0f, wheelState.suspensionCompression) * 0.14f
            val targetRubberSquash = (0.008f + impactLoad).coerceIn(0.005f, 0.052f)
            wheelState.tireRubberSquash = lerp(wheelState.tireRubberSquash, targetRubberSquash, min(1f, dt * 22f))
            wheelState.grounded = groundY - nominalBodyBottom >= -suspensionRestLength

            wheelHeightSum += groundY
            if (wheelState.id.isFront) frontHeightSum += groundY else rearHeightSum += groundY
            if (wheelState.id.isLeft) leftHeightSum += groundY else rightHeightSum += groundY
        }

        // Kuzov (tepa qism) o'rtacha sirtga sekin moslashadi - g'ildiraklar ostidagi keskin zarbalarni yutadi!
        val avgGroundY = wheelHeightSum * 0.25f
        val groundErrorY = avgGroundY - posY
        val skyhookSpring = 18.5f * groundErrorY
        val skyhookDamp = 9.2f * chassisVelY
        chassisVelY += (skyhookSpring - skyhookDamp) * dt
        posY += chassisVelY * dt
        // Kuzovning vertikal mikro-tebranishi minimal bo'lishi uchun kuchli izolyatsiya
        chassisY = clamp((avgGroundY - posY) * 0.15f, -0.045f, 0.045f)

        // 5. Gravitatsiya va Inersiya: Yon og'ish (Roll) va Old-orqa silkinish (Pitch)
        val lateralAccelG = (velForward * yawRateRad) / gravity
        val terrainRollSlopeDeg = ((rightHeightSum - leftHeightSum) * 0.5f / KaroqNodeIds.TRACK_WIDTH_METERS) * (180f / PI.toFloat())
        val targetRollDeg = clamp(lateralAccelG * 4.8f + terrainRollSlopeDeg * 0.45f, -6.5f, 6.5f)
        val rollTorque = (targetRollDeg - bodyRollDeg) * 52f - bodyRollVel * 11.5f
        bodyRollVel += rollTorque * dt
        bodyRollDeg += bodyRollVel * dt

        val actualLongAccelG = ((velForward - prevVelForward) / dt) / gravity
        val terrainPitchSlopeDeg = ((frontHeightSum - rearHeightSum) * 0.5f / KaroqNodeIds.WHEELBASE_METERS) * (180f / PI.toFloat())
        val targetPitchDeg = clamp(-actualLongAccelG * 3.4f + terrainPitchSlopeDeg * 0.5f, -5.2f, 5.2f)
        val pitchTorque = (targetPitchDeg - bodyPitchDeg) * 48f - bodyPitchVel * 10.8f
        bodyPitchVel += pitchTorque * dt
        bodyPitchDeg += bodyPitchVel * dt
    }

    private fun stepDoors(dt: Float) {
        for (door in doors.values) {
            val target = if (door.isOpen) 1f else 0f
            val stiffness = 54f
            val damping = 11.5f
            val accel = (target - door.openProgress) * stiffness - door.openVelocity * damping
            door.openVelocity += accel * dt
            door.openProgress = (door.openProgress + door.openVelocity * dt).coerceIn(0f, 1.04f)
            if (abs(target - door.openProgress) < 0.002f && abs(door.openVelocity) < 0.01f) {
                door.openProgress = target
                door.openVelocity = 0f
            }
            door.currentAngleDeg = door.id.maxOpenAngleDeg * door.openProgress
        }
    }

    fun sampleTerrainHeight(x: Float, z: Float, surface: SurfaceType): Float {
        terrainHeightSampler?.let { return it(x, z, surface) }
        val amp = surface.bumpAmplitude
        val freq = surface.bumpFrequency
        return when (surface) {
            SurfaceType.ASPHALT -> {
                sin(x * 0.25f) * cos(z * 0.25f) * amp
            }
            SurfaceType.DIRT -> {
                (sin(x * freq) * cos(z * freq * 0.8f) * 0.65f +
                    sin((x + z) * freq * 1.9f) * 0.35f) * amp
            }
            SurfaceType.GRAVEL_ROCK -> {
                val base = sin(x * freq) * sin(z * freq) * 0.55f
                val rocks = abs(sin(x * 3.4f + 1.1f) * cos(z * 3.8f)) * 0.65f
                (base + rocks - 0.25f) * amp
            }
            SurfaceType.BUMP_COBBLESTONE -> {
                // Takroriy speed-bump va chuqurchalar
                val wave = sin(z * 0.55f)
                val bump = if (wave > 0.72f) (wave - 0.72f) * 3.5f else 0f
                val cross = sin(x * 1.1f) * cos(z * 1.3f) * 0.28f
                (bump + cross) * amp
            }
        }
    }

    private fun buildSnapshot(): VehicleSnapshot {
        val speedMs = sqrt(velForward * velForward + velLateral * velLateral)
        val maxSlip = wheels.values.maxOfOrNull { it.slipIntensity } ?: 0f
        val driftAngleDeg = if (speedMs > 2.2f) {
            atan2(velLateral, max(1f, abs(velForward))) * (180f / PI.toFloat())
        } else {
            0f
        }
        val exhaustSmoke = (0.14f + currentInput.throttle * 0.75f + (engineRpm / 7000f) * 0.25f).coerceIn(0.1f, 1f)
        return VehicleSnapshot(
            posX = posX,
            posY = posY,
            posZ = posZ,
            headingDeg = headingRad * (180f / PI.toFloat()),
            speedMs = speedMs,
            speedKmh = speedMs * 3.6f,
            engineRpm = engineRpm,
            gear = currentGear,
            throttleLoad = currentInput.throttle,
            brakeLoad = currentInput.brake,
            steeringWheelAngleDeg = steeringWheelAngleDeg,
            frontWheelSteerDeg = frontSteerDeg,
            bodyRollDeg = bodyRollDeg,
            bodyPitchDeg = bodyPitchDeg,
            chassisRideOffsetY = chassisY,
            driftAngleDeg = driftAngleDeg,
            isDrifting = maxSlip > 0.35f && speedMs > 4.5f,
            maxTireSlip = maxSlip,
            backfirePulse = backfirePulse,
            exhaustSmokeIntensity = exhaustSmoke,
            surfaceType = surfaceType
        )
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

    private fun moveToward(current: Float, target: Float, maxDelta: Float): Float {
        val diff = target - current
        return if (abs(diff) <= maxDelta) target else current + sign(diff) * maxDelta
    }

    private fun clamp(v: Float, minV: Float, maxV: Float): Float = max(minV, min(maxV, v))
}
