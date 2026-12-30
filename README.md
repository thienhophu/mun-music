# Mun Music

App Android nghe nhạc offline. Nhạc được gửi từ máy tính vào điện thoại qua WiFi bằng cách kéo thả trên trình duyệt, không cần cáp hay cloud. App phát nhạc nền, chạy được trên xe qua Android Auto.

- **Thư viện:** mọi bài nhạc trong máy, chia theo Songs, Folders, Playlists, Favorites. Tìm không cần dấu: gõ `son tung` ra "Sơn Tùng".
- **Phát nhạc:** hàng chờ, trộn bài, lặp lại, tua, ảnh bìa, thông tin chất lượng. Điều khiển được từ thông báo và màn hình khóa. Mở lại app thì hàng chờ cũ vẫn còn, ở trạng thái tạm dừng.
- **Cân bằng âm lượng:** bấm nút bánh răng, bật `Balance volume` thì các bài nghe to ngang nhau. App đo từng bài một lần, chạy nền khi app đang mở hoặc đang phát.
- **Định dạng nhận qua WiFi:** MP3, M4A, AAC, FLAC, WAV, OGG, Opus.
- Cần Android 10 trở lên. Chữ trong app là tiếng Anh, chỉ có nền tối, chỉ dùng màn hình dọc.

## Cài đặt

**Tải bản có sẵn:** mở trang [Releases](https://github.com/thienhophu/mun-music/releases/latest) trên điện thoại, tải file `.apk` và chạm vào nó. Android sẽ hỏi có cho trình duyệt cài app không; cho phép rồi cài. Bản mới cài đè lên bản cũ, playlist và yêu thích được giữ nguyên.

**Tự build:** cần JDK 21 và Android SDK trên máy tính, xem [hướng dẫn cài công cụ](knowledge/02%20-%20Foundations/2.1%20Project%20setup%20and%20build.md). Bật gỡ lỗi USB trên điện thoại (Tùy chọn cho nhà phát triển), cắm cáp, và bấm cho phép khi điện thoại hỏi "Cho phép gỡ lỗi USB?". Rồi chạy trong thư mục project:

```powershell
.\gradlew.bat :app:assembleRelease
adb install -r app\build\outputs\apk\release\app-release.apk
```

Báo không tìm thấy `adb` thì gọi bằng đường dẫn đầy đủ. File nằm ở `platform-tools\adb.exe` trong thư mục Android SDK, thường là `& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r ...`.

Mở app và cho phép đọc nhạc. Lần sau cài bản mới cũng dùng đúng hai lệnh này: playlist và yêu thích được giữ nguyên. **Đừng gỡ app để cài lại**, gỡ là mất playlist và yêu thích. File nhạc thì vẫn còn.

## Gửi nhạc từ máy tính

1. Điện thoại và máy tính cùng một mạng WiFi (máy tính cắm dây vào cùng bộ phát cũng được).
2. Trong app bấm `Add music`, bật `Receive music`.
3. Mở địa chỉ app đang hiện, dạng `http://...:8080`, bằng trình duyệt trên máy tính.
4. Kéo file hoặc cả thư mục vào trang. Bài nào xong thì tự vào thư viện.
5. Tab `Music on your phone` cho xem nhạc trên máy, tạo playlist, thêm, bỏ và đổi thứ tự bài.
6. Xong thì tắt `Receive music`, hoặc cứ rời màn hình đó: sau 5 phút không ai dùng thì app tự tắt.

- Nhạc nằm ở `Music/MunMusic`, giữ nguyên thư mục con. File trùng tên được thêm số, không ghi đè.
- Tắt màn hình vẫn nhận tiếp, vuốt app khỏi danh sách gần đây thì dừng.
- Rớt WiFi hoặc đã tự tắt thì bật lại, rồi bấm `Continue` hoặc `Retry failed files` trên trang.

## Phát ra loa Google

Đã thử với loa Google thật ngày 2026-12-27, chạy ổn (không ghi kết quả từng bước).

1. Điện thoại và loa cùng một mạng WiFi. Điện thoại phải có Google Play services.
2. Ở màn hình đang phát, bấm nút thiết bị dưới các nút điều khiển và chọn loa. Nhạc chuyển sang loa từ chỗ đang nghe; phím âm lượng chỉnh loa.
3. Muốn nghe lại trên điện thoại thì chọn `This phone`. Tai nghe và loa Bluetooth chọn ở `Bluetooth and other outputs`.

- Điện thoại phải ở trong WiFi suốt lúc nghe, vì loa tải nhạc từ nó. Loa tắt hoặc mất WiFi thì nhạc tạm dừng, không tự phát ra loa ngoài.
- Nhạc đi tới loa không mã hóa: chỉ dùng loa trong WiFi bạn tin.
- Thư viện Cast của Google có thể gửi số liệu sử dụng ẩn danh cho Google và không có cách tắt, xem [trang của Google](https://developers.google.com/cast/docs/android_sender/data_disclosure). App chỉ nạp nó khi bạn mở bảng chọn thiết bị; không mở thì không có gì được gửi.

## Dùng trên xe với Android Auto

App không cài từ Play Store nên phải cho phép một lần:

1. Trên điện thoại vào Cài đặt, tìm "Android Auto".
2. Chạm "Phiên bản" (Version) khoảng 10 lần để bật chế độ nhà phát triển.
3. Mở menu ba chấm, chọn "Cài đặt cho nhà phát triển" (Developer settings), bật **"Unknown sources"**.
4. Mở Mun Music trên điện thoại một lần và cho phép đọc nhạc.
5. Vẫn không thấy trên xe thì vào "Tùy chỉnh trình chạy" (Customize launcher), đánh dấu Mun Music.

**Lời bài hát trên xe:** mở player lớn trên xe và bấm nút Lyrics. Tên bài và ca sĩ đổi thành câu đang hát. Khi chia màn hình với bản đồ, lyric nằm trong ảnh bìa của thẻ nhạc. Tab `Lyrics` hiện thêm vài câu kế tiếp.

- Khi đang nối xe và nút Lyrics đang bật, app gửi **tên bài và ca sĩ** của bài đang phát tới [LRCLIB](https://lrclib.net) để tìm lời. Tắt nút thì không gửi gì.
- Lời đã tải được lưu trên máy, lần sau không cần mạng. Không phải bài nào cũng có lời.

## Kết quả đo

Đo ngày 2026-12-27 trên Pixel 7, Android 16, bản release, trừ chỗ ghi khác.

| Việc | Kết quả |
|---|---|
| Khởi động | 208 đến 241 ms; lần đầu sau khi cài 262 đến 398 ms |
| Cuộn danh sách bài hát | 0 đến 0,5 % khung hình bị chậm |
| Bộ nhớ sau khi cuộn | 137 MB với thư viện vài chục bài |
| Server ghi vào máy | 140 đến 158 MB/s (file 300 MB, máy chỉ còn trống 1,2 GB) |
| Server, bỏ dữ liệu | 175 đến 196 MB/s (1 GB) |
| Kết nối thuần trong máy, không có server | 607 đến 1117 MB/s (1 GB) |
| Kết nối thuần từ máy tính tới điện thoại qua WiFi | 82 đến 113 MB/s |

Ba dòng "trong máy" đo bằng test gửi và nhận ngay trên điện thoại, với bản release giữ thêm vài lớp cho test. Server chậm hơn nhiều so với kết nối thuần trong máy, nhưng vẫn nhanh hơn mức trần của WiFi, nên khi gửi thật WiFi mới là chỗ chậm. Tốc độ gửi thật từ trình duyệt **chưa đo**.

Đã thử và đạt:
- Phát đủ MP3, M4A, AAC, FLAC, WAV, Opus và OGG chứa Opus. File hỏng thì báo rồi sang bài sau.
- Playlist, yêu thích, đổi thứ tự, trộn bài, nhớ hàng chờ sau khi app bị tắt hẳn.
- Tự sang bài tiếp khi tắt màn hình, và chip âm thanh tự giải mã để đỡ tốn pin (theo dõi 60 giây).
- Bật tắt nhận nhạc, mở được trang gửi từ máy tính. Phần nhận và lưu file được thử bằng test chạy trên điện thoại.

## Chưa kiểm tra

- Kéo thả thật từ trình duyệt vào điện thoại, tốc độ của việc đó, rớt WiFi giữa chừng, gửi khi tắt màn hình, hotspot.
- Android Auto trên xe thật và nút vô lăng. Với màn hình xe giả lập (Desktop Head Unit) thì đã chạy ổn.
- Bấm nút bằng tay trên màn hình khóa và thông báo, icon trộn bài và lặp lại trong thông báo, tai nghe, rút tai nghe, cuộc gọi.
- Khi chip âm thanh đang giải mã: tua, đổi hàng chờ trong 10 giây cuối bài, tắt màn hình lâu hơn 60 giây, hai bài nối liền mạch.
- Kéo một bài trong playlist dài hơn một màn hình, cỡ chữ lớn của máy trên bản này, trình đọc màn hình TalkBack.
- File OGG Vorbis (không có công cụ tạo file thử). Máy khác Pixel 7, Android 10 đến 15.
- Mức pin tiết kiệm được.
- Cân bằng âm lượng: đo file thật bằng bộ giải mã của máy, đo cả thư viện mất bao lâu, và chuyển bài khi chip âm thanh đang giải mã.

Các bước thử bằng tay và kết quả cần thấy: [Acceptance results](knowledge/06%20-%20Release/6.1%20Acceptance%20results.md).

## Giới hạn đã biết

- **Nhận nhạc không có mật khẩu.** Trong lúc bật, ai cùng WiFi cũng gửi được nhạc, xem tên bài và sửa playlist.
- **Đường truyền là HTTP, không mã hóa.** Chỉ dùng trên WiFi tin cậy, không dùng WiFi quán cà phê.
- **Bản release ký bằng khóa debug của một máy tính.** GitHub dùng cùng khóa đó khi build theo tag. Tự build trên máy khác, hoặc mất file `%USERPROFILE%\.android\debug.keystore`, thì không cài đè được: phải gỡ app và mất playlist, yêu thích.
- **Hàng chờ rất dài làm app khựng.** Mở một danh sách 5000 bài thì app giật khoảng 6 giây, có lúc đứng gần 3 giây; mỗi lần sang bài cũng có thể khựng. Vài trăm bài thì ít hơn nhiều (chưa đo).
- **Danh sách dài trên xe bị cắt** ở khoảng 150 đến 350 bài và có dòng `Showing the first ... of ...`. Tìm kiếm, thư mục và hàng chờ vẫn tới được mọi bài.
- **Chip âm thanh chỉ giải mã giúp một số file.** Trên Pixel 7: M4A và MP3 không ghi phần đệm. MP3 có ghi phần đệm (thường gặp, do LAME tạo), AAC rời, FLAC, WAV, Opus phát theo cách thường: nghe vẫn bình thường, chỉ không tiết kiệm pin thêm.
- **Cân bằng âm lượng chỉ giảm bài to, không tăng bài nhỏ.** Bài thu rất nhỏ vẫn nhỏ hơn các bài khác. Phát ra loa Google thì không được cân bằng.
- **Tên mất dấu chấm ở đầu:** `...Baby.mp3` thành `Baby.mp3`.
- Đổi tên hoặc chuyển thư mục một file nhạc thì bài đó rời khỏi playlist và yêu thích.

## Cho người sửa code

Sáu script trong `scripts/`, in tóm tắt PASS hoặc FAIL, log đầy đủ ở `build/test-logs/`:

| Script | Làm gì |
|---|---|
| `check.ps1` | test, lint, build; không cần điện thoại |
| `release.ps1` | kiểm tra trước khi ra version mới; thêm `-Publish` để đẩy tag, GitHub tự build và đưa APK lên |
| `phone-test.ps1` | test trên điện thoại bằng bản debug, rồi cài lại bản release; thêm `-Speed` để đo tốc độ |
| `phone-perf.ps1` | đo khởi động, cuộn, bộ nhớ; thêm `-Playback` hoặc `-ScreenOff` để xem audio offload |
| `lyric-song.ps1` | phát một bài đã biết là có lyric, để thử lyric trên xe; `-Add` để thêm bài |
| `car-test.ps1` | mở xe giả lập Desktop Head Unit; `-Keys` thử các nút điều khiển, có phát ra tiếng; `-Sessions` xem app nào đang giữ nút |

```powershell
powershell -ExecutionPolicy RemoteSigned -File scripts\check.ps1
```

Các script build với `--offline`, nên lần đầu phải chạy một lần có mạng để tải thư viện: `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease`.

Cần đúng một điện thoại đang nối; có nhiều máy thì đặt biến `ANDROID_SERIAL`. Script tự tìm `adb` trong `local.properties`, hoặc theo biến `ADB`. `phone-test.ps1` và `phone-perf.ps1` chỉ chạy khi máy đã mở khóa, đang ở màn hình chính, không phát gì và đã tắt `Receive music`. Chúng không gỡ app và không xóa dữ liệu của app. `-Playback` và `-ScreenOff` thay hàng chờ đang có trong app; `-ScreenOff` để lại điện thoại ở trạng thái khóa.

Tài liệu kỹ thuật ở thư mục `knowledge/`, bắt đầu từ [Start here](knowledge/00%20-%20Start%20here.md).
