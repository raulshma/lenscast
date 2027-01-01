package com.raulshma.lenscast.core

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

class LanRouteTest {
    @Test fun `restricted backups use only wifi or ethernet routes`() {
        for (wifi in listOf(false, true)) for (ethernet in listOf(false, true)) {
            assertEquals(wifi || ethernet, BackupTargetPolicy.allowsLanUpload(wifi, ethernet, false))
            assertEquals(false, BackupTargetPolicy.allowsLanUpload(wifi, ethernet, true))
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LanMonitorTest {
    @Test fun `losing one interface preserves the other and wifi automation stays specific`() {
        val context = RuntimeEnvironment.getApplication()
        val cm = shadowOf(context.getSystemService(ConnectivityManager::class.java)!!)
        val existing = cm.networkCallbacks.toSet()
        val monitor = ConnectivityMonitor(context)
        monitor.start()
        monitor.start()
        val callback = (cm.networkCallbacks - existing).single()
        val wired = ShadowNetwork.newInstance(31)
        val wifi = ShadowNetwork.newInstance(32)
        fun capabilities(type: Int) = ShadowNetworkCapabilities.newInstance().also {
            shadowOf(it).addTransportType(type)
        }
        fun checkState(lan: Boolean, wireless: Boolean) {
            assertEquals(lan, monitor.isLanConnected.value)
            assertEquals(wireless, monitor.isWifiConnected.value)
        }

        callback.onAvailable(wired)
        callback.onCapabilitiesChanged(wired, capabilities(NetworkCapabilities.TRANSPORT_ETHERNET))
        checkState(true, false)
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI))
        checkState(true, true)
        callback.onLost(wifi)
        checkState(true, false)
        callback.onAvailable(wifi)
        callback.onCapabilitiesChanged(wifi, capabilities(NetworkCapabilities.TRANSPORT_WIFI))
        callback.onLost(wired)
        checkState(true, true)
        callback.onLost(wifi)
        checkState(false, false)
    }
}
