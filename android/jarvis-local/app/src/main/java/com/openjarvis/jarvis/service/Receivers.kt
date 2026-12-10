package com.openjarvis.jarvis.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import com.openjarvis.jarvis.JarvisApp
import com.openjarvis.jarvis.R
import com.openjarvis.jarvis.core.Skill
import com.openjarvis.jarvis.core.Skills
import com.openjarvis.jarvis.ui.AtivarActivity
import com.openjarvis.jarvis.ui.MainActivity

/**
 * After a restart. Android 11 and newer do not let an app turn the
 * microphone on by itself after boot, so Jarvis asks for one tap.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = JarvisApp.of(context)
        SkillScheduler.reschedule(context)
        if (app.settings.wakeEnabled && !JarvisService.running) {
            if (Build.VERSION.SDK_INT < 30) {
                runCatching { JarvisService.start(context) }.onFailure { tapToStart(context) }
            } else {
                tapToStart(context)
            }
        }
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            SkillScheduler.skillsForEvent(app, "ao_ligar_celular").forEach { SkillScheduler.offer(context, it) }
        }
    }

    companion object {
        fun tapToStart(context: Context) {
            val pi = PendingIntent.getActivity(
                context, 5, Intent(context, AtivarActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            context.getSystemService(NotificationManager::class.java).notify(
                20,
                Notification.Builder(context, JarvisApp.CHANNEL_ACTIONS)
                    .setSmallIcon(R.drawable.ic_notificacao)
                    .setContentTitle("Toque para ativar o Jarvis")
                    .setContentText("Depois de reiniciar, o Android pede um toque para ligar o microfone.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }
}

/** Time triggers: one inexact alarm per skill (Android may delay it a few minutes to save battery). */
class SkillAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = JarvisApp.of(context)
        val id = intent.getStringExtra(EXTRA_SKILL) ?: return
        val version = app.skills.running().firstOrNull { it.skillId == id }
        val skill = version?.let { app.brain.parse(it) }
        if (skill != null) {
            val service = JarvisService.instance
            if (service != null) service.runSkill(skill) else SkillScheduler.offer(context, skill, id)
        }
        SkillScheduler.reschedule(context)
    }

    companion object {
        const val EXTRA_SKILL = "habilidade"
    }
}

object SkillScheduler {
    fun reschedule(context: Context) {
        val app = JarvisApp.of(context)
        val am = context.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        val running = runCatching { app.skills.running() }.getOrDefault(emptyList())
        val all = runCatching { app.skills.skillIds() }.getOrDefault(emptyList())
        for (id in all) am.cancel(pending(context, id))
        for (v in running) {
            val skill = app.brain.parse(v) ?: continue
            val at = Skills.nextTime(skill.trigger, now) ?: continue
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(context, v.skillId))
        }
    }

    private fun pending(context: Context, id: String) = PendingIntent.getBroadcast(
        context, id.hashCode(),
        Intent(context, SkillAlarmReceiver::class.java).putExtra(SkillAlarmReceiver.EXTRA_SKILL, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun skillsForEvent(app: JarvisApp, event: String): List<Skill> =
        app.skills.running().mapNotNull { app.brain.parse(it) }.filter { it.trigger.type == "evento" && it.trigger.value == event }

    /** Jarvis is not listening in the background: offer the skill as a notification. */
    fun offer(context: Context, skill: Skill, id: String? = null) {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_RUN_SKILL, skill.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(context, (id ?: skill.name).hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        context.getSystemService(NotificationManager::class.java).notify(
            100 + ((id ?: skill.name).hashCode() and 0xff),
            Notification.Builder(context, JarvisApp.CHANNEL_ACTIONS)
                .setSmallIcon(R.drawable.ic_notificacao)
                .setContentTitle("Habilidade: ${skill.name}")
                .setContentText("Toque para eu fazer agora.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build(),
        )
    }
}
