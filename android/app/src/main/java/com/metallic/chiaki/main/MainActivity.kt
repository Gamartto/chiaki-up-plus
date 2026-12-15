// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.main

import com.gameblabla.chiaki.discovery.DiscoveryNetworkWatcher
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.common.*
import com.gameblabla.chiaki.common.ext.putRevealExtra
import com.gameblabla.chiaki.common.ext.viewModelFactory
import com.gameblabla.chiaki.databinding.ActivityMainBinding
import com.gameblabla.chiaki.lib.Codec
import com.gameblabla.chiaki.lib.ConnectInfo
import com.gameblabla.chiaki.lib.DiscoveryHost
import com.gameblabla.chiaki.manualconsole.EditManualConsoleActivity
import com.gameblabla.chiaki.regist.RegistActivity
import com.gameblabla.chiaki.settings.SettingsActivity
import com.gameblabla.chiaki.stream.StreamActivity
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.updateLayoutParams


class MainActivity : AppCompatActivity()
{
	private lateinit var viewModel: MainViewModel

	private lateinit var binding: ActivityMainBinding
	private var discoveryMenuItem: MenuItem? = null

	// Auto connect is a once-per-launch action: it must not fire again when the
	// player comes back from a stream and expects to see the list.
	private var autoConnectAttempted = false
	private var wakeSecondsLeft = 0
	private var wakeRetryRunnable: Runnable? = null
	private var autoConnectRunnable: Runnable? = null
	private var discoveryWaitOver = false
	private var hostsCache: List<DisplayHost> = listOf()
	private lateinit var hostsAdapter: DisplayHostRecyclerViewAdapter

	// Landscape shows the selected console in a pane next to the list.
	private val twoPane get() = binding.hostDetail != null
	private var selectedKey: String? = null

	companion object
	{
		private const val AUTO_CONNECT_TIMEOUT_S = 60
		private const val AUTO_CONNECT_POLL_S = 2
		private const val AUTO_CONNECT_DISCOVERY_MS = 2000L
		private const val STATE_AUTO_CONNECT_ATTEMPTED = "auto_connect_attempted"
		private const val STATE_SELECTED_HOST = "selected_host"
	}

	// Extension for dp conversion
	private val Int.dp: Int
	get() = (this * resources.displayMetrics.density).toInt()


	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)

		// Allow drawing behind status bar
		WindowCompat.setDecorFitsSystemWindows(window, false)
		
		binding = ActivityMainBinding.inflate(layoutInflater)
		setContentView(binding.root)

		title = ""
		setSupportActionBar(binding.toolbar)
		
		ViewCompat.setOnApplyWindowInsetsListener(binding.toolbar) { v, insets ->
			val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
			v.setPadding(
				v.paddingLeft,
				systemBars.top, // only status bar
				v.paddingRight,
				v.paddingBottom
			)
			insets
		}

		ViewCompat.setOnApplyWindowInsetsListener(binding.floatingActionButton) { fab, insets ->
			val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
			fab.updateLayoutParams<CoordinatorLayout.LayoutParams> {
				bottomMargin = 16.dp + systemBars.bottom
				rightMargin = 16.dp + systemBars.right
				leftMargin = 16.dp + systemBars.left
				topMargin = 2.dp + systemBars.top
			}
			insets
		}

		// Predictive back (targetSdk 36) no longer calls onBackPressed().
		onBackPressedDispatcher.addCallback(this, closeFabCallback)
		autoConnectAttempted = savedInstanceState?.getBoolean(STATE_AUTO_CONNECT_ATTEMPTED) ?: false

		binding.floatingActionButton.setOnClickListener {
			expandFloatingActionButton(!binding.floatingActionButton.isExpanded)
		}
		binding.floatingActionButtonDialBackground.setOnClickListener {
			expandFloatingActionButton(false)
		}

		binding.addManualButton.setOnClickListener { addManualConsole() }
		binding.addManualLabelButton.setOnClickListener { addManualConsole() }

		binding.registerButton.setOnClickListener { showRegistration() }
		binding.registerLabelButton.setOnClickListener { showRegistration() }

		if(savedInstanceState == null)
			deleteExportedSettings(this)

		viewModel = ViewModelProvider(this, viewModelFactory { MainViewModel(getDatabase(this), Preferences(this)) })
			.get(MainViewModel::class.java)

		binding.autoConnectCheckBox.isChecked = Preferences(this).autoConnectEnabled
		binding.autoConnectCheckBox.setOnCheckedChangeListener { _, checked ->
			Preferences(this).autoConnectEnabled = checked
		}

		// Named: the positional order used to hand Edit to auto-connect, Delete to Edit and
		// auto-connect to Delete.
		val recyclerViewAdapter = DisplayHostRecyclerViewAdapter(
			clickCallback = this::hostClicked,
			wakeupCallback = this::wakeupHost,
			autoConnectCallback = this::setAutoConnectHost,
			editCallback = this::editHost,
			deleteCallback = this::deleteHost)
		hostsAdapter = recyclerViewAdapter
		selectedKey = savedInstanceState?.getString(STATE_SELECTED_HOST)
		binding.hostsRecyclerView.adapter = recyclerViewAdapter
		binding.hostsRecyclerView.layoutManager = LinearLayoutManager(this)
		viewModel.displayHosts.observe(this, Observer {
			val top = binding.hostsRecyclerView.computeVerticalScrollOffset() == 0
			recyclerViewAdapter.hosts = it
			hostsCache = it
			binding.autoConnectCheckBox.visibility = if(it.any { host -> host.isRegistered }) View.VISIBLE else View.GONE
			if(top)
				binding.hostsRecyclerView.scrollToPosition(0)
			updateEmptyInfo()
			updateDetail()
			maybeAutoConnect(it)
		})

		// Landscape is edge to edge: keep both panes clear of a side navigation bar or a
		// cutout, on top of their own margins.
		binding.contentPane?.let { pane ->
			val base = (16 * resources.displayMetrics.density).toInt()
			ViewCompat.setOnApplyWindowInsetsListener(pane) { v, insets ->
				val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
				v.setPadding(safe.left, 0, safe.right + base, safe.bottom + base)
				insets
			}
		}

		binding.hostDetail?.let { detail ->
			detail.detailConnectButton.setOnClickListener { selectedHost()?.let { hostTriggered(it) } }
			detail.detailOptionsButton.setOnClickListener { v -> selectedHost()?.let { hostsAdapter.showMenu(v, it) } }
		}

		viewModel.discoveryActive.observe(this, Observer { active ->
			discoveryMenuItem?.let { updateDiscoveryMenuItem(it, active) }
			updateEmptyInfo()
		})
	}

	private fun updateEmptyInfo()
	{
		if(viewModel.displayHosts.value?.isEmpty() ?: true)
		{
			binding.emptyInfoLayout.visibility = View.VISIBLE
			val discoveryActive = viewModel.discoveryActive.value ?: false
			binding.emptyInfoImageView.setImageResource(if(discoveryActive) R.drawable.ic_discover_on else R.drawable.ic_discover_off)
			binding.emptyInfoTextView.setText(if(discoveryActive) R.string.display_hosts_empty_discovery_on_info else R.string.display_hosts_empty_discovery_off_info)
		}
		else
			binding.emptyInfoLayout.visibility = View.GONE
	}

	private fun expandFloatingActionButton(expand: Boolean)
	{
		binding.floatingActionButton.isExpanded = expand
		closeFabCallback.isEnabled = expand
		binding.floatingActionButton.isActivated = binding.floatingActionButton.isExpanded
	}

	override fun onStart()
	{
		super.onStart()
		// Read here so a change in Settings applies on the way back to the list.
		if(Preferences(this).discoveryFollowNetwork)
			discoveryNetworkWatcher.start()
		else
			viewModel.discoveryManager.networkChanged(null)
		viewModel.discoveryManager.resume()
	}

	private val discoveryNetworkWatcher by lazy {
		DiscoveryNetworkWatcher(applicationContext) { broadcast ->
			viewModel.discoveryManager.networkChanged(broadcast)
		}
	}

	override fun onStop()
	{
		super.onStop()
		// Rotating while auto-connect wakes the console: the new screen starts it again.
		if(isChangingConfigurations && autoConnectWaking && wakeRetryRunnable != null)
			autoConnectAttempted = false
		stopWakeWait()
		// Leaving the list cancels a pending automatic connection; a rotation does not,
		// the new screen tries again.
		autoConnectRunnable?.let {
			handler.removeCallbacks(it)
			if(!isChangingConfigurations)
				autoConnectAttempted = true
		}
		autoConnectRunnable = null
		discoveryNetworkWatcher.stop()
		viewModel.discoveryManager.pause()
	}

	private val closeFabCallback = object: OnBackPressedCallback(false)
	{
		override fun handleOnBackPressed() = expandFloatingActionButton(false)
	}

	override fun onSaveInstanceState(outState: Bundle)
	{
		super.onSaveInstanceState(outState)
		outState.putBoolean(STATE_AUTO_CONNECT_ATTEMPTED, autoConnectAttempted)
		outState.putString(STATE_SELECTED_HOST, selectedKey)
	}

	override fun onResume()
	{
		super.onResume()
		// Back from Settings: the detail pane shows the video settings.
		if(::hostsAdapter.isInitialized)
			updateDetail()
	}

	// Gamepad shortcuts for the selected console in landscape: Start connects, Y opens
	// its options. A works through focus like any click.
	override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean
	{
		val detail = binding.hostDetail
		val host = selectedHost()
		if(detail != null && host != null)
		{
			when(keyCode)
			{
				KeyEvent.KEYCODE_BUTTON_START ->
				{
					hostTriggered(host)
					return true
				}
				KeyEvent.KEYCODE_BUTTON_Y ->
				{
					hostsAdapter.showMenu(detail.detailOptionsButton, host)
					return true
				}
			}
		}
		return super.onKeyUp(keyCode, event)
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean
	{
		menuInflater.inflate(R.menu.main, menu)
		val discoveryItem = menu.findItem(R.id.action_discover)
		discoveryMenuItem = discoveryItem
		val discoveryActive = viewModel.discoveryActive.value ?: false
		updateDiscoveryMenuItem(discoveryItem, discoveryActive)
		return true
	}

	private fun updateDiscoveryMenuItem(item: MenuItem, active: Boolean)
	{
		item.isChecked = active
		item.setIcon(if(active) R.drawable.ic_discover_on else R.drawable.ic_discover_off)
	}

	override fun onOptionsItemSelected(item: MenuItem): Boolean = when(item.itemId)
	{
		R.id.action_discover ->
		{
			viewModel.discoveryManager.active = !(viewModel.discoveryActive.value ?: false)
			true
		}

		R.id.action_settings ->
		{
			Intent(this, SettingsActivity::class.java).also {
				startActivity(it)
			}
			true
		}

		else -> super.onOptionsItemSelected(item)
	}

	private fun addManualConsole()
	{
		Intent(this, EditManualConsoleActivity::class.java).also {
			it.putRevealExtra(binding.addManualButton, binding.rootLayout)
			startActivity(it, ActivityOptions.makeSceneTransitionAnimation(this).toBundle())
		}
	}

	private fun showRegistration()
	{
		Intent(this, RegistActivity::class.java).also {
			it.putRevealExtra(binding.registerButton, binding.rootLayout)
			startActivity(it, ActivityOptions.makeSceneTransitionAnimation(this).toBundle())
		}
	}

	/**
	 * The console in the detail pane: the one the user picked, or the first one while
	 * nothing is picked or it is briefly missing from discovery. The pick itself is kept,
	 * so it comes back when the console does.
	 */
	private fun selectedHost(): DisplayHost? =
		hostsCache.firstOrNull { DisplayHostRecyclerViewAdapter.selectionKey(it) == selectedKey }
			?: hostsCache.firstOrNull()

	/**
	 * In landscape the first tap selects the console and a tap on the selected one (or
	 * Connect) connects; in portrait a tap connects, as before.
	 */
	private fun hostClicked(host: DisplayHost)
	{
		if(!twoPane)
		{
			hostTriggered(host)
			return
		}
		val key = DisplayHostRecyclerViewAdapter.selectionKey(host)
		// A tap on the console shown in the pane (picked, or the first one) connects; a tap
		// on another one picks it.
		if(key == selectedHost()?.let { DisplayHostRecyclerViewAdapter.selectionKey(it) })
			hostTriggered(host)
		else
		{
			selectedKey = key
			updateDetail()
		}
	}

	/** Fills the detail pane with the selected console, or the first one. */
	private fun updateDetail()
	{
		val detail = binding.hostDetail ?: return
		val host = selectedHost()
		hostsAdapter.selectedKey = host?.let { DisplayHostRecyclerViewAdapter.selectionKey(it) }
		detail.root.visibility = if(host == null) View.GONE else View.VISIBLE
		if(host == null)
			return
		detail.detailNameTextView.text = host.name ?: host.host
		val state = getString(when
		{
			host.isRegistered -> R.string.host_detail_registered
			host is ManualDisplayHost -> R.string.host_detail_manual
			else -> R.string.host_detail_unregistered
		})
		detail.detailInfoTextView.text = "${host.host} · $state"
		val app = DisplayHostRecyclerViewAdapter.appInfo(this, host)
		detail.detailAppTextView.text = app
		detail.detailAppTextView.visibility = if(app.isEmpty()) View.GONE else View.VISIBLE
		detail.detailConsoleImageView.setImageResource(DisplayHostRecyclerViewAdapter.consoleIcon(host))

		// What connecting will use: the same preferences the stream reads.
		val preferences = Preferences(this)
		detail.detailVideoTextView.text = getString(R.string.host_detail_video_value,
			getString(preferences.resolution.title), getString(preferences.fps.title))
		// The codec connecting will really ask for: HDR only where Auto finds support.
		val requested = preferences.videoProfile(host.isPS5).codec
		// A PS4 always streams H264, whatever the setting.
		val base = if(!host.isPS5 || requested == Codec.CODEC_H264) "H264" else "H265"
		detail.detailCodecTextView.text = if(requested == Codec.CODEC_H265_HDR)
			getString(R.string.host_detail_hdr_suffix, base) else base
		detail.detailLossTextView.setText(when(preferences.videoLossMode)
		{
			"show" -> R.string.video_loss_mode_short_show
			"freeze" -> R.string.video_loss_mode_short_freeze
			else -> R.string.video_loss_mode_short_repair
		})
		detail.detailOptionsButton.visibility = if(hostsAdapter.hasMenu(host)) View.VISIBLE else View.GONE
	}

	private fun hostTriggered(host: DisplayHost)
	{
		val registeredHost = host.registeredHost
		if(registeredHost != null)
		{

			if(host is DiscoveredDisplayHost && host.discoveredHost.state == DiscoveryHost.State.STANDBY)
			{
				MaterialAlertDialogBuilder(this)
					.setMessage(R.string.alert_message_standby_wakeup)
					.setPositiveButton(R.string.action_wakeup) { _, _ ->
						wakeupHost(host)
					}
					.setNeutralButton(R.string.action_connect_immediately) { _, _ ->
						connectTo(host)
					}
					.setNegativeButton(R.string.action_connect_cancel_connect) { _, _ -> }
					.create()
					.show()
			}
			else
				connectTo(host)
		}
		else
		{
			Intent(this, RegistActivity::class.java).let {
				it.putExtra(RegistActivity.EXTRA_HOST, host.host)
				it.putExtra(RegistActivity.EXTRA_BROADCAST, false)
				if(host is ManualDisplayHost)
					it.putExtra(RegistActivity.EXTRA_ASSIGN_MANUAL_HOST_ID, host.manualHost.id)
				startActivity(it)
			}
		}
	}

	private fun setAutoConnectHost(host: DisplayHost)
	{
		val registeredHost = host.registeredHost ?: return
		Preferences(this).autoConnectHostId = registeredHost.id
		MaterialAlertDialogBuilder(this)
			.setMessage(getString(R.string.autoconnect_host_set, host.name ?: host.host))
			.setPositiveButton(android.R.string.ok) { _, _ -> }
			.create()
			.show()
	}

	private fun maybeAutoConnect(hosts: List<DisplayHost>)
	{
		if(autoConnectAttempted)
			return
		// The saved consoles load before discovery answers. Connecting to a manual
		// entry at once would skip waking a console that is in rest mode, so give
		// discovery a moment first.
		if(viewModel.discoveryActive.value == true && hosts.none { it is DiscoveredDisplayHost && it.isRegistered })
		{
			if(autoConnectRunnable == null)
			{
				autoConnectRunnable = Runnable {
					discoveryWaitOver = true
					maybeAutoConnect(hostsCache)
				}.also { handler.postDelayed(it, AUTO_CONNECT_DISCOVERY_MS) }
			}
			if(!discoveryWaitOver)
				return
		}
		val preferences = Preferences(this)
		if(!preferences.autoConnectEnabled)
			return
		// A console added by hand and also discovered is one console, not two.
		val registered = hosts.filter { it.isRegistered }
			.sortedBy { if(it is DiscoveredDisplayHost) 0 else 1 }
			.distinctBy { it.registeredHost?.id }
		if(registered.isEmpty())
			return
		val target = if(registered.size == 1)
			registered[0]
		else
			registered.find { it.registeredHost?.id == preferences.autoConnectHostId } ?: return
		autoConnectAttempted = true
		connectWithWake(target)
		// True only while the console is being woken for this automatic connection.
		autoConnectWaking = wakeRetryRunnable != null
	}

	private fun connectTo(host: DisplayHost)
	{
		// A manual choice wins over a pending automatic one.
		autoConnectAttempted = true
		stopWakeWait()
		val registeredHost = host.registeredHost ?: return
		val connectInfo = ConnectInfo(host.isPS5, host.host, registeredHost.rpRegistKey, registeredHost.rpKey, Preferences(this).videoProfile(host.isPS5))
		Intent(this, StreamActivity::class.java).let {
			it.putExtra(StreamActivity.EXTRA_CONNECT_INFO, connectInfo)
			it.putExtra(StreamActivity.EXTRA_HOST_NAME, host.name ?: host.host)
			startActivity(it)
		}
	}

	// In rest mode the console only answers once it has woken up, so the wake packet
	// is sent and the discovery list is polled until it reports the console ready.
	private fun connectWithWake(host: DisplayHost)
	{
		val standby = host is DiscoveredDisplayHost && host.discoveredHost.state == DiscoveryHost.State.STANDBY
		if(!standby)
		{
			connectTo(host)
			return
		}

		wakeSecondsLeft = AUTO_CONNECT_TIMEOUT_S
		binding.autoConnectStatus.visibility = View.VISIBLE
		binding.autoConnectStatus.text = getString(R.string.autoconnect_waking, wakeSecondsLeft)
		wakeupHost(host)

		val tick = object: Runnable
		{
			override fun run()
			{
				// Only discovery knows the state: a manual entry always looks awake.
				val current = hostsCache.filterIsInstance<DiscoveredDisplayHost>()
					.find { it.host == host.host }
				val awake = current != null && current.discoveredHost.state != DiscoveryHost.State.STANDBY
				if(awake)
				{
					stopWakeWait()
					connectTo(current!!)
					return
				}
				if(wakeSecondsLeft <= 0)
				{
					stopWakeWait()
					Toast.makeText(this@MainActivity, R.string.autoconnect_failed, Toast.LENGTH_LONG).show()
					return
				}
				wakeSecondsLeft -= AUTO_CONNECT_POLL_S
				binding.autoConnectStatus.text = getString(R.string.autoconnect_waking, wakeSecondsLeft)
				handler.postDelayed(this, AUTO_CONNECT_POLL_S * 1000L)
			}
		}
		wakeRetryRunnable = tick
		handler.postDelayed(tick, AUTO_CONNECT_POLL_S * 1000L)
	}

	// The wake countdown under way belongs to an automatic connection.
	private var autoConnectWaking = false

	private fun stopWakeWait()
	{
		autoConnectWaking = false
		wakeRetryRunnable?.let { handler.removeCallbacks(it) }
		wakeRetryRunnable = null
		binding.autoConnectStatus.visibility = View.GONE
	}

	override fun onDestroy()
	{
		stopWakeWait()
		super.onDestroy()
	}

	private val handler = android.os.Handler(android.os.Looper.getMainLooper())

	private fun wakeupHost(host: DisplayHost)
	{
		val registeredHost = host.registeredHost ?: return
		viewModel.discoveryManager.sendWakeup(host.host, registeredHost.rpRegistKey, registeredHost.target.isPS5)
	}

	private fun editHost(host: DisplayHost)
	{
		if(host !is ManualDisplayHost)
			return
		Intent(this, EditManualConsoleActivity::class.java).also {
			it.putExtra(EditManualConsoleActivity.EXTRA_MANUAL_HOST_ID, host.manualHost.id)
			startActivity(it)
		}
	}

	private fun deleteHost(host: DisplayHost)
	{
		if(host !is ManualDisplayHost)
			return
		MaterialAlertDialogBuilder(this)
			.setMessage(getString(R.string.alert_message_delete_manual_host, host.manualHost.host))
			.setPositiveButton(R.string.action_delete) { _, _ ->
				viewModel.deleteManualHost(host.manualHost)
			}
			.setNegativeButton(R.string.action_keep) { _, _ -> }
			.create()
			.show()
	}
}
