package com.vaani.agent

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import com.vaani.agent.core.Agent
import com.vaani.agent.ui.VaaniRoot
import com.vaani.agent.ui.TalkController
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var talk: TalkController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val agent = Agent.get(this)
        talk = TalkController(this, agent, lifecycleScope)
        setContent { VaaniRoot(agent, talk) }

        if (savedInstanceState == null) {
            lifecycleScope.launch {
                // Greet him if they haven't talked for a while.
                val idleMin = (System.currentTimeMillis() - agent.store.lastUserTime()) / 60000
                if (agent.chat.value.isEmpty() || idleMin > 180) {
                    val g = agent.companion.greeting(agent.prefs.language == "te")
                    agent.say(g)
                    agent.speech.enqueue(g, flush = true)
                }
                agent.ensureLlm()
            }
            if (intent?.action == Intent.ACTION_ASSIST) talk.start()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) talk.start()
    }

    override fun onStop() {
        super.onStop()
        talk.stop()
    }
}
