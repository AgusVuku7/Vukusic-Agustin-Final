package ar.edu.dai.robotmonitor.data

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ar.edu.dai.robotmonitor.domain.Robot
import ar.edu.dai.robotmonitor.domain.RobotStatus
import ar.edu.dai.robotmonitor.domain.RequestState
import ar.edu.dai.robotmonitor.local.RobotDatabase
import ar.edu.dai.robotmonitor.local.RobotEntity
import ar.edu.dai.robotmonitor.remote.ApiClient
import ar.edu.dai.robotmonitor.remote.RobotDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import retrofit2.HttpException
import java.io.IOException

sealed interface RefreshResult {
    data object Success : RefreshResult
    data class Failure(val message: String) : RefreshResult
}

/** La respuesta llegó pero no cumple el contrato: se rechaza completa. */
private class InvalidPayloadException(message: String) : Exception(message)

class RobotRepository(context: Context, private val db: RobotDatabase, private val client: ApiClient) {
    // Guarda solo "hubo al menos una descarga válida": distingue flota vacía confirmada de nunca descargó
    // sin cambiar el esquema de Room.
    private val prefs = context.applicationContext.getSharedPreferences("fleet_sync", Context.MODE_PRIVATE)
    private val dao = db.robotDao()

    /** true si alguna vez se guardó una flota válida (aunque haya sido vacía). */
    suspend fun hadValidSync(): Boolean = withContext(Dispatchers.IO) { prefs.getBoolean(KEY_SYNCED, false) }

    /** Fuente de verdad observable: lo que hay guardado en Room. */
    val robots: Flow<List<Robot>> = dao.observarTodos().map { rows -> rows.map { it.toDomain() } }

    /**
     * Descarga la flota completa y reemplaza lo guardado en una sola transacción.
     * Ante cualquier error (red, HTTP, payload inválido) no se toca la última copia válida.
     */
    suspend fun refresh(): RefreshResult = try {
        val validated = validate(client.api.obtenerRobots())
        db.withTransaction {
            dao.eliminarTodos()
            dao.insertarTodos(validated)
        }
        prefs.edit().putBoolean(KEY_SYNCED, true).apply() // después del commit: una falla nunca lo escribe
        RefreshResult.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: InvalidPayloadException) {
        RefreshResult.Failure("Respuesta inválida (${e.message}); se conserva la última flota válida")
    } catch (e: HttpException) {
        RefreshResult.Failure("El servicio respondió con error HTTP ${e.code()}")
    } catch (e: IOException) {
        RefreshResult.Failure("No se pudo consultar la flota (${e.message ?: "sin respuesta"})")
    } catch (e: Exception) {
        RefreshResult.Failure("No se pudo interpretar la respuesta de la flota")
    }

    /**
     * Valida el lote completo antes de escribir: nulos, rangos, estados e IDs repetidos.
     * Una lista vacía es válida (flota vacía confirmada).
     */
    private fun validate(raw: List<RobotDto?>): List<RobotEntity> {
        val seen = HashSet<String>()
        return raw.mapIndexed { index, dto ->
            if (dto == null) throw InvalidPayloadException("elemento nulo en la posición $index")
            // Gson puede dejar en null campos declarados no nulos en Kotlin.
            val id: String? = dto.id
            val name: String? = dto.name
            val sector: String? = dto.sector
            val status: String? = dto.status
            if (id.isNullOrBlank()) throw InvalidPayloadException("ID vacío en la posición $index")
            if (!seen.add(id)) throw InvalidPayloadException("ID repetido: $id")
            if (name == null || sector == null) throw InvalidPayloadException("datos incompletos en $id")
            if (dto.battery !in 0..100) throw InvalidPayloadException("batería fuera de rango en $id")
            if (status == null || RobotStatus.entries.none { it.name == status })
                throw InvalidPayloadException("estado inválido en $id")
            if (dto.updatedAt <= 0L) throw InvalidPayloadException("marca de tiempo inválida en $id")
            RobotEntity(id, name, sector, dto.battery, status, dto.updatedAt)
        }
    }

    /** POST de operación. Solo `accepted=false` es rechazo; cualquier falla es resultado desconocido. */
    suspend fun solicitar(id: String): RequestState = try {
        val reply = client.api.solicitarOperacion(id)
        if (reply.accepted) RequestState.Accepted(reply.detail ?: "Solicitud aceptada")
        else RequestState.Rejected(reply.detail ?: "Solicitud rechazada")
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpException) {
        RequestState.Unknown("Sin confirmación (HTTP ${e.code()})")
    } catch (e: Exception) {
        RequestState.Unknown("Sin respuesta del gateway: no se sabe si se recibió")
    }

    private companion object { const val KEY_SYNCED = "had_valid_sync" }

    private fun RobotEntity.toDomain() =
        Robot(id, name, sector, battery, RobotStatus.valueOf(status), updatedAt)
}
