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
import ar.edu.dai.robotmonitor.domain.Robot

/** Solo dibuja el estado y comunica acciones: no conoce Retrofit ni Room. */
@Composable
fun RobotScreen(viewModel: RobotViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }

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
                OutlinedTextField(value = search, onValueChange = { search = it },
                    label = { Text("Buscar por nombre o ID") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
            }
            item {
                Button(onClick = { viewModel.refresh() }, enabled = !state.loading,
                    modifier = Modifier.fillMaxWidth()) { Text("Actualizar") }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Resultado: ${state.result}", style = MaterialTheme.typography.bodyMedium)
            }
            state.refreshError?.let { error ->
                item { Text(error, color = MaterialTheme.colorScheme.error) }
            }
            when (state.phase) {
                FleetPhase.INITIAL_LOADING -> item { Text("Cargando flota...") }
                FleetPhase.EMPTY_CONFIRMED -> item { Text("Flota vacía confirmada: el servicio no informa robots.") }
                FleetPhase.ERROR_NO_DATA -> item { Text("Sin datos guardados: no se pudo obtener la flota.") }
                FleetPhase.CONTENT -> {
                    val visible = state.robots.filter {
                        it.name.contains(search, ignoreCase = true) || it.id.contains(search, ignoreCase = true)
                    }
                    item { Text("Robots: ${visible.size}", style = MaterialTheme.typography.titleMedium) }
                    items(visible, key = { it.id }) { robot ->
                        RobotCard(robot, onOperation = { viewModel.solicitar(robot.id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun RobotCard(robot: Robot, onOperation: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("${robot.id} · ${robot.name}", style = MaterialTheme.typography.titleMedium)
            Text("Sector: ${robot.sector}")
            Text("Batería: ${robot.battery}% · Estado: ${robot.status}")
            LinearProgressIndicator(progress = { (robot.battery / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth())
            Button(onClick = onOperation, modifier = Modifier.fillMaxWidth()) {
                Text("Solicitar operación")
            }
        }
    }
}
