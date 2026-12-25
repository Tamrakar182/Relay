package com.tamrakar.relay.direct

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor

/**
 * A VPN that goes nowhere. Like Tailscale's, it doesn't let apps bypass it.
 * scripts/test-vpn.sh runs it beside the example app, because Android lets a
 * VPN's own app bypass it.
 */
class TestVpn : VpnService() {
    private var tunnel: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        tunnel?.close()
        tunnel = null
        val routes = intent?.getStringExtra("routes")?.split(',')
        if (routes == null) stopSelf() else tunnel = Builder().addAddress("100.101.102.103", 32).addAddress("fd7a:115c:a1e0::9", 128)
            .apply { for (r in routes) addRoute(r.substringBeforeLast('/'), r.substringAfterLast('/').toInt()) }.establish()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        tunnel?.close()
    }
}

/** Starts or stops [TestVpn] from adb. Emulators only: it would end a VPN that a person is using. */
class TestVpnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.HARDWARE in setOf("ranchu", "goldfish") && VpnService.prepare(this) == null) {
            startService(Intent(this, TestVpn::class.java).putExtras(intent))
        }
        finish()
    }
}
