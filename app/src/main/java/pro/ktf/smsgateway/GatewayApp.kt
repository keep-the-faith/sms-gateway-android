package pro.ktf.smsgateway

import android.app.Application
import pro.ktf.smsgateway.di.AppContainer

class GatewayApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
