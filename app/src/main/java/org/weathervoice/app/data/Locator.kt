package org.weathervoice.app.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The phone's approximate position. */
object Locator {
    fun allowed(c: Context) = granted(c, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun allowedInBackground(c: Context) = allowed(c) &&
        (Build.VERSION.SDK_INT < 29 || granted(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION))

    fun switchedOn(c: Context): Boolean {
        val lm = c.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else lm.getProviders(true).size > 1 // more than "passive"
    }

    private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Waits up to 15 seconds. Call from a background thread. */
    @SuppressLint("MissingPermission") // checked by allowed(); a provider may still refuse, which is caught
    fun current(c: Context): Location? {
        if (!allowed(c)) return null
        val lm = c.getSystemService(LocationManager::class.java) ?: return null
        val providers = lm.getProviders(true)
        val known = providers.mapNotNull { p -> tryOrNull { lm.getLastKnownLocation(p) } }
            .maxByOrNull { it.elapsedRealtimeNanos }
        val ageMin = known?.let { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 60_000_000_000L }
        if (ageMin != null && ageMin < 20) return known

        val latch = CountDownLatch(1)
        val found = AtomicReference<Location?>()
        val listener = object : LocationListener {
            override fun onLocationChanged(l: Location) { found.set(l); latch.countDown() }
            // Android 10 and older crash without these.
            override fun onProviderEnabled(p: String) = Unit
            override fun onProviderDisabled(p: String) = Unit
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(p: String?, s: Int, e: Bundle?) = Unit
        }
        // All at once, first answer wins: indoors that is usually the network, without Google's help the satellites.
        for (p in providers - LocationManager.PASSIVE_PROVIDER) {
            tryOrNull { lm.requestLocationUpdates(p, 0L, 0f, listener, Looper.getMainLooper()) }
        }
        latch.await(15, TimeUnit.SECONDS)
        lm.removeUpdates(listener)
        return found.get() ?: known
    }

    private fun <T> tryOrNull(f: () -> T?): T? = try { f() } catch (e: SecurityException) { null }
}
