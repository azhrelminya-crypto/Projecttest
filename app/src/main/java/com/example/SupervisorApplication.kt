package com.example

import android.app.Application
import com.example.di.AppContainer

class SupervisorApplication : Application() {

    @Volatile
    private var _appContainer: AppContainer? = null
    private val containerLock = Any()

    val appContainer: AppContainer
        get() = _appContainer ?: synchronized(containerLock) {
            _appContainer ?: AppContainer(applicationContext).also { _appContainer = it }
        }

    internal fun setAppContainerForTesting(container: AppContainer?) {
        val previous = synchronized(containerLock) {
            val existing = _appContainer
            _appContainer = container
            existing
        }
        previous?.dispose()
    }

    fun disposeAppContainer() {
        val existing = synchronized(containerLock) {
            val current = _appContainer
            _appContainer = null
            current
        }
        existing?.dispose()
    }

    override fun onCreate() {
        super.onCreate()
        com.google.firebase.FirebaseApp.initializeApp(this)
    }

    override fun onTerminate() {
        disposeAppContainer()
        super.onTerminate()
    }
}
