# Phân tích kỹ thuật CarStream 1.9.29

## Mẫu phân tích

- Tệp: `CarStream-1.9.29.apk`
- SHA-256: `f4f08a5dfcc47e9eeff62ed83944eecb7bcfc625595ff3edce2f8053a1543e9e`
- Kích thước: 39,218,341 byte (xấp xỉ 37.4 MiB)
- ZIP entries: 745
- DEX: một tệp `classes.dex`, 8,075,936 byte
- Native libraries: ARM64 và ARMv7; gồm Conscrypt JNI, ML Kit OCR pipeline và SPAKE2.
- Chuỗi nhận diện trong DEX: `CarStream 1.9.29`, namespace `tech.carstream`.

## Những thành phần được xác nhận từ dấu vết trong APK

| Nhóm | Dấu vết quan sát được | Ý nghĩa kỹ thuật có thể kết luận |
|---|---|---|
| Android Auto Projection | `ProjectionService`, `CarStream:projection`, `com.google.android.projection.gearhead`, `VirtualDisplay` | Có dịch vụ và đường tích hợp projection/virtual display. |
| AAP / USB | `aap` namespace, `AapSession`, `AccessoryActivity`, `UsbManager`, `UsbAccessory`, `USB_ACCESSORY_ATTACHED` | Có luồng giao tiếp AAP và USB Accessory/AOA. |
| ADB / Shell | `AdbBridge`, `ADB_AUTH_TOKEN`, `ADB_AUTH_SIGNATURE`, `ShellProtocol`, các lệnh `Touch`, `Key`, `Launch`, `AudioStream` | Có cầu ADB/Shell và giao thức lệnh điều khiển. |
| Audio capture | `ShellAudioCapture`, `MediaProjection`, `AudioPlaybackCaptureConfiguration`, `AudioRecord`, `openSystemAudioCapture` | Có các nhánh thu âm thanh hệ thống; sự hiện diện của API không chứng minh mọi ứng dụng cho phép capture. |
| Media | namespace `tech/carstream/media`, `AudioFocusRequest`, `requestAudioFocus` | Có mã quản lý media/audio focus. |
| Accessibility / OCR | `AccessibilityService`, `TakeScreenshot`, `VietMap OCR`, ML Kit OCR models | Có tích hợp Accessibility và OCR. |
| Giao diện | `MainActivity`, `DockActivity`, `LayoutActivity`, `ProActivity`, `CarLayout`, `Widget` | Có nhiều màn hình/cấu hình giao diện. |
| PiP | `PipGuard` | Có thành phần xử lý Picture-in-Picture. |

## Thành phần cấp phép

APK chứa các dấu vết văn bản liên quan đến trial/license, bao gồm trạng thái trial, thông báo hết hạn và URL endpoint cấp phép. Đây chỉ là nhận diện ở mức chuỗi tĩnh; tài liệu này không phân tích cách vô hiệu hóa, giả mạo hoặc vượt qua các kiểm tra bản quyền. CarAsistant sẽ không sử dụng mã, khóa, token hoặc máy chủ cấp phép của CarStream.

## Hướng tái triển khai hợp lệ trong CarAsistant

1. Dùng AARE mã nguồn mở làm nền tảng AAP/USB độc lập, giữ nguyên giấy phép GPL và thông báo bản quyền.
2. Đối chiếu và phát triển riêng các adapter CarAsistant cho USB lifecycle, AAP session, hiển thị, input và phục hồi kết nối.
3. Xây dựng audio module độc lập dựa trên API Android được phép; phân biệt capture bằng MediaProjection/Playback Capture với capture đặc quyền. Không hứa thu được âm thanh từ ứng dụng đã chặn capture.
4. Dùng MediaSession thật của Android; không tạo media giả, không thêm silent-media fallback.
5. Accessibility/OCR chỉ được thêm với sự đồng ý rõ ràng của người dùng và quyền Android tương ứng.
6. Có thể phát hành CarAsistant không giới hạn thời gian sử dụng vì sản phẩm do dự án kiểm soát; không phụ thuộc trial/license backend của CarStream.

## Giới hạn bằng chứng

Phân tích hiện tại dựa trên cấu trúc ZIP, kích thước DEX/native/assets và chuỗi ký tự trong DEX. Chưa có báo cáo giải mã manifest đầy đủ, call graph, luồng runtime hay kiểm thử thiết bị. Vì vậy không suy diễn rằng tất cả các module đều hoạt động trên mọi ROM/đầu xe.
