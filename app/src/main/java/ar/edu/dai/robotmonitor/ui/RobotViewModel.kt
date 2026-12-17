package ar.edu.dai.robotmonitor.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ar.edu.dai.robotmonitor.data.OperatorRepository
import ar.edu.dai.robotmonitor.data.RefreshResult
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.domain.FleetFilter
import ar.edu.dai.robotmonitor.domain.RequestBlock
import ar.edu.dai.robotmonitor.domain.RequestRules
import ar.edu.dai.robotmonitor.domain.RequestState
import ar.edu.dai.robotmonitor.domain.Robot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Qué muestra la pantalla de flota. Salen de combinar lo guardado con el resultado de la consulta. */
enum class FleetPhase { INITIAL_LOADING, EMPTY_CONFIRMED, ERROR_NO_DATA, CONTENT }

data class OperatorUi(val loading: Boolean = false, val message: String = "Sin consulta")

/** Un robot tal como lo ve la pantalla: datos guardados + antigüedad actual + si puede solicitarse. */
data class RobotItem(
    val robot: Robot,
    val ageSeconds: Long,
    /** null = se puede solicitar. */
    val block: RequestBlock?,
    val request: RequestState?
)

data class RobotUiState(
    val phase: FleetPhase = FleetPhase.INITIAL_LOADING,
    /** Lista ya filtrada: derivada de Room + filtro + búsqueda, nunca una copia guardada aparte. */
    val robots: List<RobotItem> = emptyList(),
    val totalCount: Int = 0,
    val criticalCount: Int = 0,
    val filter: FleetFilter = FleetFilter.ALL,
    val search: String = "",
    val loading: Boolean = false,
    /** Aviso de la última consulta fallida; con datos guardados la lista sigue visible. */
    val refreshError: String? = null,
    val operator: OperatorUi = OperatorUi()
)

class RobotViewModel(
    private val robots: RobotRepository,
    private val operators: OperatorRepository,
    private val saved: SavedStateHandle,
    private val clock: () -> Long = System::currentTimeMillis
) : ViewModel() {

    private data class FetchState(val everSucceeded: Boolean = false, val error: String? = null)

    /** null hasta la primera emisión de Room: distingue "todavía no sé" de "lista vacía". */
    private val stored = MutableStateFlow<List<Robot>?>(null)
    private val fetch = MutableStateFlow(FetchState())
    private val loading = MutableStateFlow(false)
    private val operator = MutableStateFlow(OperatorUi())

    /** Estado de la última solicitud por robot. Vive en el ViewModel: no se reenvía ni se pierde al rotar. */
    private val requests = MutableStateFlow<Map<String, RequestState>>(emptyMap())

    // Filtro y búsqueda viven en SavedStateHandle: sobreviven a rotación y a muerte del proceso.
    private val filter: StateFlow<FleetFilter> = saved.getStateFlow(KEY_FILTER, FleetFilter.ALL.name)
        .map { name -> FleetFilter.entries.firstOrNull { it.name == name } ?: FleetFilter.ALL }
        .stateIn(viewModelScope, SharingStarted.Eagerly, FleetFilter.ALL)
    private val search: StateFlow<String> = saved.getStateFlow(KEY_SEARCH, "")

    /** Reloj de 1 s mientras la pantalla está visible: la antigüedad y el botón no dependen de una recomposición casual. */
    private val ticker: Flow<Long> = flow {
        while (true) {
            emit(clock())
            delay(1_000)
        }
    }

    private val fleet = combine(stored, fetch, loading) { s, f, l -> Triple(s, f, l) }
    private val controls = combine(filter, search) { f, q -> f to q }
    private val requestClock = combine(requests, ticker) { r, now -> r to now }

    val state: StateFlow<RobotUiState> = combine(fleet, controls, operator, requestClock) { (s, f, l), (flt, q), op, (reqs, now) ->
        val phase = when {
            s == null -> FleetPhase.INITIAL_LOADING
            s.isNotEmpty() -> FleetPhase.CONTENT
            f.everSucceeded -> FleetPhase.EMPTY_CONFIRMED
            f.error != null -> FleetPhase.ERROR_NO_DATA
            else -> FleetPhase.INITIAL_LOADING
        }
        val all = s.orEmpty()
        val visible = all.filter { robot ->
            (flt == FleetFilter.ALL || robot.isCritical) &&
                (robot.name.contains(q, ignoreCase = true) || robot.id.contains(q, ignoreCase = true))
        }.map { robot ->
            val request = reqs[robot.id]
            RobotItem(
                robot = robot,
                ageSeconds = robot.ageMs(now) / 1000L,
                block = RequestRules.check(robot, now, inFlight = request is RequestState.InFlight),
                request = request
            )
        }
        RobotUiState(phase, visible, all.size, all.count { it.isCritical }, flt, q, l, f.error, op)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RobotUiState())

    init {
        viewModelScope.launch { robots.robots.collect { stored.value = it } }
        // Tras reiniciar el proceso: si ya hubo una flota válida guardada (aunque vacía), no es "nunca descargó".
        viewModelScope.launch {
            if (robots.hadValidSync()) fetch.update { it.copy(everSucceeded = true) }
        }
        refresh() // carga inicial: una vez por ViewModel, no por recomposición
    }

    fun setFilter(value: FleetFilter) { saved[KEY_FILTER] = value.name }
    fun setSearch(value: String) { saved[KEY_SEARCH] = value }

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

    /**
     * Procesa la acción "solicitar operación". La regla se evalúa acá con el dato guardado más reciente
     * y la hora actual, no con lo que la pantalla creyó al dibujar el botón.
     * Corre en el hilo principal: marcar "en curso" antes del launch hace que un segundo toque sea rechazado.
     */
    fun solicitar(id: String) {
        if (requests.value[id] is RequestState.InFlight) return // duplicado: se ignora, sigue el primero
        val robot = stored.value?.firstOrNull { it.id == id }
        val block = if (robot == null) RequestBlock.UNKNOWN_ROBOT
        else RequestRules.check(robot, clock(), inFlight = false)
        if (block != null) {
            requests.update { it + (id to RequestState.Blocked(block)) }
            return
        }
        requests.update { it + (id to RequestState.InFlight) }
        viewModelScope.launch {
            val outcome = robots.solicitar(id)
            requests.update { it + (id to outcome) }
        }
    }

    private companion object {
        const val KEY_FILTER = "filter"
        const val KEY_SEARCH = "search"
    }
}
