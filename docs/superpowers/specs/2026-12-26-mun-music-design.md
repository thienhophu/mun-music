# Mun Music: thiết kế bản đầu

Trạng thái: bản gốc đã duyệt trong chat ngày 2026-12-26. Sau đó người dùng yêu cầu thêm Android Auto và tìm hiểu Rust.

## Mục đích

App Android nghe nhạc offline, giao diện lấy cảm hứng từ Sony Music (Walkman). Chép nhạc riêng vào điện thoại qua WiFi bằng cách kéo thả trên trình duyệt máy tính, giống FiiO Music.

Lý do (suy ra khi trao đổi, người dùng không đính chính): không cần cáp hay cloud để đưa thư viện nhạc vào máy.

## Bản đầu có gì

- **Thư viện:** nền tối, ảnh bìa lớn. Các mục Bài hát, Album, Nghệ sĩ, Thư mục, Playlist, Yêu thích; có tìm kiếm. Gồm cả nhạc có sẵn trong máy và nhạc nhận qua WiFi.
- **Đang phát:** ảnh bìa lớn, màu nền theo ảnh bìa, thanh tua, trộn bài, lặp lại, hàng chờ, thông tin chất lượng (định dạng, bit, kHz). Màn hình khác có thanh phát thu nhỏ.
- **Phát nền:** điều khiển từ thông báo, màn hình khóa, tai nghe.
- **Âm thanh:** equalizer; MP3, AAC, FLAC, WAV, OGG, Opus.
- **Gửi qua WiFi:** app hiện địa chỉ `http://<ip>:8080`, mã QR, mã PIN. Trang web nhận kéo thả nhiều file hoặc cả thư mục, có tiến độ từng file. Nhạc nhận xong tự vào thư viện. Server chỉ chạy khi người dùng bật.
- **Android Auto:** duyệt Bài hát, Album, Nghệ sĩ, Playlist và điều khiển phát trên màn hình xe, tìm bằng giọng nói. Android Auto tự vẽ giao diện theo mẫu của nó.

## Không làm ở bản đầu

Streaming online, lời bài hát, DSD, xuất thẳng ra USB DAC, bản cài thẳng lên xe chạy Android Automotive OS. Không dùng logo, icon hay tài sản của Sony.

## Các cách đã cân nhắc

| Cách | Được | Mất |
|---|---|---|
| **Kotlin + Jetpack Compose (đã chọn)** | Dùng thẳng Media3, MediaStore, equalizer và foreground service của Android | Chỉ chạy Android |
| Flutter | Có thể mở rộng sang iPhone | Phát nền, equalizer, quét nhạc phải qua plugin |
| React Native | Dùng được kỹ năng web | Như Flutter, thêm lớp cầu nối JS |
| Lõi Rust + UI Kotlin | Kiểm soát sâu phần giải mã và server | Thêm NDK, JNI và phải tự làm lại phần Media3 có sẵn; chưa có số đo cho thấy nhanh hơn |

Chọn Kotlin vì người dùng chỉ cần Android và phần khó nhất của app đều là API gốc.

## Quy tắc quan trọng

- Mọi yêu cầu upload phải có phiên đã nhập đúng PIN. PIN mới mỗi lần bật server; nhập sai nhiều lần thì bị khóa tạm.
- Kết nối là HTTP trong mạng nội bộ, không mã hóa. Màn hình gửi nhạc nhắc chỉ dùng trên WiFi tin cậy.
- Tên file từ trình duyệt là dữ liệu không tin cậy: làm sạch, không cho thoát khỏi thư mục nhạc.
- File ghi dở không được xuất hiện trong thư viện. Trùng tên thì thêm số, không ghi đè.
- Chỉ nhận đuôi file nhạc được hỗ trợ; file khác báo lỗi riêng, không dừng cả lượt gửi.
- Mất WiFi hoặc hết dung lượng phải báo rõ ở cả app lẫn trang web.

## Các lựa chọn mặc định (Claude đề xuất, sửa được)

- Android 10 (API 29) trở lên, để ghi nhạc qua MediaStore mà không xin quyền ghi bộ nhớ.
- Nhạc nhận được lưu ở `Music/MunMusic`, nên vẫn còn khi gỡ app và app khác cũng thấy.
- Giao diện tiếng Việt, chỉ có nền tối.
- Cổng 8080; nếu bận thì thử các cổng kế tiếp.
- Equalizer dùng bộ có sẵn của Android, nên số dải tần tùy từng máy.

## Xong khi

Trên điện thoại thật: kéo một thư mục nhạc từ trình duyệt máy tính vào, các bài hiện trong thư viện, phát được khi tắt màn hình, và điều khiển được từ màn hình khóa. Trên Desktop Head Unit và xe thật: duyệt được thư viện và phát nhạc qua Android Auto.
