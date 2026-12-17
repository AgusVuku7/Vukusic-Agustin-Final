# CAMBIOS — Robot Operations Monitor (Final DAI)

Probé todo en el emulador `Medium_Phone_API_37.0`, con build Debug y JDK 21, cambiando de escenario con `cambiar-mock.ps1`. No toqué el mock.

## 1. Arquitectura

**Problema.** `MainActivity` tenía el estado, las llamadas a Retrofit y las reglas, todo junto. El GET de la flota salía de un `LaunchedEffect`, y la UI hablaba directo con la capa de datos.

**Cambio.** Separé en capas: `ui/RobotScreen` solo dibuja y avisa de las acciones; `ui/RobotViewModel` expone un `StateFlow` que la pantalla recolecta con `collectAsStateWithLifecycle`; debajo están `data/RobotRepository` y `data/OperatorRepository`, que usan Room y Retrofit. `RobotApp` arma las dependencias. La carga inicial está en el `init` del ViewModel. El GET de operador pasó a `OperatorRepository`, con el origen todavía visible y sin fallback. Actualizar queda deshabilitado mientras hay una consulta en curso, y `refresh()` ignora una segunda llamada.

**Por qué.** El ViewModel sobrevive a la rotación, así que la carga se hace una vez y no cada vez que se recompone la pantalla. Además la UI ya no conoce Retrofit ni Room, y cada regla vive en un solo lugar.

**Alternativa descartada.** Hilt o `viewModel()` de Compose, para no sumar dependencias ni cambiar versiones del proyecto base. Tampoco cargué desde un `LaunchedEffect(Unit)`, porque se repite si la composición se recrea. El único `LaunchedEffect` que queda en la pantalla solo le pasa al ViewModel el texto de búsqueda restaurado; no consulta nada.

**Verificado.** Rotando dos veces no apareció ningún `GET /robots` nuevo en el log.

## 2. Persistencia y fallos

**Problema.** Cualquier falla hacía `robots = emptyList()` y no se guardaba nada. No había forma de distinguir una lista vacía de un error.

**Cambio.** Room pasó a ser la fuente observable. `refresh()` valida el lote entero (nulos, IDs repetidos o vacíos, batería entre 0 y 100, estado válido, `updatedAt > 0`) y recién después hace `eliminarTodos` + `insertarTodos` dentro de `db.withTransaction`. Si algo falla no se escribe nada y queda la última copia. Un 200 con lista vacía es válido y vacía la tabla. La pantalla distingue cuatro estados: carga inicial, flota vacía confirmada, error sin datos y error con datos guardados (se ve la lista con un aviso). Relanzo `CancellationException` y `loading` se libera en un `finally`.

**Por qué.** Sin transacción, una falla entre el borrado y la inserción deja la flota vacía. Validar antes de escribir evita guardar datos a medias.

**Alternativa descartada.** `@Transaction` sobre una interfaz DAO con método por defecto (pide flags de kapt) y `fallbackToDestructiveMigration` (no cambié el esquema, sigue en versión 1).

**Flota vacía confirmada después de reiniciar.** Un Room vacío no distingue "vacío confirmado" de "nunca descargó". Para resolverlo guardo en `SharedPreferences` un booleano "hubo al menos una descarga válida", que se escribe después del commit de la transacción; una falla nunca lo escribe. Descarté una tabla de metadatos con migración 1→2: costaba más para el mismo resultado.

**Verificado.**
- `pm clear` + `timeout`: "error sin datos".
- `normal` y después `timeout` o `http_error`: se mantiene la lista de 3 con el aviso.
- `empty`: "flota vacía confirmada".
- `empty`, matar el proceso y `timeout`: sigue "vacía confirmada", con el aviso.
- Sin red (modo avión): Actualizar anda igual, porque el mock corre en el proceso.

**Datos inválidos.** Con este mock, `MockSettings` rechaza batería fuera de rango o IDs duplicados antes de responder, y llega como `IOException` ("mock_config.json inválido"). Probé con `normal` y después un JSON con batería 150 y otro con un ID repetido: en los dos casos la lista se conservó con el aviso. La validación del repositorio queda como segunda barrera para un servidor real; con este mock nunca se alcanza.

## 3. Filtro reactivo

**Problema.** No había filtro, y la lista visible se calculaba dentro de Compose.

**Cambio.** `FleetFilter.ALL/CRITICAL`; un robot es crítico si `status == ERROR` o `battery < 20`. La lista visible se arma en el ViewModel con `combine(Room, estado de la consulta, filtro, búsqueda)`. El filtro vive en `SavedStateHandle`; el texto del campo de búsqueda, en `rememberSaveable` (estado síncrono), y se le envía al ViewModel.

**Por qué.** Como la lista sale de Room, se actualiza sola cuando cambia la flota o el filtro, sin copias que se desactualicen.

**Alternativa descartada.** Filtrar en Compose con `remember`, o guardar una copia filtrada en el estado: las dos duplican a Room y pueden quedar viejas. También probé pasar el texto de búsqueda por `SavedStateHandle` → `combine`, pero al tipear duplicaba el primer carácter ("AAtlas"), porque el teclado necesita estado síncrono.

**Verificado.** `normal` → R02 y R03. `low_battery` → los 3. `recovered` → R01 y R02. `threshold` → solo R03 (R02 con 20% no es crítico). El filtro y la búsqueda se conservan al rotar y después de una muerte real del proceso (otro pid y un `GET /robots #1` nuevo en el log).

## 4. Validación de solicitudes y feedback

**Problema.** El botón estaba siempre activo, "aceptada" se mostraba como "completada" y cualquier excepción aparecía como "rechazada".

**Cambio.** `RequestRules.check` junta las cuatro condiciones (IDLE, batería ≥ 20, antigüedad ≤ 30 s desde `updatedAt`, sin solicitud en curso para ese robot). La usan el botón y `RobotViewModel.solicitar()`, que la vuelve a evaluar con el dato guardado y la hora actual antes de llamar a la API. El estado "en curso" se marca de forma síncrona antes del `launch`. Un reloj de 1 s, activo solo con la pantalla visible, actualiza la antigüedad y el botón. Cada robot muestra su resultado: en curso, aceptada (sin afirmar que se ejecutó), rechazada (`accepted=false`) o desconocida (timeout, error HTTP o cualquier otra falla). Esos resultados quedan en el ViewModel, sobreviven a la rotación y al segundo plano, y nunca se reenvían.

**Por qué.** Deshabilitar el botón no alcanza: no frena un doble toque ni cubre que pasen 30 s entre que se dibuja el botón y se toca. Por eso la regla se revalida al procesar la acción.

**Alternativa descartada.** Un Mutex global (bloquearía robots que no tienen nada que ver) o chequear solo al dibujar el botón.

**Verificado.**
- Doble toque: un solo POST.
- Robot con 15%, en `WORKING` o con telemetría de 43 s: bloqueado, con su motivo. El caso de los 30 s cambia solo, sin apretar Actualizar.
- `threshold`: R02 con 20% queda habilitado.
- `operation_rejected` y `operation_timeout`: "rechazada explícitamente" y "resultado desconocido".
- Rotar durante el POST: sigue siendo un solo POST y el resultado queda visible.
- El resultado se mantuvo después de 8 s en segundo plano.

**Decisión que dejo declarada.** Un resultado desconocido no bloquea una solicitud nueva: la consigna solo prohíbe el reenvío automático.

## Qué quedó sin verificar

- El build Release (minificado) compila, pero no lo ejecuté en el emulador.
- El operador lo probé con `PUBLIC` (red real), con `operator_mock` y sin red. No probé una red lenta cerca del timeout de 8 s.
