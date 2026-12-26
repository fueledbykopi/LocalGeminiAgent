package com.localgemini.agent

import android.app.Application
import com.localgemini.agent.ai.AiRuntimeManager
import com.localgemini.agent.data.AppPrefs
import com.localgemini.agent.data.ChatDatabase
import java.io.File

class LocalGeminiApp : Application() {

    lateinit var prefs: AppPrefs
        private set
    lateinit var db: ChatDatabase
        private set
    lateinit var aiRuntime: AiRuntimeManager
        private set

    val modelsDir: File by lazy {
        File(filesDir, "models").apply { mkdirs() }
    }

    val workspaceDir: File by lazy {
        File(filesDir, "workspace").apply { mkdirs() }
    }

    val generatedImagesDir: File by lazy {
        File(filesDir, "generated_images").apply { mkdirs() }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = AppPrefs(this)
        db = ChatDatabase(this)
        aiRuntime = AiRuntimeManager(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) {
            aiRuntime.emergencyReleaseRam()
        }
    }

    companion object {
        lateinit var instance: LocalGeminiApp
            private set
    }
}
