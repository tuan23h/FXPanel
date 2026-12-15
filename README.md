# FX Trade Panel

Hệ thống quản lý lệnh MetaTrader 5 từ xa gồm 3 thành phần:

- **`server/`** — MT5 Bridge Server (Python + `MetaTrader5`, HTTP/SSE API xác thực `X-API-Key` + `HMAC-SHA256`, GUI quản lý VPS, tích hợp Telegram & Zalo Bot, bộ EA `.mq5`).
- **`WindowsClient/`** — Ứng dụng Windows WPF (.NET 9) hiển thị thông số lệnh Buy/Sell/PnL, tin tức kinh tế theo giờ Việt Nam, chế độ ghim nổi góc dưới bên phải màn hình, thu nhỏ khay hệ thống và đóng gói bằng Inno Setup.
- **`AndroidClient/`** — Ứng dụng Android (Kotlin) với bong bóng nổi điều khiển lệnh nhanh, đồng bộ trạng thái Bot & tài khoản MT5 theo thời gian thực.

## Cấu hình trước khi chạy

1. Sao chép `.env.example` thành `.env` (nếu dùng biến môi trường).
2. Trong `server/`, sao chép `vps_settings.example.json` thành `vps_settings.json` và `bridge_secrets.example.json` thành `bridge_secrets.json`, sau đó điền thông tin MT5 & API Key/HMAC Secret của bạn.
3. Không commit `.env`, `vps_settings.json`, `bridge_secrets.json` hoặc `AndroidClient/local.properties` lên Git.
