package ar.edu.dai.robotmonitor

import android.app.Application
import ar.edu.dai.robotmonitor.data.OperatorRepository
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.local.RobotDatabase
import ar.edu.dai.robotmonitor.mock.MockSettings
import ar.edu.dai.robotmonitor.remote.ApiClient

/** Raíz de dependencias del proceso: un único cliente, una base y los repositorios. */
class RobotApp : Application() {
    val robotRepository: RobotRepository by lazy {
        RobotRepository(this, RobotDatabase.get(this), apiClient)
    }
    val operatorRepository: OperatorRepository by lazy { OperatorRepository(apiClient) }

    private val apiClient: ApiClient by lazy { ApiClient(MockSettings(this)) }
}
