package com.munmusic.app.cast

import android.content.Context
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions

/** Bộ thư viện Cast tạo lớp này theo tên ghi trong AndroidManifest.xml. */
class SpeakerOptions : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        // Trình phát mặc định của Google trên loa: không phải đăng ký app.
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        // App bị tắt thì server nhạc cũng mất và địa chỉ cũ vô dụng, nên không tự nối lại phiên cũ.
        .setResumeSavedSession(false)
        .setEnableReconnectionService(false)
        .setStopReceiverApplicationWhenEndingSession(true)
        // Cho chọn lại điện thoại hoặc Bluetooth ngay trong bảng đầu ra của Android.
        .setRemoteToLocalEnabled(true)
        // Thông báo và phiên điều khiển đã do Media3 lo; thư viện Cast không được tạo thêm một bộ nữa.
        .setCastMediaOptions(CastMediaOptions.Builder().setMediaSessionEnabled(false).setNotificationOptions(null).build())
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}
