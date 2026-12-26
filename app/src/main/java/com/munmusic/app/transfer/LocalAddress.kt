package com.munmusic.app.transfer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/** Android phát tin này khi bật, tắt điểm phát sóng. Tên không có trong SDK, nhưng không có cách công khai nào khác. */
private const val HOTSPOT_CHANGED = "android.net.conn.TETHER_STATE_CHANGED"

private val WIFI = Regex("wlan\\d+")

/** Tên cổng khi điện thoại phát hotspot, tùy hãng. Vài máy, như Pixel, dùng luôn `wlan1` hoặc `wlan2`. */
private val HOTSPOT = Regex("(ap|swlan|softap)\\d+|ap_br_\\w+")

/**
 * Địa chỉ để mở server, chọn trong các cặp (tên cổng mạng, IPv4), hoặc null khi không có WiFi hay hotspot.
 * Chỉ nhận đúng các tên đã biết, nên không bao giờ rơi vào mạng di động hay VPN.
 */
fun pickAddress(candidates: List<Pair<String, String>>): String? {
    // 169.254.x.x là địa chỉ máy tự đặt khi không xin được địa chỉ thật.
    val usable = candidates.filterNot { it.second.startsWith("169.254.") }.sortedBy { it.first }
    val chosen = usable.find { WIFI.matches(it.first) } ?: usable.find { HOTSPOT.matches(it.first) }
    return chosen?.second
}

/**
 * Các địa chỉ hiện có, ghép từ hai nguồn: WiFi do ConnectivityManager báo, và [interfaces] của máy, nơi duy nhất thấy
 * được hotspot. Gọi được từ nhiều luồng.
 *
 * Khi vừa mất WiFi, cổng mạng có thể còn giữ địa chỉ cũ thêm một lúc; địa chỉ đó phải coi là đã mất.
 */
internal class KnownAddresses(private val interfaces: () -> List<Pair<String, String>>) {
    private val wifi = mutableMapOf<Any, List<Pair<String, String>>>()
    private val gone = mutableSetOf<Pair<String, String>>()

    @Synchronized
    fun wifiChanged(network: Any, addresses: List<Pair<String, String>>) {
        gone += wifi[network].orEmpty()
        gone -= addresses.toSet()
        wifi[network] = addresses
    }

    @Synchronized
    fun wifiLost(network: Any) {
        gone += wifi.remove(network).orEmpty()
    }

    /** Hotspot có thể dùng lại đúng cổng và địa chỉ mà WiFi vừa bỏ. */
    @Synchronized
    fun hotspotChanged() = gone.clear()

    @Synchronized
    fun all(): List<Pair<String, String>> = (wifi.values.flatten() + interfaces().filter { it !in gone }).distinct()
}

/** Phát ngay danh sách địa chỉ lúc này, rồi phát lại mỗi khi mạng đổi. Không hỏi lặp đi lặp lại. */
internal fun localAddresses(context: Context): Flow<List<Pair<String, String>>> = callbackFlow {
    val known = KnownAddresses(::interfaceAddresses)
    fun publish() {
        trySend(known.all())
    }

    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
            val name = link.interfaceName.orEmpty()
            known.wifiChanged(network, link.linkAddresses.mapNotNull { ipv4(name, it.address) })
            publish()
        }

        override fun onLost(network: Network) {
            known.wifiLost(network)
            publish()
        }
    }
    val hotspot = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            known.hotspotChanged()
            publish()
        }
    }

    publish()
    // VPN chạy trên WiFi cũng mang nhãn WiFi, nên phải loại riêng. Không đòi có internet: WiFi nội bộ là đủ.
    val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()
    connectivity.registerNetworkCallback(request, callback)
    // EXPORTED vì phần hotspot của Android không chạy dưới uid hệ thống. Tin giả chỉ làm app đọc lại danh sách.
    ContextCompat.registerReceiver(context, hotspot, IntentFilter(HOTSPOT_CHANGED), ContextCompat.RECEIVER_EXPORTED)
    awaitClose {
        connectivity.unregisterNetworkCallback(callback)
        context.unregisterReceiver(hotspot)
    }
}.conflate().distinctUntilChanged().flowOn(Dispatchers.IO)

private fun interfaceAddresses(): List<Pair<String, String>> = runCatching {
    NetworkInterface.getNetworkInterfaces().asSequence()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { port -> port.inetAddresses.asSequence().mapNotNull { ipv4(port.name, it) } }
        .toList()
}.getOrDefault(emptyList())

private fun ipv4(name: String, address: InetAddress): Pair<String, String>? =
    (address as? Inet4Address)?.hostAddress?.let { name to it }
