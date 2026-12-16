package com.vaani.agent.ui

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vaani.agent.R
import com.vaani.agent.care.Planner
import com.vaani.agent.core.Agent
import com.vaani.agent.core.MemoryStore
import com.vaani.agent.core.ModelKind
import com.vaani.agent.core.ModelManager
import com.vaani.agent.core.Prefs
import com.vaani.agent.voice.WakeService
import com.vaani.agent.voice.WakeWord
import kotlinx.coroutines.launch

private val Bg = Color(0xFF0F1522)
private val CardC = Color(0xFF1A2335)
private val Accent = Color(0xFFFF7A59)
private val Rose = Color(0xFFE0476B)
private val UserC = Color(0xFF2C4A7C)
private val Muted = Color(0xFF9AA6BA)
private val TextC = Color(0xFFF2F4F8)

@Composable
fun VaaniRoot(agent: Agent, talk: TalkController) {
    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, secondary = Rose, background = Bg, surface = CardC)) {
        var tab by remember { mutableIntStateOf(0) }
        Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
            Box(Modifier.weight(1f)) {
                when (tab) {
                    0 -> ChatScreen(agent, talk)
                    1 -> TodayScreen(agent)
                    2 -> MemoryScreen(agent)
                    else -> SetupScreen(agent)
                }
            }
            NavigationBar(containerColor = CardC) {
                val tabs = listOf("Chat" to Icons.Filled.Favorite, "Today" to Icons.Filled.DateRange, "Memory" to Icons.Filled.Person, "Setup" to Icons.Filled.Settings)
                tabs.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icon, label) }, label = { Text(label) })
                }
            }
        }
    }
}

// ================================================================== Chat

@Composable
fun ChatScreen(agent: Agent, talk: TalkController) {
    val lines by agent.chat.collectAsState()
    val mic by talk.state.collectAsState()
    val level by talk.level.collectAsState()
    val notice by talk.notice.collectAsState()
    val heard by talk.partial.collectAsState()
    val llm by agent.llmReady.collectAsState()
    val stt by agent.sttReady.collectAsState()
    val wake by WakeService.running.collectAsState()
    val status by agent.status.collectAsState()
    val list = rememberLazyListState()
    var input by remember { mutableStateOf("") }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    LaunchedEffect(lines.size, lines.lastOrNull()?.text) { if (lines.isNotEmpty()) list.animateScrollToItem(lines.size - 1) }
    LaunchedEffect(Unit) { perms.launch(basicPermissions()) }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).background(Accent, CircleShape), contentAlignment = Alignment.Center) {
                Text(agent.prefs.herName.take(1), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(agent.prefs.herName + " ♡", color = TextC, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                val net = agent.cloud.usable()
                val parts = listOfNotNull(if (net) "online • Google Search" else if (llm) "offline brain" else "basic chat", if (wake) "hands-free on" else null)
                Text(status.ifBlank { parts.joinToString(" • ") }, color = Muted, fontSize = 12.sp)
            }
        }

        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), state = list) {
            if (!agent.cloud.hasKey()) item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF26324A)), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text("Open Setup and paste your free Google AI key to make ${agent.prefs.herName} super fast and able to search the internet. Download the offline brain too, for when there's no internet.",
                        color = TextC, modifier = Modifier.padding(12.dp), fontSize = 14.sp)
                }
            }
            items(lines, key = { it.id }) { l ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = if (l.fromUser) Arrangement.End else Arrangement.Start) {
                    Surface(color = if (l.fromUser) UserC else CardC, shape = RoundedCornerShape(18.dp), modifier = Modifier.widthIn(max = 300.dp)) {
                        Text(l.text, color = TextC, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.padding(14.dp, 10.dp))
                    }
                }
            }
        }

        notice?.let { Text(it, color = Accent, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
        if (heard.isNotBlank()) Text("“$heard”", color = TextC, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp))

        Column(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val active = mic != MicState.IDLE
            Box(Modifier.size(78.dp).scale(1f + level * 0.35f).background(if (mic == MicState.LISTENING) Rose else Accent, CircleShape)
                .clickable { talk.toggle() }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_mic), "Talk", tint = Color.White, modifier = Modifier.size(38.dp))
            }
            Text(when (mic) {
                MicState.IDLE -> "Tap to talk"
                MicState.LISTENING -> "Listening… (tap to stop)"
                MicState.UNDERSTANDING -> "Understanding…"
                MicState.THINKING -> "Thinking…"
                MicState.SPEAKING -> "Speaking…"
            }, color = if (active) Accent else Muted, fontSize = 13.sp, modifier = Modifier.padding(4.dp))
        }

        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f),
                placeholder = { Text("Type here / ఇక్కడ టైప్ చేయి") }, shape = RoundedCornerShape(24.dp), maxLines = 4)
            IconButton(onClick = { talk.send(input); input = "" }) { Icon(Icons.Filled.Send, "Send", tint = Accent) }
        }
    }
}

fun basicPermissions(): Array<String> {
    val p = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    if (Build.VERSION.SDK_INT >= 33) p += Manifest.permission.POST_NOTIFICATIONS
    return p.toTypedArray()
}

// ================================================================== Today

@Composable
fun TodayScreen(agent: Agent) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val plan = remember(refresh) { agent.store.plan(MemoryStore.today()) }
    val te = agent.prefs.language == "te"
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Today's plan", color = TextC, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("She reminds you gently through the day. Change your routine in Setup.", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        Button(onClick = { Planner.planToday(ctx); refresh++ }) { Text("Re-plan today") }
        LazyColumn(Modifier.padding(top = 8.dp)) {
            items(plan, key = { it.id }) { p ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).background(CardC, RoundedCornerShape(14.dp)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = p.done, onCheckedChange = { agent.store.markDone(p.id, it); refresh++ })
                    Text(p.time, color = Accent, fontWeight = FontWeight.Bold, modifier = Modifier.width(56.dp))
                    Text(if (te) p.te else p.en, color = if (p.done) Muted else TextC, fontSize = 15.sp)
                }
            }
        }
    }
}

// ================================================================== Memory

@Composable
fun MemoryScreen(agent: Agent) {
    var refresh by remember { mutableIntStateOf(0) }
    val facts = remember(refresh) { agent.store.facts() }
    val notes = remember(refresh) { agent.store.notes() }
    var confirm by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            Text("What she knows about you", color = TextC, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Learned from your conversations and kept only on this phone. Tap ✕ to make her forget something.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            if (facts.isEmpty()) Text("Nothing yet. Tell her about yourself: what you like, your work, your family…", color = Muted)
        }
        items(facts, key = { "f" + it.id }) { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(CardC, RoundedCornerShape(12.dp)).padding(12.dp, 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(f.text, color = TextC, modifier = Modifier.weight(1f))
                IconButton(onClick = { agent.store.deleteFact(f.id); refresh++ }) { Icon(Icons.Filled.Close, "Forget", tint = Muted) }
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            Text("Notes", color = TextC, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (notes.isEmpty()) Text("Say \"take a note…\" or \"… నోట్ చేయి\".", color = Muted)
        }
        items(notes, key = { "n" + it.id }) { n ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(CardC, RoundedCornerShape(12.dp)).padding(12.dp, 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(n.text, color = TextC, modifier = Modifier.weight(1f))
                IconButton(onClick = { agent.store.deleteNote(n.id); refresh++ }) { Icon(Icons.Filled.Close, "Delete", tint = Muted) }
            }
        }
        item {
            Spacer(Modifier.height(20.dp))
            OutlinedButton(onClick = { confirm = true }) { Text("Forget everything about me") }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Forget everything?") },
        text = { Text("This deletes everything she has learned about you and your chat history. It can't be undone.") },
        confirmButton = { TextButton(onClick = { agent.store.clearFacts(); agent.clearChat(); confirm = false; refresh++ }) { Text("Forget", color = Rose) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
    )
}

// ================================================================== Setup

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = CardC), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text(title, color = TextC, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            content()
        }
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TextC, modifier = Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
fun SetupScreen(agent: Agent) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloads by ModelManager.state.collectAsState()
    val llm by agent.llmReady.collectAsState()
    val stt by agent.sttReady.collectAsState()
    val wakeOn by WakeService.running.collectAsState()
    val wakeErr by WakeService.lastError.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var importKind by remember { mutableStateOf(ModelKind.LLM) }
    var voicePicker by remember { mutableStateOf<String?>(null) }
    val prefs = agent.prefs

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val kind = importKind
            if (ModelManager.import(ctx, uri, kind, "Imported file")) {
                ModelManager.setInstalledName(agent.store, kind, "Imported file")
                agent.reload(kind); refresh++
            }
        }
    }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        item { Text("Setup", color = TextC, fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) }

        // ----- online brain
        item(key = "cloud$refresh") {
            Section("Online brain (fast replies + Google Search)") {
                Text("Uses Google's Gemini with a free API key. Your key stays on this phone. With no internet, she switches to the offline brain automatically.",
                    color = Muted, fontSize = 12.sp)
                var key by remember { mutableStateOf(prefs.apiKey) }
                var testResult by remember { mutableStateOf<String?>(null) }
                OutlinedTextField(key, { key = it }, label = { Text("Google AI API key") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                Row {
                    Button(onClick = {
                        prefs.apiKey = key; prefs.modelResolved = ""; testResult = "Testing…"
                        scope.launch {
                            testResult = try {
                                "✓ Working: " + kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { agent.cloud.test() }
                            } catch (e: Exception) { "✗ " + (e.message ?: "failed") }
                        }
                    }, modifier = Modifier.padding(end = 8.dp)) { Text("Save & test") }
                    OutlinedButton(onClick = {
                        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                    }) { Text("Get free key") }
                }
                testResult?.let { Text(it, color = if (it.startsWith("✓")) Color(0xFF7BD88F) else if (it.startsWith("✗")) Rose else Muted, fontSize = 13.sp) }
                ToggleRow("Use the online brain when connected", prefs.useCloud) { prefs.useCloud = it; refresh++ }
                ToggleRow("Let her search the internet", prefs.useSearch) { prefs.useSearch = it; refresh++ }
                Text("Speed", color = TextC, fontSize = 14.sp)
                Row {
                    listOf("fast" to "Fastest", "smart" to "Smarter").forEach { (k, label) ->
                        val sel = prefs.cloudSpeed == k
                        Surface(color = if (sel) Accent else Color(0xFF26324A), shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.padding(end = 8.dp, top = 4.dp).clickable { prefs.cloudSpeed = k; refresh++ }) {
                            Text(label, color = Color.White, modifier = Modifier.padding(14.dp, 8.dp))
                        }
                    }
                }
                if (prefs.modelResolved.isNotBlank()) Text("Model: ${prefs.modelResolved}", color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Text("Listening", color = TextC, fontSize = 14.sp)
                Row {
                    listOf("google" to "Fast (Google)", "whisper" to "Always offline (Whisper)").forEach { (k, label) ->
                        val sel = prefs.sttEngine == k
                        Surface(color = if (sel) Accent else Color(0xFF26324A), shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.padding(end = 8.dp, top = 4.dp).clickable { prefs.sttEngine = k; refresh++ }) {
                            Text(label, color = Color.White, modifier = Modifier.padding(12.dp, 8.dp), fontSize = 13.sp)
                        }
                    }
                }
                Text("Fast uses Google's speech recognition (instant, best Telugu). With no internet she uses the phone's offline pack or Whisper.", color = Muted, fontSize = 12.sp)
            }
        }

        // ----- models
        for (kind in listOf(ModelKind.LLM, ModelKind.STT)) item(key = kind.name + refresh) {
            val ready = if (kind == ModelKind.LLM) llm else stt
            val installed = ModelManager.installedName(agent.store, kind).ifBlank { if (ModelManager.file(ctx, kind).exists()) "Installed" else "" }
            Section(if (kind == ModelKind.LLM) "Offline brain (for no internet)" else "Offline ears (Whisper, for no internet)") {
                Text(if (ready) "✓ Ready: $installed" else if (installed.isNotEmpty()) "$installed (loading…)" else "Not installed yet. Download once on Wi-Fi:",
                    color = if (ready) Color(0xFF7BD88F) else Muted, fontSize = 14.sp)
                downloads[kind]?.let { d ->
                    Spacer(Modifier.height(6.dp))
                    Text(if (d.error != null) "${d.title}: ${d.error}" else "${d.title}: ${d.percent}%", color = if (d.error != null) Rose else TextC, fontSize = 13.sp)
                    if (d.running) {
                        LinearProgressIndicator(progress = { d.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
                        TextButton(onClick = { ModelManager.cancel(ctx, kind) }) { Text("Cancel") }
                    }
                }
                ModelManager.catalog.filter { it.kind == kind }.forEach { opt ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${opt.title}  •  ${opt.sizeMb} MB", color = TextC, fontSize = 14.sp)
                            Text(opt.note, color = Muted, fontSize = 12.sp)
                        }
                        TextButton(onClick = { ModelManager.startDownload(ctx, opt) }) { Text("Get") }
                    }
                }
                TextButton(onClick = { importKind = kind; picker.launch(arrayOf("*/*")) }) {
                    Text(if (kind == ModelKind.LLM) "Import a .gguf file from phone storage" else "Import a ggml .bin file from phone storage")
                }
            }
        }

        // ----- hands-free
        item(key = "wake$refresh") {
            Section("Hands-free (wake word)") {
                val bundled = WakeWord.bundledAvailable(ctx)
                val name = WakeWord.defaultModelName(ctx)?.substringBefore("_v")?.replace('_', ' ') ?: "—"
                val custom = ModelManager.file(ctx, ModelKind.WAKE).exists()
                Text("Say \"${if (custom) "your custom wake word" else name}\" anytime, even with the screen off. Uses a tiny offline model.", color = Muted, fontSize = 13.sp)
                ToggleRow("Listen for the wake word", wakeOn) { on ->
                    prefs.wakeWord = on
                    if (on) {
                        if (!bundled) WakeService.lastError.value = "Wake word models are missing from this build."
                        else WakeService.start(ctx)
                    } else WakeService.stop(ctx)
                }
                wakeErr?.let { Text(it, color = Rose, fontSize = 13.sp) }
                Text("Sensitivity", color = TextC, fontSize = 14.sp)
                var th by remember { mutableStateOf(prefs.wakeThreshold) }
                Slider(value = 1f - th, onValueChange = { th = 1f - it; prefs.wakeThreshold = th }, valueRange = 0.2f..0.8f)
                TextButton(onClick = { importKind = ModelKind.WAKE; picker.launch(arrayOf("*/*")) }) { Text("Import a custom wake word (.onnx, e.g. \"Hey Vaani\")") }
                ToggleRow("Keep the conversation going after each reply", prefs.keepTalking) { prefs.keepTalking = it; refresh++ }
            }
        }

        // ----- language & voice
        item(key = "voice$refresh") {
            Section("Language & her voice") {
                Row {
                    listOf("auto" to "Auto", "te" to "తెలుగు", "en" to "English").forEach { (k, label) ->
                        val sel = prefs.language == k
                        Surface(color = if (sel) Accent else Color(0xFF26324A), shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.padding(end = 8.dp).clickable { prefs.language = k; refresh++ }) {
                            Text(label, color = Color.White, modifier = Modifier.padding(14.dp, 8.dp))
                        }
                    }
                }
                Text("Auto understands Telugu, English and Tenglish and replies in the language you use.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(8.dp))
                Row {
                    OutlinedButton(onClick = { voicePicker = "en" }, modifier = Modifier.padding(end = 8.dp)) { Text("English voice") }
                    OutlinedButton(onClick = { voicePicker = "te" }) { Text("Telugu voice") }
                }
                if (!agent.speech.teluguInstalled()) {
                    TextButton(onClick = { ctx.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                        Text("Telugu voice not installed: install voice data")
                    }
                }
                Text("Tone", color = TextC, fontSize = 14.sp)
                var pitch by remember { mutableStateOf(prefs.pitch) }
                Slider(value = pitch, onValueChange = { pitch = it; prefs.pitch = it }, valueRange = 0.9f..1.4f,
                    onValueChangeFinished = { agent.speech.enqueue(if (prefs.language == "te") "ఇలా ఉంటుంది నా గొంతు." else "This is how I'll sound.", flush = true) })
                Text("Speed", color = TextC, fontSize = 14.sp)
                var rate by remember { mutableStateOf(prefs.rate) }
                Slider(value = rate, onValueChange = { rate = it; prefs.rate = it }, valueRange = 0.7f..1.3f)
            }
        }

        // ----- names
        item(key = "names$refresh") {
            Section("Names") {
                var her by remember { mutableStateOf(prefs.herName) }
                var me by remember { mutableStateOf(prefs.userName) }
                OutlinedTextField(her, { her = it }, label = { Text("Her name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(me, { me = it }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = { if (her.isNotBlank()) prefs.herName = her; prefs.userName = me; refresh++ }, modifier = Modifier.padding(top = 6.dp)) { Text("Save") }
            }
        }

        // ----- routine & care
        item(key = "care$refresh") {
            Section("Your routine & her care") {
                ToggleRow("Plan my day every morning", prefs.dailyPlan) { prefs.dailyPlan = it; if (it) Planner.planToday(ctx); refresh++ }
                ToggleRow("Check on me during the day", prefs.checkIns) { prefs.checkIns = it; Planner.scheduleCheckIns(ctx, it); refresh++ }
                ToggleRow("Speak reminders out loud", prefs.speakReminders) { prefs.speakReminders = it; refresh++ }
                Text("She stays quiet between your sleep and wake-up times, and when the phone is on silent.", color = Muted, fontSize = 12.sp)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Prefs.ROUTINE_KEYS.forEach { key ->
                    val time = prefs.routine(key)
                    Row(Modifier.fillMaxWidth().clickable {
                        val m = Prefs.toMinutes(time)
                        TimePickerDialog(ctx, { _, h, min -> prefs.setRoutine(key, Prefs.fromMinutes(h * 60 + min)); Planner.planToday(ctx); refresh++ },
                            m / 60, m % 60, false).show()
                    }.padding(vertical = 8.dp)) {
                        Text(Prefs.ROUTINE_LABELS[key] ?: key, color = TextC, modifier = Modifier.weight(1f))
                        Text(time, color = Accent, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ----- permissions
        item {
            Section("Permissions (needed for tasks)") {
                Text("Tap each once. Your memories stay on this phone.", color = Muted, fontSize = 12.sp)
                fun open(i: Intent) = try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                val pkg = Uri.parse("package:" + ctx.packageName)
                PermButton("Microphone, contacts, calls, calendar, notifications") { perms.launch(basicPermissions()) }
                PermButton("Do tasks while hands-free (display over other apps)") { open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)) }
                PermButton("Silent / Do Not Disturb control") { open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                PermButton("Keep running in background (battery)") { open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)) }
                PermButton("Make her your assistant (long-press Home)") { open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    voicePicker?.let { lang -> VoicePicker(agent, lang) { voicePicker = null } }
}

@Composable
private fun PermButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = TextC)) { Text(label, fontSize = 13.sp) }
}

@Composable
private fun VoicePicker(agent: Agent, lang: String, onClose: () -> Unit) {
    var voices by remember { mutableStateOf<List<Voice>>(emptyList()) }
    var chosen by remember { mutableStateOf(if (lang == "te") agent.prefs.voiceTe else agent.prefs.voiceEn) }
    LaunchedEffect(lang) { voices = agent.speech.voices(lang) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (lang == "te") "Choose her Telugu voice" else "Choose her English voice") },
        text = {
            if (voices.isEmpty()) Text("No voices found. Install voice data from Setup → Language & her voice.")
            else LazyColumn(Modifier.height(360.dp)) {
                items(voices, key = { it.name }) { v ->
                    Row(Modifier.fillMaxWidth().clickable {
                        chosen = v.name
                        if (lang == "te") agent.prefs.voiceTe = v.name else agent.prefs.voiceEn = v.name
                        agent.speech.preview(v, if (lang == "te") "హాయ్, నా గొంతు ఇలా ఉంటుంది. నచ్చిందా?" else "Hi, this is how I sound. Do you like it?")
                    }.padding(vertical = 10.dp)) {
                        Text((if (v.name == chosen) "● " else "○ ") + "${v.locale.displayCountry} • ${v.name}" + if (v.isNetworkConnectionRequired) " (online)" else "",
                            color = if (v.name == chosen) Accent else TextC, fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}
