package org.vehicoule.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network as AndroidNetwork
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.vehicoule.engine.Connection
import org.vehicoule.engine.Network

/** The network Android gives to the apps, as long as the app lives. */
class SystemNetwork(context: Context) : Network {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val now =
        MutableStateFlow(kind(manager.activeNetwork?.let(manager::getNetworkCapabilities)))
    override val connection: StateFlow<Connection> = now.asStateFlow()

    init {
        manager.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: AndroidNetwork,
                    capabilities: NetworkCapabilities,
                ) {
                    now.value = kind(capabilities)
                }

                override fun onLost(network: AndroidNetwork) {
                    now.value = Connection.NONE
                }
            },
        )
    }
}

private fun kind(capabilities: NetworkCapabilities?): Connection =
    when {
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true ->
            Connection.NONE
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ->
            Connection.FREE
        else -> Connection.METERED
    }
