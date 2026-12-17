package ar.edu.dai.robotmonitor.domain

enum class RobotStatus { IDLE, WORKING, ERROR }

/** Un robot crítico está en ERROR o tiene batería estrictamente menor al umbral. */
const val CRITICAL_BATTERY = 20

/** Batería mínima (inclusive) para poder solicitar una operación. */
const val MIN_BATTERY_TO_REQUEST = 20

/** Antigüedad máxima (inclusive) de la telemetría para solicitar una operación. */
const val MAX_TELEMETRY_AGE_MS = 30_000L

data class Robot(
    val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: RobotStatus,
    val updatedAt: Long
) {
    val isCritical: Boolean get() = status == RobotStatus.ERROR || battery < CRITICAL_BATTERY
    fun ageMs(now: Long): Long = (now - updatedAt).coerceAtLeast(0L)
}

enum class FleetFilter { ALL, CRITICAL }
