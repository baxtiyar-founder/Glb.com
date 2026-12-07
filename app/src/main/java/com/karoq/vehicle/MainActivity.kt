package com.karoq.vehicle

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Sof Android Native boshqaruv oynasi (Kotlin + OpenGL ES 3.0).
 * OpenGL ES 3.0 sahnasi ustida native Android sensorli rul, gaz, tormoz, drift,
 * 5 ta eshik va yo'l sirti boshqaruvi ishlaydi.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var glView: GLSurfaceView
    private lateinit var controller: KaroqVehicleController
    private lateinit var telemetryText: TextView

    private var throttleInput = 0f
    private var brakeInput = 0f
    private var steerInput = 0f
    private var handbrakeInput = false

    private var lastOrbitX = 0f
    private var lastOrbitY = 0f
    private var orbitDragging = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        controller = KaroqVehicleController(this)

        val root = FrameLayout(this)
        glView = GLSurfaceView(this)
        controller.attachToGLSurfaceView(glView)

        // Orbit kamera uchun ekranni surish
        glView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastOrbitX = event.x
                    lastOrbitY = event.y
                    orbitDragging = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (orbitDragging && controller.renderer.cameraMode == KaroqVehicleRenderer.CameraMode.ORBIT_INSPECT) {
                        val dx = event.x - lastOrbitX
                        val dy = event.y - lastOrbitY
                        lastOrbitX = event.x
                        lastOrbitY = event.y
                        controller.adjustOrbitCamera(-dx * 0.25f, dy * 0.2f)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    orbitDragging = false
                }
            }
            true
        }
        root.addView(glView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        // Yuqori panel: tezlik, uzatma, sirt va kameralar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 16, 24, 12)
        }

        telemetryText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(0x9910141A.toInt())
            setPadding(18, 10, 18, 10)
            text = "0 km/h | N1 | 850 RPM"
        }
        topBar.addView(telemetryText)

        val surfaceNames = listOf(
            VehiclePhysicsEngine.SurfaceType.ASPHALT to "Asfalt",
            VehiclePhysicsEngine.SurfaceType.DIRT to "Tuproq",
            VehiclePhysicsEngine.SurfaceType.GRAVEL_ROCK to "Toshli",
            VehiclePhysicsEngine.SurfaceType.BUMP_COBBLESTONE to "Notekis"
        )
        for ((surface, title) in surfaceNames) {
            topBar.addView(createHudButton(title) {
                controller.setSurfaceType(surface)
            })
        }

        var camIdx = 0
        val camModes = KaroqVehicleRenderer.CameraMode.entries
        topBar.addView(createHudButton("Kamera") {
            camIdx = (camIdx + 1) % camModes.size
            controller.setCameraMode(camModes[camIdx])
        })

        topBar.addView(createHudButton("Ovoz") {
            controller.audio.setMuted(!controller.audio.isMuted())
        })

        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ))

        // O'ng tepa: 5 ta eshik va Backfire tugmalari
        val doorPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(16, 110, 20, 16)
        }
        val doorButtons = listOf(
            KaroqNodeIds.DoorId.FRONT_LEFT to "Old Chap",
            KaroqNodeIds.DoorId.REAR_LEFT to "Orqa Chap",
            KaroqNodeIds.DoorId.FRONT_RIGHT to "Old O'ng",
            KaroqNodeIds.DoorId.REAR_RIGHT to "Orqa O'ng",
            KaroqNodeIds.DoorId.TAILGATE_TRUNK to "Yukxona"
        )
        for ((doorId, label) in doorButtons) {
            doorPanel.addView(createHudButton(label) {
                controller.toggleDoor(doorId)
            })
        }
        doorPanel.addView(createHudButton("Hammasi") {
            val anyClosed = controller.physics.doors.values.any { !it.isOpen }
            if (anyClosed) controller.openAllDoors() else controller.closeAllDoors()
        })
        doorPanel.addView(createHudButton("Olov") {
            controller.triggerBackfire()
        })
        root.addView(doorPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.TOP
        ))

        // Chap pastki burchak: Sensorli Rul
        val steeringWheelView = NativeSteeringWheelView(this) { steer ->
            steerInput = steer
            pushControls()
        }
        val steerLp = FrameLayout.LayoutParams(300, 300, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = 36
            bottomMargin = 28
        }
        root.addView(steeringWheelView, steerLp)

        // O'ng pastki burchak: Drift (Handbrake), Tormoz va Gaz pedallari
        val pedalBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        pedalBar.addView(createHoldButton("DRIFT", 0xCCF59E0B.toInt()) { down ->
            handbrakeInput = down
            pushControls()
        }, LinearLayout.LayoutParams(150, 130).apply { rightMargin = 16 })

        pedalBar.addView(createHoldButton("TORMOZ", 0xCCDC2626.toInt()) { down ->
            brakeInput = if (down) 1f else 0f
            pushControls()
        }, LinearLayout.LayoutParams(150, 155).apply { rightMargin = 16 })

        pedalBar.addView(createHoldButton("GAZ", 0xCC16A34A.toInt()) { down ->
            throttleInput = if (down) 1f else 0f
            pushControls()
        }, LinearLayout.LayoutParams(165, 200))

        val pedalLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply {
            rightMargin = 32
            bottomMargin = 28
        }
        root.addView(pedalBar, pedalLp)

        setContentView(root)

        controller.setTelemetryListener { snap ->
            runOnUiThread {
                val gearText = if (snap.gear < 0) "R" else "D${snap.gear}"
                val driftFlag = if (snap.isDrifting) " | DRIFT" else ""
                telemetryText.text = "${snap.speedKmh.roundToInt()} km/h | $gearText | ${snap.engineRpm.roundToInt()} RPM | ${snap.surfaceType.labelUz}$driftFlag"
                steeringWheelView.displayAngleDeg = snap.steeringWheelAngleDeg
            }
        }
    }

    private fun pushControls() {
        controller.setControls(
            throttle = throttleInput,
            brake = brakeInput,
            steer = steerInput,
            handbrake = handbrakeInput,
            reverseRequested = brakeInput > 0.5f && controller.latestSnapshot.speedKmh < 3f && throttleInput < 0.05f
        )
    }

    private fun createHudButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            setBackgroundColor(0xAA1F2937.toInt())
            setPadding(18, 12, 18, 12)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(8, 4, 4, 4)
            }
            setOnClickListener { onClick() }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createHoldButton(label: String, bgColor: Int, onHoldChanged: (Boolean) -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setBackgroundColor(bgColor)
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.alpha = 0.72f
                        onHoldChanged(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.alpha = 1f
                        onHoldChanged(false)
                    }
                }
                true
            }
        }
    }

    override fun onResume() {
        super.onResume()
        controller.onResume(glView)
    }

    override fun onPause() {
        controller.onPause(glView)
        super.onPause()
    }

    /**
     * Native Android Canvas asosidagi silliq sensorli rul komponenti.
     */
    private class NativeSteeringWheelView(
        context: Context,
        private val onSteerChanged: (Float) -> Unit
    ) : View(context) {

        var displayAngleDeg: Float = 0f
            set(value) {
                field = value
                invalidate()
            }

        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 22f
            color = 0xDDE5E7EB.toInt()
        }
        private val spokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 14f
            color = 0xCC9CA3AF.toInt()
        }
        private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF1F2937.toInt()
        }
        private val bounds = RectF()
        private var touching = false

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width * 0.5f
            val cy = height * 0.5f
            val r = min(cx, cy) - 24f
            bounds.set(cx - r, cy - r, cx + r, cy + r)

            canvas.save()
            canvas.rotate(displayAngleDeg * 0.35f, cx, cy)
            canvas.drawOval(bounds, ringPaint)
            for (deg in floatArrayOf(0f, 180f, 270f)) {
                val rad = deg * PI.toFloat() / 180f
                canvas.drawLine(cx, cy, cx + cos(rad) * r, cy + sin(rad) * r, spokePaint)
            }
            canvas.drawCircle(cx, cy, r * 0.24f, centerPaint)
            canvas.restore()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val cx = width * 0.5f
            val cy = height * 0.5f
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    touching = true
                    val dx = event.x - cx
                    val dy = event.y - cy
                    val norm = (dx / (cx * 0.85f)).coerceIn(-1f, 1f)
                    val angleHint = (atan2(dx, -dy) / (PI.toFloat() * 0.55f)).coerceIn(-1f, 1f)
                    val steer = if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) norm else angleHint
                    onSteerChanged(steer)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    onSteerChanged(0f)
                    invalidate()
                }
            }
            return true
        }
    }
}
