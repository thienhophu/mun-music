---
tags: [munmusic/muc-luc]
---
# Error lookup

Các lỗi và sự cố **đã thật sự gặp** khi làm project, kèm cách sửa và bài để đọc sâu hơn.

| Triệu chứng | Nguyên nhân | Cách sửa | Đọc |
|---|---|---|---|
| `Dependency 'androidx.compose.ui:ui-android:1.13.1' requires ... compile against version 37.1 or later` | Compose BOM 2026.12.00 đòi SDK mới hơn gói `android-37.0` | hạ BOM xuống 2026.09.00 | [[2.1 Project setup and build]] |
| `Dependency 'io.coil-kt.coil3:coil-compose-android:3.7.0' requires ... at least 37.1` | Coil 3.7.0 cũng đòi 37.1 và kéo Compose 1.13 theo | dùng Coil 3.6.3 | [[2.1 Project setup and build]] |
| Test báo `RuntimeException` ở dòng gọi `android.util.Log` | JUnit thường không có code thật của Android | thêm `@RunWith(RobolectricTestRunner::class)` cho class test | [[3.2 Reading music with MediaStore]] |
| File chép bằng `adb push` hiện tên file, thiếu nghệ sĩ và album, `is_music` trống | MediaStore mới ghi nhận file, chưa đọc thẻ | gửi `am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Music/...` cho từng file | [[3.2 Reading music with MediaStore]] |
| Tên bài tiếng Việt rất ngắn hiện thành chữ lạ, ví dụ "Út" thành `ﾚt` | Android đoán sai bảng mã của thẻ ID3v2.3 ghi bằng UTF-16; MediaStore đã lưu sai sẵn | ghi lại thẻ dạng ID3v2.4 UTF-8 rồi quét lại | [[3.2 Reading music with MediaStore]] |
| Đang phát đang mở, bấm Back lần đầu không thấy gì, lần hai mới đóng | `Scaffold` dựng `NavHost` sau, nên `NavHost` nhận Back trước và lùi màn hình bên dưới | đặt `BackHandler` ngay sau `NavHost`, trong nội dung `Scaffold` | [[4.1 Background playback with Media3]] |
| Rời app rồi quay lại thì Đang phát tự đóng, thanh thu nhỏ biến mất một lúc | thả `MediaController` gọi `onDisconnected` ngay, bị hiểu là session đã tắt | xóa tham chiếu controller trước rồi mới thả | [[4.1 Background playback with Media3]] |
| Test ExoPlayer trong Robolectric chờ mãi không có trạng thái | đồng hồ giả của Robolectric đứng yên, việc hẹn giờ không chạy | lặp `shadowOf(Looper.getMainLooper()).idleFor(...)` | [[4.1 Background playback with Media3]] |
| Icon thanh trạng thái thành màu đen khi mở tấm trượt | `ModalBottomSheet` mở cửa sổ riêng, theo nền sáng của máy | dùng `MunSheet` | [[4.1 Background playback with Media3]] |
| Test Robolectric in `Music scan failed` và `A resource was acquired ... but never released` dù test vẫn đạt | mỗi test khởi động `MunMusicApp`, app quét MediaStore giả và để hở database của nó | thêm `application=android.app.Application` vào `robolectric.properties` | [[3.3 Playlists and favorites with Room]] |
| `adb shell cmd media_session volume --set` chạy không báo lỗi nhưng âm lượng giữ nguyên (Pixel 7, Android 16) | lệnh này không còn tác dụng trên máy đã thử | dùng `adb shell cmd audio set-volume 3 <mức>`, đọc lại bằng `get-stream-volume 3` | [[2.1 Project setup and build]] |
| Test hoặc chương trình dùng Ktor in `No SLF4J providers were found` | Ktor ghi log qua SLF4J, app không kèm nơi ghi log; vô hại | trong test đặt `slf4j.internal.verbosity=ERROR` ở `app/build.gradle.kts` | [[5.1 Transfer server and PIN]] |
| Lưu `song-MP3.MP3` sau `song-mp3.mp3` thì tên thành `song-mp3 (1).mp3` | bộ nhớ dùng chung của Android không phân biệt hoa thường, hai tên đó là trùng | không phải lỗi, cả hai file đều còn; luôn dùng tên mà `commit()` trả về | [[5.3 Saving received files]] |
| Test gọi `provider.apply { attachInfo(context, ...) }` rồi báo `Required value was null` | trong `apply`, `context` là của chính provider và còn null | đặt tên khác cho context của test, ví dụ `app` | [[4.3 Android Auto]] |
| Trên Windows, file vừa mở bằng `ParcelFileDescriptor` xóa không được trong test, dù trên Android xóa được | Windows không cho xóa file đang mở | chỉ kiểm bước đó khi không chạy trên Windows; trên điện thoại xem thư mục `cache` | [[4.3 Android Auto]] |
| Build release báo `Missing class java.lang.management.ManagementFactory` (và `RuntimeMXBean`) | Ktor nhắc tới hai lớp chỉ có trên PC, R8 không tìm thấy | thêm hai dòng `-dontwarn` vào `app/proguard-rules.pro` | [[2.1 Project setup and build]] |
| Build release với `--offline` báo `No cached version of org.jetbrains.kotlin:compose-group-mapping` | plugin Compose muốn tạo file đối chiếu cho stack trace khi R8 bật | `composeCompiler { includeComposeMappingFile = false }` | [[2.1 Project setup and build]] |
| Lint báo `StateFlowValueCalledInComposition` và build dừng | đọc `flow.value` trong hàm `@Composable` | `collectAsStateWithLifecycle()` rồi `derivedStateOf` | [[2.1 Project setup and build]] |
| Nút trộn bài đọc là "Đang bật" trên máy đặt tiếng Việt | chuỗi `state_on` của app trùng tên với chuỗi của Compose, bản dịch của Compose thắng | lọc `localeFilters`, đổi tên chuỗi | [[2.1 Project setup and build]] |
| Test trên Windows đọc lại bằng `AtomicFile` vẫn ra bản cũ, không có lỗi nào | trên Windows không đổi tên đè được lên file đã có, và `AtomicFile` chỉ ghi log chứ không báo lỗi | ghi file tạm rồi `Files.move` với `ATOMIC_MOVE`, `REPLACE_EXISTING` | [[4.1 Background playback with Media3]] |
| `... .ps1 cannot be loaded because running scripts is disabled on this system` | Windows mặc định không cho chạy file script | gọi bằng `powershell -ExecutionPolicy RemoteSigned -File ...`, chỉ có tác dụng cho lần chạy đó | [[6.1 Acceptance results]] |
| App giật vài giây khi mở danh sách hàng nghìn bài, kể cả bản release | Media3 gửi cả hàng chờ cho hệ thống ở mỗi lần đổi | chưa sửa, xem cách chọn trong bài | [[6.1 Acceptance results]] |
| Phím âm lượng không đổi âm lượng của loa Cast dù `deviceInfo` đã là REMOTE | `MediaController` bỏ lệnh âm lượng khi tưởng đang phát trên máy; danh sách lệnh tới trước thông tin thiết bị | `setAllowDeviceVolumeCommandsForLocalPlayback(true)` khi tạo controller | [[4.4 Play on Google speakers]] |
