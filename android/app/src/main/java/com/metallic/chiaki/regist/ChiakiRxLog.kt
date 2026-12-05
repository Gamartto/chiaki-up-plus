// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.regist

import com.gameblabla.chiaki.lib.ChiakiLog
import io.reactivex.Observable
import io.reactivex.subjects.BehaviorSubject
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class ChiakiRxLog(levelMask: Int)
{
	private val accSubject: BehaviorSubject<String> = BehaviorSubject.create<String>().also {
		it.onNext("")
	}
	private val accMutex = ReentrantLock()

	private companion object
	{
		const val MAX_CHARS = 64 * 1024
	}
	val logText: Observable<String> get() = accSubject

	val log = ChiakiLog(levelMask, callback = { level, text ->
		accMutex.withLock {
			val cur = accSubject.value ?: ""
			val next = cur + (if(cur.isEmpty()) "" else "\n") + ChiakiLog.formatLog(level, text)
			accSubject.onNext(next.takeLast(MAX_CHARS))
		}
	})
}
