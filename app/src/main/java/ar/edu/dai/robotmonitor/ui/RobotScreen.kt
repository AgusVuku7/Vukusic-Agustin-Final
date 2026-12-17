package ar.edu.dai.robotmonitor.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ar.edu.dai.robotmonitor.domain.FleetFilter
import ar.edu.dai.robotmonitor.domain.RequestState

/** Solo dibuja el estado y comunica acciones: no conoce Retrofit ni Room. */
@Composable
fun RobotScreen(viewModel: RobotViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // El texto del campo se mantiene en estado local síncrono (el IME no tolera un ida y vuelta asíncrono);
    // el ViewModel recibe cada cambio y es quien filtra. rememberSaveable lo restaura tras rotación y muerte del proceso.
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { viewModel.setSearch(query) } // re-sincroniza el ViewModel con el texto restaurado

    Scaffold { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text("Robot Operations Monitor", style = MaterialTheme.typography.headlineSmall)
                Text("DAI · Proyecto base", style = MaterialTheme.typography.labelMedium)
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("Operador", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(onClick = { viewModel.consultarOperador() },
                            enabled = !state.operator.loading) { Text("Consultar operador") }
                        if (state.operator.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(state.operator.message, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                OutlinedTextField(value = query, onValueChange = { query = it; viewModel.setSearch(it) },
                    label = { Text("Buscar por nombre o ID") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = state.filter == FleetFilter.ALL,
                        onClick = { viewModel.setFilter(FleetFilter.ALL) },
                        label = { Text("Todos (${state.totalCount})") })
                    FilterChip(selected = state.filter == FleetFilter.CRITICAL,
                        onClick = { viewModel.setFilter(FleetFilter.CRITICAL) },
                        label = { Text("Críticos (${state.criticalCount})") })
                }
            }
            item {
                Button(onClick = { viewModel.refresh() }, enabled = !state.loading,
                    modifier = Modifier.fillMaxWidth()) { Text("Actualizar") }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            state.refreshError?.let { error ->
                item { Text(error, color = MaterialTheme.colorScheme.error) }
            }
            when (state.phase) {
                FleetPhase.INITIAL_LOADING -> item { Text("Cargando flota...") }
                FleetPhase.EMPTY_CONFIRMED -> item { Text("Flota vacía confirmada: el servicio no informa robots.") }
                FleetPhase.ERROR_NO_DATA -> item { Text("Sin datos guardados: no se pudo obtener la flota.") }
                FleetPhase.CONTENT -> {
                    item { Text("Robots: ${state.robots.size}", style = MaterialTheme.typography.titleMedium) }
                    items(state.robots, key = { it.robot.id }) { item ->
                        RobotCard(item, onOperation = { viewModel.solicitar(item.robot.id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun RobotCard(item: RobotItem, onOperation: () -> Unit) {
    val robot = item.robot
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("${robot.id} · ${robot.name}", style = MaterialTheme.typography.titleMedium)
            Text("Sector: ${robot.sector}")
            Text("Batería: ${robot.battery}% · Estado: ${robot.status}" +
                if (robot.isCritical) " · CRÍTICO" else "")
            LinearProgressIndicator(progress = { (robot.battery / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth())
            Text("Telemetría de hace ${item.ageSeconds} s", style = MaterialTheme.typography.bodySmall)
            Button(onClick = onOperation, enabled = item.block == null, modifier = Modifier.fillMaxWidth()) {
                Text("Solicitar operación")
            }
            // Motivo por el que no se puede solicitar (si hay una solicitud en curso ya se informa abajo).
            if (item.block != null && item.request !is RequestState.InFlight) {
                Text("No se puede solicitar: ${item.block.message}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
            }
            item.request?.let { request ->
                val (text, isError) = when (request) {
                    RequestState.InFlight -> "Solicitud en curso..." to false
                    is RequestState.Accepted -> "Aceptada por el gateway (no demuestra ejecución física)" to false
                    is RequestState.Rejected -> "Rechazada explícitamente: ${request.detail}" to true
                    is RequestState.Unknown -> "Resultado desconocido: ${request.detail}" to true
                    is RequestState.Blocked -> "Solicitud no enviada: ${request.reason.message}" to true
                }
                Text(text, style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
