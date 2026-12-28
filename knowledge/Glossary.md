---
tags: [munmusic/muc-luc]
---
# Glossary

Giải nghĩa ngắn gọn. Mỗi mục có link tới bài giải thích kỹ hơn.

| Từ | Nghĩa dễ hiểu | Đọc thêm |
|---|---|---|
| **MediaStore** | Danh mục nhạc, ảnh, video do Android quản lý; app đọc và ghi nhạc qua đây. | [[3.2 Reading music with MediaStore]] |
| **Media3** | Thư viện phát nhạc chính thức của Android. | [[4.1 Background playback with Media3]] |
| **Foreground service** | Phần app chạy tiếp khi tắt màn hình, luôn kèm một thông báo. | [[4.1 Background playback with Media3]] |
| **Audio offload** | Giao việc xử lý âm thanh cho chip riêng để đỡ tốn pin. | [[4.2 Audio offload]] |
| **Gapless** | Phát nối hai bài liền nhau, không chèn khoảng lặng. | [[4.2 Audio offload]] |
| **Desktop Head Unit** | Màn hình xe giả lập trên PC để thử Android Auto. | [[4.3 Android Auto]] |
| **Android Auto** | App trên điện thoại đưa nhạc, bản đồ lên màn hình xe. | [[4.3 Android Auto]] |
| **MediaBrowser** | Phía hỏi danh sách nhạc từ MediaSession, ví dụ Android Auto. | [[4.3 Android Auto]] |
| **ContentProvider** | Cửa để app khác đọc dữ liệu của app qua địa chỉ `content://`. | [[4.3 Android Auto]] |
| **Playback resumption** | Bấm phát khi hàng chờ còn trống, app tự chọn nhạc để phát. | [[4.3 Android Auto]] |
| **LRC** | File lời bài hát có mốc thời gian trước mỗi câu. | [[4.5 Lyrics in the car]] |
| **Metadata** | Thông tin đi kèm bài hát: tên, ca sĩ, ảnh bìa. | [[4.5 Lyrics in the car]] |
| **LRCLIB** | Kho lời bài hát miễn phí trên mạng. | [[4.5 Lyrics in the car]] |
| **Gradle** | Công cụ build: tải thư viện, biên dịch, chạy test, đóng gói. | [[2.1 Project setup and build]] |
| **Gradle wrapper** | Script `gradlew` đi kèm repo, tự tải đúng phiên bản Gradle. | [[2.1 Project setup and build]] |
| **AGP** | Android Gradle Plugin, phần giúp Gradle build được app Android. | [[2.1 Project setup and build]] |
| **APK** | File cài đặt app Android. | [[2.1 Project setup and build]] |
| **compileSdk** | Phiên bản bộ API Android dùng lúc biên dịch. | [[2.1 Project setup and build]] |
| **BOM** | Danh sách phiên bản của một nhóm thư viện đã được thử đi cùng nhau. | [[2.1 Project setup and build]] |
| **Jetpack Compose** | Cách viết giao diện Android bằng hàm Kotlin, không dùng file XML layout. | [[2.1 Project setup and build]] |
| **Robolectric** | Giả lập Android trên PC để chạy test không cần điện thoại. | [[2.1 Project setup and build]] |
| **R8** | Công cụ thu nhỏ và tối ưu app khi build bản release. | [[2.1 Project setup and build]] |
| **JUnit** | Công cụ viết và chạy test cho code Kotlin, Java. | [[3.1 Grouping and Vietnamese search]] |
| **NFD** | Cách ghi Unicode tách chữ có dấu thành chữ gốc cộng các dấu rời. | [[3.1 Grouping and Vietnamese search]] |
| **Collator** | Bộ so sánh chuỗi theo thứ tự bảng chữ cái của một ngôn ngữ. | [[3.1 Grouping and Vietnamese search]] |
| **NFC** | Cách ghi Unicode gộp chữ và dấu thành một ký tự, ngược với NFD. | [[3.2 Reading music with MediaStore]] |
| **ContentObserver** | Đăng ký để Android báo khi một danh mục dữ liệu thay đổi. | [[3.2 Reading music with MediaStore]] |
| **StateFlow** | Luồng dữ liệu của Kotlin luôn giữ giá trị mới nhất cho giao diện theo dõi. | [[3.2 Reading music with MediaStore]] |
| **Coil** | Thư viện tải và giữ ảnh trong bộ nhớ cho Compose. | [[3.2 Reading music with MediaStore]] |
| **Edge-to-edge** | App vẽ tràn cả dưới thanh trạng thái và thanh điều hướng. | [[3.2 Reading music with MediaStore]] |
| **ExoPlayer** | Trình phát trong Media3, đọc file và đưa âm thanh ra loa. | [[4.1 Background playback with Media3]] |
| **MediaSession** | Điểm nối chung để thông báo, tai nghe và xe điều khiển trình phát. | [[4.1 Background playback with Media3]] |
| **MediaController** | Phía gửi lệnh và nhận trạng thái từ MediaSession; giao diện dùng nó. | [[4.1 Background playback with Media3]] |
| **Audio focus** | Quy tắc nhường tiếng giữa các app, ví dụ dừng nhạc khi có cuộc gọi. | [[4.1 Background playback with Media3]] |
| **Wake lock** | Yêu cầu máy không ngủ hẳn trong lúc còn việc phải làm. | [[4.1 Background playback with Media3]] |
| **Palette** | Thư viện lấy các màu nổi bật từ một ảnh. | [[4.1 Background playback with Media3]] |
| **MediaButtonReceiver** | Nơi Android gửi nút phát từ xe, tai nghe khi app không chạy. | [[4.3 Android Auto]] |
| **Room** | Thư viện database của Android, đặt trên SQLite. | [[3.3 Playlists and favorites with Room]] |
| **DAO** | Interface liệt kê các câu truy vấn database. | [[3.3 Playlists and favorites with Room]] |
| **KSP** | Công cụ đọc annotation lúc build rồi sinh thêm code. | [[3.3 Playlists and favorites with Room]] |
| **Transaction** | Một nhóm thay đổi database: hoặc xong cả, hoặc không đổi gì. | [[3.3 Playlists and favorites with Room]] |
| **Migration** | Đoạn chuyển dữ liệu cũ sang lược đồ database mới. | [[3.3 Playlists and favorites with Room]] |
| **Ktor CIO** | Thư viện Kotlin chạy một server HTTP nhỏ ngay trong app. | [[5.1 Transfer server and PIN]] |
| **Token** | Chuỗi ngẫu nhiên dài chứng minh trình duyệt đã nhập đúng PIN. | [[5.1 Transfer server and PIN]] |
| **Content-Length** | Header cho biết yêu cầu có bao nhiêu byte. | [[5.1 Transfer server and PIN]] |
| **CORS** | Cơ chế cho phép trang web khác gọi vào server. Server nhận nhạc không bật; server cho loa thì có. | [[5.1 Transfer server and PIN]], [[4.4 Play on Google speakers]] |
| **Google Cast** | Cách điện thoại bảo loa hay TV trong cùng WiFi tự tải và phát một địa chỉ. | [[4.4 Play on Google speakers]] |
| **CastPlayer** | Trình phát của Media3, tự chuyển qua lại giữa điện thoại và loa Cast. | [[4.4 Play on Google speakers]] |
| **Default Media Receiver** | Trình phát có sẵn của Google trên loa, dùng được mà không phải đăng ký. | [[4.4 Play on Google speakers]] |
| **Range** | Header HTTP xin một đoạn của file, để tua mà không tải lại từ đầu. | [[4.4 Play on Google speakers]] |
| **Google Play services** | Bộ dịch vụ của Google trên điện thoại; tìm và nối loa phải nhờ nó. | [[4.4 Play on Google speakers]] |
| **CSP** | Header quy định trang web được tải và kết nối tới đâu. | [[5.1 Transfer server and PIN]] |
| **DataTransfer** | Đối tượng trình duyệt đưa cho trang khi thả file, chứa các file và thư mục. | [[5.2 Drag and drop upload page]] |
| **XMLHttpRequest** | Cách gửi yêu cầu từ trang web, báo được tiến độ tải lên. | [[5.2 Drag and drop upload page]] |
| **sessionStorage** | Ngăn nhớ của một tab trình duyệt, mất khi đóng tab. | [[5.2 Drag and drop upload page]] |
| **aria-live** | Đánh dấu vùng chữ mà trình đọc màn hình tự đọc khi nội dung đổi. | [[5.2 Drag and drop upload page]] |
| **IS_PENDING** | Cờ của MediaStore cho file đang ghi dở; app khác chưa thấy file đó. | [[5.3 Saving received files]] |
| **WifiLock** | Yêu cầu máy không cho WiFi ngủ trong lúc đang truyền. | [[5.3 Saving received files]] |
| **Hotspot** | Điện thoại tự phát WiFi cho máy khác nối vào. | [[5.3 Saving received files]] |
| **Instrumented test** | Test chạy ngay trên điện thoại, dùng Android thật. | [[5.3 Saving received files]] |
| **Loopback** | Địa chỉ `127.0.0.1`, máy tự nói chuyện với chính nó, không qua WiFi. | [[5.3 Saving received files]] |
| **Janky frame** | Khung hình vẽ không kịp lượt làm mới màn hình, mắt thấy như khựng. | [[6.1 Acceptance results]] |
| **PSS** | Phần bộ nhớ thật một app đang dùng. | [[6.1 Acceptance results]] |
