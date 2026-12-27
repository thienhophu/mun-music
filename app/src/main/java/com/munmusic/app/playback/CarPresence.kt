package com.munmusic.app.playback

import android.content.Context
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn

/** Điện thoại có đang đưa hình lên màn hình xe không. Media3 báo khi xe nối vào nhưng không báo khi xe đi. */
fun carConnected(context: Context): Flow<Boolean> = callbackFlow {
    val type = CarConnection(context).type
    val observer = Observer<Int> { trySend(it == CarConnection.CONNECTION_TYPE_PROJECTION) }
    type.observeForever(observer)
    awaitClose { type.removeObserver(observer) }
}.conflate().flowOn(Dispatchers.Main)
