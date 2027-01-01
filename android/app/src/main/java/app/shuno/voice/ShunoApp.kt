package app.shuno.voice

import android.app.Application
import app.shuno.voice.core.EngineHost
import app.shuno.voice.core.ModelStore
import app.shuno.voice.core.TestInfoStore

class ShunoApp : Application() {
    lateinit var testInfoStore: TestInfoStore
        private set
    lateinit var modelStore: ModelStore
        private set
    lateinit var engineHost: EngineHost
        private set

    override fun onCreate() {
        super.onCreate()
        testInfoStore = TestInfoStore(this)
        testInfoStore.installCrashHandler()
        modelStore = ModelStore(this)
        engineHost = EngineHost(this, modelStore, testInfoStore)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            engineHost.unloadModels()
        }
    }
}
