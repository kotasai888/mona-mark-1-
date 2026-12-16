package com.vaani.agent

import android.app.Application
import com.vaani.agent.care.Notifier
import com.vaani.agent.care.Planner
import com.vaani.agent.core.Agent
import com.vaani.agent.core.ModelManager
import kotlinx.coroutines.launch

class VaaniApp : Application() {
    lateinit var agent: Agent
        private set

    override fun onCreate() {
        super.onCreate()
        agent = Agent(this)
        Notifier.channels(this)
        agent.tools.onRoutineChanged = { Planner.planToday(this) }
        ModelManager.onInstalled = { kind -> agent.reload(kind) }
        Planner.ensure(this)
        // Whisper is only preloaded if chosen as the main ears; otherwise it loads when you go offline.
        if (agent.prefs.sttEngine == "whisper") agent.scope.launch { agent.ensureStt() }
    }
}
