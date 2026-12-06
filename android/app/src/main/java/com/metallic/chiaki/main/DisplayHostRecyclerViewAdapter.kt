// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.main

import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AnimationUtils
import android.widget.PopupMenu
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.gameblabla.chiaki.R
import com.gameblabla.chiaki.common.DiscoveredDisplayHost
import com.gameblabla.chiaki.common.DisplayHost
import com.gameblabla.chiaki.common.ManualDisplayHost
import com.gameblabla.chiaki.common.ext.inflate
import com.gameblabla.chiaki.databinding.ItemDisplayHostBinding
import com.gameblabla.chiaki.lib.DiscoveryHost

class DisplayHostDiffCallback(val old: List<DisplayHost>, val new: List<DisplayHost>): DiffUtil.Callback()
{
	override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) = (old[oldItemPosition] == new[newItemPosition])
	override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) = (old[oldItemPosition] == new[newItemPosition])
	override fun getOldListSize() = old.size
	override fun getNewListSize() = new.size
}

class DisplayHostRecyclerViewAdapter(
	val clickCallback: (DisplayHost) -> Unit,
	val wakeupCallback: (DisplayHost) -> Unit,
	val autoConnectCallback: (DisplayHost) -> Unit,
	val editCallback: (DisplayHost) -> Unit,
	val deleteCallback: (DisplayHost) -> Unit
): RecyclerView.Adapter<DisplayHostRecyclerViewAdapter.ViewHolder>()
{
	var hosts: List<DisplayHost> = listOf()
		set(value)
		{
			val diff = DiffUtil.calculateDiff(DisplayHostDiffCallback(field, value))
			field = value
			diff.dispatchUpdatesTo(this)
		}

	/**
	 * The console shown in the detail pane (landscape), drawn with the accent outline.
	 * Matched by [selectionKey], since a discovered console changes as its state does.
	 */
	var selectedKey: String? = null
		set(value)
		{
			if(field == value)
				return
			field = value
			notifyItemRangeChanged(0, itemCount)
		}

	class ViewHolder(val binding: ItemDisplayHostBinding): RecyclerView.ViewHolder(binding.root)

	override fun onCreateViewHolder(parent: ViewGroup, viewType: Int)
		= ViewHolder(ItemDisplayHostBinding.inflate(LayoutInflater.from(parent.context), parent, false))

	override fun getItemCount() = hosts.count()

	override fun onBindViewHolder(holder: ViewHolder, position: Int)
	{
		val context = holder.itemView.context
		val host = hosts[position]
		holder.binding.also {
			it.nameTextView.text = host.name
			it.hostTextView.text = context.getString(R.string.display_host_host, host.host)
			val id = host.id
			it.idTextView.text =
				if(id != null)
					context.getString(
						if(host.isRegistered)
							R.string.display_host_id_registered
						else
							R.string.display_host_id_unregistered,
						id)
				else
					""
			it.bottomInfoTextView.text = appInfo(context, host)
			it.bottomInfoTextView.isVisible = it.bottomInfoTextView.text.isNotEmpty()
			it.idTextView.isVisible = it.idTextView.text.isNotEmpty()
			it.discoveredIndicatorLayout.visibility = if(host is DiscoveredDisplayHost) View.VISIBLE else View.GONE
			it.stateIndicatorImageView.setImageResource(consoleIcon(host))
			it.root.isActivated = selectedKey != null && selectionKey(host) == selectedKey
			it.root.setOnClickListener { clickCallback(host) }

			val canWakeup = host.registeredHost != null
			val canEditDelete = host is ManualDisplayHost
			if(canWakeup || canEditDelete)
			{
				it.menuButton.isVisible = true
				it.menuButton.setOnClickListener { _ -> showMenu(it.menuButton, host) }
			}
			else
			{
				it.menuButton.isGone = true
				it.menuButton.setOnClickListener(null)
			}
		}
	}

	/** True if the console has anything in its menu. */
	fun hasMenu(host: DisplayHost) = host.registeredHost != null || host is ManualDisplayHost

	/** The console's menu (wake up, auto-connect, edit, delete), from the card or the detail pane. */
	fun showMenu(anchor: View, host: DisplayHost)
	{
		val canWakeup = host.registeredHost != null
		val canEditDelete = host is ManualDisplayHost
		if(!canWakeup && !canEditDelete)
			return
		val menu = PopupMenu(anchor.context, anchor)
		menu.menuInflater.inflate(R.menu.display_host, menu.menu)
		menu.menu.findItem(R.id.action_wakeup).isVisible = canWakeup
		menu.menu.findItem(R.id.action_autoconnect).isVisible = canWakeup
		menu.menu.findItem(R.id.action_edit).isVisible = canEditDelete
		menu.menu.findItem(R.id.action_delete).isVisible = canEditDelete
		menu.setOnMenuItemClickListener { menuItem ->
			when(menuItem.itemId)
			{
				R.id.action_wakeup -> wakeupCallback(host)
				R.id.action_autoconnect -> autoConnectCallback(host)
				R.id.action_edit -> editCallback(host)
				R.id.action_delete -> deleteCallback(host)
				else -> return@setOnMenuItemClickListener false
			}
			true
		}
		menu.show()
	}

	companion object
	{
		/**
		 * Stable identity of a list entry across discovery updates. By entry, not by
		 * console: two manual entries (e.g. LAN and WAN) for one console stay apart.
		 */
		fun selectionKey(host: DisplayHost): String = when(host)
		{
			is ManualDisplayHost -> "manual:" + host.manualHost.id
			is DiscoveredDisplayHost -> "disc:" + (host.discoveredHost.hostId ?: host.discoveredHost.hostAddr ?: "")
		}

		fun consoleIcon(host: DisplayHost): Int = when
		{
			host is DiscoveredDisplayHost -> when(host.discoveredHost.state)
			{
				DiscoveryHost.State.STANDBY -> if(host.isPS5) R.drawable.ic_console_ps5_standby else R.drawable.ic_console_standby
				DiscoveryHost.State.READY -> if(host.isPS5) R.drawable.ic_console_ps5_ready else R.drawable.ic_console_ready
				else -> if(host.isPS5) R.drawable.ic_console_ps5 else R.drawable.ic_console
			}
			host.isPS5 -> R.drawable.ic_console_ps5
			else -> R.drawable.ic_console
		}

		fun appInfo(context: android.content.Context, host: DisplayHost): String =
			(host as? DiscoveredDisplayHost)?.discoveredHost?.let { discoveredHost ->
				if(discoveredHost.runningAppName != null || discoveredHost.runningAppTitleid != null)
					context.getString(R.string.display_host_app_title_id, discoveredHost.runningAppName ?: "", discoveredHost.runningAppTitleid ?: "")
				else
					""
			} ?: ""
	}
}
