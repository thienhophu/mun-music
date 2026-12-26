package com.munmusic.app.transfer

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

private const val MAX_WRONG_PINS = 5
private const val LOCK_MS = 60_000L

sealed interface LoginResult {
    data class Ok(val token: String) : LoginResult {
        /** Không để token lọt vào log. */
        override fun toString() = "Ok"
    }

    data object WrongPin : LoginResult
    data class Locked(val seconds: Int) : LoginResult
}

/**
 * PIN và token của một lần bật server: mỗi lần bật tạo một [PinAuth] mới. Gọi được từ nhiều luồng.
 *
 * Khóa tính chung cho mọi máy, vì trong mạng nội bộ đổi địa chỉ rất dễ.
 *
 * @param now đồng hồ mili giây chỉ chạy tới (trên Android: `SystemClock.elapsedRealtime`), để đổi giờ máy không mở khóa.
 */
class PinAuth(private val now: () -> Long, random: SecureRandom) {
    val pin: String = random.nextInt(1_000_000).toString().padStart(6, '0')

    private val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(Locale.ROOT, it) }
    private var wrongPins = 0
    private var lockedUntil: Long? = null

    /** Lần sai thứ năm liên tiếp trả luôn [LoginResult.Locked]; trong lúc khóa, PIN đúng cũng bị từ chối. */
    @Synchronized
    fun login(attempt: String): LoginResult {
        lockedUntil?.let { until ->
            val left = until - now()
            if (left > 0) return LoginResult.Locked(((left + 999) / 1000).toInt())
            lockedUntil = null
        }
        if (sameText(attempt, pin)) {
            wrongPins = 0
            return LoginResult.Ok(token)
        }
        if (++wrongPins < MAX_WRONG_PINS) return LoginResult.WrongPin
        wrongPins = 0
        lockedUntil = now() + LOCK_MS
        return LoginResult.Locked((LOCK_MS / 1000).toInt())
    }

    fun isValid(token: String?): Boolean = token != null && sameText(token, this.token)

    /** So trong thời gian không đổi, để không đoán dần được từng ký tự qua thời gian trả lời. */
    private fun sameText(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
