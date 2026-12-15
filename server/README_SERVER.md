# Hướng Dẫn Cài Đặt & Đóng Gói VPS Server (Giao Diện Desktop)

Thư mục `server/` chứa toàn bộ mã nguồn phần mềm chạy trên máy chủ VPS Windows có cài MetaTrader 5.

## 1. Chạy Giao Diện Quản Lý Trên VPS (`vps_gui.py`)
1. Chạy `start_mt5_bridge.bat` (hoặc chạy trực tiếp `FX_VPS_Server.exe` sau khi đóng gói).
2. Trên giao diện:
   - Tab **Cấu hình Hệ thống (Thay .env)**: Nhập toàn bộ thông số (`MT5_PATH`, `MT5_LOGIN`, `MT5_PASSWORD`, `MT5_SERVER`, `BRIDGE_PORT`, `SIGNAL_SYMBOL=XAUUSDc`, `DEFAULT_TP_PIPS`, `DEFAULT_SL_PIPS`, v.v.) và bấm **Lưu Cấu hình & Áp dụng Ngay**. Toàn bộ cấu hình được lưu vào `vps_settings.json` (không cần chỉnh tay file `.env` nữa).
   - Tab **Bảng điều khiển & Logs**: Bấm **▶ Khởi động Server**, sao chép **API Key** và **HMAC Secret** để nhập vào ứng dụng Android.

## 2. Đóng Gói Thành File `.exe` Độc Lập Cho Các VPS Khác
1. Trên máy có cài Python 3.10+ và thư viện `MetaTrader5`, chạy `build_windows_exe.bat`.
2. Script sẽ tự cài PyInstaller (nếu chưa có) và đóng gói thành 1 file duy nhất:
   `server\dist\FX_VPS_Server.exe`
3. Bạn chỉ cần **copy file `FX_VPS_Server.exe` sang bất kỳ VPS Windows nào** (không cần cài Python trên VPS mới) và mở lên để cấu hình và chạy ngay!

## 3. Tự Động Khởi Động Khi VPS Tắt Đột Ngột
- Bấm nút **⚙ Cài Tự Khởi Động Windows** ngay trên giao diện phần mềm, hoặc chạy `install_autostart.bat` với quyền **Run as Administrator**.
- Hoặc chạy `watchdog_bridge.bat` để tự động khởi động lại sau 3 giây nếu tiến trình bị tắt đột ngột.

## 4. Cài Đặt EA SuperTrend & Trend Ngắn Hạn Trên MT5
1. Copy `server/MT5_EA/SuperTrend_ShortTrend_Notifier.mq5` vào `MQL5/Experts/` trong MT5 Data Folder và Compile (`F7`).
2. Trong MT5 vào **Tools → Options → Expert Advisors**, tích **Allow WebRequest for listed URL** và thêm `http://127.0.0.1:8000`.
3. Kéo EA lên chart (`XAUUSDc`), nhập `InpApiKey` từ giao diện Server. Khi bạn đổi khung thời gian trên app Android, EA sẽ tự động đồng bộ theo.

## 5. Cài Đặt CopyTrade Nội Bộ Trên Cùng 1 VPS (`FILE_COMMON`)
1. **Trên MT5 Master (Vantage)**: Copy `server/MT5_EA/Copier_Master_Sender.mq5` vào `MQL5/Experts/`, Compile (`F7`) và kéo lên 1 chart bất kỳ (`InpMagicFilter = 888`).
2. **Trên MT5 Slave (Exness 1000 USC)**: Copy `server/MT5_EA/Copier_Slave_Receiver.mq5` vào `MQL5/Experts/`, Compile (`F7`) và kéo lên chart `XAUUSDc`:
   - `InpSymbolMap = XAUUSD.sc=XAUUSDc`
   - `InpLotMultiplier = 0.10` (chia 10: `0.10 → 0.01`, `0.29 → 0.03`...)
   - `InpMaxFloatingLossUSC = 500.0` (cắt lỗ bảo vệ rổ ở mức `-500 USC`)
3. Bật **Algo Trading** ở cả 2 MT5. Tốc độ đồng bộ mặc định `100ms`.
