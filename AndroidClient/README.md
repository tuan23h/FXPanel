# Forex Home Assistant - Ứng Dụng Phím Nổi Điều Khiển Lệnh MT4/MT5 Trên Android

Ứng dụng Android dạng **Home Assistant / Phím ảo nổi (Floating Assistive Overlay)** hiển thị trực tiếp đè lên biểu đồ MetaTrader 4, MetaTrader 5, Exness hoặc bất kỳ ứng dụng nào khác để trader thực hiện thao tác đóng lệnh, chốt lời và dời Stop Loss/Take Profit siêu tốc.

---

## 📸 Giao Diện & Thiết Kế
Giao diện được thiết kế dạng **kính mờ trong suốt (Glassmorphism)** với bo góc mềm mại, độ trong suốt có thể tùy chỉnh từ 20% đến 100% để trader vừa quan sát nến/chart vừa thao tác lệnh nhanh chóng:

- **Bong bóng nổi (Home Assistant Bubble)**: Khi thu nhỏ, hiển thị icon tròn nhỏ gọn ở mép màn hình, tự động hít cạnh (snap-to-edge), chạm vào để bung toàn bộ bảng điều khiển.
- **Thanh tiêu đề kéo thả (Draggable Header)**: Cho phép kéo rê bảng điều khiển đến bất kỳ vị trí nào trên màn hình.
- **Nút thu nhỏ & đóng**: Dễ dàng chuyển đổi qua lại giữa bong bóng phím ảo và bảng điều khiển.

---

## 🎯 Chi Tiết 11 Chức Năng Trên Giao Diện

| Vị trí | Nút hiển thị | Màu sắc | Chức năng chi tiết |
| :--- | :--- | :--- | :--- |
| **Góc trái trên** | **Đóng Sell** | Hồng san hô (`#EF808C`) | Đóng toàn bộ các lệnh SELL đang mở |
| **Góc trái giữa** | **Đóng Sell+** | Đỏ đậm (`#C81427`) | Chỉ đóng các lệnh SELL đang có **lãi dương (Profit > 0)**, bảo toàn các lệnh đang âm hoặc giữ vị thế |
| **Góc trái 3** | **TP Sell** | Kính mờ viền xanh | Đặt/cập nhật nhanh Take Profit cho toàn bộ lệnh SELL (+30 pips hoặc tùy chỉnh) |
| **Góc trái dưới** | **SL Sell** | Kính mờ viền đỏ | Dời nhanh Stop Loss cho toàn bộ lệnh SELL về Hòa vốn (BE) hoặc khoảng pips an toàn |
| **Trung tâm** | **Đóng hết** | Vàng cam (`#FBA937`) | **Nút lớn 2 hàng**: Đóng tất cả mọi lệnh (cả BUY và SELL) ngay lập tức |
| **Trung tâm 3** | **Sửa TP** | Xanh dương (`#2F6DB5`) | Mở hộp thoại điều chỉnh Take Profit (chọn áp dụng cho Tất cả / BUY / SELL; chọn nhanh +10p, +20p, +30p, +50p hoặc nhập tùy ý, hoặc Xóa bỏ TP) |
| **Trung tâm dưới**| **Sửa SL** | Mận đỏ (`#9D2B3C`) | Mở hộp thoại điều chỉnh Stop Loss (chọn áp dụng cho Tất cả / BUY / SELL; dời về Hòa vốn BE, -15p, -25p, -40p hoặc nhập số pips, hoặc Xóa bỏ SL) |
| **Góc phải trên** | **Đóng Buy** | Xanh bạc hà (`#9FE09F`) | Đóng toàn bộ các lệnh BUY đang mở |
| **Góc phải giữa** | **Đóng Buy+** | Xanh ngọc lục bảo (`#28A037`)| Chỉ đóng các lệnh BUY đang có **lãi dương (Profit > 0)** |
| **Góc phải 3** | **TP Buy** | Kính mờ viền xanh | Đặt/cập nhật nhanh Take Profit cho toàn bộ lệnh BUY (+30 pips) |
| **Góc phải dưới** | **SL Buy** | Kính mờ viền đỏ | Dời nhanh Stop Loss cho toàn bộ lệnh BUY về Hòa vốn (BE) |

---

## ⚙️ Các Chế Độ Kết Nối & Tích Hợp

1. **Chế độ Mô Phỏng (Simulation Mode - Mặc định)**:
   - Tự động nạp danh sách lệnh giả lập (XAUUSD, EURUSD, GBPUSD, USDJPY) với tính toán lời/lỗ thời gian thực.
   - Thao tác các nút sẽ đóng lệnh, cập nhật số dư P/L, rung haptic và hiển thị thông báo phản hồi ngay lập tức.
   - Có nút **Reset lệnh** để thử nghiệm lại không giới hạn.

2. **Chế độ Telegram Bot**:
   - Tự động kết nối với bot Telegram từ cấu hình `.env` (`TELEGRAM_BOT_TOKEN`, `TELEGRAM_ALLOWED_USERS`).
   - Khi bấm các nút, ứng dụng tự động gửi lệnh tương ứng (`/close_all`, `/close_sell`, `/close_sell_profit`, `/close_buy`, `/modify_tp`, `/set_sl BE`,...) tới bot để điều khiển EA MetaTrader 5 trên máy chủ.

3. **Chế độ MT5 Webhook / REST Server**:
   - Gửi yêu cầu HTTP POST/GET trực tiếp đến máy chủ backend MT5 (FastAPI / Flask) trong mạng nội bộ hoặc qua domain.

---

## 🚀 Cài Đặt & Mở Trong Android Studio

1. **Mở dự án**:
   - Khởi động **Android Studio**.
   - Chọn **Open** và dẫn tới thư mục `D:\Workspace\Forex\Android`.
   - Android Studio sẽ tự động đồng bộ Gradle và nhận diện module `:app`.

2. **Cài đặt file APK trực tiếp**:
   - File APK đã được build sẵn tại:
     `D:\Workspace\Forex\Android\app\build\outputs\apk\debug\app-debug.apk`
   - Có thể cài vào điện thoại hoặc máy ảo Android qua lệnh:
     ```bash
     adb install app/build/outputs/apk/debug/app-debug.apk
     ```

3. **Cấp quyền hiển thị nổi**:
   - Mở ứng dụng, nhấn **Cấp quyền hiển thị trên ứng dụng khác (Overlay Permission)**.
   - Bật công tắc **Bật Trợ lý nổi**.
   - Bong bóng phím ảo xuất hiện trên màn hình, mở MT4/MT5 và trải nghiệm!
