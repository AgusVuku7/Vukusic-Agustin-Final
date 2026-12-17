package ar.edu.dai.robotmonitor.domain

/** Motivo por el que no se permite iniciar una solicitud. */
enum class RequestBlock(val message: String) {
    IN_FLIGHT("Ya hay una solicitud en curso para este robot"),
    NOT_IDLE("El robot no está en estado IDLE"),
    LOW_BATTERY("Batería menor al 20%"),
    STALE_TELEMETRY("Telemetría de más de 30 s de antigüedad"),
    UNKNOWN_ROBOT("El robot ya no figura en la flota")
}

sealed interface RequestState {
    /** Solicitud enviada, sin respuesta todavía. */
    data object InFlight : RequestState
    /** El gateway aceptó la solicitud. No demuestra ejecución física. */
    data class Accepted(val detail: String) : RequestState
    /** Rechazo explícito del gateway. */
    data class Rejected(val detail: String) : RequestState
    /** Falla de comunicación: no se sabe si el gateway la recibió. */
    data class Unknown(val detail: String) : RequestState
    /** Intento bloqueado por la validación. */
    data class Blocked(val reason: RequestBlock) : RequestState
}

/** Única fuente de la regla; la usan el botón (habilitado) y la acción del ViewModel. */
object RequestRules {
    fun check(robot: Robot, now: Long, inFlight: Boolean): RequestBlock? = when {
        inFlight -> RequestBlock.IN_FLIGHT
        robot.status != RobotStatus.IDLE -> RequestBlock.NOT_IDLE
        robot.battery < MIN_BATTERY_TO_REQUEST -> RequestBlock.LOW_BATTERY
        robot.ageMs(now) > MAX_TELEMETRY_AGE_MS -> RequestBlock.STALE_TELEMETRY
        else -> null
    }
}
