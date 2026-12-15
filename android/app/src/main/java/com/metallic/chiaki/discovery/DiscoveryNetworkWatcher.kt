// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Follows the local networks (Wi-Fi, Ethernet) and reports the broadcast address of
 * the one in use whenever it changes, appears or goes away, so discovery can start
 * again on it. Without this the discovery socket stays on the network it was opened
 * on: after the phone reconnects or changes band the consoles are no longer found
 * until Wi-Fi is turned off and on.
 *
 * The broadcast address is the subnet's own (192.168.1.255 for 192.168.1.0/24). A VPN
 * that leaves the local network out (Tailscale with LAN access, for one) still lets it
 * out through Wi-Fi, where 255.255.255.255 may follow the VPN's default route.
 */
class DiscoveryNetworkWatcher(context: Context, private val onChange: (InetAddress?) -> Unit)
{
	companion object
	{
		private const val TAG = "DiscoveryNetwork"
		// Connecting brings several updates in a row; one restart is enough.
		private const val SETTLE_MS = 600L

		/** The subnet's broadcast address, or null if there is no usable IPv4 subnet. */
		fun broadcastOf(properties: LinkProperties?): InetAddress?
		{
			val link = properties?.linkAddresses?.firstOrNull {
				it.address is Inet4Address && it.prefixLength in 1..30
			} ?: return null
			return broadcastOf(link.address.address, link.prefixLength)
		}

		fun broadcastOf(address: ByteArray, prefixLength: Int): InetAddress?
		{
			if(address.size != 4 || prefixLength !in 1..30)
				return null
			val ip = address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
			val mask = (0xffffffffL shl (32 - prefixLength)) and 0xffffffffL
			val broadcast = (ip or (mask.inv() and 0xffffffffL)) and 0xffffffffL
			return InetAddress.getByAddress(byteArrayOf(
				(broadcast shr 24).toByte(), (broadcast shr 16).toByte(),
				(broadcast shr 8).toByte(), broadcast.toByte()))
		}
	}

	private val connectivity = context.getSystemService(ConnectivityManager::class.java)
	private val handler = Handler(Looper.getMainLooper())
	private val networks = LinkedHashMap<Network, InetAddress?>()
	private var registered = false

	private val callback = object: ConnectivityManager.NetworkCallback()
	{
		override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties)
		{
			networks[network] = broadcastOf(properties)
			settle()
		}

		override fun onLost(network: Network)
		{
			networks.remove(network)
			settle()
		}
	}

	// Every settled change restarts discovery, also a reconnect to the same subnet:
	// the socket opened before it may be the stale one.
	private val settleRunnable = Runnable {
		// The network Android uses by default, if it is one of ours; else the first.
		val default = connectivity?.activeNetwork?.let { networks[it] }
		val current = default ?: networks.values.firstOrNull { it != null }
		Log.i(TAG, "Discovery network: ${current?.hostAddress ?: "none (255.255.255.255)"}")
		onChange(current)
	}

	private fun settle()
	{
		handler.removeCallbacks(settleRunnable)
		handler.postDelayed(settleRunnable, SETTLE_MS)
	}

	fun start()
	{
		if(registered || connectivity == null)
			return
		val request = NetworkRequest.Builder()
			.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
			.addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
			// A console network without internet access is still the one to search.
			.removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
			.build()
		try
		{
			connectivity.registerNetworkCallback(request, callback, handler)
			registered = true
			// With no Wi-Fi or Ethernet at all no callback ever comes: settle anyway, so
			// a broadcast address from a network that went away meanwhile is dropped.
			settle()
		}
		catch(e: RuntimeException)
		{
			Log.w(TAG, "Could not follow the network, discovery stays as it is", e)
		}
	}

	fun stop()
	{
		handler.removeCallbacks(settleRunnable)
		if(!registered)
			return
		registered = false
		networks.clear()
		try
		{
			connectivity?.unregisterNetworkCallback(callback)
		}
		catch(e: IllegalArgumentException)
		{
		}
	}
}
