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
