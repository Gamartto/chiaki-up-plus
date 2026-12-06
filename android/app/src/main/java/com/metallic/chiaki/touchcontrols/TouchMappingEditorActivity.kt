// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.touchcontrols

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.gameblabla.chiaki.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.abs

/**
 * Full-screen editor for touch profiles, in landscape like the stream so the zones land
 * where they will be used. Every change is saved at once.
 */
class TouchMappingEditorActivity : AppCompatActivity()
{
	private lateinit var store: TouchProfileStore
	private lateinit var profiles: MutableList<TouchProfile>
	private var current = 0
	private lateinit var editor: ZoneEditorView
	private lateinit var profileButton: MaterialButton
	private lateinit var twoFingerButton: MaterialButton
	private lateinit var useButton: MaterialButton

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		store = TouchProfileStore(this)
		profiles = store.ensureOne(getString(R.string.touch_mapping_default_name)).toMutableList()
		current = profiles.indexOfFirst { it.id == store.activeId }.coerceAtLeast(0)

		val density = resources.displayMetrics.density
		fun button(text: String, onClick: () -> Unit) = MaterialButton(this, null,
			com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
			this.text = text
			setTextColor(Color.WHITE)
			isAllCaps = false
			setOnClickListener { onClick() }
			layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also {
				it.marginEnd = (8 * density).toInt()
			}
		}

		profileButton = button("") { showProfileMenu() }
		useButton = button(getString(R.string.touch_mapping_use)) {
			store.activeId = profiles[current].id
			store.enabled = true
			refreshBar()
		}
		val addButton = button(getString(R.string.touch_mapping_add_zone)) { editor.addZone() }
		twoFingerButton = button("") { pickTwoFinger() }
		val doneButton = button(getString(R.string.touch_mapping_done)) { finish() }

		val bar = LinearLayout(this).apply {
			orientation = LinearLayout.HORIZONTAL
			gravity = Gravity.CENTER_VERTICAL
			setBackgroundColor(0xCC000000.toInt())
			val pad = (8 * density).toInt()
			setPadding(pad, pad, pad, pad)
			addView(profileButton)
			addView(useButton)
			addView(addButton)
			addView(twoFingerButton)
			addView(doneButton)
		}
		val hint = TextView(this).apply {
			text = getString(R.string.touch_mapping_hint)
			setTextColor(0xB3FFFFFF.toInt())
			val pad = (8 * density).toInt()
			setPadding(pad, pad, pad, pad)
		}

		editor = ZoneEditorView(this).apply {
			onChanged = { zones -> updateCurrent(profiles[current].copy(zones = zones)) }
			onZoneTapped = { index -> showZoneDialog(index) }
		}

		val root = FrameLayout(this).apply {
			setBackgroundColor(0xFF101418.toInt())
			addView(editor, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
			addView(LinearLayout(context).apply {
				orientation = LinearLayout.VERTICAL
				addView(bar)
				addView(hint)
			}, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
				Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
		}
		setContentView(root)

		// Full screen like the stream, so the fractions mean the same area.
		WindowCompat.setDecorFitsSystemWindows(window, false)
		WindowCompat.getInsetsController(window, root).apply {
			hide(WindowInsetsCompat.Type.systemBars())
			systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
		}

		showProfile()
	}

	private fun showProfile()
	{
		editor.zones = profiles[current].zones
		refreshBar()
	}

	private fun refreshBar()
	{
		val p = profiles[current]
		profileButton.text = p.name
		val inUse = store.enabled && store.activeProfile?.id == p.id
		useButton.text = getString(if(inUse) R.string.touch_mapping_in_use else R.string.touch_mapping_use)
		useButton.isEnabled = !inUse
		twoFingerButton.text = getString(R.string.touch_mapping_two_finger, p.twoFingerTap?.label ?: getString(R.string.touch_mapping_none))
	}

	private fun updateCurrent(profile: TouchProfile)
	{
		profiles[current] = profile
		store.profiles = profiles
		refreshBar()
	}

	private fun showProfileMenu()
	{
		val names = profiles.map { it.name }
		val actions = names + listOf(getString(R.string.touch_mapping_new_profile), getString(R.string.touch_mapping_rename),
			getString(R.string.touch_mapping_delete_profile))
		MaterialAlertDialogBuilder(this)
			.setItems(actions.toTypedArray()) { _, which ->
				when(which - names.size)
				{
					0 -> askName("") { name ->
						profiles.add(store.newProfile(name))
						current = profiles.size - 1
						store.profiles = profiles
						showProfile()
					}
					1 -> askName(profiles[current].name) { name -> updateCurrent(profiles[current].copy(name = name)) }
					2 -> deleteCurrent()
					else ->
					{
						current = which
						showProfile()
					}
				}
			}
			.show()
	}

	private fun deleteCurrent()
	{
		val removed = profiles.removeAt(current)
		if(profiles.isEmpty())
			profiles.add(store.newProfile(getString(R.string.touch_mapping_default_name)))
		current = current.coerceAtMost(profiles.size - 1)
		store.profiles = profiles
		if(store.activeId == removed.id)
			store.activeId = profiles[current].id
		showProfile()
	}

	private fun askName(initial: String, done: (String) -> Unit)
	{
		val input = EditText(this).apply {
			setText(initial)
			inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
			setSingleLine()
		}
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.touch_mapping_profile_name)
			.setView(input)
			.setPositiveButton(android.R.string.ok) { _, _ ->
				val name = input.text.toString().trim()
				done(if(name.isEmpty()) getString(R.string.touch_mapping_default_name) else name)
			}
			.setNegativeButton(android.R.string.cancel, null)
			.show()
	}

	private fun pickTwoFinger()
	{
		val labels = listOf(getString(R.string.touch_mapping_none)) + MappedButton.values().map { it.label }
		val selected = profiles[current].twoFingerTap?.let { it.ordinal + 1 } ?: 0
		MaterialAlertDialogBuilder(this)
			.setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, which ->
				updateCurrent(profiles[current].copy(twoFingerTap = if(which == 0) null else MappedButton.values()[which - 1]))
				dialog.dismiss()
			}
			.show()
	}

	private fun showZoneDialog(index: Int)
	{
		val zone = editor.zones.getOrNull(index) ?: return
		val buttons = MappedButton.values()
		val triggerLabels = arrayOf(getString(R.string.touch_mapping_trigger_hold), getString(R.string.touch_mapping_trigger_double))
		MaterialAlertDialogBuilder(this)
			.setTitle(R.string.touch_mapping_zone_title)
			.setSingleChoiceItems(buttons.map { it.label }.toTypedArray(), zone.button.ordinal) { dialog, which ->
				editor.replaceZone(index, zone.copy(button = buttons[which]))
				dialog.dismiss()
			}
			.setNeutralButton(triggerLabels[if(zone.trigger == ZoneTrigger.HOLD) 1 else 0]) { _, _ ->
				editor.replaceZone(index, zone.copy(trigger = if(zone.trigger == ZoneTrigger.HOLD) ZoneTrigger.DOUBLE_TAP else ZoneTrigger.HOLD))
			}
			.setNegativeButton(R.string.touch_mapping_delete_zone) { _, _ -> editor.removeZone(index) }
			.show()
	}
}

/** Draws the zones of one profile and lets them be moved, resized and tapped. */
class ZoneEditorView(context: Context) : View(context)
{
	var zones: List<TouchZone> = listOf()
		set(value)
		{
			field = value
			invalidate()
		}
	var onChanged: ((List<TouchZone>) -> Unit)? = null
	var onZoneTapped: ((Int) -> Unit)? = null

	private val density = resources.displayMetrics.density
	private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4422D3EE }
	private val fillDouble = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x447C5CFF }
	private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * density; color = Color.WHITE }
	private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 18 * density; textAlign = Paint.Align.CENTER }
	private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); textSize = 12 * density; textAlign = Paint.Align.CENTER }
	private val handleRadius = 14 * density
	private val slop = 8 * density

	private var dragIndex = -1
	private var resizing = false
	private var startX = 0f
	private var startY = 0f
	private var startZone: TouchZone? = null
	private var moved = false

	fun addZone()
	{
		val z = TouchZone(0.4f, 0.4f, 0.6f, 0.6f, MappedButton.CROSS)
		zones = zones + z
		onChanged?.invoke(zones)
	}

	fun replaceZone(index: Int, zone: TouchZone)
	{
		zones = zones.toMutableList().also { it[index] = zone.normalized() }
		onChanged?.invoke(zones)
	}

	fun removeZone(index: Int)
	{
		zones = zones.toMutableList().also { it.removeAt(index) }
		onChanged?.invoke(zones)
	}

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		val w = width.toFloat()
		val h = height.toFloat()
		for(z in zones)
		{
			val l = z.left * w; val t = z.top * h; val r = z.right * w; val b = z.bottom * h
			canvas.drawRect(l, t, r, b, if(z.trigger == ZoneTrigger.HOLD) fill else fillDouble)
			canvas.drawRect(l, t, r, b, stroke)
			canvas.drawText(z.button.label, (l + r) / 2, (t + b) / 2, text)
			if(z.trigger == ZoneTrigger.DOUBLE_TAP)
				canvas.drawText("×2", (l + r) / 2, (t + b) / 2 + 20 * density, small)
			canvas.drawCircle(r, b, handleRadius / 2, stroke)
		}
	}

	@SuppressLint("ClickableViewAccessibility")
	override fun onTouchEvent(event: MotionEvent): Boolean
	{
		val w = width.toFloat()
		val h = height.toFloat()
		if(w <= 0f || h <= 0f)
			return false
		when(event.actionMasked)
		{
			MotionEvent.ACTION_DOWN ->
			{
				startX = event.x
				startY = event.y
				moved = false
				resizing = false
				// Corner handles first, from the top-most zone down.
				dragIndex = zones.indices.reversed().firstOrNull { i ->
					val z = zones[i]
					abs(event.x - z.right * w) <= handleRadius && abs(event.y - z.bottom * h) <= handleRadius
				}?.also { resizing = true }
					?: zones.indices.reversed().firstOrNull { zones[it].contains(event.x / w, event.y / h) }
					?: -1
				startZone = zones.getOrNull(dragIndex)
				return dragIndex >= 0
			}
			MotionEvent.ACTION_MOVE ->
			{
				val z = startZone ?: return false
				val dx = event.x - startX
				val dy = event.y - startY
				if(!moved && abs(dx) < slop && abs(dy) < slop)
					return true
				moved = true
				val fx = dx / w
				val fy = dy / h
				val updated = if(resizing)
					z.copy(right = z.right + fx, bottom = z.bottom + fy).normalized()
				else
				{
					val zw = z.right - z.left
					val zh = z.bottom - z.top
					val l = (z.left + fx).coerceIn(0f, 1f - zw)
					val t = (z.top + fy).coerceIn(0f, 1f - zh)
					z.copy(left = l, top = t, right = l + zw, bottom = t + zh)
				}
				zones = zones.toMutableList().also { it[dragIndex] = updated }
				return true
			}
			MotionEvent.ACTION_UP ->
			{
				if(dragIndex >= 0)
				{
					if(moved)
						onChanged?.invoke(zones)
					else
						onZoneTapped?.invoke(dragIndex)
				}
				dragIndex = -1
				startZone = null
				return true
			}
			MotionEvent.ACTION_CANCEL ->
			{
				if(dragIndex >= 0 && moved)
					onChanged?.invoke(zones)
				dragIndex = -1
				startZone = null
				return true
			}
		}
		return super.onTouchEvent(event)
	}
}
