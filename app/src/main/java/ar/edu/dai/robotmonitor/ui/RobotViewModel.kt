package ar.edu.dai.robotmonitor.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ar.edu.dai.robotmonitor.data.OperatorRepository
import ar.edu.dai.robotmonitor.data.RefreshResult
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.domain.Robot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Qué muestra la pantalla de flota. Salen de combinar lo guardado con el resultado de la consulta. */
enum class FleetPhase { INITIAL_LOADING, EMPTY_CONFIRMED, ERROR_NO_DATA, CONTENT }

data class OperatorUi(val loading: Boolean = false, val message: String = "Sin consulta")

data class RobotUiState(
    val phase: FleetPhase = FleetPhase.INITIAL_LOADING,
    val robots: List<Robot> = emptyList(),
    val loading: Boolean = false,
    /** Aviso de la última consulta fallida; con datos guardados la lista sigue visible. */
    val refreshError: String? = null,
    val operator: OperatorUi = OperatorUi(),
    val result: String = "Sin solicitudes"
)

class RobotViewModel(
    private val robots: RobotRepository,
    private val operators: OperatorRepository,
    @Suppress("unused") private val saved: SavedStateHandle
) : ViewModel() {

    private data class FetchState(val everSucceeded: Boolean = false, val error: String? = null)

    /** null hasta la primera emisión de Room: distingue "todavía no sé" de "lista vacía". */
    private val stored = MutableStateFlow<List<Robot>?>(null)
    private val fetch = MutableStateFlow(FetchState())
    private val loading = MutableStateFlow(false)
    private val operator = MutableStateFlow(OperatorUi())
    private val result = MutableStateFlow("Sin solicitudes")

    val state: StateFlow<RobotUiState> = combine(stored, fetch, loading, operator, result) { s, f, l, op, res ->
        val phase = when {
            s == null -> FleetPhase.INITIAL_LOADING
            s.isNotEmpty() -> FleetPhase.CONTENT
            f.everSucceeded -> FleetPhase.EMPTY_CONFIRMED
            f.error != null -> FleetPhase.ERROR_NO_DATA
            else -> FleetPhase.INITIAL_LOADING
        }
        RobotUiState(phase, s.orEmpty(), l, f.error, op, res)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RobotUiState())

    init {
        viewModelScope.launch { robots.robots.collect { stored.value = it } }
        refresh() // carga inicial: una vez por ViewModel, no por recomposición
    }

    fun refresh() {
        if (loading.value) return // no se superponen consultas
        loading.value = true
        viewModelScope.launch {
            try {
                when (val r = robots.refresh()) {
                    RefreshResult.Success -> fetch.value = FetchState(everSucceeded = true)
                    is RefreshResult.Failure -> fetch.update { it.copy(error = r.message) }
                }
            } finally {
                loading.value = false // se libera aun si se cancela
            }
        }
    }

    fun consultarOperador() {
        if (operator.value.loading) return
        operator.value = OperatorUi(true, "Consultando operador...")
        viewModelScope.launch {
            operator.value = try {
                val info = operators.consultar()
                OperatorUi(false, "${info.origin}: ${info.name} (${info.username})")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OperatorUi(false, "No se pudo consultar el operador.")
            }
        }
    }

    fun solicitar(id: String) {
        result.value = "Enviando solicitud..."
        viewModelScope.launch {
            result.value = robots.solicitar(id).toString()
        }
    }
}
