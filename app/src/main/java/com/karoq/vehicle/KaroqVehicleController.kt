package com.karoq.vehicle

import android.content.Context
import android.opengl.GLSurfaceView

/**
 * Asosiy o'yin bilan integratsiya qilish uchun tayyor, yaxlit Skoda Karoq boshqaruv paketi.
 * Barcha qismlar (4 g'ildirak, rul, 5 eshik, amortizator, tutun/backfire, ovoz) bitta fasad orqali boshqariladi.
 */
class KaroqVehicleController(context: Context) {

    val physics = VehiclePhysicsEngine()
    val audio = VehicleAudioEngine(context)

    @Volatile
    var latestSnapshot: VehiclePhysicsEngine.VehicleSnapshot = VehiclePhysicsEngine.VehicleSnapshot()
        private set

    @Volatile
    var loadedModel: GlbModelLoader.LoadedGlbModel? = null
        private set

    val renderer: KaroqVehicleRenderer = KaroqVehicleRenderer(
        context = context,
        physics = physics,
        onSnapshotUpdated = { snap ->
            latestSnapshot = snap
            audio.updateTelemetry(snap)
            telemetryListener?.invoke(snap)
        },
        onModelReady = { glb ->
            loadedModel = glb
        }
    )

    private var telemetryListener: ((VehiclePhysicsEngine.VehicleSnapshot) -> Unit)? = null

    fun attachToGLSurfaceView(glView: GLSurfaceView) {
        glView.setEGLContextClientVersion(3)
        glView.setEGLConfigChooser(8, 8, 8, 8, 24, 0)
        glView.setRenderer(renderer)
        glView.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
    }

    fun setTelemetryListener(listener: ((VehiclePhysicsEngine.VehicleSnapshot) -> Unit)?) {
        telemetryListener = listener
    }

    fun setControls(
        throttle: Float,
        brake: Float,
        steer: Float,
        handbrake: Boolean = false,
        reverseRequested: Boolean = false
    ) {
        physics.setControlInput(
            VehiclePhysicsEngine.ControlInput(
                throttle = throttle,
                brake = brake,
                steer = steer,
                handbrake = handbrake,
                reverseRequested = reverseRequested
            )
        )
    }

    fun setSurfaceType(surface: VehiclePhysicsEngine.SurfaceType) {
        physics.surfaceType = surface
    }

    fun setCustomTerrainSampler(sampler: ((x: Float, z: Float, surface: VehiclePhysicsEngine.SurfaceType) -> Float)?) {
        physics.terrainHeightSampler = sampler
    }

    fun toggleDoor(doorId: KaroqNodeIds.DoorId): Boolean = physics.toggleDoor(doorId)

    fun setDoorOpen(doorId: KaroqNodeIds.DoorId, open: Boolean) {
        physics.setDoorOpen(doorId, open)
    }

    /**
     * Aniq GLB Node ID nomi orqali eshikni ochish/yopish (masalan: "door_lf_dummy", "boot_dummy").
     */
    fun setDoorOpenByNodeId(nodeId: String, open: Boolean): Boolean {
        val door = KaroqNodeIds.DoorId.fromNodeId(nodeId) ?: return false
        physics.setDoorOpen(door, open)
        return true
    }

    fun openAllDoors() = physics.setAllDoorsOpen(true)

    fun closeAllDoors() = physics.setAllDoorsOpen(false)

    fun setCameraMode(mode: KaroqVehicleRenderer.CameraMode) {
        renderer.cameraMode = mode
    }

    fun adjustOrbitCamera(deltaYawDeg: Float, deltaPitchDeg: Float, zoomDelta: Float = 0f) {
        renderer.adjustOrbitCamera(deltaYawDeg, deltaPitchDeg, zoomDelta)
    }

    fun triggerBackfire() = physics.triggerBackfire()

    fun resetVehicle(x: Float = 0f, z: Float = 0f, headingDeg: Float = 0f) {
        physics.resetPosition(x, z, headingDeg)
    }

    /**
     * Asosiy o'yinda aniq Node ID bo'yicha jonli dunyo matritsasini olish (masalan: "wheel.003", "door_ok").
     */
    fun getNodeWorldMatrix(nodeId: String): FloatArray? =
        loadedModel?.findNodeById(nodeId)?.runtimeMatrix

    fun getWheelState(wheelId: KaroqNodeIds.WheelId): VehiclePhysicsEngine.WheelPhysicsState =
        physics.wheels.getValue(wheelId)

    fun onResume(glView: GLSurfaceView? = null) {
        glView?.onResume()
        audio.start()
    }

    fun onPause(glView: GLSurfaceView? = null) {
        glView?.onPause()
        audio.stop()
    }
}
