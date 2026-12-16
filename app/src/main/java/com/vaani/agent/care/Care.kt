package com.vaani.agent.care

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.vaani.agent.MainActivity
import com.vaani.agent.R
import com.vaani.agent.core.Agent
import com.vaani.agent.core.MemoryStore
import com.vaani.agent.core.PlanItem
import com.vaani.agent.core.Prefs
import java.util.Calendar
import java.util.concurrent.TimeUnit

// =====================================================================================
// Notifications
// =====================================================================================
object Notifier {
    const val CARE = "care"
    const val SERVICE = "listening"

    fun channels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CARE, "Messages from her", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Check-ins, reminders and your daily plan"
        })
        nm.createNotificationChannel(NotificationChannel(SERVICE, "Hands-free listening", NotificationManager.IMPORTANCE_LOW))
    }

    fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun show(ctx: Context, title: String, text: String, id: Int = (System.currentTimeMillis() % 100000).toInt()) {
        val n = NotificationCompat.Builder(ctx, CARE)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }
}

// =====================================================================================
// Daily plan
// =====================================================================================
object Planner {

    /** Builds today's caring schedule from his routine. */
    fun build(prefs: Prefs): List<PlanItem> {
        val day = MemoryStore.today()
        fun m(k: String) = Prefs.toMinutes(prefs.routine(k))
        val wake = m("wake"); val ws = m("work_start"); val we = m("work_end"); val sleep = m("sleep").let { if (it < wake) it + 1440 else it }
        val items = mutableListOf<Triple<Int, String, Pair<String, String>>>()
        fun add(min: Int, kind: String, en: String, te: String) { items += Triple(min, kind, en to te) }

        add(wake, "morning", "Good morning plan", "గుడ్ మార్నింగ్ ప్లాన్")
        add(wake + 20, "water", "Drink a glass of water", "ఒక గ్లాస్ నీళ్ళు తాగు")
        add(m("breakfast"), "meal", "Breakfast time, eat properly", "టిఫిన్ టైం, బాగా తిను")
        add(ws, "focus", "Focus block: start your most important task", "ఫోకస్ టైం: ముఖ్యమైన పని మొదలుపెట్టు")
        var t = ws + 90
        var n = 0
        while (t < we - 30 && n < 4) {
            if (kotlin.math.abs(t - m("lunch")) > 45) add(t, "break", "Stretch, rest your eyes, sip water", "కాసేపు లేచి నడువు, కళ్ళకి రెస్ట్, నీళ్ళు తాగు")
            t += 90; n++
        }
        add(m("lunch"), "meal", "Lunch time, take a real break", "భోజనం టైం, సరిగ్గా బ్రేక్ తీసుకో")
        add(m("lunch") + 150, "water", "Water check", "నీళ్ళు తాగావా?")
        add(we, "rest", "Work is done, relax a little", "పని అయిపోయింది, కాసేపు రిలాక్స్ అవ్వు")
        add(we + 60, "connect", "Walk or call family / a friend", "కాసేపు నడువు, లేదా ఇంటివాళ్ళకి కాల్ చేయి")
        add(m("dinner"), "meal", "Dinner time", "రాత్రి భోజనం టైం")
        add(sleep - 45, "winddown", "Wind down: screens off soon, plan tomorrow", "నిద్రకి రెడీ అవ్వు: ఫోన్ తగ్గించు, రేపటి ప్లాన్ వేసుకో")
        add(sleep, "sleep", "Sleep time. Good night", "నిద్ర సమయం. గుడ్ నైట్")

        return items.filter { it.first in 0 until 1440 + 120 }.sortedBy { it.first }
            .map { PlanItem(0, day, Prefs.fromMinutes(it.first), it.second, it.third.first, it.third.second, false) }
    }

    /** Saves today's plan and schedules a gentle reminder for every item still ahead. */
    fun planToday(ctx: Context): List<PlanItem> {
        val agent = Agent.get(ctx)
        val items = build(agent.prefs)
        agent.store.replacePlan(MemoryStore.today(), items)
        val wm = WorkManager.getInstance(ctx)
        wm.cancelAllWorkByTag("plan")
        val now = Calendar.getInstance()
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        items.forEachIndexed { i, it ->
            if (it.kind == "morning") return@forEachIndexed
            val delayMin = Prefs.toMinutes(it.time) - nowMin
            if (delayMin <= 0) return@forEachIndexed
            val req = OneTimeWorkRequestBuilder<ReminderWorker>()
                .setInitialDelay(delayMin.toLong(), TimeUnit.MINUTES)
                .setInputData(workDataOf("en" to it.en, "te" to it.te, "kind" to it.kind))
                .addTag("plan")
                .build()
            wm.enqueueUniqueWork("plan_$i", ExistingWorkPolicy.REPLACE, req)
        }
        scheduleMorning(ctx)
        return items
    }

    /** Next morning planner run at his wake-up time. */
    fun scheduleMorning(ctx: Context) {
        val prefs = Agent.get(ctx).prefs
        val wake = Prefs.toMinutes(prefs.routine("wake"))
        val now = Calendar.getInstance()
        val target = (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, wake / 60); set(Calendar.MINUTE, wake % 60); set(Calendar.SECOND, 0)
            if (!after(now)) add(Calendar.DAY_OF_YEAR, 1)
        }
        val delay = target.timeInMillis - now.timeInMillis
        val req = OneTimeWorkRequestBuilder<MorningWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("morning", ExistingWorkPolicy.REPLACE, req)
    }

    /** Periodic check-ins every ~3 hours (Android decides the exact minute to save battery). */
    fun scheduleCheckIns(ctx: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (!enabled) { wm.cancelUniqueWork("checkin"); return }
        val req = PeriodicWorkRequestBuilder<CheckInWorker>(3, TimeUnit.HOURS, 1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        wm.enqueueUniquePeriodicWork("checkin", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Called on app start: makes sure today has a plan and everything is scheduled. */
    fun ensure(ctx: Context) {
        val agent = Agent.get(ctx)
        if (agent.prefs.dailyPlan) {
            if (agent.store.plan(MemoryStore.today()).isEmpty()) planToday(ctx) else scheduleMorning(ctx)
        }
        scheduleCheckIns(ctx, agent.prefs.checkIns)
    }

    fun isQuietTime(prefs: Prefs): Boolean {
        val c = Calendar.getInstance()
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val sleep = Prefs.toMinutes(prefs.routine("sleep"))
        val wake = Prefs.toMinutes(prefs.routine("wake"))
        return if (sleep > wake) now >= sleep + 15 || now < wake else now in (sleep + 15) until wake
    }

    /** Speak out loud only when the phone isn't on silent/vibrate and it's not night. */
    fun maySpeak(ctx: Context, prefs: Prefs): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return prefs.speakReminders && am.ringerMode == AudioManager.RINGER_MODE_NORMAL && !isQuietTime(prefs)
    }
}

// =====================================================================================
// Workers
// =====================================================================================
class MorningWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val agent = Agent.get(applicationContext)
        if (!agent.prefs.dailyPlan) { Planner.scheduleMorning(applicationContext); return Result.success() }
        val plan = Planner.planToday(applicationContext)
        val msg = try { agent.morningMessage(plan) } catch (_: Throwable) { agent.companion.greeting(agent.prefs.language == "te") }
        agent.say(msg)
        Notifier.show(applicationContext, agent.prefs.herName, msg, 1001)
        if (Planner.maySpeak(applicationContext, agent.prefs)) agent.speech.speakAndWait(msg)
        return Result.success()
    }
}

class ReminderWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val agent = Agent.get(applicationContext)
        val kind = inputData.getString("kind") ?: ""
        if (Planner.isQuietTime(agent.prefs) && kind != "sleep") return Result.success()
        val te = agent.prefs.language == "te"
        val base = (if (te) inputData.getString("te") else inputData.getString("en")) ?: return Result.success()
        val name = agent.prefs.userName
        val text = when (kind) {
            "sleep", "winddown" -> base
            else -> if (name.isNotBlank()) "$name, $base" else base
        }
        agent.say(text)
        Notifier.show(applicationContext, agent.prefs.herName, text, 2000 + kind.hashCode() % 500)
        if (Planner.maySpeak(applicationContext, agent.prefs) || kind == "sleep" && agent.prefs.speakReminders) agent.speech.speakAndWait(text)
        return Result.success()
    }
}

class CheckInWorker(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val agent = Agent.get(applicationContext)
        if (!agent.prefs.checkIns || Planner.isQuietTime(agent.prefs)) return Result.success()
        // Only check in if you haven't talked to her for a while.
        val idleMin = (System.currentTimeMillis() - agent.store.lastUserTime()) / 60000
        if (idleMin < 150) return Result.success()
        val msg = try { agent.careMessage("checkin") } catch (_: Throwable) { agent.companion.checkIn(agent.prefs.language == "te") }
        agent.say(msg)
        Notifier.show(applicationContext, agent.prefs.herName, msg, 3001)
        if (Planner.maySpeak(applicationContext, agent.prefs)) agent.speech.speakAndWait(msg)
        return Result.success()
    }
}
