# CAMBIOS — Robot Operations Monitor (Final DAI)

Entorno de prueba: emulador `Medium_Phone_API_37.0`, build Debug con JDK 21, escenarios cambiados con `cambiar-mock.ps1`. El mock no se modificó.

## Arquitectura (pedido 1)
- **Problema:** `MainActivity` concentraba estado, Retrofit y reglas; el GET de flota se disparaba desde un `LaunchedEffect` y una falla vaciaba la lista.
- **Cambio:** `ui/RobotScreen` (solo dibuja) → `ui/RobotViewModel` (`StateFlow`, `collectAsStateWithLifecycle`) → `data/RobotRepository` y `data/OperatorRepository` → Room y Retrofit. `RobotApp` arma las dependencias. La carga inicial está en el `init` del ViewModel: una por ViewModel, no por recomposición. La consulta manual no se superpone (`loading` se libera en `finally`). El GET de operador pasó al `OperatorRepository` conservando el origen visible y sin fallback.
- **Alternativa descartada:** Hilt/`viewModel()` de Compose (para no agregar dependencias ni cambiar versiones del proyecto base); ejecutar la carga en un `LaunchedEffect(Unit)` (se repite si la pantalla se recompone o rota).

## Persistencia y fallos (pedido 2)
- **Problema:** una falla ponía `robots = emptyList()`; nada se guardaba.
- **Cambio:** Room es la fuente observable. `refresh()` valida el lote completo (nulos, IDs repetidos o vacíos, batería 0–100, estado válido, `updatedAt > 0`) y recién después hace `eliminarTodos + insertarTodos` dentro de `db.withTransaction`. Si algo falla, no se escribe y queda la última copia. Una lista vacía válida (200 `[]`) se acepta y vacía la tabla. Cuatro estados: `INITIAL_LOADING`, `EMPTY_CONFIRMED`, `ERROR_NO_DATA` y `CONTENT` con aviso (error con datos guardados). Se relanza `CancellationException`.
- **Por qué:** sin transacción, un fallo entre el borrado y la inserción deja la flota vacía.
- **Alternativa descartada:** `@Transaction` en una interfaz DAO con método por defecto (exige flags de kapt); `fallbackToDestructiveMigration` (no hay cambio de esquema, sigue en versión 1).
- **Vacía confirmada tras reiniciar:** Room vacío no distingue "vacío confirmado" de "nunca descargó". Se guarda en `SharedPreferences` el booleano "hubo al menos una descarga válida", escrito recién después del commit de la transacción (una falla nunca lo escribe), sin cambiar el esquema de Room. Con la tabla vacía y ese booleano, la pantalla muestra "flota vacía confirmada" aunque la consulta siguiente falle.

## Filtro reactivo (pedido 3)
- **Búsqueda:** el texto del campo es estado local síncrono (`rememberSaveable`) que además notifica al ViewModel; con el valor leído de un flujo asíncrono el IME duplicaba la primera letra ("AAtlas").
- **Cambio:** `FleetFilter.ALL/CRITICAL`; crítico = `status == ERROR || battery < 20`. Filtro y búsqueda viven en `SavedStateHandle` (sobreviven a rotación y a muerte de proceso). La lista visible se deriva con `combine(Room, estado de consulta, filtro, búsqueda)`: no hay copias de la lista guardadas aparte, así cambia al tocar el control y al llegar datos nuevos.
- **Verificado:** NORMAL → R02, R03; LOW_BATTERY → 3; RECOVERED → R01, R02; THRESHOLD → solo R03 (R02 con 20% no es crítico).

## Validación de solicitudes y feedback (pedido 4)
- **Problema:** el botón siempre estaba activo, "aceptada" se mostraba como "completada" y toda excepción como "rechazada".
- **Cambio:** `RequestRules.check` (IDLE, batería ≥ 20, antigüedad ≤ 30 s desde `updatedAt`, sin solicitud en curso para ese robot) la usan el botón y `RobotViewModel.solicitar()`, que la reevalúa con el dato guardado y la hora actual antes de llamar a la API. "En curso" se marca de forma síncrona antes del `launch`, así que un segundo toque se ignora. Un reloj de 1 s (solo con la pantalla visible) actualiza antigüedad y botón sin depender de una recomposición. Resultados por robot: en curso, aceptada (sin afirmar ejecución física), rechazada (`accepted=false`) y desconocida (timeout, error HTTP, cualquier falla). El mapa de resultados vive en el ViewModel: sobrevive a rotación y a segundo plano y nunca se reenvía.
- **Verificado:** doble toque → un solo POST; robot con 15% o `WORKING` o telemetría de 43 s → bloqueado con su motivo; R02 con 20% → habilitado; rotar durante el POST → un solo POST y el resultado sigue visible.
- **Decisión declarada:** un resultado desconocido no bloquea una solicitud nueva (la consigna solo prohíbe el reenvío automático).

- **Búsqueda:** el texto del campo se mantiene en estado local síncrono (`rememberSaveable`) y se envía al ViewModel; hacerlo pasar por `SavedStateHandle`→`combine` duplicaba el primer carácter al tipear.

## Qué quedó sin verificar
- Build Release (minificado): compila, pero no se ejecutó en el emulador.
- Operador: probado en el emulador con `operator_mock` (origen "Mock local") y con `PUBLIC` (HTTPS real, "Leanne Graham"); no se probó sin red.
