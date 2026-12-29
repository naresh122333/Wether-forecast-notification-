package org.weathervoice.app

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.Assert.*
import org.weathervoice.app.alerts.*
import org.weathervoice.app.core.*
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Store

/** Run explicitly on a locked test phone. Never seed real places, preferences or alerts. */
class LockedWeatherProbe {
    @Test fun simulatedAlerts() {
        val ins = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("weatherProbe") == "yes")
        val ctx = ins.targetContext
        val lock = ctx.getSystemService(KeyguardManager::class.java)
        val nm = ctx.getSystemService(NotificationManager::class.java)
        fun report(line: String) = ins.sendStatus(2, Bundle().apply { putString("stream", "\nPROBE $line\n") })
        assertEquals("Select Telugu before testing", Lang.TELUGU, Store(ctx).language)
        assertTrue("Allow notifications", nm.areNotificationsEnabled())
        val ledger = Ledger()
        var failures = 0
        fun runCase(id: String, chance: Int, mm: Double, code: Int, expected: AlertType, severe: Boolean, voice: Boolean) {
            val rules = Rules(rain = Limit(true, 30), rainVoiceAt = 70, leadHours = 6, shortRain = !severe)
            val place = Place("probe", "పరీక్ష", 0.0, 0.0, rules = rules)
            val now = System.currentTimeMillis() / 1000
            val f = Forecast(0, listOf(Hour(now + 3600, rainChance = chance.toDouble(), rainMm = mm, code = code)), emptyList())
            val a = AlertRules.evaluate(f, rules, now).single()
            val high = a.highChance(rules)
            val decision = a.type == expected && a.severe == severe && a.readAloud(rules) == voice &&
                ledger.shouldSend(a, now, high)
            if (!decision) { report("$id decision failed"); failures++; return }
            ledger.record(a, now, high)
            val raw = Messages.alert(ctx, Lang.TELUGU, place, a, now)
            val msg = raw.copy(text = "ఇది పరీక్ష మాత్రమే. " + raw.text, english = "Test only. " + raw.english)
            val tag = "locked-probe:$id"
            val kind = when { severe -> Notifier.Kind.SEVERE; high -> Notifier.Kind.LIKELY; else -> Notifier.Kind.ALERT }
            val before = lock.isKeyguardLocked
            Notifier.show(ctx, tag, kind, Messages.title(a.type), msg)
            Thread.sleep(1300)
            val n = nm.activeNotifications.firstOrNull { it.tag == tag }?.notification
            val posted = n?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString() == msg.text
            val spoken = if (a.readAloud(rules)) Speaker(ctx).speak(listOf(msg), false, 0L) else 0
            val locked = before && lock.isKeyguardLocked
            val ok = posted && locked && spoken == (if (voice) 1 else 0)
            report("$id posted=$posted channel=${n?.channelId} locked=$locked speechCompleted=$spoken pass=$ok")
            if (!ok) failures++
            Thread.sleep(3500)
        }
        try {
            runCase("rain30", 30, 0.1, 61, AlertType.RAIN, false, false)
            runCase("rain70", 70, 1.0, 61, AlertType.RAIN, false, true)
            runCase("heavy25mm", 90, 25.0, 65, AlertType.RAIN, true, true)
            runCase("thunderstorm", 95, 4.0, 95, AlertType.STORM, true, true)
        } finally {
            Notifier.clear(ctx) { it.startsWith("locked-probe:") }
        }
        assertEquals("Check PROBE lines", 0, failures)
    }
}
