// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

package com.gameblabla.chiaki.common.ext

import androidx.lifecycle.LiveData
import io.reactivex.BackpressureStrategy
import io.reactivex.Flowable
import io.reactivex.Observable
import org.reactivestreams.Publisher
import androidx.lifecycle.toLiveData as publisherToLiveData

fun <T: Any> Flowable<T>.toLiveData(): LiveData<T> = (this as Publisher<T>).publisherToLiveData()
fun <T: Any> Observable<T>.toLiveData(): LiveData<T> = this.toFlowable(BackpressureStrategy.LATEST).toLiveData()
