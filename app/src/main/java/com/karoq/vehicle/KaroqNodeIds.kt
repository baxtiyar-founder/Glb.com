package com.karoq.vehicle

/**
 * 2019 Skoda Karoq GLB modelining barcha aniq Node ID, Mesh ID va Material ID bog'lanishlari.
 * Barcha nomlar to'g'ridan-to'g'ri `2019_skoda_karoq.glb` iyerarxiyasidan olingan.
 */
object KaroqNodeIds {

    const val ASSET_FILE_NAME = "2019_skoda_karoq.glb"
    const val MODEL_URL_MAIN =
        "https://raw.githubusercontent.com/baxtiyar-founder/glb-modellerimdi-urlama/main/2019_skoda_karoq.glb"
    const val MODEL_URL_COMMIT =
        "https://raw.githubusercontent.com/baxtiyar-founder/glb-modellerimdi-urlama/d822b3f98cb4a83da9332ac0b0ac905134bd432d/2019_skoda_karoq.glb"

    // Asosiy kuzov va shassi tugunlari (Node IDs)
    const val NODE_ROOT = "karoq"
    const val NODE_CHASSIS_DUMMY = "chassis_dummy"
    const val NODE_CHASSIS = "chassis"
    const val NODE_BODY_UNDER = "body"
    const val NODE_BODY_PRIMARY = "body.001"
    const val NODE_BODY_REAR_TRIM = "body.003"
    const val NODE_HEADLIGHTS = "fars"
    const val NODE_TAILLIGHT_LEFT = "boot_ok.001"
    const val NODE_TAILLIGHT_RIGHT = "boot_ok.002"
    const val NODE_REAR_PLATE_TRIM = "boot_ok"
    const val NODE_INTERIOR = "interior"
    const val NODE_DASHBOARD_PANEL = "panel"
    const val NODE_GLASS_REAR = "glass"
    const val NODE_GLASS_FRONT = "glass.001"

    // 4 ta g'ildirak Node ID lari (GLB ichidagi aniq nomlar)
    const val NODE_WHEEL_GROUP = "wheel_rf_dummy"
    const val NODE_WHEEL_FR = "wheel"      // Old o'ng (+X, -Z)
    const val NODE_WHEEL_RR = "wheel.001"  // Orqa o'ng (+X, +Z)
    const val NODE_WHEEL_RL = "wheel.002"  // Orqa chap (-X, +Z, scaleX = -1)
    const val NODE_WHEEL_FL = "wheel.003"  // Old chap (-X, -Z, scaleX = -1)

    // 5 ta eshikning burilish (hinge/dummy) va qanot Node ID lari
    const val NODE_DOOR_FL_PIVOT = "door_lf_dummy"
    const val NODE_DOOR_FL_LEAF = "door_ok"
    const val NODE_DOOR_RL_PIVOT = "door_lr_dummy"
    const val NODE_DOOR_RL_LEAF = "door_ok.001"
    const val NODE_DOOR_RR_PIVOT = "door_rr_dummy"
    const val NODE_DOOR_RR_LEAF = "door_ok.002"
    const val NODE_DOOR_FR_PIVOT = "door_rf_dummy"
    const val NODE_DOOR_FR_LEAF = "door_ok.003"
    const val NODE_DOOR_TRUNK_PIVOT = "boot_dummy"
    const val NODE_DOOR_TRUNK_LEAF = "boot_ok.003"

    // Rul, amortizator va tutun/olov effektlari uchun tayanch Node/Anchor ID lar
    const val NODE_STEERING_WHEEL = "steering_wheel"          // Ajratilgan rul modeli bo'lsa avtomatik bog'lanadi
    const val NODE_STEERING_ANCHOR = "karoq_steering_anchor"  // Salon ichidagi haydovchi rul o'qi (-0.38, 0.96, -0.42)
    const val NODE_SUSPENSION_FL = "suspension_fl_anchor"
    const val NODE_SUSPENSION_FR = "suspension_fr_anchor"
    const val NODE_SUSPENSION_RL = "suspension_rl_anchor"
    const val NODE_SUSPENSION_RR = "suspension_rr_anchor"
    const val NODE_EXHAUST_LEFT = "exhaust_left_emitter"
    const val NODE_EXHAUST_RIGHT = "exhaust_right_emitter"
    const val NODE_TIRE_SMOKE_FL = "tire_smoke_fl"
    const val NODE_TIRE_SMOKE_FR = "tire_smoke_fr"
    const val NODE_TIRE_SMOKE_RL = "tire_smoke_rl"
    const val NODE_TIRE_SMOKE_RR = "tire_smoke_rr"

    // Asosiy Mesh ID lar
    const val MESH_BODY_PRIMARY = "body.001_primary_0"
    const val MESH_BODY_TRIM = "body.001_body.0_0"
    const val MESH_BODY_UNDER = "body_body.0_0"
    const val MESH_DASHBOARD_PANEL = "panel_panel.0_0"
    const val MESH_INTERIOR_BASE = "interior_interior.0_0"
    const val MESH_HEADLIGHT = "fars_right front light_0"
    const val MESH_DOOR_FL_PRIMARY = "door_ok_primary_0"
    const val MESH_DOOR_RL_PRIMARY = "door_ok.001_primary_0"
    const val MESH_DOOR_RR_PRIMARY = "door_ok.002_primary_0"
    const val MESH_DOOR_FR_PRIMARY = "door_ok.003_primary_0"
    const val MESH_TRUNK_PRIMARY = "boot_ok.003_primary_0"
    const val MESH_WHEEL_FR_TIRE = "wheel_wheel.5_0"
    const val MESH_WHEEL_RR_TIRE = "wheel.001_wheel.5_0"
    const val MESH_WHEEL_RL_TIRE = "wheel.002_wheel.5_0"
    const val MESH_WHEEL_FL_TIRE = "wheel.003_wheel.5_0"

    // GLB o'lchamlari (metrda)
    const val WHEEL_RADIUS_METERS = 0.396f
    const val WHEELBASE_METERS = 3.074f
    const val TRACK_WIDTH_METERS = 1.862f

    // Glushitel (exhaust) va rul koordinatalari (kuzov mahalliy koordinatasida: Y yuqoriga, -Z oldinga)
    val EXHAUST_LEFT_LOCAL = floatArrayOf(-0.56f, 0.24f, 2.46f)
    val EXHAUST_RIGHT_LOCAL = floatArrayOf(0.56f, 0.24f, 2.46f)
    val STEERING_ANCHOR_LOCAL = floatArrayOf(-0.38f, 0.96f, -0.44f)

    // Eshiklar va ularning aylanish o'qlari / maksimal ochilish burchaklari
    enum class DoorId(
        val pivotNodeId: String,
        val leafNodeId: String,
        val primaryMeshId: String,
        val axis: Axis,
        val maxOpenAngleDeg: Float
    ) {
        FRONT_LEFT(
            pivotNodeId = NODE_DOOR_FL_PIVOT,
            leafNodeId = NODE_DOOR_FL_LEAF,
            primaryMeshId = MESH_DOOR_FL_PRIMARY,
            axis = Axis.CHASSIS_Z,
            maxOpenAngleDeg = -68f
        ),
        REAR_LEFT(
            pivotNodeId = NODE_DOOR_RL_PIVOT,
            leafNodeId = NODE_DOOR_RL_LEAF,
            primaryMeshId = MESH_DOOR_RL_PRIMARY,
            axis = Axis.CHASSIS_Z,
            maxOpenAngleDeg = -64f
        ),
        REAR_RIGHT(
            pivotNodeId = NODE_DOOR_RR_PIVOT,
            leafNodeId = NODE_DOOR_RR_LEAF,
            primaryMeshId = MESH_DOOR_RR_PRIMARY,
            axis = Axis.CHASSIS_Z,
            maxOpenAngleDeg = 64f
        ),
        FRONT_RIGHT(
            pivotNodeId = NODE_DOOR_FR_PIVOT,
            leafNodeId = NODE_DOOR_FR_LEAF,
            primaryMeshId = MESH_DOOR_FR_PRIMARY,
            axis = Axis.CHASSIS_Z,
            maxOpenAngleDeg = 68f
        ),
        TAILGATE_TRUNK(
            pivotNodeId = NODE_DOOR_TRUNK_PIVOT,
            leafNodeId = NODE_DOOR_TRUNK_LEAF,
            primaryMeshId = MESH_TRUNK_PRIMARY,
            axis = Axis.CHASSIS_X,
            maxOpenAngleDeg = -78f
        );

        companion object {
            fun fromNodeId(nodeId: String): DoorId? =
                entries.firstOrNull { it.pivotNodeId == nodeId || it.leafNodeId == nodeId }
        }
    }

    enum class WheelId(
        val nodeId: String,
        val tireMeshId: String,
        val suspensionAnchorId: String,
        val smokeAnchorId: String,
        val isFront: Boolean,
        val isLeft: Boolean,
        val mirroredX: Boolean,
        val restPosWorld: FloatArray
    ) {
        FRONT_LEFT(
            nodeId = NODE_WHEEL_FL,
            tireMeshId = MESH_WHEEL_FL_TIRE,
            suspensionAnchorId = NODE_SUSPENSION_FL,
            smokeAnchorId = NODE_TIRE_SMOKE_FL,
            isFront = true,
            isLeft = true,
            mirroredX = true,
            restPosWorld = floatArrayOf(-0.932f, 0.404f, -1.454f)
        ),
        FRONT_RIGHT(
            nodeId = NODE_WHEEL_FR,
            tireMeshId = MESH_WHEEL_FR_TIRE,
            suspensionAnchorId = NODE_SUSPENSION_FR,
            smokeAnchorId = NODE_TIRE_SMOKE_FR,
            isFront = true,
            isLeft = false,
            mirroredX = false,
            restPosWorld = floatArrayOf(0.930f, 0.404f, -1.454f)
        ),
        REAR_LEFT(
            nodeId = NODE_WHEEL_RL,
            tireMeshId = MESH_WHEEL_RL_TIRE,
            suspensionAnchorId = NODE_SUSPENSION_RL,
            smokeAnchorId = NODE_TIRE_SMOKE_RL,
            isFront = false,
            isLeft = true,
            mirroredX = true,
            restPosWorld = floatArrayOf(-0.932f, 0.408f, 1.620f)
        ),
        REAR_RIGHT(
            nodeId = NODE_WHEEL_RR,
            tireMeshId = MESH_WHEEL_RR_TIRE,
            suspensionAnchorId = NODE_SUSPENSION_RR,
            smokeAnchorId = NODE_TIRE_SMOKE_RR,
            isFront = false,
            isLeft = false,
            mirroredX = false,
            restPosWorld = floatArrayOf(0.930f, 0.408f, 1.620f)
        );

        companion object {
            fun fromNodeId(nodeId: String): WheelId? =
                entries.firstOrNull { it.nodeId == nodeId }
        }
    }

    enum class Axis {
        CHASSIS_X,
        CHASSIS_Y,
        CHASSIS_Z
    }

    /**
     * Barcha boshqariladigan qism ID lari xaritasi (Asosiy o'yin bilan integratsiya uchun).
     */
    val ALL_MANAGED_NODE_IDS: List<String> = listOf(
        NODE_CHASSIS,
        NODE_BODY_PRIMARY,
        NODE_WHEEL_FL,
        NODE_WHEEL_FR,
        NODE_WHEEL_RL,
        NODE_WHEEL_RR,
        NODE_DOOR_FL_PIVOT,
        NODE_DOOR_RL_PIVOT,
        NODE_DOOR_RR_PIVOT,
        NODE_DOOR_FR_PIVOT,
        NODE_DOOR_TRUNK_PIVOT,
        NODE_DASHBOARD_PANEL,
        NODE_STEERING_WHEEL,
        NODE_STEERING_ANCHOR,
        NODE_SUSPENSION_FL,
        NODE_SUSPENSION_FR,
        NODE_SUSPENSION_RL,
        NODE_SUSPENSION_RR,
        NODE_EXHAUST_LEFT,
        NODE_EXHAUST_RIGHT,
        NODE_TIRE_SMOKE_FL,
        NODE_TIRE_SMOKE_FR,
        NODE_TIRE_SMOKE_RL,
        NODE_TIRE_SMOKE_RR
    )
}
