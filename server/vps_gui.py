import os
import sys
import socket
import subprocess
import tkinter as tk
from tkinter import ttk, messagebox, filedialog
from tkinter.scrolledtext import ScrolledText

import MetaTrader5 as mt5
import mt5_bridge_server as bridge

BG_DARK = "#0F1722"
BG_CARD = "#1A2332"
BG_INPUT = "#111824"
BORDER_SUBTLE = "#2B3A4E"
FG_WHITE = "#F8FAFC"
FG_MUTED = "#94A3B8"
ACCENT_BLUE = "#2F6DB5"
ACCENT_BLUE_HOVER = "#3B82F6"
ACCENT_GREEN = "#28A037"
ACCENT_GREEN_HOVER = "#22C55E"
ACCENT_RED = "#C81427"
ACCENT_RED_HOVER = "#EF4444"
ACCENT_ORANGE = "#F59E0B"
ACCENT_SLATE = "#334155"
ACCENT_SLATE_HOVER = "#475569"


def resource_path(relative_path: str) -> str:
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    return os.path.join(base, relative_path)


def get_local_ip():
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def draw_rounded_rect(canvas: tk.Canvas, x1, y1, x2, y2, r, **kwargs):
    points = [
        x1 + r, y1,
        x2 - r, y1,
        x2, y1, x2, y1 + r,
        x2, y2 - r,
        x2, y2, x2 - r, y2,
        x1 + r, y2,
        x1, y2, x1, y2 - r,
        x1, y1 + r,
        x1, y1,
    ]
    return canvas.create_polygon(points, smooth=True, **kwargs)


class RoundedButton(tk.Canvas):
    def __init__(
        self,
        parent,
        text: str,
        command=None,
        bg_color=ACCENT_BLUE,
        hover_color=ACCENT_BLUE_HOVER,
        fg_color=FG_WHITE,
        width=150,
        height=36,
        radius=10,
        font=("Segoe UI", 9, "bold"),
        parent_bg=BG_CARD,
    ):
        super().__init__(
            parent, width=width, height=height, bg=parent_bg,
            highlightthickness=0, cursor="hand2"
        )
        self.command = command
        self.bg_color = bg_color
        self.hover_color = hover_color
        self.fg_color = fg_color
        self.radius = radius
        self._enabled = True
        self._text = text
        self._font = font

        self._rect = draw_rounded_rect(self, 1, 1, width - 1, height - 1, radius, fill=bg_color, outline="")
        self._label = self.create_text(width / 2, height / 2, text=text, fill=fg_color, font=font)

        self.bind("<Enter>", lambda e: self._on_hover(True))
        self.bind("<Leave>", lambda e: self._on_hover(False))
        self.bind("<Button-1>", self._on_click)

    def _on_hover(self, entering: bool):
        if not self._enabled:
            return
        self.itemconfig(self._rect, fill=self.hover_color if entering else self.bg_color)

    def _on_click(self, _event):
        if self._enabled and self.command:
            self.command()

    def set_enabled(self, enabled: bool):
        self._enabled = enabled
        if enabled:
            self.configure(cursor="hand2")
            self.itemconfig(self._rect, fill=self.bg_color)
            self.itemconfig(self._label, fill=self.fg_color)
        else:
            self.configure(cursor="")
            self.itemconfig(self._rect, fill="#243040")
            self.itemconfig(self._label, fill="#64748B")


class ToggleSwitch(tk.Canvas):
    def __init__(self, parent, variable: tk.BooleanVar, parent_bg=BG_CARD, on_change=None):
        super().__init__(parent, width=48, height=24, bg=parent_bg, highlightthickness=0, cursor="hand2")
        self.var = variable
        self.on_change = on_change
        self.pill = draw_rounded_rect(self, 1, 1, 47, 23, 11, fill=ACCENT_SLATE, outline="")
        self.knob = self.create_oval(3, 3, 21, 21, fill=FG_WHITE, outline="")
        self.bind("<Button-1>", self._toggle)
        self.var.trace_add("write", lambda *_: self._redraw())
        self._redraw()

    def _toggle(self, _event=None):
        self.var.set(not self.var.get())
        if self.on_change:
            self.on_change(self.var.get())

    def _redraw(self):
        if self.var.get():
            self.itemconfig(self.pill, fill=ACCENT_GREEN)
            self.coords(self.knob, 27, 3, 45, 21)
        else:
            self.itemconfig(self.pill, fill=ACCENT_SLATE)
            self.coords(self.knob, 3, 3, 21, 21)


class VpsServerGui:
    def __init__(self, root: tk.Tk, auto_start: bool = False):
        self.root = root
        self.root.title("FX MT5 Bridge Server - VPS Control Panel")
        self.root.geometry("900x720")
        self.root.configure(bg=BG_DARK)
        self.root.minsize(800, 620)

        ico = resource_path("fx.ico")
        if os.path.exists(ico):
            try:
                self.root.iconbitmap(ico)
            except Exception:
                pass

        self.is_running = False
        self._configure_styles()
        self._build_ui()
        self._load_settings_to_form()
        self._refresh_secrets_display()

        bridge.set_log_callback(self._append_log_threadsafe)
        self._schedule_status_refresh()

        if auto_start:
            self.root.after(400, self.start_server)

        self.root.protocol("WM_DELETE_WINDOW", self._on_close)

    def _configure_styles(self):
        style = ttk.Style()
        style.theme_use("clam")
        style.configure("TNotebook", background=BG_DARK, borderwidth=0)
        style.configure("TNotebook.Tab", background=BG_CARD, foreground=FG_MUTED, padding=(16, 9), font=("Segoe UI", 10, "bold"), borderwidth=0)
        style.map("TNotebook.Tab", background=[("selected", ACCENT_BLUE)], foreground=[("selected", FG_WHITE)])
        style.configure("Dark.TFrame", background=BG_DARK)

    def _build_ui(self):
        header = tk.Frame(self.root, bg=BG_CARD, padx=18, pady=12)
        header.pack(fill="x")

        tk.Label(
            header, text="FX MT5 Bridge Server", bg=BG_CARD, fg=FG_WHITE,
            font=("Segoe UI", 15, "bold")
        ).pack(side="left")

        tk.Label(
            header, text="  •  VPS Control Panel", bg=BG_CARD, fg=FG_MUTED,
            font=("Segoe UI", 10)
        ).pack(side="left", pady=(3, 0))

        self.lbl_server_badge = tk.Label(
            header, text="● ĐANG DỪNG", bg=BG_CARD, fg=ACCENT_RED_HOVER,
            font=("Segoe UI", 11, "bold")
        )
        self.lbl_server_badge.pack(side="right")

        self.notebook = ttk.Notebook(self.root)
        self.notebook.pack(fill="both", expand=True, padx=14, pady=12)

        self.tab_dash = ttk.Frame(self.notebook, style="Dark.TFrame")
        self.tab_settings = ttk.Frame(self.notebook, style="Dark.TFrame")
        self.notebook.add(self.tab_dash, text="  Bảng điều khiển & Logs  ")
        self.notebook.add(self.tab_settings, text="  Cấu hình Hệ thống & Bot  ")

        self._build_dashboard_tab()
        self._build_settings_tab()

    def _build_dashboard_tab(self):
        card_status = tk.Frame(self.tab_dash, bg=BG_CARD, padx=16, pady=14, highlightbackground=BORDER_SUBTLE, highlightthickness=1)
        card_status.pack(fill="x", pady=(6, 10))

        self.lbl_listen_url = tk.Label(
            card_status, text=f"Địa chỉ kết nối App: http://{get_local_ip()}:{bridge.BRIDGE_PORT}",
            bg=BG_CARD, fg=ACCENT_ORANGE, font=("Segoe UI", 10, "bold")
        )
        self.lbl_listen_url.pack(anchor="w")

        self.lbl_mt5_info = tk.Label(
            card_status, text="MT5: Chưa kết nối", bg=BG_CARD, fg=FG_MUTED, font=("Segoe UI", 10)
        )
        self.lbl_mt5_info.pack(anchor="w", pady=(4, 0))

        btn_row = tk.Frame(card_status, bg=BG_CARD)
        btn_row.pack(fill="x", pady=(12, 0))

        self.btn_start = RoundedButton(
            btn_row, "▶ Khởi động", command=self.start_server,
            bg_color=ACCENT_GREEN, hover_color=ACCENT_GREEN_HOVER, width=130, height=36
        )
        self.btn_start.pack(side="left", padx=(0, 8))

        self.btn_stop = RoundedButton(
            btn_row, "■ Dừng", command=self.stop_server,
            bg_color=ACCENT_RED, hover_color=ACCENT_RED_HOVER, width=105, height=36
        )
        self.btn_stop.set_enabled(False)
        self.btn_stop.pack(side="left", padx=(0, 8))

        RoundedButton(
            btn_row, "↻ Khởi động lại", command=self.restart_server,
            bg_color=ACCENT_BLUE, hover_color=ACCENT_BLUE_HOVER, width=140, height=36
        ).pack(side="left", padx=(0, 8))

        RoundedButton(
            btn_row, "🔓 Mở Firewall", command=self.open_firewall_port,
            bg_color="#0F766E", hover_color="#14B8A6", width=125, height=36
        ).pack(side="left", padx=(0, 8))

        RoundedButton(
            btn_row, "✕ Gỡ Khởi Động", command=self.uninstall_windows_autostart,
            bg_color="#4E342E", hover_color="#6D4C41", width=130, height=36
        ).pack(side="right", padx=(8, 0))

        RoundedButton(
            btn_row, "⚙ Tự Khởi Động", command=self.install_windows_autostart,
            bg_color=ACCENT_SLATE, hover_color=ACCENT_SLATE_HOVER, width=135, height=36
        ).pack(side="right")

        # Security Secrets Card
        card_sec = tk.Frame(self.tab_dash, bg=BG_CARD, padx=16, pady=14, highlightbackground=BORDER_SUBTLE, highlightthickness=1)
        card_sec.pack(fill="x", pady=(0, 10))

        sec_top = tk.Frame(card_sec, bg=BG_CARD)
        sec_top.pack(fill="x")
        tk.Label(
            sec_top, text="Khóa Bảo mật Kết nối App Android:",
            bg=BG_CARD, fg=FG_WHITE, font=("Segoe UI", 10, "bold")
        ).pack(side="left")

        RoundedButton(
            sec_top, "Tạo lại Key mới", command=self._rotate_secrets,
            bg_color="#5D4037", hover_color="#795548", width=125, height=28, radius=8, font=("Segoe UI", 8, "bold")
        ).pack(side="right")

        self.var_api_key = tk.StringVar()
        self.var_hmac_secret = tk.StringVar()
        self._make_copy_row(card_sec, "API Key:", self.var_api_key)
        self._make_copy_row(card_sec, "HMAC Secret:", self.var_hmac_secret)

        # Logs Card
        card_logs = tk.Frame(self.tab_dash, bg=BG_CARD, padx=16, pady=12, highlightbackground=BORDER_SUBTLE, highlightthickness=1)
        card_logs.pack(fill="both", expand=True)

        tk.Label(
            card_logs, text="Nhật ký hoạt động (Server, MT5 & Bot):",
            bg=BG_CARD, fg=FG_WHITE, font=("Segoe UI", 10, "bold")
        ).pack(anchor="w", pady=(0, 6))

        self.txt_logs = ScrolledText(
            card_logs, bg=BG_INPUT, fg="#CBD5E1", insertbackground=FG_WHITE,
            font=("Consolas", 9), relief="flat", height=11, state="disabled", padx=8, pady=8
        )
        self.txt_logs.pack(fill="both", expand=True)

    def _make_copy_row(self, parent, label_text, str_var):
        row = tk.Frame(parent, bg=BG_CARD)
        row.pack(fill="x", pady=(8, 0))
        tk.Label(row, text=label_text, width=13, anchor="w", bg=BG_CARD, fg=FG_MUTED, font=("Segoe UI", 9)).pack(side="left")
        entry = tk.Entry(
            row, textvariable=str_var, bg=BG_INPUT, fg=FG_WHITE, readonlybackground=BG_INPUT,
            relief="flat", font=("Consolas", 9), state="readonly",
            highlightbackground=BORDER_SUBTLE, highlightthickness=1
        )
        entry.pack(side="left", fill="x", expand=True, padx=(4, 8), ipady=5)
        RoundedButton(
            row, "Copy", command=lambda: self._copy_to_clipboard(str_var.get()),
            bg_color=ACCENT_BLUE, hover_color=ACCENT_BLUE_HOVER, width=72, height=28, radius=8, font=("Segoe UI", 8, "bold")
        ).pack(side="right")

    def _build_settings_tab(self):
        canvas = tk.Canvas(self.tab_settings, bg=BG_DARK, highlightthickness=0)
        scrollbar = ttk.Scrollbar(self.tab_settings, orient="vertical", command=canvas.yview)
        scroll_frame = tk.Frame(canvas, bg=BG_DARK)

        scroll_frame.bind("<Configure>", lambda e: canvas.configure(scrollregion=canvas.bbox("all")))
        canvas.create_window((0, 0), window=scroll_frame, anchor="nw")
        canvas.configure(yscrollcommand=scrollbar.set)

        canvas.pack(side="left", fill="both", expand=True, pady=6)
        scrollbar.pack(side="right", fill="y")

        self.vars = {}

        # Section 1: MT5
        sec_mt5 = self._create_section(scroll_frame, "1. Cấu hình MetaTrader 5")
        self._add_file_field(sec_mt5, "mt5_path", "Đường dẫn terminal64.exe:")
        self._add_text_field(sec_mt5, "mt5_login", "MT5 Login ID (Trống nếu đã đăng nhập sẵn):")
        self._add_text_field(sec_mt5, "mt5_password", "MT5 Password (Trống nếu đã đăng nhập sẵn):", show="*")
        self._add_text_field(sec_mt5, "mt5_server", "MT5 Server (VD: Exness-MT5Real25):")
        self._add_toggle_field(sec_mt5, "auto_launch_mt5", "Tự động mở MT5 Terminal nếu chưa chạy")

        # Section 2: Server & Security
        sec_srv = self._create_section(scroll_frame, "2. Cấu hình Server & Bảo mật")
        self._add_text_field(sec_srv, "bridge_port", "Cổng Server (BRIDGE_PORT, mặc định 8000):")
        self._add_toggle_field(sec_srv, "require_hmac", "Bắt buộc ký xác thực HMAC-SHA256 (Khuyên dùng)")
        self._add_text_field(sec_srv, "allowed_ips", "Giới hạn IP truy cập (cách nhau dấu phẩy, trống = tất cả):")
        self._add_text_field(sec_srv, "ssl_cert_file", "File SSL Cert (HTTPS tùy chọn):")
        self._add_text_field(sec_srv, "ssl_key_file", "File SSL Key (HTTPS tùy chọn):")

        # Section 3: Trading Defaults
        sec_trd = self._create_section(scroll_frame, "3. Thông số Giao dịch & Chỉ báo Mặc định")
        self._add_text_field(sec_trd, "signal_symbol", "Cặp tiền mặc định (VD: XAUUSDc):")
        self._add_text_field(sec_trd, "default_tp_pips", "TP nhanh mặc định (Pips):")
        self._add_text_field(sec_trd, "default_sl_pips", "SL mặc định (Pips):")
        self._add_toggle_field(sec_trd, "default_sl_be", "SL nhanh mặc định dời về Hòa vốn (BE)")
        self._add_text_field(sec_trd, "deviation", "Độ trượt giá tối đa (Points):")
        self._add_text_field(sec_trd, "magic", "Magic Number:")
        self._add_text_field(sec_trd, "comment", "Order Comment:")

        # Section 4: Telegram & Zalo Bot Notifications
        sec_bot = self._create_section(scroll_frame, "4. Cấu hình Bot Thông báo Telegram & Zalo")
        self._add_toggle_field(sec_bot, "telegram_enabled", "Bật thông báo qua Telegram Bot")
        self._add_text_field(sec_bot, "telegram_bot_token", "Telegram Bot Token (@BotFather):")
        self._add_text_field(sec_bot, "telegram_allowed_users", "Telegram Chat IDs (cách nhau dấu phẩy):")

        tg_btn_row = tk.Frame(sec_bot, bg=BG_CARD)
        tg_btn_row.pack(fill="x", pady=(4, 10))
        RoundedButton(
            tg_btn_row, "Test gửi Telegram", command=self._test_telegram,
            bg_color=ACCENT_BLUE, hover_color=ACCENT_BLUE_HOVER, width=155, height=30, radius=8, font=("Segoe UI", 8, "bold")
        ).pack(side="right")

        self._add_toggle_field(sec_bot, "zalo_enabled", "Bật thông báo qua Zalo Bot")
        self._add_text_field(sec_bot, "zalo_bot_token", "Zalo Bot Token (bot.zaloplatforms.com):")
        self._add_text_field(sec_bot, "zalo_allowed_users", "Zalo User IDs (cách nhau dấu phẩy):")

        zl_btn_row = tk.Frame(sec_bot, bg=BG_CARD)
        zl_btn_row.pack(fill="x", pady=(4, 2))
        RoundedButton(
            zl_btn_row, "Test gửi Zalo", command=self._test_zalo,
            bg_color=ACCENT_BLUE, hover_color=ACCENT_BLUE_HOVER, width=155, height=30, radius=8, font=("Segoe UI", 8, "bold")
        ).pack(side="right")
        RoundedButton(
            zl_btn_row, "🔍 Hướng dẫn lấy ID", command=self._show_zalo_id_help,
            bg_color=ACCENT_SLATE, hover_color=ACCENT_SLATE_HOVER, width=155, height=30, radius=8, font=("Segoe UI", 8, "bold")
        ).pack(side="right", padx=(0, 8))

        save_wrap = tk.Frame(scroll_frame, bg=BG_DARK)
        save_wrap.pack(fill="x", padx=10, pady=14)
        RoundedButton(
            save_wrap, "💾 Lưu Cấu hình & Áp dụng Ngay", command=self._save_settings_from_form,
            bg_color=ACCENT_GREEN, hover_color=ACCENT_GREEN_HOVER, width=820, height=42, radius=10,
            font=("Segoe UI", 10, "bold"), parent_bg=BG_DARK
        ).pack(fill="x")

    def _create_section(self, parent, title):
        frame = tk.Frame(parent, bg=BG_CARD, padx=16, pady=12, highlightbackground=BORDER_SUBTLE, highlightthickness=1)
        frame.pack(fill="x", padx=10, pady=6)
        tk.Label(frame, text=title, bg=BG_CARD, fg=ACCENT_ORANGE, font=("Segoe UI", 11, "bold")).pack(anchor="w", pady=(0, 8))
        return frame

    def _add_text_field(self, parent, key, label, show=None):
        row = tk.Frame(parent, bg=BG_CARD)
        row.pack(fill="x", pady=4)
        tk.Label(row, text=label, width=42, anchor="w", bg=BG_CARD, fg=FG_WHITE, font=("Segoe UI", 9)).pack(side="left")
        var = tk.StringVar()
        self.vars[key] = var
        entry = tk.Entry(
            row, textvariable=var, width=38, bg=BG_INPUT, fg=FG_WHITE,
            insertbackground=FG_WHITE, relief="flat", show=show or "",
            highlightbackground=BORDER_SUBTLE, highlightthickness=1
        )
        entry.pack(side="left", fill="x", expand=True, ipady=5)

    def _add_file_field(self, parent, key, label):
        row = tk.Frame(parent, bg=BG_CARD)
        row.pack(fill="x", pady=4)
        tk.Label(row, text=label, width=42, anchor="w", bg=BG_CARD, fg=FG_WHITE, font=("Segoe UI", 9)).pack(side="left")
        var = tk.StringVar()
        self.vars[key] = var
        tk.Entry(
            row, textvariable=var, width=30, bg=BG_INPUT, fg=FG_WHITE,
            insertbackground=FG_WHITE, relief="flat",
            highlightbackground=BORDER_SUBTLE, highlightthickness=1
        ).pack(side="left", fill="x", expand=True, ipady=5)
        RoundedButton(
            row, "Chọn...", command=lambda: self._browse_file(var),
            bg_color=ACCENT_BLUE, hover_color=ACCENT_BLUE_HOVER, width=70, height=28, radius=8, font=("Segoe UI", 8, "bold")
        ).pack(side="right", padx=(8, 0))

    def _add_toggle_field(self, parent, key, label):
        row = tk.Frame(parent, bg=BG_CARD)
        row.pack(fill="x", pady=5)
        tk.Label(row, text=label, anchor="w", bg=BG_CARD, fg=FG_WHITE, font=("Segoe UI", 9)).pack(side="left")
        var = tk.BooleanVar()
        self.vars[key] = var
        ToggleSwitch(row, var, parent_bg=BG_CARD).pack(side="right")

    def _browse_file(self, var):
        path = filedialog.askopenfilename(filetypes=[("Executable", "*.exe"), ("All files", "*.*")])
        if path:
            var.set(path)

    def _load_settings_to_form(self):
        s = bridge.VPS_SETTINGS
        for key, var in self.vars.items():
            val = s.get(key, "")
            if isinstance(var, tk.BooleanVar):
                var.set(bool(val))
            else:
                var.set(str(val))

    def _collect_settings_dict(self):
        return {
            "mt5_path": self.vars["mt5_path"].get().strip(),
            "mt5_login": self.vars["mt5_login"].get().strip(),
            "mt5_password": self.vars["mt5_password"].get(),
            "mt5_server": self.vars["mt5_server"].get().strip(),
            "bridge_port": int(self.vars["bridge_port"].get().strip() or 8000),
            "auto_launch_mt5": bool(self.vars["auto_launch_mt5"].get()),
            "require_hmac": bool(self.vars["require_hmac"].get()),
            "allowed_ips": self.vars["allowed_ips"].get().strip(),
            "ssl_cert_file": self.vars["ssl_cert_file"].get().strip(),
            "ssl_key_file": self.vars["ssl_key_file"].get().strip(),
            "signal_symbol": self.vars["signal_symbol"].get().strip() or "XAUUSDc",
            "default_tp_pips": float(self.vars["default_tp_pips"].get().strip() or 30.0),
            "default_sl_pips": float(self.vars["default_sl_pips"].get().strip() or 25.0),
            "default_sl_be": bool(self.vars["default_sl_be"].get()),
            "deviation": int(self.vars["deviation"].get().strip() or 20),
            "magic": int(self.vars["magic"].get().strip() or 100000),
            "comment": self.vars["comment"].get().strip() or "ForexAssistant",
            "telegram_enabled": bool(self.vars["telegram_enabled"].get()),
            "telegram_bot_token": self.vars["telegram_bot_token"].get().strip(),
            "telegram_allowed_users": self.vars["telegram_allowed_users"].get().strip(),
            "zalo_enabled": bool(self.vars["zalo_enabled"].get()),
            "zalo_bot_token": self.vars["zalo_bot_token"].get().strip(),
            "zalo_allowed_users": self.vars["zalo_allowed_users"].get().strip(),
        }

    def _save_settings_from_form(self):
        try:
            new_cfg = self._collect_settings_dict()
        except ValueError as e:
            messagebox.showerror("Lỗi nhập liệu", f"Vui lòng kiểm tra lại giá trị số: {e}")
            return

        bridge.apply_vps_settings(new_cfg)
        self.lbl_listen_url.config(text=f"Địa chỉ kết nối App: http://{get_local_ip()}:{bridge.BRIDGE_PORT}")
        if self.is_running:
            self.restart_server()
        messagebox.showinfo("Thành công", "Đã lưu cấu hình vào vps_settings.json và áp dụng!")

    def _test_telegram(self):
        try:
            bridge.apply_vps_settings(self._collect_settings_dict())
        except Exception:
            pass
        ok, msg = bridge.send_telegram_notify("✅ Kiểm tra kết nối Telegram Bot từ FX VPS Server thành công!")
        messagebox.showinfo("Telegram Test", msg) if ok else messagebox.showwarning("Telegram Test", msg)

    def _test_zalo(self):
        try:
            bridge.apply_vps_settings(self._collect_settings_dict())
        except Exception:
            pass
        ok, msg = bridge.send_zalo_notify("✅ Kiểm tra kết nối Zalo Bot từ FX VPS Server thành công!")
        messagebox.showinfo("Zalo Test", msg) if ok else messagebox.showwarning("Zalo Test", msg)

    def _show_zalo_id_help(self):
        messagebox.showinfo(
            "Cách lấy Zalo Chat ID",
            "1. Bật công tắc 'Bật thông báo qua Zalo Bot' và nhập Zalo Bot Token.\n"
            "2. Bấm 'Lưu Cấu hình & Áp dụng Ngay' rồi 'Khởi động Server'.\n"
            "3. Dùng Zalo trên điện thoại nhắn '/id' cho Bot.\n"
            "4. Bot sẽ trả lời lại chính xác Zalo Chat ID của bạn (đồng thời hiện trong tab Logs)!"
        )

    def _refresh_secrets_display(self):
        self.var_api_key.set(bridge.BRIDGE_SECRETS.get("api_key", ""))
        self.var_hmac_secret.set(bridge.BRIDGE_SECRETS.get("hmac_secret", ""))

    def _rotate_secrets(self):
        if messagebox.askyesno("Xác nhận", "Tạo lại API Key và HMAC Secret mới? Các app đang kết nối sẽ cần nhập lại key mới."):
            bridge.regenerate_secrets()
            self._refresh_secrets_display()
            bridge.log_msg("[!] Đã tạo mới API Key và HMAC Secret.")

    def _copy_to_clipboard(self, text):
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        bridge.log_msg("[*] Đã sao chép vào Clipboard.")

    def start_server(self):
        if self.is_running:
            return
        try:
            bridge.start_bridge_server(blocking=False)
            self.is_running = True
            self.lbl_server_badge.config(text="● ĐANG CHẠY", fg=ACCENT_GREEN_HOVER)
            self.btn_start.set_enabled(False)
            self.btn_stop.set_enabled(True)
        except Exception as e:
            messagebox.showerror("Lỗi khởi động", str(e))

    def stop_server(self):
        if not self.is_running:
            return
        bridge.stop_bridge_server()
        self.is_running = False
        self.lbl_server_badge.config(text="● ĐÃ DỪNG", fg=ACCENT_RED_HOVER)
        self.btn_start.set_enabled(True)
        self.btn_stop.set_enabled(False)

    def restart_server(self):
        self.stop_server()
        self.root.after(400, self.start_server)

    def open_firewall_port(self):
        port = bridge.BRIDGE_PORT
        rule_name = f"FX_VPS_Server_{port}"
        try:
            subprocess.run(
                [
                    "netsh", "advfirewall", "firewall", "add", "rule",
                    f"name={rule_name}", "dir=in", "action=allow",
                    "protocol=TCP", f"localport={port}"
                ],
                check=True, capture_output=True, text=True
            )
            bridge.log_msg(f"[+] Đã mở Windows Firewall Inbound TCP Port {port}")
            messagebox.showinfo("Thành công", f"Đã mở cổng TCP {port} trên Windows Firewall!\nLưu ý: Nếu VPS dùng Cloud Security Group (AWS/Vultr/Viettel...), hãy mở thêm cổng {port} trên trang quản trị VPS.")
        except Exception as e:
            messagebox.showwarning("Cần quyền Admin", f"Không thể mở Firewall tự động (cần chạy Run as Administrator): {e}\nLệnh thủ công:\nnetsh advfirewall firewall add rule name=\"{rule_name}\" dir=in action=allow protocol=TCP localport={port}")

    def install_windows_autostart(self):
        exe_path = sys.executable if getattr(sys, "frozen", False) else os.path.abspath(__file__)
        cmd_target = f'"{exe_path}" --autostart' if getattr(sys, "frozen", False) else f'"{sys.executable}" "{exe_path}" --autostart'
        try:
            subprocess.run(
                ["schtasks", "/Create", "/TN", "ForexAssistant_VPS_Server", "/TR", cmd_target, "/SC", "ONLOGON", "/RL", "HIGHEST", "/F"],
                check=True, capture_output=True, text=True
            )
            messagebox.showinfo("Thành công", "Đã đăng ký tự khởi động cùng Windows (Task Scheduler)!")
        except Exception:
            # Fallback to Startup folder (works WITHOUT Admin rights!)
            try:
                startup_dir = os.path.join(os.environ.get("APPDATA", ""), r"Microsoft\Windows\Start Menu\Programs\Startup")
                bat_path = os.path.join(startup_dir, "FX_VPS_Server_Autostart.bat")
                with open(bat_path, "w", encoding="utf-8") as f:
                    f.write(f'@echo off\nstart "" {cmd_target}\n')
                messagebox.showinfo("Thành công", "Đã cài tự khởi động vào thư mục Startup (không cần quyền Admin)!")
            except Exception as e2:
                messagebox.showwarning("Lỗi", f"Không thể cài tự khởi động: {e2}")

    def uninstall_windows_autostart(self):
        removed = False
        try:
            subprocess.run(["schtasks", "/Delete", "/TN", "ForexAssistant_VPS_Server", "/F"], check=True, capture_output=True, text=True)
            removed = True
        except Exception:
            pass
        startup_bat = os.path.join(os.environ.get("APPDATA", ""), r"Microsoft\Windows\Start Menu\Programs\Startup\FX_VPS_Server_Autostart.bat")
        if os.path.exists(startup_bat):
            try:
                os.remove(startup_bat)
                removed = True
            except Exception:
                pass
        if removed:
            messagebox.showinfo("Thành công", "Đã gỡ bỏ chế độ tự khởi động cùng Windows!")
        else:
            messagebox.showinfo("Thông báo", "Chưa có tác vụ tự khởi động nào được cài đặt.")

    def _schedule_status_refresh(self):
        if self.is_running:
            acc = mt5.account_info()
            if acc:
                self.lbl_mt5_info.config(
                    text=f"MT5: Đã kết nối {acc.server} (#{acc.login})  |  Số dư: {acc.balance:.2f} {acc.currency}  |  Equity: {acc.equity:.2f}",
                    fg="#86EFAC"
                )
            else:
                self.lbl_mt5_info.config(text="MT5: Đang chờ kết nối Terminal...", fg=ACCENT_ORANGE)
        else:
            self.lbl_mt5_info.config(text="MT5: Server đang dừng", fg=FG_MUTED)
        self.root.after(2000, self._schedule_status_refresh)

    def _append_log_threadsafe(self, line: str):
        self.root.after(0, lambda: self._append_log(line))

    def _append_log(self, line: str):
        self.txt_logs.config(state="normal")
        self.txt_logs.insert("end", line + "\n")
        self.txt_logs.see("end")
        self.txt_logs.config(state="disabled")

    def _on_close(self):
        if self.is_running:
            self.stop_server()
        self.root.destroy()


if __name__ == "__main__":
    auto = "--autostart" in sys.argv
    root = tk.Tk()
    app = VpsServerGui(root, auto_start=auto)
    root.mainloop()
