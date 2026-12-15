// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.discovery

import android.util.Log
import com.gameblabla.chiaki.common.MacAddress
import com.gameblabla.chiaki.common.ext.hexToByteArray
import com.gameblabla.chiaki.lib.CreateError
import com.gameblabla.chiaki.lib.DiscoveryHost
import com.gameblabla.chiaki.lib.DiscoveryService
import com.gameblabla.chiaki.lib.DiscoveryServiceOptions
import io.reactivex.Observable
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.rxkotlin.addTo
import io.reactivex.subjects.BehaviorSubject
import io.reactivex.subjects.Subject
import java.lang.NumberFormatException
import java.net.InetSocketAddress
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

val DiscoveryHost.serverMac get() = this.hostId?.hexToByteArray()?.let {
	if(it.size == MacAddress.LENGTH)
		MacAddress(it)
	else
		null
}

class DiscoveryManager
{
	companion object
	{
		const val HOSTS_MAX: ULong = 16U
		const val DROP_PINGS: ULong = 3U
		const val PING_MS: ULong = 500U
		const val PORT = 987

		const val DEBOUNCE_EMPTY_MS = 1000L
		// After a network change: (DROP_PINGS + 1) pings, the time a console has to answer.
		val KEPT_HOSTS_MS = ((DROP_PINGS + 1U) * PING_MS).toLong()
	}

	private var discoveryService: DiscoveryService? = null

	private val discoveryActiveSubject: Subject<Boolean> = BehaviorSubject.create<Boolean>().also { it.onNext(false) }
	val discoveryActive: Observable<Boolean> get() = discoveryActiveSubject
	var active = false
		set(value)
		{
			field = value
			discoveryActiveSubject.onNext(value)
			updateService()
		}
	private var paused = false

	private val disposable = CompositeDisposable()

	private var discoveredHostsSubjectDebounced: Subject<List<DiscoveryHost>> = BehaviorSubject.create<List<DiscoveryHost>>().also {
		it.onNext(listOf())
	}.toSerialized()

	// Fed from both the native discovery thread and the UI thread.
	private var discoveredHostsSubjectRaw: Subject<List<DiscoveryHost>> = BehaviorSubject.create<List<DiscoveryHost>>().toSerialized().also { subject ->
		subject.debounce { hosts ->
				if(hosts.isEmpty())
					Observable.timer(DEBOUNCE_EMPTY_MS, TimeUnit.MILLISECONDS)
				else
					Observable.empty()
			}
			.subscribe { hosts ->
				discoveredHostsSubjectDebounced.onNext(hosts)
			}
			.addTo(disposable)
	}

	val discoveredHosts: Observable<List<DiscoveryHost>> get() = discoveredHostsSubjectDebounced

	private val defaultSendAddr get() = InetSocketAddress("255.255.255.255", PORT)
	private var sendAddr = defaultSendAddr

	/**
	 * The local network changed (or [broadcast] is null: none, or not followed). The
	 * service is opened again on it, sending to its broadcast address, so a reconnect
	 * or a band change does not leave discovery on the old network. The hosts already
	 * found stay listed while the new service finds them again.
	 */
	fun networkChanged(broadcast: java.net.InetAddress?)
	{
		sendAddr = broadcast?.let { InetSocketAddress(it, PORT) } ?: defaultSendAddr
		// Also when an earlier start failed: a new network is a new chance.
		if(!active || paused)
			return
		discoveryService?.dispose()
		discoveryService = null
		updateService(keepHosts = true)
		// A new service only reports when it finds something, so on a network without
		// consoles the kept hosts would stay forever: they go after the time a console
		// has to answer, unless the new service reports first.
		mainHandler.removeCallbacks(clearKeptHosts)
		mainHandler.postDelayed(clearKeptHosts, KEPT_HOSTS_MS)
	}

	private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
	private val clearKeptHosts = Runnable { discoveredHostsSubjectRaw.onNext(listOf()) }

	// From the native discovery thread: the first report of a service ends the grace.
	private fun hostsReported(hosts: List<DiscoveryHost>)
	{
		mainHandler.post { mainHandler.removeCallbacks(clearKeptHosts) }
		discoveredHostsSubjectRaw.onNext(hosts)
	}

	fun resume()
	{
		paused = false
		updateService()
	}

	fun pause()
	{
		paused = true
		updateService()
	}

	fun dispose()
	{
		active = false
		disposable.dispose()
	}

	fun sendWakeup(host: String, registKey: ByteArray, ps5: Boolean)
	{
		val registKeyString = registKey.indexOfFirst { it == 0.toByte() }.let { end -> registKey.copyOfRange(0, if(end >= 0) end else registKey.size) }.toString(StandardCharsets.UTF_8)
		val credential = try { registKeyString.toULong(16) } catch(e: NumberFormatException) {
			Log.e("DiscoveryManager", "Failed to convert registKey to int", e)
			return
		}
		DiscoveryService.wakeup(discoveryService, host, credential, ps5)
	}

	private fun updateService(keepHosts: Boolean = false)
	{
		if(active && !paused && discoveryService == null)
		{
			if(!keepHosts)
				discoveredHostsSubjectRaw.onNext(listOf())
			try
			{
				discoveryService = DiscoveryService(DiscoveryServiceOptions(
					HOSTS_MAX, DROP_PINGS, PING_MS, sendAddr
				), ::hostsReported)
			}
			catch(e: CreateError)
			{
				Log.e("DiscoveryManager", "Failed to start Discovery Service: $e")
			}
		}
		else if((!active || paused) && discoveryService != null)
		{
			mainHandler.removeCallbacks(clearKeptHosts)
			val service = discoveryService ?: return
			service.dispose()
			discoveryService = null
			if(!active)
				discoveredHostsSubjectRaw.onNext(listOf())
		}
	}
}
