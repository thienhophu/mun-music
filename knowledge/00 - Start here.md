---
tags: [munmusic/muc-luc]
---
# Start here

Sổ tay của **Mun Music**, app Android nghe nhạc offline, nhận nhạc qua WiFi và dùng được trên xe qua Android Auto.
Mỗi bài kỹ thuật đi theo cùng một khung:

> **Vấn đề** gặp trong project → **Giải pháp** đã dùng → **Giải thích** cho người mới → **Ghi nhớ**

Gặp từ lạ thì mở [[Glossary]]. Gặp lỗi lạ thì mở [[Error lookup]].

## Lộ trình đọc gợi ý

1. **Thiết kế**
   - [[1.1 First version design]]: app làm gì, không làm gì, vì sao
   - [[1.2 Implementation plan]]: 11 task và cách kiểm tra từng task
   - [[1.3 Cast and car design]]: phát ra loa Google và chạy trên xe như Spotify
   - [[1.4 Car lyrics design]]: lời bài hát chạy theo nhạc trên màn hình xe
   - [[1.5 Car lyrics plan]]: 7 task cho phần lời bài hát
   - [[1.6 Balance volume design]]: cân bằng âm lượng giữa các bài
2. **Nền tảng**
   - [[2.1 Project setup and build]]: cài công cụ, chạy test, tạo bản cài thử
3. **Thư viện nhạc**
   - [[3.1 Grouping and Vietnamese search]]: nhóm theo thư mục, sắp tên tiếng Việt và tìm không dấu
   - [[3.2 Reading music with MediaStore]]: đọc nhạc trong máy, xin quyền, ảnh bìa
   - [[3.3 Playlists and favorites with Room]]: lưu playlist, yêu thích, đổi thứ tự
4. **Phát nhạc**
   - [[4.1 Background playback with Media3]]: phát nền, hàng chờ, trộn bài, bỏ qua file hỏng
   - [[4.2 Audio offload]]: để chip âm thanh giải mã, đỡ tốn pin khi tắt màn hình
   - [[4.3 Android Auto]]: thư viện trên màn hình xe, ai được nối vào, ảnh bìa cho app khác
   - [[4.4 Play on Google speakers]]: phát ra loa Google, server cho loa tải nhạc, khi loa mất kết nối
   - [[4.5 Lyrics in the car]]: đổi tên bài thành câu đang hát, tab Lyrics, những gì gửi ra mạng
   - [[4.6 Balance volume]]: đo độ to từng bài, phát mọi bài ở cùng một mức
5. **Gửi nhạc qua WiFi**
   - [[5.1 Transfer server]]: server nhận file, tự tắt, playlist cho trang web, làm sạch tên file, không để file dở
   - [[5.2 Drag and drop upload page]]: trang web kéo thả, đọc thư mục lớn, báo đúng lỗi khi mất kết nối
   - [[5.3 Saving received files]]: lưu vào MediaStore, chạy nền, chọn địa chỉ WiFi, thử trên điện thoại
6. **Phát hành**
   - [[6.1 Acceptance results]]: kết quả nghiệm thu, số đo, script thử lại, việc cần thử bằng tay
   - [[6.2 Cast and car test steps]]: từng bước thử loa Google và màn hình xe; còn thiếu xe thật
   - [[6.3 Releasing a version]]: tăng version, GitHub tự build APK theo tag, khóa ký

Hướng dẫn cài và dùng app nằm ở [README](../README.md).

## Tra cứu nhanh
- [[Glossary]]: giải nghĩa từ chuyên môn
- [[Error lookup]]: lỗi đã gặp → cách sửa → bài liên quan

## Tag dùng trong sổ
| Tag | Ý nghĩa |
|---|---|
| #munmusic/muc-luc | trang mục lục và tra cứu |
| #munmusic/thiet-ke | thiết kế và kế hoạch |
| #munmusic/nen-tang | cài đặt, build, cấu trúc project |
| #munmusic/thu-vien | quét nhạc, tìm kiếm, playlist |
| #munmusic/phat-nhac | phát nền, audio offload, Android Auto |
| #munmusic/wifi | gửi nhạc qua WiFi |
| #munmusic/phat-hanh | kiểm tra và phát hành |
