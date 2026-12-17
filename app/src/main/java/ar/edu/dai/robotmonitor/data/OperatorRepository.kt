package ar.edu.dai.robotmonitor.data

import ar.edu.dai.robotmonitor.mock.OperatorSource
import ar.edu.dai.robotmonitor.remote.ApiClient

data class OperatorInfo(val origin: String, val name: String, val username: String)

/** Consulta auxiliar del directorio de operadores. No autentica ni autoriza nada. */
class OperatorRepository(private val client: ApiClient) {
    suspend fun consultar(): OperatorInfo {
        val publico = client.operatorSource() == OperatorSource.PUBLIC
        val api = if (publico) client.publicOperator else client.mockOperator
        val ficha = api.consultarOperador()
        return OperatorInfo(if (publico) "HTTPS público" else "Mock local", ficha.name, ficha.username)
    }
}
