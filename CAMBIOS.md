# CAMBIOS — Robot Operations Monitor (Final DAI)

Entorno de prueba: emulador `Medium_Phone_API_37.0`, build Debug con JDK 21, escenarios cambiados con `cambiar-mock.ps1`. El mock no se modificó.

## 1. Arquitectura
- **Problema:** `MainActivity` concentraba estado, Retrofit y reglas; el GET de flota se disparaba desde un `LaunchedEffect`, y la UI llamaba directo a la capa de datos.
- **Cambio:** `ui/RobotScreen` (solo dibuja y comunica acciones) → `ui/RobotViewModel` (`StateFlow`, recolectado con `collectAsStateWithLifecycle`) → `data/RobotRepository` y `data/OperatorRepository` → Room y Retrofit. `RobotApp` arma las dependencias. La carga inicial está en el `init` del ViewModel; el GET de operador pasó a `OperatorRepository` conservando el origen visible y sin fallback.
- **Por qué:** el ViewModel sobrevive a la rotación, así que la carga ocurre una vez y no por recomposición; la UI deja de conocer Retrofit y Room, y cada regla tiene un solo lugar.
- **Alternativa descartada:** Hilt o `viewModel()` de Compose (para no agregar dependencias ni cambiar versiones del proyecto base); cargar en un `LaunchedEffect(Unit)` (se repite cuando la composición se recrea).
- **Nota:** el único `LaunchedEffect` de la pantalla solo reenvía al ViewModel el texto de búsqueda restaurado; no consulta nada.
- **Verificado:** rotar dos veces → 0 `GET /robots` nuevos en el log; Actualizar con una consulta en curso queda deshabilitado.

## 2. Persistencia y fallos
- **Problema:** una falla ponía `robots = emptyList()` y nada se guardaba; la lista vacía y el error eran indistinguibles.
- **Cambio:** Room es la fuente observable. `refresh()` valida el lote completo (nulos, IDs repetidos o vacíos, batería 0–100, estado válido, `updatedAt > 0`) y recién después hace `eliminarTodos + insertarTodos` en `db.withTransaction`. Si algo falla no se escribe y queda la última copia. Una lista vacía válida (200 `[]`) se acepta y vacía la tabla. Cuatro estados: carga inicial, flota vacía confirmada, error sin datos, y error con datos guardados (lista visible + aviso). Se relanza `CancellationException`; `loading` se libera en `finally`.
- **Por qué:** sin transacción, una falla entre el borrado y la inserción deja la flota vacía; validar antes evita escribir datos parciales.
- **Alternativa descartada:** `@Transaction` en una interfaz DAO con método por defecto (exige flags de kapt); `fallbackToDestructiveMigration` (no hay cambio de esquema: sigue en versión 1).
- **Vacía confirmada tras reiniciar:** Room vacío no distingue "vacío confirmado" de "nunca descargó". Se guarda en `SharedPreferences` el booleano "hubo al menos una descarga válida", escrito después del commit de la transacción (una falla nunca lo escribe). Alternativa descartada: tabla de metadatos con migración 1→2, más costosa para el mismo resultado.
- **Verificado:** `pm clear` + `timeout` → "error sin datos"; `normal` + `timeout` o `http_error` → lista de 3 con aviso; `empty` → "vacía confirmada"; `empty`, matar proceso, `timeout` → "vacía confirmada" + aviso; sin red (modo avión) → Actualizar funciona porque el mock corre en proceso.
- **Datos inválidos:** con este mock, `MockSettings` rechaza batería fuera de rango o IDs duplicados antes de responder (llega como `IOException` "mock_config.json inválido"): se probó con `normal` y luego un JSON con batería 150 y otro con ID repetido, y en ambos la lista se conservó con el aviso. La validación del repositorio es una segunda barrera para un servidor real y no se alcanza con este mock.

## 3. Filtro reactivo
- **Problema:** no existía el filtro; la lista visible se calculaba dentro de Compose.
- **Cambio:** `FleetFilter.ALL/CRITICAL`; crítico = `status == ERROR || battery < 20`. La lista visible se deriva con `combine(Room, estado de consulta, filtro, búsqueda)` en el ViewModel. El filtro vive en `SavedStateHandle`; el texto del campo de búsqueda, en `rememberSaveable` (síncrono) y se envía al ViewModel.
- **Por qué:** al derivar de Room, la lista se actualiza sola cuando cambia la flota o el filtro, sin copias que se desincronicen.
- **Alternativa descartada:** filtrar en Compose con `remember` o guardar una copia filtrada en el estado (duplican Room y pueden quedar viejas). Pasar el texto de búsqueda por `SavedStateHandle`→`combine` duplicaba el primer carácter al tipear (el IME exige estado síncrono).
- **Verificado:** `normal` → R02, R03; `low_battery` → 3; `recovered` → R01, R02; `threshold` → solo R03 (R02 con 20% no es crítico). Filtro y búsqueda se conservan al rotar y tras una muerte real del proceso (pid distinto, `GET /robots #1` nuevo).

## 4. Validación de solicitudes y feedback
- **Problema:** el botón siempre estaba activo, "aceptada" se mostraba como "completada" y toda excepción como "rechazada".
- **Cambio:** `RequestRules.check` (IDLE, batería ≥ 20, antigüedad ≤ 30 s desde `updatedAt`, sin solicitud en curso para ese robot) la usan el botón y `RobotViewModel.solicitar()`, que la reevalúa con el dato guardado y la hora actual antes de llamar a la API. "En curso" se marca de forma síncrona antes del `launch`. Un reloj de 1 s (solo con la pantalla visible) actualiza antigüedad y botón. Resultados por robot: en curso, aceptada (sin afirmar ejecución física), rechazada (`accepted=false`) y desconocida (timeout, HTTP o cualquier falla). El mapa de resultados vive en el ViewModel: sobrevive a rotación y a segundo plano y nunca se reenvía.
- **Por qué:** deshabilitar el botón no alcanza: no frena un doble toque ni cubre que pasen 30 s entre el dibujo y el toque; por eso la regla se vuelve a evaluar al procesar la acción.
- **Alternativa descartada:** un Mutex global (bloquearía robots no relacionados); chequear solo al dibujar el botón.
- **Verificado:** doble toque → un solo POST; robot con 15%, `WORKING` o telemetría de 43 s → bloqueado con su motivo (el de 30 s cambia solo, sin Actualizar); `threshold` → R02 con 20% habilitado; `operation_rejected` / `operation_timeout` → "rechazada explícitamente" / "resultado desconocido"; rotar durante el POST → un solo POST y el resultado visible; resultado conservado tras 8 s en segundo plano.
- **Decisión declarada:** un resultado desconocido no bloquea una solicitud nueva (la consigna solo prohíbe el reenvío automático).

## Qué quedó sin verificar
- Build Release (minificado): compila, pero no se ejecutó en el emulador.
- Operador `PUBLIC` con red real y sin red (modo avión) y `operator_mock` se probaron en el emulador; no se probó una red lenta cerca del timeout de 8 s.
