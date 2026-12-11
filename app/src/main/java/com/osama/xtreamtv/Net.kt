package com.osama.xtreamtv

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Whether the TV has working internet, and a watch for when that changes (on the main thread). */
object Net {

    fun online(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= 23) cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        else @Suppress("DEPRECATION") (cm.activeNetworkInfo?.isConnected == true)
    }.getOrDefault(true) // Can't tell: act as if online (never block anything on a guess).

    /** Calls [changed] with online true/false whenever that changes. Returns a function that stops the watch. */
    fun watch(context: Context, changed: (Boolean) -> Unit): () -> Unit {
        if (Build.VERSION.SDK_INT < 24) return {}
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val main = Handler(Looper.getMainLooper())
        var last: Boolean? = null
        fun report() {
            val now = online(context)
            if (now != last) { last = now; changed(now) }
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { main.post { report() } }
            override fun onLost(network: Network) { main.postDelayed({ report() }, 300) }
            override fun onAvailable(network: Network) { main.post { report() } }
        }
        return runCatching {
            cm.registerDefaultNetworkCallback(callback)
            main.post { report() }
            val stop: () -> Unit = { runCatching { cm.unregisterNetworkCallback(callback) } }
            stop
        }.getOrElse { {} }
    }
}
