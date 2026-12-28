# Hướng dẫn cài và kiểm tra CarAsistant trên Redmi K50 Ultra

**Thiết bị mục tiêu:** Redmi K50 Ultra (22081212C), HyperOS nội địa, Android 15.  
**Đầu xe:** Honda BR-V màn hình nguyên bản, kết nối USB Android Auto.

## 1. Cài ứng dụng

1. Tải APK CarAsistant Standalone 0.4.5 từ bản build GitHub Actions mới nhất.
2. Cài như ứng dụng Android thông thường và mở CarAsistant một lần.
3. Nếu Android báo xung đột chữ ký, chỉ gỡ bản thử nghiệm **CarAsistant Standalone** cũ rồi cài lại. Không gỡ CarAsistant V10 hoặc ứng dụng ngân hàng.
4. Để đặt giao diện tiếng Việt: vào Cài đặt HyperOS > Ứng dụng > Quản lý ứng dụng > CarAsistant > Ngôn ngữ ứng dụng (App language) > Tiếng Việt. Nếu HyperOS ẩn mục này, tạm chuyển ngôn ngữ hệ thống sang Tiếng Việt.

## 2. Gỡ hạn chế chạy nền của HyperOS

Vào Cài đặt và tìm CarAsistant:

- **Ứng dụng > Quyền > Tự khởi động nền:** bật CarAsistant.
- **Ứng dụng > Quản lý ứng dụng > CarAsistant > Tiết kiệm pin:** chọn **Không hạn chế**.
- Mở CarAsistant, vào màn hình ứng dụng gần đây và khóa thẻ ứng dụng bằng biểu tượng ổ khóa nếu HyperOS có mục này.
- Không bật Tiết kiệm pin siêu cấp trong lúc sử dụng trên xe.

Tên menu có thể khác đôi chút giữa các bản HyperOS nội địa. Đây là các thiết lập để tránh hệ thống tự dừng dịch vụ chiếu khi màn hình điện thoại tắt; chúng không cần root.

## 3. Chỉ cấp quyền cần thiết

- **USB:** cấp quyền khi Android hiện hộp thoại cho phép CarAsistant truy cập phụ kiện USB.
- **Thông báo / quyền truy cập thông báo:** chỉ bật nếu muốn nhận thông báo, thông tin bài hát hoặc hướng dẫn rẽ từ ứng dụng dẫn đường.
- **Ghi âm / micrô:** chỉ bật khi cần trợ lý giọng nói hoặc chức năng dùng micrô trên xe.
- **Thiết bị ở gần / Bluetooth:** chỉ cấp khi dùng ghép nối Bluetooth, cuộc gọi hoặc kết nối không dây.
- **Vị trí:** chỉ cấp khi muốn dùng dữ liệu GPS của xe hoặc tính năng cần vị trí.
- **Danh bạ, nhật ký cuộc gọi, lịch:** không cần cấp cho bài kiểm tra chiếu USB cơ bản.

Không cài hoặc khởi chạy Shizuku, không cấp quyền root, không bật LSPosed, không cấp quyền lớp phủ hoặc Trợ năng cho CarAsistant.

## 4. Kết nối lần đầu — chỉ dùng USB

Thử khi xe đang đỗ:

1. Bật màn hình Honda BR-V và cắm cáp dữ liệu vào đúng cổng USB Android Auto.
2. Chờ đầu xe chuyển điện thoại sang chế độ USB AOA. Nếu Android hỏi mở CarAsistant, chọn CarAsistant.
3. Nếu cần, mở CarAsistant trên điện thoại để xem trạng thái kết nối.
4. Khi đầu xe gửi chứng chỉ lần đầu, ứng dụng sẽ yêu cầu xác nhận tin cậy. Chỉ xác nhận khi đang kết nối trực tiếp với màn hình Honda BR-V và đã kiểm tra dấu vân tay được hiển thị.
5. Nếu trạng thái báo đầu xe từ chối chứng chỉ điện thoại tự ký, dừng kiểm tra và lưu nhật ký kết nối. CarAsistant không tải, trích xuất, đóng gói hoặc nhập khóa riêng Android Auto/Google/OEM để vượt qua bước xác thực.

Không bật kết nối không dây trong lần thử đầu. Chỉ bật sau khi USB, hình ảnh và thao tác cảm ứng đã hoạt động ổn định.

## 5. Âm thanh trên xe khi không root

AARE có thể dùng quyền thu âm thanh phát lại của Android:

1. Mở phần **Âm thanh xe hơi** trong CarAsistant.
2. Chọn phương thức thu âm thanh qua quyền chụp màn hình/phát lại âm thanh nếu được cung cấp.
3. Xác nhận hộp thoại hệ thống Android.
4. Mở YouTube hoặc Zing MP3, phát thử và kiểm tra loa xe.

Giới hạn cần biết:

- Chỉ thu được âm thanh từ các ứng dụng cho phép Android thu phát lại; một số ứng dụng chặn tính năng này.
- Phương pháp này không tách riêng kênh tiếng dẫn đường như chế độ âm thanh đặc quyền của Android Auto.
- Âm thanh điện thoại có thể vẫn phát ra loa điện thoại cùng lúc.
- Nếu hình ảnh chiếu được nhưng không có âm thanh, hãy kiểm tra chính sách thu âm của ứng dụng nguồn và thử đường âm thanh Bluetooth riêng. Không kết luận lỗi AAP chỉ từ việc thiếu âm thanh.

## 6. Giữ an toàn cho ứng dụng ngân hàng

- Để tùy chọn **Màn hình điện thoại / Phone screen** ở trạng thái tắt.
- Chỉ dùng giao diện xe do CarAsistant/AARE tự dựng và các ứng dụng tương thích được hỗ trợ.
- Không bật tính năng chiếu toàn bộ màn hình điện thoại; không mở ứng dụng ngân hàng trên màn hình xe.
- CarAsistant không sửa, hook, tự động thao tác hay đóng gói lại ứng dụng ngân hàng.

## 7. Thứ tự kiểm thử và cách đọc kết quả

| Mốc | Kết quả cần thấy | Nếu không đạt |
|---|---|---|
| 1. USB AOA | Phụ kiện Android Auto xuất hiện | Kiểm tra cổng/cáp và việc đầu xe có chuyển sang AOA |
| 2. USB stream | Dịch vụ mở luồng dữ liệu | Kiểm tra quyền USB và vòng đời phụ kiện |
| 3. TLS/AAP | Bắt tay và xác thực thành công | Nếu chứng chỉ bị từ chối, đây là giới hạn tương thích đầu xe |
| 4. Service discovery | Nhận danh sách dịch vụ đầu xe | Kiểm tra lỗi giao thức hoặc phiên |
| 5. Video focus | Đầu xe chấp nhận hiển thị trình chiếu | Nếu có kết nối nhưng màn hình đen, cần phân tích video/focus |
| 6. Hình ảnh và cảm ứng | Có giao diện, chạm đúng vị trí | Kiểm tra cấu hình màn hình và kênh input |
| 7. Media và âm thanh | Điều khiển MediaSession, âm thanh ra loa xe | Kiểm tra quyền thu phát lại và chính sách của ứng dụng nguồn |
| 8. Kết nối dài | Tự khôi phục sau rút/cắm USB; chạy 30–60 phút | Xuất nhật ký trong ứng dụng |

Nếu có lỗi:
1. Mở **Nâng cao > Nhật ký kết nối**.
2. Bật **Ghi nhật ký giao thức chi tiết** trước khi thử kết nối lại.
3. Sau lần thử, quay lại mục này và nhấn **Lưu** để lưu tệp nhật ký.
Không cần tự thu logcat.

**Lưu ý:** USB được nhận diện, hộp thoại cấp quyền xuất hiện hoặc build APK thành công không đồng nghĩa màn hình Honda BR-V đã chấp nhận AAP. Chỉ xác nhận hoạt động sau khi hoàn thành các mốc trên.
