package app.shuno.voice

import android.app.Application
import app.shuno.voice.core.EngineHost
import app.shuno.voice.core.ModelStore
import app.shuno.voice.core.TestInfoStore
import app.shuno.voice.data.SettingsStore
import app.shuno.voice.data.ShunoDatabase
import app.shuno.voice.data.TranscriptRepository

class ShunoApp : Application() {
    lateinit var testInfoStore: TestInfoStore
        private set
    lateinit var modelStore: ModelStore
        private set
    lateinit var engineHost: EngineHost
        private set
    lateinit var database: ShunoDatabase
        private set
    lateinit var repository: TranscriptRepository
        private set
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var languageCatalog: app.shuno.voice.core.LanguageCatalog
        private set

    override fun onCreate() {
        super.onCreate()
        testInfoStore = TestInfoStore(this)
        testInfoStore.installCrashHandler()
        modelStore = ModelStore(this)
        engineHost = EngineHost(this, modelStore, testInfoStore)
        database = ShunoDatabase.build(this)
        repository = TranscriptRepository(database.shunoDao())
        settingsStore = SettingsStore(this)
        languageCatalog = app.shuno.voice.core.LanguageCatalog(this, modelStore, database.shunoDao())
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            engineHost.unloadModels()
        }
    }
}
