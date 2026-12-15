# FX Trade Panel

Hệ thống quản lý lệnh MetaTrader 5 từ xa gồm 3 thành phần:

- **`server/`** — MT5 Bridge Server (Python + `MetaTrader5`, HTTP/SSE API xác thực `X-API-Key` + `HMAC-SHA256`, GUI quản lý VPS, tích hợp Telegram & Zalo Bot, bộ EA `.mq5`).
- **`WindowsClient/`** — Ứng dụng Windows WPF (.NET 9) hiển thị thông số lệnh Buy/Sell/PnL, tin tức kinh tế theo giờ Việt Nam, chế độ ghim nổi góc dưới bên phải màn hình, thu nhỏ khay hệ thống và đóng gói bằng Inno Setup.
- **`AndroidClient/`** — Ứng dụng Android (Kotlin) với bong bóng nổi điều khiển lệnh nhanh, đồng bộ trạng thái Bot & tài khoản MT5 theo thời gian thực.

## Cấu hình trước khi chạy

1. Sao chép `.env.example` thành `.env` (nếu dùng biến môi trường).
2. Trong `server/`, sao chép `vps_settings.example.json` thành `vps_settings.json` và `bridge_secrets.example.json` thành `bridge_secrets.json`, sau đó điền thông tin MT5 & API Key/HMAC Secret của bạn.
3. Không commit `.env`, `vps_settings.json`, `bridge_secrets.json` hoặc `AndroidClient/local.properties` lên Git.
Server VPS:
<img width="921" height="765" alt="image" src="https://github.com/user-attachments/assets/7b48306d-1f4f-4680-be20-5a39e057bfc4" />
Windows Client:
<img width="360" height="326" alt="image" src="https://github.com/user-attachments/assets/f1e6286a-ecfc-4805-bcf5-39b7f44c8459" />
<img width="1046" height="773" alt="image" src="https://github.com/user-attachments/assets/72738f96-e244-419f-832f-2afd31470bcb" />
Android Client:
<img width="1080" height="2400" alt="1797323871630_192841040652319013_8492506719427344467_69842b3c70c255ee71f51cfa246f1665" src="https://github.com/user-attachments/assets/b9a95dae-5b86-47b0-bf2f-2e10e89d00e6" />
