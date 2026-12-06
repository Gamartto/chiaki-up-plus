// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.touchcontrols

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.FrameLayout
import com.gameblabla.chiaki.lib.ControllerState
import io.reactivex.Observable
import io.reactivex.subjects.BehaviorSubject

/**
 * The container of the touch controls, which also maps touches to buttons when a
 * [TouchProfile] is set ("Touch mapping"). It sees every touch before its children:
 * touches on a zone or the two-finger gesture are kept here, everything else goes on to
 * the touchpad as before. With no profile it is a plain FrameLayout.
 */
class TouchMappingLayout @JvmOverloads constructor(
	context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr)
{
	private val handler = Handler(Looper.getMainLooper())
	private val stateSubject = BehaviorSubject.createDefault(ControllerState())
	val controllerState: Observable<ControllerState> get() = stateSubject

	private var engine: TouchMapEngine? = null

	// Pointers kept from the children: once taken, a pointer never reaches them again.
	private val kept = mutableSetOf<Int>()

	/** The profile in use; null turns mapping off. Applies immediately. */
	var profile: TouchProfile? = null
		set(value)
		{
			if(field == value)
				return
			field = value
			resetGesture()
			rebuild()
			invalidate()
		}

	private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
	private val slopPx = 24f * resources.displayMetrics.density

	init
	{
		setWillNotDraw(false)
	}

	private fun rebuild()
	{
		val p = profile
		engine = if(p == null || width <= 0 || height <= 0) null
			else TouchMapEngine(p, width.toFloat(), height.toFloat(), slopPx)
		publish()
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int)
	{
		super.onSizeChanged(w, h, oldw, oldh)
		resetGesture()
		rebuild()
	}

	private fun resetGesture()
	{
		engine?.cancelAll(SystemClock.uptimeMillis())
		kept.clear()
		handler.removeCallbacks(tickRunnable)
	}

	private val tickRunnable = Runnable {
		engine?.tick(SystemClock.uptimeMillis())
		publish()
		schedule()
	}

	private fun schedule()
	{
		handler.removeCallbacks(tickRunnable)
		val deadline = engine?.nextDeadline() ?: return
		handler.postAtTime(tickRunnable, deadline)
	}

	private var lastPublished = ControllerState()

	private fun publish()
	{
		val e = engine
		val state = ControllerState(
			buttons = e?.buttons ?: 0U,
			l2State = if(e?.l2 == true) 255U else 0U,
			r2State = if(e?.r2 == true) 255U else 0U)
		if(state.buttons != lastPublished.buttons || state.l2State != lastPublished.l2State || state.r2State != lastPublished.r2State)
		{
			lastPublished = state
			stateSubject.onNext(state)
			invalidate()
		}
	}

	/** Lets go of everything, e.g. when the stream pauses. */
	fun reset()
	{
		resetGesture()
		publish()
	}

	override fun onDetachedFromWindow()
	{
		resetGesture()
		publish()
		super.onDetachedFromWindow()
	}

	override fun dispatchTouchEvent(ev: MotionEvent): Boolean
	{
		val e = engine ?: return super.dispatchTouchEvent(ev)
		// Event times share the uptime clock the deadlines are scheduled on.
		val now = ev.eventTime
		val action = ev.actionMasked
		val index = ev.actionIndex
		val id = ev.getPointerId(index)

		var steal = setOf<Int>()
		when(action)
		{
			MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
			{
				if(action == MotionEvent.ACTION_DOWN)
				{
					// A new gesture: fingers left over from the last one are gone.
					e.dropPointers(now)
					kept.clear()
				}
				when(val r = e.down(id, ev.getX(index), ev.getY(index), now))
				{
					is TouchMapEngine.Down.Pass -> { }
					is TouchMapEngine.Down.Consume -> kept.add(id)
					is TouchMapEngine.Down.ConsumeAndSteal ->
					{
						kept.add(id)
						steal = r.stolen
					}
				}
			}
			MotionEvent.ACTION_MOVE ->
				for(i in 0 until ev.pointerCount)
					e.move(ev.getPointerId(i), ev.getX(i), ev.getY(i), now)
			MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> e.up(id, now)
			MotionEvent.ACTION_CANCEL -> e.cancelAll(now)
		}

		if(steal.isNotEmpty())
		{
			// The children already saw these pointers: cancel their gesture, then never
			// give them these pointers again.
			val cancel = MotionEvent.obtain(ev)
			cancel.action = MotionEvent.ACTION_CANCEL
			super.dispatchTouchEvent(cancel)
			cancel.recycle()
			kept.addAll(steal)
		}

		val forChildren = filtered(ev, kept)
		if(forChildren != null)
		{
			super.dispatchTouchEvent(forChildren)
			if(forChildren !== ev)
				forChildren.recycle()
		}

		if(action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
			kept.clear()
		else if(action == MotionEvent.ACTION_POINTER_UP)
			kept.remove(id)

		publish()
		schedule()
		// Kept touches are handled; the rest decide nothing here either way.
		return true
	}

	/**
	 * [ev] without the pointers in [drop], with the action rewritten for what is left;
	 * null if nothing in it concerns the children.
	 */
	private fun filtered(ev: MotionEvent, drop: Set<Int>): MotionEvent?
	{
		if(drop.isEmpty())
			return ev
		val action = ev.actionMasked
		val actionId = ev.getPointerId(ev.actionIndex)
		val keep = (0 until ev.pointerCount).filter { ev.getPointerId(it) !in drop }
		if(keep.isEmpty())
			return null
		if(keep.size == ev.pointerCount)
			return ev // nothing to take out: keep the event as it is, history included
		if(action == MotionEvent.ACTION_CANCEL)
			return ev
		val newAction = when(action)
		{
			MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
			{
				if(actionId in drop)
					return null // only kept pointers changed
				val newIndex = keep.indexOfFirst { ev.getPointerId(it) == actionId }
				if(keep.size == 1) MotionEvent.ACTION_DOWN
				else MotionEvent.ACTION_POINTER_DOWN or (newIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
			}
			MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP ->
			{
				if(actionId in drop)
					return null
				val newIndex = keep.indexOfFirst { ev.getPointerId(it) == actionId }
				if(keep.size == 1) MotionEvent.ACTION_UP
				else MotionEvent.ACTION_POINTER_UP or (newIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
			}
			else -> action
		}
		val props = Array(keep.size) { MotionEvent.PointerProperties().also { p -> ev.getPointerProperties(keep[it], p) } }
		val coords = Array(keep.size) { MotionEvent.PointerCoords().also { c -> ev.getPointerCoords(keep[it], c) } }
		return MotionEvent.obtain(ev.downTime, ev.eventTime, newAction, keep.size, props, coords,
			ev.metaState, ev.buttonState, ev.xPrecision, ev.yPrecision, ev.deviceId, ev.edgeFlags, ev.source, ev.flags)
	}

	override fun onDraw(canvas: Canvas)
	{
		super.onDraw(canvas)
		// A faint flash on the zones that are pressing something, so a tap is felt.
		val p = profile ?: return
		val e = engine ?: return
		for(z in p.zones)
		{
			val active = (z.button.mask != 0U && (e.buttons and z.button.mask) != 0U) || (z.button.l2 && e.l2) || (z.button.r2 && e.r2)
			if(active)
				canvas.drawRect(z.left * width, z.top * height, z.right * width, z.bottom * height, zonePaint)
		}
	}
}
