package com.vaani.agent.core

import android.Manifest
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A phone action Vaani can take. */
data class ToolCall(val name: String, val args: JSONObject)

/**
 * Everything Vaani can do on the phone. Used two ways:
 *  1. [route] — instant pattern matching for common commands in English, Telugu and Tenglish.
 *  2. [execute] — called with the tool name + JSON arguments that the AI model chose ("function calling").
 */
class Tools(private val ctx: Context, private val store: MemoryStore, private val prefs: Prefs) {

    /** Called after a routine change so the day's reminders can be rebuilt. */
    var onRoutineChanged: (() -> Unit)? = null
    var onLanguageChanged: (() -> Unit)? = null

    private fun t(te: Boolean, en: String, tel: String) = if (te) tel else en
    private fun has(s: String, vararg k: String) = k.any { s.contains(it) }

    // =============================================================== tool descriptions for the AI

    val toolSpec = """
        set_alarm {"hour":0-23,"minute":0-59,"label":"text"}
        set_timer {"seconds":number}
        add_event {"title":"text","date":"YYYY-MM-DD","time":"HH:MM","minutes":60}
        open_app {"name":"app name"}
        note {"text":"text"}
        remember {"fact":"short fact about him"}
        call {"name":"contact name or number"}
        message {"name":"contact","text":"message"}
        setting {"name":"wifi|bluetooth|torch_on|torch_off|volume_up|volume_down|mute|silent|ring|dnd_on|dnd_off|location|brightness"}
        routine {"key":"wake|breakfast|work_start|lunch|work_end|dinner|sleep","time":"HH:MM"}
        read_plan {}
        read_notes {}
    """.trimIndent()

    // =============================================================== execution

    fun execute(call: ToolCall, te: Boolean): String {
        val a = call.args
        return try {
            when (call.name) {
                "set_alarm" -> setAlarm(a.optInt("hour", -1), a.optInt("minute", 0), a.optString("label", prefs.herName), te)
                "set_timer" -> setTimer(a.optInt("seconds", 0), te)
                "add_event" -> addEvent(a.optString("title"), a.optString("date"), a.optString("time"), a.optInt("minutes", 60), te)
                "open_app" -> openApp(a.optString("name"), te)
                "note" -> { store.addNote(a.optString("text")); t(te, "Noted.", "నోట్ చేసుకున్నాను.") }
                "remember" -> { store.addFact(a.optString("fact")); t(te, "I'll remember that.", "గుర్తుంచుకుంటాను.") }
                "call" -> call(a.optString("name"), te)
                "message" -> message(a.optString("name"), a.optString("text"), te)
                "setting" -> setting(a.optString("name"), te)
                "routine" -> routine(a.optString("key"), a.optString("time"), te)
                "read_plan" -> readPlan(te)
                "read_notes" -> readNotes(te)
                else -> t(te, "I can't do that yet.", "అది ఇంకా చేయలేను.")
            }
        } catch (e: Exception) {
            t(te, "Sorry, that didn't work: ${e.message}", "క్షమించు, అది కుదరలేదు.")
        }
    }

    private fun start(i: Intent): Boolean = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        true
    } catch (e: Exception) {
        false
    }

    private fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun clock(h: Int, m: Int) = String.format(Locale.ENGLISH, "%d:%02d %s", if (h % 12 == 0) 12 else h % 12, m, if (h < 12) "AM" else "PM")

    fun setAlarm(h: Int, m: Int, label: String, te: Boolean): String {
        if (h !in 0..23 || m !in 0..59) return t(te, "What time should I set the alarm for?", "అలారం ఎన్ని గంటలకు పెట్టాలి?")
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label.ifBlank { prefs.herName }).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (start(i)) t(te, "Alarm set for ${clock(h, m)}. I'll wake you up.", "${clock(h, m)} కి అలారం పెట్టాను. నేనే నిన్ను లేపుతాను.")
        else t(te, "I couldn't reach the clock app.", "క్లాక్ యాప్ తెరవలేకపోయాను.")
    }

    fun setTimer(sec: Int, te: Boolean): String {
        if (sec <= 0) return t(te, "For how long?", "ఎంతసేపు?")
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, sec)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true).putExtra(AlarmClock.EXTRA_MESSAGE, prefs.herName)
        return if (start(i)) t(te, "Timer set for ${describe(sec, false)}.", "${describe(sec, true)} టైమర్ పెట్టాను.")
        else t(te, "I couldn't reach the clock app.", "క్లాక్ యాప్ తెరవలేకపోయాను.")
    }

    private fun describe(sec: Int, te: Boolean): String {
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return buildString {
            if (h > 0) append("$h ${if (te) "గంటల" else if (h == 1) "hour" else "hours"} ")
            if (m > 0) append("$m ${if (te) "నిమిషాల" else if (m == 1) "minute" else "minutes"} ")
            if (s > 0) append("$s ${if (te) "సెకన్ల" else "seconds"}")
        }.trim()
    }

    fun addEvent(title: String, date: String, time: String, minutes: Int, te: Boolean): String {
        val cal = Calendar.getInstance()
        try {
            if (date.isNotBlank()) {
                val d = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).parse(date)
                if (d != null) { val c2 = Calendar.getInstance().apply { this.time = d }; cal.set(c2.get(Calendar.YEAR), c2.get(Calendar.MONTH), c2.get(Calendar.DAY_OF_MONTH)) }
            }
            if (time.isNotBlank()) {
                val mins = Prefs.toMinutes(time)
                cal.set(Calendar.HOUR_OF_DAY, mins / 60); cal.set(Calendar.MINUTE, mins % 60)
            }
        } catch (_: Exception) {}
        cal.set(Calendar.SECOND, 0)
        val start = cal.timeInMillis
        val end = start + minutes.coerceAtLeast(5) * 60_000L
        val name = title.ifBlank { t(te, "Event", "కార్యక్రమం") }
        val whenText = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH).format(Date(start))

        // Direct insert when calendar permission is given (works hands-free); otherwise open the calendar app.
        if (granted(Manifest.permission.WRITE_CALENDAR) && granted(Manifest.permission.READ_CALENDAR)) {
            val calId = ctx.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars.VISIBLE}=1 AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}",
                null, "${CalendarContract.Calendars.IS_PRIMARY} DESC"
            )?.use { if (it.moveToFirst()) it.getLong(0) else null }
            if (calId != null) {
                val cv = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calId); put(CalendarContract.Events.TITLE, name)
                    put(CalendarContract.Events.DTSTART, start); put(CalendarContract.Events.DTEND, end)
                    put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                }
                val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, cv)
                val eventId = uri?.lastPathSegment?.toLongOrNull()
                if (eventId != null) {
                    ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
                        put(CalendarContract.Reminders.EVENT_ID, eventId); put(CalendarContract.Reminders.MINUTES, 15)
                        put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                    })
                    return t(te, "Added \"$name\" on $whenText to your calendar.", "\"$name\" ని $whenText కి క్యాలెండర్ లో పెట్టాను.")
                }
            }
        }
        val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, name)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
        return if (start(i)) t(te, "I've opened the calendar with \"$name\" on $whenText. Tap save.", "\"$name\" క్యాలెండర్ లో రెడీ చేశాను, సేవ్ నొక్కు.")
        else t(te, "I couldn't find a calendar app.", "క్యాలెండర్ యాప్ దొరకలేదు.")
    }

    // ---------------------------------------------------------------- apps
    private val appAliases = linkedMapOf(
        "వాట్సాప్" to "whatsapp", "వాట్స్ యాప్" to "whatsapp", "యూట్యూబ్" to "youtube", "కెమెరా" to "camera",
        "గ్యాలరీ" to "gallery", "ఫోటోలు" to "photos", "ఫోటోస్" to "photos", "క్రోమ్" to "chrome", "మ్యాప్స్" to "maps",
        "జీమెయిల్" to "gmail", "కాలిక్యులేటర్" to "calculator", "క్యాలెండర్" to "calendar", "గడియారం" to "clock",
        "క్లాక్" to "clock", "ప్లే స్టోర్" to "play store", "ఇన్స్టాగ్రామ్" to "instagram", "ఇన్‌స్టాగ్రామ్" to "instagram",
        "ఫేస్బుక్" to "facebook", "ఫేస్‌బుక్" to "facebook", "టెలిగ్రామ్" to "telegram", "ఫోన్ పే" to "phonepe",
        "ఫోన్‌పే" to "phonepe", "గూగుల్ పే" to "gpay", "పేటీఎం" to "paytm", "స్పాటిఫై" to "spotify",
        "మెసేజెస్" to "messages", "కాంటాక్ట్స్" to "contacts", "ఫైల్స్" to "files", "google pay" to "gpay", "phone pe" to "phonepe",
    )

    fun openApp(target: String, te: Boolean): String {
        var want = target.lowercase(Locale.ROOT).trim()
        if (want.isEmpty()) return t(te, "Which app?", "ఏ యాప్?")
        if (has(want, "setting", "సెట్టింగ్")) { start(Intent(Settings.ACTION_SETTINGS)); return t(te, "Opening settings.", "సెట్టింగ్స్ తెరుస్తున్నాను.") }
        if (has(want, "camera", "కెమెరా")) { start(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)); return t(te, "Opening the camera. Smile!", "కెమెరా తెరుస్తున్నాను. నవ్వు!") }
        appAliases.entries.firstOrNull { want.contains(it.key) }?.let { want = it.value }
        val pm = ctx.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val wantFlat = want.replace(" ", "")
        val wantSkel = Translit.skeleton(want)
        var best: android.content.pm.ResolveInfo? = null
        var bestScore = 0
        for (ri in apps) {
            val label = ri.loadLabel(pm).toString().lowercase(Locale.ROOT)
            val flat = label.replace(" ", "")
            val pkg = ri.activityInfo.packageName.lowercase(Locale.ROOT)
            val score = when {
                flat == wantFlat -> 100
                flat.startsWith(wantFlat) -> 80
                wantFlat.length >= 3 && flat.contains(wantFlat) -> 60
                flat.length >= 3 && wantFlat.contains(flat) -> 50
                wantFlat.length >= 4 && pkg.contains(wantFlat) -> 40
                wantSkel.length >= 2 && Translit.skeleton(label) == wantSkel -> 30
                else -> 0
            }
            if (score > bestScore) { bestScore = score; best = ri }
        }
        val b = best ?: return t(te, "I couldn't find an app called $target.", "$target అనే యాప్ దొరకలేదు.")
        val launch = pm.getLaunchIntentForPackage(b.activityInfo.packageName) ?: return t(te, "That app can't be opened.", "ఆ యాప్ తెరవలేను.")
        val label = b.loadLabel(pm).toString()
        return if (start(launch)) t(te, "Opening $label.", "$label తెరుస్తున్నాను.") else t(te, "I couldn't open $label.", "$label తెరవలేకపోయాను.")
    }

    // ---------------------------------------------------------------- contacts
    private fun findContact(spoken: String): Pair<String, String>? {
        if (!granted(Manifest.permission.READ_CONTACTS)) return null
        val want = spoken.lowercase(Locale.ROOT).trim()
        val latin = if (Translit.hasTelugu(want)) Translit.toLatin(want) else want
        val skel = Translit.skeleton(latin)
        var best: Pair<String, String>? = null
        var bestScore = 0
        ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                val n = name.lowercase(Locale.ROOT)
                val score = when {
                    n == want || n == latin -> 100
                    n.startsWith(want) || n.startsWith(latin) -> 80
                    n.contains(want) || n.contains(latin) -> 60
                    skel.length >= 2 && Translit.skeleton(n.split(" ")[0]) == skel -> 50
                    skel.length >= 2 && Translit.skeleton(n) == skel -> 45
                    else -> 0
                }
                if (score > bestScore) { bestScore = score; best = name to num }
            }
        }
        return best
    }

    fun call(who: String, te: Boolean): String {
        val digits = who.replace(Regex("[^0-9+]"), "")
        val (name, number) = if (digits.length >= 5) digits to digits
        else findContact(who) ?: return if (!granted(Manifest.permission.READ_CONTACTS))
            t(te, "Please allow contacts permission in Setup first.", "ముందు Setup లో కాంటాక్ట్స్ పర్మిషన్ ఇవ్వు.")
        else t(te, "I couldn't find $who in your contacts.", "$who కాంటాక్ట్స్ లో దొరకలేదు.")
        val action = if (granted(Manifest.permission.CALL_PHONE)) Intent.ACTION_CALL else Intent.ACTION_DIAL
        start(Intent(action, Uri.parse("tel:" + Uri.encode(number))))
        return t(te, "Calling $name.", "$name కి కాల్ చేస్తున్నాను.")
    }

    fun message(who: String, text: String, te: Boolean): String {
        val digits = who.replace(Regex("[^0-9+]"), "")
        val (name, number) = if (digits.length >= 5) digits to digits
        else findContact(who) ?: return t(te, "I couldn't find $who in your contacts.", "$who కాంటాక్ట్స్ లో దొరకలేదు.")
        start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).putExtra("sms_body", text))
        return t(te, "Message to $name is ready. Just tap send.", "$name కి మెసేజ్ రెడీ. సెండ్ నొక్కు.")
    }

    // ---------------------------------------------------------------- settings
    private fun torch(on: Boolean): Boolean = try {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        if (id != null) { cm.setTorchMode(id, on); true } else false
    } catch (_: Exception) { false }

    fun setting(name: String, te: Boolean): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return when (name.lowercase(Locale.ROOT)) {
            "wifi" -> {
                start(Intent(if (android.os.Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS))
                t(te, "Here's Wi-Fi.", "వైఫై ఇదిగో.")
            }
            "bluetooth" -> { start(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)); t(te, "Here's Bluetooth.", "బ్లూటూత్ ఇదిగో.") }
            "location" -> { start(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); t(te, "Here's location.", "లొకేషన్ ఇదిగో.") }
            "brightness" -> { start(Intent(Settings.ACTION_DISPLAY_SETTINGS)); t(te, "Here are display settings.", "డిస్ప్లే సెట్టింగ్స్ ఇదిగో.") }
            "torch_on" -> if (torch(true)) t(te, "Torch on.", "టార్చ్ ఆన్ చేశాను.") else t(te, "I couldn't use the torch.", "టార్చ్ కుదరలేదు.")
            "torch_off" -> if (torch(false)) t(te, "Torch off.", "టార్చ్ ఆఫ్ చేశాను.") else t(te, "I couldn't use the torch.", "టార్చ్ కుదరలేదు.")
            "volume_up", "volume_down" -> {
                val dir = if (name == "volume_up") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                repeat(3) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, if (it == 2) AudioManager.FLAG_SHOW_UI else 0) }
                if (name == "volume_up") t(te, "Volume up.", "సౌండ్ పెంచాను.") else t(te, "Volume down.", "సౌండ్ తగ్గించాను.")
            }
            "mute" -> { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI); t(te, "Muted.", "మ్యూట్ చేశాను.") }
            "silent", "dnd_on", "dnd_off", "ring" -> {
                if (!nm.isNotificationPolicyAccessGranted) {
                    start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    return t(te, "Please allow Do Not Disturb access for Mona once, then ask me again.", "ఒకసారి Vaani కి Do Not Disturb అనుమతి ఇవ్వు, తర్వాత మళ్ళీ అడుగు.")
                }
                when (name) {
                    "dnd_on" -> { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY); t(te, "Do Not Disturb is on. Rest well.", "డిస్టర్బ్ చేయొద్దు ఆన్ చేశాను.") }
                    "dnd_off" -> { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL); t(te, "Do Not Disturb is off.", "డిస్టర్బ్ చేయొద్దు ఆఫ్ చేశాను.") }
                    "silent" -> { am.ringerMode = AudioManager.RINGER_MODE_SILENT; t(te, "Phone is on silent.", "ఫోన్ సైలెంట్ లో పెట్టాను.") }
                    else -> { am.ringerMode = AudioManager.RINGER_MODE_NORMAL; t(te, "Ringer is back on.", "రింగ్ మళ్ళీ ఆన్ చేశాను.") }
                }
            }
            else -> t(te, "I can't change that setting.", "ఆ సెట్టింగ్ మార్చలేను.")
        }
    }

    fun routine(key: String, time: String, te: Boolean): String {
        if (key !in Prefs.ROUTINE_KEYS || !Regex("\\d{1,2}:\\d{2}").matches(time)) return t(te, "Tell me the time like 6:30.", "టైం 6:30 లాగా చెప్పు.")
        val hhmm = Prefs.fromMinutes(Prefs.toMinutes(time))
        prefs.setRoutine(key, hhmm)
        onRoutineChanged?.invoke()
        val h = Prefs.toMinutes(hhmm)
        return t(te, "Got it, ${key.replace('_', ' ')} at ${clock(h / 60, h % 60)}. I've updated your day.",
            "సరే, ${clock(h / 60, h % 60)} అని గుర్తుంచుకున్నాను. నీ రోజు ప్లాన్ మార్చాను.")
    }

    fun readPlan(te: Boolean): String {
        val items = store.plan(MemoryStore.today())
        if (items.isEmpty()) return t(te, "No plan for today yet.", "ఈరోజుకి ఇంకా ప్లాన్ లేదు.")
        val now = Prefs.fromMinutes(Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) })
        val next = items.filter { it.time >= now }.take(4).ifEmpty { items.takeLast(2) }
        return t(te, "Coming up: ", "తర్వాత: ") + next.joinToString("; ") {
            val m = Prefs.toMinutes(it.time); "${clock(m / 60, m % 60)} ${if (te) it.te else it.en}"
        }
    }

    fun readNotes(te: Boolean): String {
        val n = store.notes()
        if (n.isEmpty()) return t(te, "You don't have any notes yet.", "ఇంకా నోట్స్ ఏమీ లేవు.")
        return t(te, "Your notes: ", "నీ నోట్స్: ") + n.take(8).mapIndexed { i, x -> "${i + 1}. ${x.text}" }.joinToString(". ")
    }

    // =============================================================== instant command matching

    /** Returns a finished reply if the sentence is a simple command; null means "let the AI handle it". */
    fun route(raw: String, te: Boolean): String? {
        val s = " " + raw.lowercase(Locale.ROOT).replace(Regex("[?!,।.]"), " ").replace(Regex("\\s+"), " ").trim() + " "
        val trimmed = s.trim()
        fun call(name: String, vararg kv: Pair<String, Any>) = execute(ToolCall(name, JSONObject().apply { kv.forEach { put(it.first, it.second) } }), te)

        // language
        if (has(s, "speak telugu", "talk in telugu", "switch to telugu", "తెలుగులో మాట్లాడు", "తెలుగు లో మాట్లాడు", "telugu lo matladu")) {
            prefs.language = "te"; onLanguageChanged?.invoke(); return "సరే, ఇకనుంచి తెలుగులో మాట్లాడతాను."
        }
        if (has(s, "speak english", "talk in english", "switch to english", "ఇంగ్లీష్ లో మాట్లాడు", "ఇంగ్లీషులో మాట్లాడు")) {
            prefs.language = "en"; onLanguageChanged?.invoke(); return "Sure, English it is."
        }

        // names
        Regex("^(?:my name is|call me) (.+)").find(trimmed)?.let {
            val n = cap(it.groupValues[1]); prefs.userName = n; store.addFact("His name is $n", "identity")
            return t(te, "$n. I like that. I'll remember it.", "$n. బాగుంది, గుర్తుంచుకుంటాను.")
        }
        Regex("^నా పేరు (.+?)(?: అని)?$").find(trimmed)?.let {
            if (!has(s, "ఏమిటి", "ఏంటి", "తెలుసా")) {
                val n = cap(it.groupValues[1]); prefs.userName = n; store.addFact("His name is $n", "identity")
                return "$n. బాగుంది, గుర్తుంచుకుంటాను."
            }
        }
        Regex("^your name (?:is|will be) (.+)").find(trimmed)?.let {
            prefs.herName = cap(it.groupValues[1]); return t(te, "I love it. Call me ${prefs.herName}.", "బాగుంది. నన్ను ${prefs.herName} అని పిలువు.")
        }

        // time, date, battery
        if (!has(s, "timer", "టైమర్") && has(s, "what time", "the time", "time now", "time is it", "టైం ఎంత", "టైమ్ ఎంత", "సమయం ఎంత", "ఎన్ని గంటలు", "time entha")) {
            val now = SimpleDateFormat("h:mm a", Locale.ENGLISH).format(Date())
            return t(te, "It's $now.", "ఇప్పుడు టైం $now.")
        }
        if (has(s, "what's the date", "what is the date", "today's date", "what day is", "తేదీ ఎంత", "ఈరోజు తేదీ", "ఈరోజు ఏ రోజు")) {
            val en = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.ENGLISH).format(Date())
            val tel = SimpleDateFormat("EEEE, d MMMM yyyy", Locale("te", "IN")).format(Date())
            return t(te, "Today is $en.", "ఈరోజు $tel.")
        }
        if (has(s, "battery", "బ్యాటరీ", "charge left")) {
            val lvl = (ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            return t(te, "Battery is at $lvl percent.", "బ్యాటరీ $lvl శాతం ఉంది.") + if (lvl < 20) t(te, " Please charge it.", " ఛార్జింగ్ పెట్టు.") else ""
        }

        // torch / volume / dnd
        if (has(s, "torch", "flashlight", "flash light", "టార్చ్", "ఫ్లాష్ లైట్")) return call("setting", "name" to if (has(s, " off", "ఆఫ్", "ఆపు", "ఆర్పు")) "torch_off" else "torch_on")
        if (has(s, "do not disturb", "dnd", "డిస్టర్బ్")) return call("setting", "name" to if (has(s, " off", "ఆఫ్", "disable")) "dnd_off" else "dnd_on")
        if (has(s, "silent", "సైలెంట్")) return call("setting", "name" to "silent")
        if (has(s, "mute", "మ్యూట్")) return call("setting", "name" to "mute")
        if (has(s, "volume", "sound", "సౌండ్", "వాల్యూమ్")) return call("setting", "name" to if (has(s, "down", "decrease", "lower", "reduce", "తగ్గించు", "తక్కువ")) "volume_down" else "volume_up")
        if (has(s, "wifi", "wi-fi", "వైఫై")) return call("setting", "name" to "wifi")
        if (has(s, "bluetooth", "బ్లూటూత్")) return call("setting", "name" to "bluetooth")

        // timer / alarm
        if (has(s, "timer", "టైమర్")) {
            val secs = parseDuration(s)
            return if (secs > 0) call("set_timer", "seconds" to secs) else t(te, "For how long?", "ఎంతసేపు?")
        }
        if (has(s, "alarm", "అలారం", "అలారమ్", "wake me", "నిద్ర లేపు")) {
            val hm = parseTime(s) ?: return t(te, "What time should I set it for?", "ఎన్ని గంటలకు పెట్టాలి?")
            return call("set_alarm", "hour" to hm.first, "minute" to hm.second, "label" to prefs.herName)
        }

        // notes & plan
        if (has(s, "read my notes", "read notes", "my notes", "నోట్స్ చదువు", "నా నోట్స్")) return readNotes(te)
        Regex("(?:take a note|note down|write down|make a note)(?: that)? (.+)").find(trimmed)?.let { return call("note", "text" to it.groupValues[1]) }
        if (has(s, "నోట్ చేయి", "నోట్ చెయ్", "రాసుకో", "రాసి పెట్టు")) {
            val note = trimmed.replace(Regex("నోట్ చేయి|నోట్ చెయ్|రాసుకో|రాసి పెట్టు|అని"), "").trim()
            if (note.isNotEmpty()) return call("note", "text" to note)
        }
        if (has(s, "my plan", "today's plan", "plan for today", "my schedule", "ఈరోజు ప్లాన్", "నా ప్లాన్", "ఈరోజు ఏం చేయాలి")) return readPlan(te)

        // routine ("I wake up at 6", "నేను 6 గంటలకు లేస్తాను")
        val routineKey = when {
            has(s, "wake up at", "i get up at", "లేస్తాను", "లేస్తా") -> "wake"
            has(s, "sleep at", "go to bed at", "పడుకుంటాను", "పడుకుంటా") -> "sleep"
            else -> null
        }
        if (routineKey != null) parseTime(s)?.let { return call("routine", "key" to routineKey, "time" to Prefs.fromMinutes(it.first * 60 + it.second)) }

        // maths
        calc(s)?.let { return t(te, "That's $it.", "జవాబు $it.") }

        // calls & messages
        Regex("(?:message|sms|text) to (.+?)(?: saying | that )(.+)").find(trimmed)?.let { return call("message", "name" to it.groupValues[1], "text" to it.groupValues[2]) }
        Regex("^(\\S+?)(?:కి|కు)\\s+(.*?)(?:\\s*అని)?\\s*(?:మెసేజ్|సందేశం)").find(trimmed)?.let { return call("message", "name" to it.groupValues[1], "text" to it.groupValues[2]) }
        Regex("^(?:please )?(?:call|phone|dial|ring) (.+)").find(trimmed)?.let { if (it.groupValues[1] != "me") return call("call", "name" to it.groupValues[1]) }
        if (has(s, "కి కాల్", "కు కాల్", "కాల్ చేయి", "కాల్ చెయ్", "ఫోన్ చేయి", "ki call chey")) {
            val who = trimmed.replace(Regex("కాల్|చేయి|చెయ్|చేయండి|ఫోన్|ప్లీజ్|call|chey|cheyyi"), " ").trim().replace(Regex("(కి|కు|ki|ku)$"), "").trim()
            if (who.isNotEmpty()) return call("call", "name" to who)
        }

        // camera / music
        if (has(s, "take a photo", "take a picture", "selfie", "ఫోటో తీయి", "సెల్ఫీ")) return call("open_app", "name" to "camera")
        if (has(s, "play music", "play songs", "పాటలు పెట్టు", "పాట పెట్టు", "మ్యూజిక్ పెట్టు")) {
            return if (start(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC))) t(te, "Here's your music.", "నీ పాటలు ఇదిగో.")
            else t(te, "I couldn't find a music app.", "మ్యూజిక్ యాప్ దొరకలేదు.")
        }

        // open app
        val openEn = Regex("^(?:please )?(?:open|launch|start) (.+)").find(trimmed)
        if (openEn != null) return call("open_app", "name" to openEn.groupValues[1].replace(Regex("\\b(the|app|application)\\b"), "").trim())
        if (has(s, "ఓపెన్", "తెరువు", "తెరవు", "తెరిచి", "open chey")) {
            val target = trimmed.replace(Regex("ఓపెన్|తెరువు|తెరవు|తెరిచి|చేయి|చెయ్|యాప్|ప్లీజ్|ఒకసారి|open|chey|cheyyi"), " ").trim().replace(Regex("(ని|ను)$"), "").trim()
            if (target.isNotEmpty()) return call("open_app", "name" to target)
        }
        return null
    }

    // ---------------------------------------------------------------- parsing helpers
    private fun numberWords(x: String): String {
        var s = x.replace("పదిహేను", " 15 ").replace("ఒకటి", " 1 ")
        val w = listOf("రెండు" to "2", "మూడు" to "3", "నాలుగు" to "4", "ఐదు" to "5", "ఆరు" to "6", "ఏడు" to "7", "ఎనిమిది" to "8",
            "తొమ్మిది" to "9", "పది" to "10", "ఇరవై" to "20", "ముప్పై" to "30", " one " to " 1 ", " two " to " 2 ", " three " to " 3 ",
            " four " to " 4 ", " five " to " 5 ", " six " to " 6 ", " seven " to " 7 ", " eight " to " 8 ", " nine " to " 9 ",
            " ten " to " 10 ", " fifteen " to " 15 ", " twenty " to " 20 ", " thirty " to " 30 ")
        for ((a, b) in w) s = s.replace(a, " $b ")
        return s
    }

    private fun parseDuration(x: String): Int {
        val s = numberWords(x.replace(" an hour", " 1 hour").replace(" a minute", " 1 minute").replace("ఒక గంట", " 1 గంట")
            .replace("ఒక నిమిష", " 1 నిమిష").replace("అర గంట", " 30 నిమిష").replace("half an hour", "30 minutes"))
        val num = "(\\d+(?:\\.\\d+)?)"
        var total = 0
        Regex("$num\\s*(hours?|hrs?|గంట|ganta)").find(s)?.let { total += (it.groupValues[1].toDouble() * 3600).toInt() }
        Regex("$num\\s*(minutes?|mins?|నిమిష|nimisha)").find(s)?.let { total += (it.groupValues[1].toDouble() * 60).toInt() }
        Regex("$num\\s*(seconds?|secs?|సెకన|సెకండ)").find(s)?.let { total += it.groupValues[1].toDouble().toInt() }
        if (total == 0) Regex(num).find(s)?.let { total = (it.groupValues[1].toDouble() * 60).toInt() }
        return total
    }

    private fun parseTime(x: String): Pair<Int, Int>? {
        val s = numberWords(x).replace("a.m", "am").replace("p.m", "pm")
        val m = Regex("(\\d{1,2})(?:[:.](\\d{2}))?\\s*(?:am|pm|o'clock|గంట|కి |కు |న్నర|ki |ku )").find(s)
            ?: Regex("(?:at|for) (\\d{1,2})(?:[:.](\\d{2}))?").find(s)
            ?: Regex("(\\d{1,2})(?:[:.](\\d{2}))?").find(s) ?: return null
        var h = m.groupValues[1].toInt()
        var min = m.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
        if (has(s, "న్నర", "half past")) min = 30
        val pm = has(s, " pm", "evening", "night", "afternoon", "సాయంత్రం", "రాత్రి", "మధ్యాహ్నం", "sayantram", "ratri")
        val am = has(s, " am", "morning", "ఉదయం", "పొద్దున", "tomorrow morning", "podduna")
        if (pm && h < 12) h += 12
        if (am && h == 12) h = 0
        return if (h in 0..23 && min in 0..59) h to min else null
    }

    private fun calc(x: String): String? {
        val s = numberWords(x).replace("multiplied by", "*").replace("times", "*").replace(" into ", " * ").replace(" x ", " * ")
            .replace("×", "*").replace("divided by", "/").replace("÷", "/").replace("plus", "+").replace("minus", "-")
            .replace("ప్లస్", "+").replace("మైనస్", "-").replace("ఇంటు", "*").replace("భాగించు", "/").replace("డివైడ్", "/")
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*([+\\-*/])\\s*(\\d+(?:\\.\\d+)?)").find(s) ?: return null
        val a = m.groupValues[1].toDouble(); val b = m.groupValues[3].toDouble()
        val r = when (m.groupValues[2]) { "+" -> a + b; "-" -> a - b; "*" -> a * b; else -> if (b == 0.0) return "undefined" else a / b }
        return if (r == Math.rint(r) && kotlin.math.abs(r) < 1e15) r.toLong().toString() else "%.2f".format(Locale.ENGLISH, r)
    }

    private fun cap(n: String) = n.trim().trimEnd('.').split(" ").filter { it.isNotBlank() }
        .joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }
}
