import os
import sys
import ssl
import hmac
import json
import time
import math
import ctypes
import hashlib
import secrets
import subprocess
import threading
import urllib.request
from datetime import datetime
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs
import MetaTrader5 as mt5

if getattr(sys, "frozen", False):
    SERVER_DIR = os.path.dirname(sys.executable)
else:
    SERVER_DIR = os.path.dirname(os.path.abspath(__file__))
ROOT_DIR = os.path.dirname(SERVER_DIR)
ENV_FILE = os.path.join(SERVER_DIR, ".env")
if not os.path.exists(ENV_FILE):
    ENV_FILE = os.path.join(ROOT_DIR, ".env")

CONFIG_FILE = os.path.join(SERVER_DIR, "bridge_config.json")
SECRETS_FILE = os.path.join(SERVER_DIR, "bridge_secrets.json")
SIGNAL_CONFIG_FILE = os.path.join(SERVER_DIR, "signal_config.json")
BOT_STATE_FILE = os.path.join(SERVER_DIR, "bot_state.json")
VPS_SETTINGS_FILE = os.path.join(SERVER_DIR, "vps_settings.json")

env_config = {}
if os.path.exists(ENV_FILE):
    with open(ENV_FILE, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, v = line.split("=", 1)
                env_config[k.strip()] = v.strip()


def load_vps_settings():
    defaults = {
        "mt5_path": env_config.get("MT5_PATH", r"C:\Program Files\MetaTrader 5\terminal64.exe"),
        "mt5_login": env_config.get("MT5_LOGIN", ""),
        "mt5_password": env_config.get("MT5_PASSWORD", ""),
        "mt5_server": env_config.get("MT5_SERVER", ""),
        "bridge_port": int(env_config.get("BRIDGE_PORT", "8000")) if str(env_config.get("BRIDGE_PORT", "8000")).isdigit() else 8000,
        "auto_launch_mt5": env_config.get("AUTO_LAUNCH_MT5", "true").lower() == "true",
        "require_hmac": env_config.get("REQUIRE_HMAC", "true").lower() == "true",
        "allowed_ips": env_config.get("ALLOWED_IPS", ""),
        "ssl_cert_file": env_config.get("SSL_CERT_FILE", "").strip(),
        "ssl_key_file": env_config.get("SSL_KEY_FILE", "").strip(),
        "signal_symbol": env_config.get("SIGNAL_SYMBOL", "XAUUSDc"),
        "default_tp_pips": float(env_config.get("DEFAULT_TP_PIPS", 30.0)),
        "default_sl_pips": float(env_config.get("DEFAULT_SL_PIPS", 25.0)),
        "default_sl_be": env_config.get("DEFAULT_SL_BE", "true").lower() == "true",
        "deviation": int(env_config.get("MT5_DEVIATION", 20)),
        "magic": int(env_config.get("MT5_MAGIC", 100000)),
        "comment": env_config.get("MT5_COMMENT", "FXTradePanel"),
        "telegram_enabled": bool(env_config.get("TELEGRAM_BOT_TOKEN", "").strip() and "YOUR_" not in env_config.get("TELEGRAM_BOT_TOKEN", "")),
        "telegram_bot_token": env_config.get("TELEGRAM_BOT_TOKEN", ""),
        "telegram_allowed_users": env_config.get("TELEGRAM_ALLOWED_USERS", ""),
        "zalo_enabled": bool(env_config.get("ZALO_BOT_TOKEN", "").strip() and "YOUR_" not in env_config.get("ZALO_BOT_TOKEN", "")),
        "zalo_bot_token": env_config.get("ZALO_BOT_TOKEN", ""),
        "zalo_allowed_users": env_config.get("ZALO_ALLOWED_USERS", ""),
    }
    if os.path.exists(VPS_SETTINGS_FILE):
        try:
            with open(VPS_SETTINGS_FILE, "r", encoding="utf-8") as f:
                saved = json.load(f)
                if isinstance(saved, dict):
                    defaults.update(saved)
        except Exception:
            pass
    else:
        try:
            with open(VPS_SETTINGS_FILE, "w", encoding="utf-8") as f:
                json.dump(defaults, f, indent=2, ensure_ascii=False)
        except Exception:
            pass
    return defaults


VPS_SETTINGS = load_vps_settings()

MT5_PATH = VPS_SETTINGS["mt5_path"]
MT5_LOGIN = int(VPS_SETTINGS["mt5_login"]) if str(VPS_SETTINGS["mt5_login"]).isdigit() else None
MT5_PASSWORD = VPS_SETTINGS["mt5_password"]
MT5_SERVER = VPS_SETTINGS["mt5_server"]
BRIDGE_PORT = int(VPS_SETTINGS["bridge_port"])
AUTO_LAUNCH_MT5 = bool(VPS_SETTINGS["auto_launch_mt5"])
ALLOWED_IPS = {ip.strip() for ip in str(VPS_SETTINGS["allowed_ips"]).split(",") if ip.strip()}
SSL_CERT_FILE = str(VPS_SETTINGS["ssl_cert_file"]).strip()
SSL_KEY_FILE = str(VPS_SETTINGS["ssl_key_file"]).strip()


def load_or_create_secrets():
    data = {}
    if os.path.exists(SECRETS_FILE):
        try:
            with open(SECRETS_FILE, "r", encoding="utf-8") as f:
                data = json.load(f)
        except Exception:
            data = {}

    env_key = env_config.get("BRIDGE_API_KEY", "").strip()
    env_hmac = env_config.get("BRIDGE_HMAC_SECRET", "").strip()

    changed = False
    if env_key:
        data["api_key"] = env_key
    elif not data.get("api_key"):
        data["api_key"] = secrets.token_urlsafe(24)
        changed = True

    if env_hmac:
        data["hmac_secret"] = env_hmac
    elif not data.get("hmac_secret"):
        data["hmac_secret"] = secrets.token_hex(32)
        changed = True

    if "require_hmac" not in data:
        data["require_hmac"] = env_config.get("REQUIRE_HMAC", "true").lower() == "true"
        changed = True

    if changed or not os.path.exists(SECRETS_FILE):
        with open(SECRETS_FILE, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2)
    return data


BRIDGE_SECRETS = load_or_create_secrets()

DEFAULT_CONFIG = {
    "default_tp_pips": float(env_config.get("DEFAULT_TP_PIPS", 30.0)),
    "default_sl_pips": float(env_config.get("DEFAULT_SL_PIPS", 25.0)),
    "default_sl_be": env_config.get("DEFAULT_SL_BE", "true").lower() == "true",
    "deviation": int(env_config.get("MT5_DEVIATION", 20)),
    "magic": int(env_config.get("MT5_MAGIC", 100000)),
    "comment": env_config.get("MT5_COMMENT", "ForexAssistant"),
}

DEFAULT_SIGNAL_CONFIG = {
    "symbol": env_config.get("SIGNAL_SYMBOL", "XAUUSDc"),
    "supertrend_tf": "M15",
    "short_trend_tf": "M5",
    "atr_period": 10,
    "atr_multiplier": 3.0,
    "fast_ema": 9,
    "slow_ema": 21,
    "adx_period": 14,
    "min_adx": 20.0,
    "confirm_closed_bar": True,
    "min_consecutive_bars": 2,
}

DEFAULT_BOT_STATE = {
    "bot_enabled": True,
    "schedule_enabled": False,
    "start_time": "08:00",
    "stop_time": "22:30",
    "auto_pause_on_sideway": False,
}

config_lock = threading.Lock()
news_lock = threading.Lock()
auth_lock = threading.Lock()
signal_lock = threading.Lock()
bot_lock = threading.Lock()

news_cache = {"timestamp": 0, "items": []}
auth_failures = {}  # ip -> {"count": int, "blocked_until": float}
seen_nonces = {}    # nonce -> expires_at
last_mt5_retry = 0.0

ea_signal_state = {
    "updated_at": 0,
    "symbol": DEFAULT_SIGNAL_CONFIG["symbol"],
    "supertrend": "SIDEWAY",
    "short_trend": "SIDEWAY",
    "recommendation": "STOP_TRADING",
    "reason": "Chưa có tín hiệu từ EA",
    "adx": 0.0,
    "atr": 0.0,
    "source": "BRIDGE_CALC",
}


def load_json_file(path, defaults):
    cfg = dict(defaults)
    if os.path.exists(path):
        try:
            with open(path, "r", encoding="utf-8") as f:
                saved = json.load(f)
                if isinstance(saved, dict):
                    cfg.update(saved)
        except Exception:
            pass
    return cfg


def save_json_file(path, data):
    try:
        with open(path, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2, ensure_ascii=False)
    except Exception as e:
        print(f"[-] Không thể lưu {path}: {e}")


BRIDGE_CONFIG = load_json_file(CONFIG_FILE, DEFAULT_CONFIG)
SIGNAL_CONFIG = load_json_file(SIGNAL_CONFIG_FILE, DEFAULT_SIGNAL_CONFIG)
BOT_STATE = load_json_file(BOT_STATE_FILE, DEFAULT_BOT_STATE)


def init_mt5(allow_launch=True):
    if not mt5.initialize(path=MT5_PATH):
        if allow_launch and AUTO_LAUNCH_MT5 and os.path.exists(MT5_PATH):
            try:
                print("[*] Đang thử khởi động MT5 Terminal...")
                subprocess.Popen([MT5_PATH])
                time.sleep(5)
                mt5.initialize(path=MT5_PATH)
            except Exception as e:
                print(f"[-] Không thể khởi động MT5: {e}")
        if mt5.terminal_info() is None:
            return False

    if MT5_LOGIN and MT5_PASSWORD:
        authorized = mt5.login(MT5_LOGIN, password=MT5_PASSWORD, server=MT5_SERVER)
        if not authorized:
            return False
    return True


def ensure_mt5_connected():
    global last_mt5_retry
    acc = mt5.account_info()
    if acc is not None:
        return acc
    now = time.time()
    if now - last_mt5_retry >= 10:
        last_mt5_retry = now
        init_mt5(allow_launch=False)
        return mt5.account_info()
    return None


def tf_str_to_mt5(tf_str):
    mapping = {
        "M1": mt5.TIMEFRAME_M1,
        "M5": mt5.TIMEFRAME_M5,
        "M15": mt5.TIMEFRAME_M15,
        "M30": mt5.TIMEFRAME_M30,
        "H1": mt5.TIMEFRAME_H1,
        "H4": mt5.TIMEFRAME_H4,
        "D1": mt5.TIMEFRAME_D1,
    }
    return mapping.get(str(tf_str).upper(), mt5.TIMEFRAME_M15)


def compute_ema(values, period):
    if not values or period <= 1:
        return list(values)
    k = 2.0 / (period + 1)
    emas = [values[0]]
    for v in values[1:]:
        emas.append(v * k + emas[-1] * (1.0 - k))
    return emas


def compute_supertrend_direction(rates, atr_period=10, multiplier=3.0, closed_only=True, min_bars=2):
    if rates is None or len(rates) < atr_period + min_bars + 5:
        return "SIDEWAY", 0.0

    highs = [float(r["high"]) for r in rates]
    lows = [float(r["low"]) for r in rates]
    closes = [float(r["close"]) for r in rates]

    trs = [highs[0] - lows[0]]
    for i in range(1, len(rates)):
        tr = max(
            highs[i] - lows[i],
            abs(highs[i] - closes[i - 1]),
            abs(lows[i] - closes[i - 1]),
        )
        trs.append(tr)

    # Simple RMA/EMA ATR
    atrs = [sum(trs[:atr_period]) / atr_period] * atr_period
    for i in range(atr_period, len(trs)):
        atrs.append((atrs[-1] * (atr_period - 1) + trs[i]) / atr_period)

    upper = [0.0] * len(rates)
    lower = [0.0] * len(rates)
    trend = [1] * len(rates)

    for i in range(atr_period, len(rates)):
        hl2 = (highs[i] + lows[i]) / 2.0
        basic_upper = hl2 + multiplier * atrs[i]
        basic_lower = hl2 - multiplier * atrs[i]

        upper[i] = basic_upper if (basic_upper < upper[i - 1] or closes[i - 1] > upper[i - 1]) else upper[i - 1]
        lower[i] = basic_lower if (basic_lower > lower[i - 1] or closes[i - 1] < lower[i - 1]) else lower[i - 1]

        if trend[i - 1] == 1:
            trend[i] = -1 if closes[i] < lower[i] else 1
        else:
            trend[i] = 1 if closes[i] > upper[i] else -1

    end_idx = len(trend) - 2 if closed_only else len(trend) - 1
    if end_idx < min_bars:
        return "SIDEWAY", round(atrs[-1], 4)

    recent = trend[end_idx - min_bars + 1 : end_idx + 1]
    if all(x == 1 for x in recent):
        return "UP", round(atrs[end_idx], 4)
    if all(x == -1 for x in recent):
        return "DOWN", round(atrs[end_idx], 4)
    return "SIDEWAY", round(atrs[end_idx], 4)


def compute_short_trend_direction(rates, fast_p=9, slow_p=21, adx_p=14, min_adx=20.0, closed_only=True, min_bars=2):
    if rates is None or len(rates) < max(slow_p, adx_p * 2) + min_bars + 5:
        return "SIDEWAY", 0.0

    highs = [float(r["high"]) for r in rates]
    lows = [float(r["low"]) for r in rates]
    closes = [float(r["close"]) for r in rates]

    fast = compute_ema(closes, fast_p)
    slow = compute_ema(closes, slow_p)

    # Approximate ADX for anti-noise sideway filter
    plus_dm, minus_dm, trs = [0.0], [0.0], [highs[0] - lows[0]]
    for i in range(1, len(rates)):
        up_move = highs[i] - highs[i - 1]
        down_move = lows[i - 1] - lows[i]
        plus_dm.append(up_move if (up_move > down_move and up_move > 0) else 0.0)
        minus_dm.append(down_move if (down_move > up_move and down_move > 0) else 0.0)
        trs.append(max(highs[i] - lows[i], abs(highs[i] - closes[i - 1]), abs(lows[i] - closes[i - 1])))

    sm_tr = compute_ema(trs, adx_p)
    sm_plus = compute_ema(plus_dm, adx_p)
    sm_minus = compute_ema(minus_dm, adx_p)
    dx = []
    for i in range(len(rates)):
        if sm_tr[i] <= 1e-9:
            dx.append(0.0)
            continue
        pdi = 100.0 * sm_plus[i] / sm_tr[i]
        mdi = 100.0 * sm_minus[i] / sm_tr[i]
        denom = pdi + mdi
        dx.append(100.0 * abs(pdi - mdi) / denom if denom > 1e-9 else 0.0)
    adx_series = compute_ema(dx, adx_p)

    end_idx = len(rates) - 2 if closed_only else len(rates) - 1
    cur_adx = round(adx_series[end_idx], 2)
    if cur_adx < min_adx:
        return "SIDEWAY", cur_adx

    dirs = []
    for i in range(end_idx - min_bars + 1, end_idx + 1):
        if fast[i] > slow[i] and closes[i] > fast[i]:
            dirs.append(1)
        elif fast[i] < slow[i] and closes[i] < fast[i]:
            dirs.append(-1)
        else:
            dirs.append(0)

    if all(d == 1 for d in dirs):
        return "UP", cur_adx
    if all(d == -1 for d in dirs):
        return "DOWN", cur_adx
    return "SIDEWAY", cur_adx


def build_recommendation(st_dir, short_dir):
    if st_dir == "UP" and short_dir == "UP":
        return "BUY", "SuperTrend & Trend ngắn hạn đồng thuận TĂNG -> Đề xuất giao dịch BUY"
    if st_dir == "DOWN" and short_dir == "DOWN":
        return "SELL", "SuperTrend & Trend ngắn hạn đồng thuận GIẢM -> Đề xuất giao dịch SELL"
    if st_dir == "SIDEWAY" or short_dir == "SIDEWAY":
        return "STOP_TRADING", "Thị trường đang SIDEWAY / ADX yếu -> Đề xuất NGỪNG giao dịch"
    return "STOP_TRADING", "SuperTrend và Trend ngắn hạn ngược chiều (nhiễu) -> Đề xuất NGỪNG giao dịch"


def get_live_signal_status():
    now = time.time()
    with signal_lock:
        cfg = dict(SIGNAL_CONFIG)
        ea_fresh = (now - ea_signal_state.get("updated_at", 0)) <= 30
        if ea_fresh:
            res = dict(ea_signal_state)
            res["config"] = cfg
            return res

    symbol = cfg["symbol"]
    st_rates = mt5.copy_rates_from_pos(symbol, tf_str_to_mt5(cfg["supertrend_tf"]), 0, 150)
    sh_rates = mt5.copy_rates_from_pos(symbol, tf_str_to_mt5(cfg["short_trend_tf"]), 0, 150)

    st_dir, atr_val = compute_supertrend_direction(
        st_rates,
        atr_period=int(cfg["atr_period"]),
        multiplier=float(cfg["atr_multiplier"]),
        closed_only=bool(cfg["confirm_closed_bar"]),
        min_bars=int(cfg["min_consecutive_bars"]),
    )
    sh_dir, adx_val = compute_short_trend_direction(
        sh_rates,
        fast_p=int(cfg["fast_ema"]),
        slow_p=int(cfg["slow_ema"]),
        adx_p=int(cfg["adx_period"]),
        min_adx=float(cfg["min_adx"]),
        closed_only=bool(cfg["confirm_closed_bar"]),
        min_bars=int(cfg["min_consecutive_bars"]),
    )
    rec, reason = build_recommendation(st_dir, sh_dir)

    return {
        "updated_at": int(now),
        "symbol": symbol,
        "supertrend": st_dir,
        "short_trend": sh_dir,
        "recommendation": rec,
        "reason": reason,
        "adx": adx_val,
        "atr": atr_val,
        "source": "BRIDGE_CALC",
        "config": cfg,
    }


def is_within_schedule(start_hhmm, stop_hhmm):
    try:
        now_mins = datetime.now().hour * 60 + datetime.now().minute
        sh, sm = [int(x) for x in start_hhmm.split(":")]
        eh, em = [int(x) for x in stop_hhmm.split(":")]
        start_m = sh * 60 + sm
        stop_m = eh * 60 + em
        if start_m <= stop_m:
            return start_m <= now_mins <= stop_m
        return now_mins >= start_m or now_mins <= stop_m
    except Exception:
        return True


def _find_mt5_algo_cmd_id(user32, hmenu):
    """Walk MT5 menu tree to locate the exact WM_COMMAND ID for Algo Trading (Ctrl+E)."""
    MF_BYPOSITION = 0x0400
    count = user32.GetMenuItemCount(hmenu)
    if count <= 0:
        return None
    for idx in range(count):
        sub = user32.GetSubMenu(hmenu, idx)
        if sub:
            found = _find_mt5_algo_cmd_id(user32, sub)
            if found:
                return found
            continue
        buf = ctypes.create_unicode_buffer(256)
        user32.GetMenuStringW(hmenu, idx, buf, 256, MF_BYPOSITION)
        norm = buf.value.replace("&", "").lower()
        if "ctrl+e" in norm or "algo trading" in norm or "autotrading" in norm:
            cmd_id = user32.GetMenuItemID(hmenu, idx)
            if cmd_id and cmd_id != 0xFFFFFFFF:
                return int(cmd_id)
    return None


def set_mt5_algo_trading(enable: bool):
    """Toggle MT5 Terminal Algo Trading via Win32 Class + PostMessageW(WM_COMMAND) without focus/Ctrl+E."""
    ensure_mt5_connected()
    ti = mt5.terminal_info()
    if ti is None:
        return False, "MT5 chưa kết nối"
    if bool(ti.trade_allowed) == enable:
        return True, f"Algo Trading MT5 đang {'BẬT' if enable else 'TẮT'}"

    try:
        user32 = ctypes.windll.user32
        WM_COMMAND = 0x0111
        candidates = []

        @ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)
        def _enum_cb(hwnd, _lparam):
            cls_buf = ctypes.create_unicode_buffer(256)
            user32.GetClassNameW(hwnd, cls_buf, 256)
            cls_name = cls_buf.value
            if cls_name.startswith("MetaQuotes::MetaTrader::"):
                t_len = user32.GetWindowTextLengthW(hwnd)
                t_buf = ctypes.create_unicode_buffer(max(t_len + 1, 1))
                if t_len > 0:
                    user32.GetWindowTextW(hwnd, t_buf, t_len + 1)
                has_menu = bool(user32.GetMenu(hwnd))
                candidates.append((hwnd, cls_name, t_buf.value, has_menu))
            return True

        user32.EnumWindows(_enum_cb, 0)
        if not candidates:
            return False, "Không tìm thấy cửa sổ MT5 (class MetaQuotes::MetaTrader::*)"

        # Prefer MT5 window matching active login and having a menu bar
        login_str = str(MT5_LOGIN) if MT5_LOGIN else ""
        candidates.sort(
            key=lambda x: (
                bool(login_str and login_str in x[2]),
                x[3],
            ),
            reverse=True,
        )
        hwnd, cls_name, _title, _has_menu = candidates[0]

        hmenu = user32.GetMenu(hwnd)
        cmd_id = _find_mt5_algo_cmd_id(user32, hmenu) if hmenu else None
        if not cmd_id:
            cmd_id = 32851  # Fallback MT5 standard Algo Trading command ID

        user32.PostMessageW(hwnd, WM_COMMAND, cmd_id, 0)
        time.sleep(0.25)

        ti2 = mt5.terminal_info()
        if ti2 and bool(ti2.trade_allowed) == enable:
            log_msg(f"[+] Đã {'BẬT' if enable else 'TẮT'} Algo Trading trên MT5 (WM_COMMAND={cmd_id})")
            return True, f"Đã {'BẬT' if enable else 'TẮT'} Algo Trading trên MT5"
        return False, (
            f"Đã gửi WM_COMMAND (ID={cmd_id}) tới cửa sổ {cls_name} nhưng trạng thái Algo Trading chưa đổi "
            "(kiểm tra quyền Admin/UIPI hoặc phiên RDP)"
        )
    except Exception as e:
        return False, f"Lỗi điều khiển Algo Trading MT5: {e}"


order_action_lock = threading.Lock()


def execute_with_temp_algo_trading(action_fn):
    """Run an MT5 order action; temporarily enable Algo Trading if currently OFF and restore it."""
    with order_action_lock:
        ensure_mt5_connected()
        ti = mt5.terminal_info()
        if ti is None:
            return False, "MT5 chưa kết nối", {}

        was_off = not bool(ti.trade_allowed)
        if was_off:
            ok_on, msg_on = set_mt5_algo_trading(True)
            if not ok_on:
                return False, f"Bot đang TẮT và không bật tạm Algo Trading được: {msg_on}", {}

        try:
            return action_fn()
        finally:
            if was_off:
                ok_off, msg_off = set_mt5_algo_trading(False)
                if not ok_off:
                    log_msg(f"[!] Cảnh báo: Không tắt lại được Algo Trading sau khi thực hiện lệnh: {msg_off}")


def close_positions_batch(targets):
    """Close a list of MT5 positions and return (closed_count, total_profit, last_error)."""
    closed, total_profit, last_err = 0, 0.0, ""
    for p in targets:
        total_profit += p.profit
        if close_position(p):
            closed += 1
        else:
            err = mt5.last_error()
            last_err = f"{err}"
    return closed, round(total_profit, 2), last_err


def get_effective_bot_status():
    sig = get_live_signal_status()
    with bot_lock:
        state = dict(BOT_STATE)

    ti = mt5.terminal_info()
    if ti is not None:
        state["bot_enabled"] = bool(ti.trade_allowed)

    active = bool(state["bot_enabled"])
    status_reason = "Algo Trading đang BẬT" if active else "Algo Trading đang TẮT"

    if active and state["schedule_enabled"]:
        in_window = is_within_schedule(state["start_time"], state["stop_time"])
        if not in_window:
            active = False
            status_reason = f"Ngoài khung giờ hẹn ({state['start_time']} - {state['stop_time']})"

    if active and state["auto_pause_on_sideway"] and sig["recommendation"] == "STOP_TRADING":
        active = False
        status_reason = "Tự động tạm dừng do thị trường Sideway / Nhiễu"

    state["effective_active"] = active
    state["status_reason"] = status_reason
    state["recommendation"] = sig["recommendation"]
    return state


def close_position(pos):
    symbol = pos.symbol
    tick = mt5.symbol_info_tick(symbol)
    if not tick:
        return False

    order_type = mt5.ORDER_TYPE_BUY if pos.type == mt5.ORDER_TYPE_SELL else mt5.ORDER_TYPE_SELL
    price = tick.ask if order_type == mt5.ORDER_TYPE_BUY else tick.bid

    with config_lock:
        deviation = int(BRIDGE_CONFIG.get("deviation", 20))
        magic = int(BRIDGE_CONFIG.get("magic", 100000))
        comment = str(BRIDGE_CONFIG.get("comment", "ForexAssistant"))[:31]

    request = {
        "action": mt5.TRADE_ACTION_DEAL,
        "symbol": symbol,
        "volume": pos.volume,
        "type": order_type,
        "position": pos.ticket,
        "price": price,
        "deviation": deviation,
        "magic": magic,
        "comment": comment,
        "type_time": mt5.ORDER_TIME_GTC,
        "type_filling": mt5.ORDER_FILLING_IOC,
    }
    result = mt5.order_send(request)
    return result is not None and result.retcode == mt5.TRADE_RETCODE_DONE


def get_positions():
    pos_list = mt5.positions_get()
    if pos_list is None:
        return []
    return [
        {
            "ticket": p.ticket,
            "symbol": p.symbol,
            "type": "BUY" if p.type == mt5.ORDER_TYPE_BUY else "SELL",
            "volume": p.volume,
            "open_price": p.price_open,
            "current_price": p.price_current,
            "sl": p.sl,
            "tp": p.tp,
            "profit": round(p.profit, 2),
        }
        for p in pos_list
    ]


def _get_client_ssl_context():
    try:
        import certifi
        ca = certifi.where()
        if os.path.exists(ca):
            return ssl.create_default_context(cafile=ca)
    except Exception:
        pass
    return ssl._create_unverified_context()


CLIENT_SSL_CTX = _get_client_ssl_context()


def fetch_cached_news():
    now = time.time()
    with news_lock:
        if now - news_cache["timestamp"] < 300 and news_cache["items"]:
            return news_cache["items"]
    items = []
    try:
        req = urllib.request.Request(
            "https://nfs.faireconomy.media/ff_calendar_thisweek.json",
            headers={"User-Agent": "ForexAssistantBridge/2.1"},
        )
        with urllib.request.urlopen(req, timeout=8, context=CLIENT_SSL_CTX) as resp:
            raw = json.loads(resp.read().decode("utf-8"))
            if isinstance(raw, list):
                items = raw
    except Exception:
        pass
    if items:
        with news_lock:
            news_cache["timestamp"] = now
            news_cache["items"] = items
    return items or news_cache["items"]


class MT5Handler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        print(f"[{time.strftime('%H:%M:%S')}] {self.address_string()} - {format % args}")

    def _send_json(self, data, status=200):
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "*")
        self.end_headers()
        self.wfile.write(json.dumps(data, ensure_ascii=False).encode("utf-8"))

    def _send_api(self, success, message, data=None, code="OK", status=200, extra=None):
        payload = {
            "success": success,
            "code": code,
            "message": message,
            "timestamp": int(time.time()),
            "data": data if data is not None else {},
        }
        if isinstance(extra, dict):
            payload.update(extra)
        self._send_json(payload, status=status)

    def _read_raw_body(self):
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if length <= 0:
                return ""
            return self.rfile.read(length).decode("utf-8")
        except Exception:
            return ""

    def _check_security(self, method, path, qs, raw_body):
        client_ip = self.client_address[0]
        now = time.time()

        if ALLOWED_IPS and client_ip not in ALLOWED_IPS and client_ip != "127.0.0.1":
            self._send_api(False, "IP không nằm trong danh sách cho phép", code="FORBIDDEN_IP", status=403)
            return False

        with auth_lock:
            rec = auth_failures.get(client_ip)
            if rec and rec["blocked_until"] > now:
                self._send_api(False, "IP tạm thời bị khóa do sai xác thực nhiều lần", code="RATE_LIMITED", status=429)
                return False

        api_key = BRIDGE_SECRETS["api_key"]
        header_key = self.headers.get("X-API-Key", "").strip()
        query_key = qs.get("api_key", [""])[0].strip()

        if api_key not in (header_key, query_key):
            self._record_auth_failure(client_ip)
            self._send_api(False, "API Key không hợp lệ", code="UNAUTHORIZED", status=401)
            return False

        # Verify HMAC-SHA256 if required or provided (localhost EA push uses API-Key)
        is_local_ea_push = (client_ip in ("127.0.0.1", "::1") and path == "/api/signals/push")
        sig = self.headers.get("X-Signature", "").strip()
        if (BRIDGE_SECRETS.get("require_hmac", True) and not is_local_ea_push) or sig:
            ts_str = self.headers.get("X-Timestamp", "").strip()
            nonce = self.headers.get("X-Nonce", "").strip()
            if not sig or not ts_str or not nonce:
                self._record_auth_failure(client_ip)
                self._send_api(False, "Thiếu chữ ký bảo mật HMAC", code="MISSING_SIGNATURE", status=401)
                return False
            try:
                ts = int(ts_str)
            except ValueError:
                self._send_api(False, "Timestamp không hợp lệ", code="INVALID_TIMESTAMP", status=401)
                return False

            if abs(int(now) - ts) > 120:
                self._send_api(False, "Yêu cầu đã hết hạn (Replay Protection)", code="EXPIRED_REQUEST", status=401)
                return False

            with auth_lock:
                # Prune expired nonces
                expired = [k for k, v in seen_nonces.items() if v < now]
                for k in expired:
                    del seen_nonces[k]
                if nonce in seen_nonces:
                    self._send_api(False, "Nonce đã được sử dụng", code="REPLAY_DETECTED", status=401)
                    return False
                seen_nonces[nonce] = now + 180

            canonical = f"{method}|{path}|{ts_str}|{nonce}|{raw_body}"
            expected = hmac.new(
                BRIDGE_SECRETS["hmac_secret"].encode("utf-8"),
                canonical.encode("utf-8"),
                hashlib.sha256,
            ).hexdigest()

            if not hmac.compare_digest(expected.lower(), sig.lower()):
                self._record_auth_failure(client_ip)
                self._send_api(False, "Chữ ký HMAC không khớp", code="INVALID_SIGNATURE", status=401)
                return False

        return True

    def _record_auth_failure(self, ip):
        now = time.time()
        with auth_lock:
            rec = auth_failures.get(ip, {"count": 0, "blocked_until": 0})
            rec["count"] += 1
            if rec["count"] >= 10:
                rec["blocked_until"] = now + 300
                rec["count"] = 0
            auth_failures[ip] = rec

    def do_OPTIONS(self):
        self._send_api(True, "ok")

    def do_GET(self):
        parsed = urlparse(self.path)
        path = parsed.path.rstrip("/") or "/"
        qs = parse_qs(parsed.query)

        if not self._check_security("GET", path, qs, ""):
            return

        if path in ("/api/health", "/api/ping"):
            acc = ensure_mt5_connected()
            self._send_api(
                True,
                "MT5 Bridge Server v2.1 (Secured)",
                data={
                    "version": "2.1.0",
                    "mt5_connected": acc is not None,
                    "server": acc.server if acc else MT5_SERVER,
                    "login": acc.login if acc else (MT5_LOGIN or 0),
                },
                extra={"mt5_connected": acc is not None, "version": "2.1.0"},
            )

        elif path == "/api/status":
            acc = ensure_mt5_connected()
            positions = get_positions() if acc else []
            with config_lock:
                cfg = dict(BRIDGE_CONFIG)
            account_dict = {
                "login": acc.login,
                "server": acc.server,
                "balance": round(acc.balance, 2),
                "equity": round(acc.equity, 2),
                "margin": round(acc.margin, 2),
                "free_margin": round(acc.margin_free, 2),
                "profit": round(acc.profit, 2),
                "currency": acc.currency,
                "leverage": acc.leverage,
            } if acc else None
            self._send_api(
                True,
                "MT5 đã kết nối" if acc else "MT5 chưa kết nối",
                data={"connected": acc is not None, "account": account_dict, "positions": positions, "config": cfg},
                code="OK" if acc else "MT5_DISCONNECTED",
                extra={"connected": acc is not None, "account": account_dict, "positions": positions, "config": cfg},
            )

        elif path == "/api/config":
            with config_lock:
                cfg = dict(BRIDGE_CONFIG)
            self._send_api(True, "Đã tải cấu hình MT5 Bridge", data=cfg, extra={"config": cfg})

        elif path == "/api/news":
            items = fetch_cached_news()
            self._send_api(True, f"Đã tải {len(items)} sự kiện", data={"items": items}, extra={"items": items})

        elif path == "/api/signals/status":
            sig = get_live_signal_status()
            self._send_api(True, sig["reason"], data=sig, extra=sig)

        elif path == "/api/signals/config":
            with signal_lock:
                cfg = dict(SIGNAL_CONFIG)
            self._send_api(True, "Đã tải cấu hình chỉ báo", data=cfg, extra={"config": cfg})

        elif path == "/api/bot/status":
            st = get_effective_bot_status()
            self._send_api(True, st["status_reason"], data=st, extra=st)

        elif path == "/api/stream":
            try:
                interval_sec = float(qs.get("interval", ["5.0"])[0])
            except ValueError:
                interval_sec = 5.0
            interval_sec = max(1.0, min(60.0, interval_sec))

            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-cache")
            self.send_header("Connection", "keep-alive")
            self.send_header("Access-Control-Allow-Origin", "*")
            self.end_headers()

            try:
                while True:
                    acc = ensure_mt5_connected()
                    positions = get_positions() if acc else []
                    sig = get_live_signal_status()
                    bot = get_effective_bot_status()

                    account_dict = {
                        "login": acc.login,
                        "server": acc.server,
                        "balance": round(acc.balance, 2),
                        "equity": round(acc.equity, 2),
                        "margin": round(acc.margin, 2),
                        "free_margin": round(acc.margin_free, 2),
                        "profit": round(acc.profit, 2),
                        "currency": acc.currency,
                        "leverage": acc.leverage,
                    } if acc else None

                    event_payload = {
                        "timestamp": int(time.time()),
                        "connected": acc is not None,
                        "account": account_dict,
                        "positions": positions,
                        "signal": sig,
                        "bot": bot,
                    }
                    msg = f"event: sync\ndata: {json.dumps(event_payload, ensure_ascii=False)}\n\n"
                    self.wfile.write(msg.encode("utf-8"))
                    self.wfile.flush()
                    time.sleep(interval_sec)
            except (BrokenPipeError, ConnectionResetError, OSError):
                pass

        else:
            self._send_api(False, "Endpoint not found", code="NOT_FOUND", status=404)

    def do_POST(self):
        parsed = urlparse(self.path)
        path = parsed.path.rstrip("/")
        qs = parse_qs(parsed.query)
        raw_body = self._read_raw_body()

        if not self._check_security("POST", path, qs, raw_body):
            return

        try:
            body = json.loads(raw_body) if raw_body else {}
            if not isinstance(body, dict):
                body = {}
        except Exception:
            body = {}

        if path == "/api/config":
            with config_lock:
                if "default_tp_pips" in body:
                    BRIDGE_CONFIG["default_tp_pips"] = max(1.0, float(body["default_tp_pips"]))
                if "default_sl_pips" in body:
                    BRIDGE_CONFIG["default_sl_pips"] = max(1.0, float(body["default_sl_pips"]))
                if "default_sl_be" in body:
                    BRIDGE_CONFIG["default_sl_be"] = bool(body["default_sl_be"])
                if "deviation" in body:
                    BRIDGE_CONFIG["deviation"] = max(1, int(body["deviation"]))
                if "magic" in body:
                    BRIDGE_CONFIG["magic"] = int(body["magic"])
                if "comment" in body:
                    BRIDGE_CONFIG["comment"] = str(body["comment"])[:31] or "ForexAssistant"
                save_json_file(CONFIG_FILE, BRIDGE_CONFIG)
                cfg = dict(BRIDGE_CONFIG)
            self._send_api(True, "Đã đồng bộ cấu hình MT5", data=cfg, extra={"config": cfg})
            return

        if path == "/api/signals/config":
            with signal_lock:
                for key in ("symbol", "supertrend_tf", "short_trend_tf"):
                    if key in body and str(body[key]).strip():
                        SIGNAL_CONFIG[key] = str(body[key]).strip()
                if "atr_period" in body:
                    SIGNAL_CONFIG["atr_period"] = max(2, int(body["atr_period"]))
                if "atr_multiplier" in body:
                    SIGNAL_CONFIG["atr_multiplier"] = max(0.5, float(body["atr_multiplier"]))
                if "fast_ema" in body:
                    SIGNAL_CONFIG["fast_ema"] = max(2, int(body["fast_ema"]))
                if "slow_ema" in body:
                    SIGNAL_CONFIG["slow_ema"] = max(5, int(body["slow_ema"]))
                if "adx_period" in body:
                    SIGNAL_CONFIG["adx_period"] = max(5, int(body["adx_period"]))
                if "min_adx" in body:
                    SIGNAL_CONFIG["min_adx"] = max(0.0, float(body["min_adx"]))
                if "confirm_closed_bar" in body:
                    SIGNAL_CONFIG["confirm_closed_bar"] = bool(body["confirm_closed_bar"])
                if "min_consecutive_bars" in body:
                    SIGNAL_CONFIG["min_consecutive_bars"] = max(1, int(body["min_consecutive_bars"]))
                save_json_file(SIGNAL_CONFIG_FILE, SIGNAL_CONFIG)
                cfg = dict(SIGNAL_CONFIG)
                # Write to MT5 Terminal Common Files so MQL5 EA picks up timeframe/anti-noise changes
                appdata = os.environ.get("APPDATA", "")
                if appdata:
                    common_dir = os.path.join(appdata, "MetaQuotes", "Terminal", "Common", "Files")
                    if os.path.isdir(common_dir):
                        save_json_file(os.path.join(common_dir, "forex_signal_config.json"), cfg)
            self._send_api(True, "Đã lưu cấu hình SuperTrend & Trend ngắn hạn", data=cfg, extra={"config": cfg})
            return

        if path == "/api/signals/push":
            st_dir = str(body.get("supertrend", "SIDEWAY")).upper()
            sh_dir = str(body.get("short_trend", "SIDEWAY")).upper()
            rec, reason = build_recommendation(st_dir, sh_dir)
            with signal_lock:
                ea_signal_state.update({
                    "updated_at": int(time.time()),
                    "symbol": str(body.get("symbol", SIGNAL_CONFIG["symbol"])),
                    "supertrend": st_dir,
                    "short_trend": sh_dir,
                    "recommendation": body.get("recommendation", rec),
                    "reason": body.get("reason", reason),
                    "adx": float(body.get("adx", 0.0)),
                    "atr": float(body.get("atr", 0.0)),
                    "source": "EA_MQL5",
                })
            self._send_api(True, "Đã nhận tín hiệu từ EA MQL5")
            return

        if path == "/api/bot/toggle":
            target = bool(body.get("enabled", not BOT_STATE["bot_enabled"]))
            ok_mt5, mt5_msg = set_mt5_algo_trading(target)
            with bot_lock:
                BOT_STATE["bot_enabled"] = target
                save_json_file(BOT_STATE_FILE, BOT_STATE)
            st = get_effective_bot_status()
            broadcast_bot_notify(f"🤖 Bot: {'BẬT' if st['bot_enabled'] else 'TẮT'} ({mt5_msg})")
            self._send_api(ok_mt5, mt5_msg, data=st, extra=st)
            return

        if path == "/api/bot/schedule":
            with bot_lock:
                if "bot_enabled" in body:
                    BOT_STATE["bot_enabled"] = bool(body["bot_enabled"])
                if "schedule_enabled" in body:
                    BOT_STATE["schedule_enabled"] = bool(body["schedule_enabled"])
                if "start_time" in body:
                    BOT_STATE["start_time"] = str(body["start_time"])
                if "stop_time" in body:
                    BOT_STATE["stop_time"] = str(body["stop_time"])
                if "auto_pause_on_sideway" in body:
                    BOT_STATE["auto_pause_on_sideway"] = bool(body["auto_pause_on_sideway"])
                save_json_file(BOT_STATE_FILE, BOT_STATE)
            st = get_effective_bot_status()
            self._send_api(True, "Đã lưu lịch hẹn giờ & quy tắc Bot", data=st, extra=st)
            return

        # Order actions
        positions = mt5.positions_get() or ()

        if path in ("/api/close_all", "/api/orders/close_all"):
            if not positions:
                self._send_api(True, "Không có lệnh nào đang mở", data={"closed_count": 0, "total_profit": 0.0}, extra={"closed_count": 0, "total_profit": 0.0})
                return
            def _do():
                closed, total_profit, last_err = close_positions_batch(positions)
                msg = f"Đã đóng {closed}/{len(positions)} lệnh (P/L: {total_profit})"
                if closed == 0 and last_err:
                    msg += f" — Lỗi MT5: {last_err}"
                return closed > 0, msg, {"closed_count": closed, "total_profit": total_profit}
            ok, msg, payload = execute_with_temp_algo_trading(_do)
            if ok:
                broadcast_bot_notify(f"⚡ [Đóng tất cả] {msg}")
            self._send_api(ok, msg, data=payload, extra=payload)

        elif path in ("/api/close_sell", "/api/orders/close_sell"):
            targets = [p for p in positions if p.type == mt5.ORDER_TYPE_SELL]
            if not targets:
                self._send_api(True, "Không có lệnh SELL nào đang mở", data={"closed_count": 0, "total_profit": 0.0}, extra={"closed_count": 0, "total_profit": 0.0})
                return
            def _do():
                closed, total_profit, last_err = close_positions_batch(targets)
                msg = f"Đã đóng {closed}/{len(targets)} lệnh SELL (P/L: {total_profit})"
                if closed == 0 and last_err:
                    msg += f" — Lỗi MT5: {last_err}"
                return closed > 0, msg, {"closed_count": closed, "total_profit": total_profit}
            ok, msg, payload = execute_with_temp_algo_trading(_do)
            if ok:
                broadcast_bot_notify(f"⚡ [Đóng SELL] {msg}")
            self._send_api(ok, msg, data=payload, extra=payload)

        elif path in ("/api/close_sell_plus", "/api/orders/close_sell_plus"):
            targets = [p for p in positions if p.type == mt5.ORDER_TYPE_SELL and p.profit > 0]
            if not targets:
                self._send_api(True, "Không có lệnh SELL nào đang có lãi (+)", data={"closed_count": 0, "total_profit": 0.0}, extra={"closed_count": 0, "total_profit": 0.0})
                return
            def _do():
                closed, total_profit, last_err = close_positions_batch(targets)
                msg = f"Đã chốt lời {closed} lệnh SELL (+{total_profit})" if closed > 0 else f"Chốt lời SELL+ thất bại ({last_err})"
                return closed > 0, msg, {"closed_count": closed, "total_profit": total_profit}
            ok, msg, payload = execute_with_temp_algo_trading(_do)
            if ok:
                broadcast_bot_notify(f"⚡ [Đóng SELL+] {msg}")
            self._send_api(ok, msg, data=payload, extra=payload)

        elif path in ("/api/close_buy", "/api/orders/close_buy"):
            targets = [p for p in positions if p.type == mt5.ORDER_TYPE_BUY]
            if not targets:
                self._send_api(True, "Không có lệnh BUY nào đang mở", data={"closed_count": 0, "total_profit": 0.0}, extra={"closed_count": 0, "total_profit": 0.0})
                return
            def _do():
                closed, total_profit, last_err = close_positions_batch(targets)
                msg = f"Đã đóng {closed}/{len(targets)} lệnh BUY (P/L: {total_profit})"
                if closed == 0 and last_err:
                    msg += f" — Lỗi MT5: {last_err}"
                return closed > 0, msg, {"closed_count": closed, "total_profit": total_profit}
            ok, msg, payload = execute_with_temp_algo_trading(_do)
            if ok:
                broadcast_bot_notify(f"⚡ [Đóng BUY] {msg}")
            self._send_api(ok, msg, data=payload, extra=payload)

        elif path in ("/api/close_buy_plus", "/api/orders/close_buy_plus"):
            targets = [p for p in positions if p.type == mt5.ORDER_TYPE_BUY and p.profit > 0]
            if not targets:
                self._send_api(True, "Không có lệnh BUY nào đang có lãi (+)", data={"closed_count": 0, "total_profit": 0.0}, extra={"closed_count": 0, "total_profit": 0.0})
                return
            def _do():
                closed, total_profit, last_err = close_positions_batch(targets)
                msg = f"Đã chốt lời {closed} lệnh BUY (+{total_profit})" if closed > 0 else f"Chốt lời BUY+ thất bại ({last_err})"
                return closed > 0, msg, {"closed_count": closed, "total_profit": total_profit}
            ok, msg, payload = execute_with_temp_algo_trading(_do)
            if ok:
                broadcast_bot_notify(f"⚡ [Đóng BUY+] {msg}")
            self._send_api(ok, msg, data=payload, extra=payload)

        elif path in ("/api/modify_tp", "/api/orders/modify_tp"):
            scope = str(body.get("scope") or qs.get("scope", ["all"])[0]).lower()
            is_clear = bool(body.get("clear", False)) or qs.get("clear", ["false"])[0].lower() == "true"
            with config_lock:
                default_tp = float(BRIDGE_CONFIG.get("default_tp_pips", 30.0))
            pips = float(body.get("pips") if "pips" in body else qs.get("pips", [default_tp])[0])
            targets = [
                p for p in positions
                if not (scope == "buy" and p.type != mt5.ORDER_TYPE_BUY)
                and not (scope == "sell" and p.type != mt5.ORDER_TYPE_SELL)
            ]
            if not targets:
                self._send_api(True, "Không có lệnh phù hợp để cập nhật TP", data={"updated": 0}, extra={"updated": 0})
                return
            def _do():
                updated = 0
                for p in targets:
                    info = mt5.symbol_info(p.symbol)
                    point = info.point if info else 0.0001
                    digits = info.digits if info else 5
                    pip_val = point * (10 if digits in (3, 5) else 1)
                    new_tp = 0.0
                    if not is_clear and pips > 0:
                        new_tp = round(p.price_open + (pips * pip_val) if p.type == mt5.ORDER_TYPE_BUY else p.price_open - (pips * pip_val), digits)
                    res = mt5.order_send({"action": mt5.TRADE_ACTION_SLTP, "position": p.ticket, "symbol": p.symbol, "sl": p.sl, "tp": new_tp})
                    if res and res.retcode == mt5.TRADE_RETCODE_DONE:
                        updated += 1
                return updated > 0, f"Đã cập nhật TP cho {updated}/{len(targets)} lệnh", {"updated": updated}
            ok, msg, payload = execute_with_temp_algo_trading(_do)
            self._send_api(ok, msg, data=payload, extra=payload)

        elif path in ("/api/modify_sl", "/api/orders/modify_sl"):
            scope = str(body.get("scope") or qs.get("scope", ["all"])[0]).lower()
            is_clear = bool(body.get("clear", False)) or qs.get("clear", ["false"])[0].lower() == "true"
            with config_lock:
                default_sl_pips = float(BRIDGE_CONFIG.get("default_sl_pips", 25.0))
                default_sl_be = bool(BRIDGE_CONFIG.get("default_sl_be", True))
            if "be" in body:
                is_be = bool(body["be"])
            elif "be" in qs:
                is_be = qs.get("be", ["false"])[0].lower() == "true"
            elif "pips" in body or "pips" in qs or is_clear:
                is_be = False
            else:
                is_be = default_sl_be
            pips = float(body.get("pips") if "pips" in body else qs.get("pips", [default_sl_pips])[0])
            targets = [
                p for p in positions
                if not (scope == "buy" and p.type != mt5.ORDER_TYPE_BUY)
                and not (scope == "sell" and p.type != mt5.ORDER_TYPE_SELL)
            ]
            if not targets:
                self._send_api(True, "Không có lệnh phù hợp để cập nhật SL", data={"updated": 0}, extra={"updated": 0})
                return
            def _do():
                updated = 0
                for p in targets:
                    info = mt5.symbol_info(p.symbol)
                    point = info.point if info else 0.0001
                    digits = info.digits if info else 5
                    pip_val = point * (10 if digits in (3, 5) else 1)
                    new_sl = 0.0
                    if is_be:
                        new_sl = p.price_open
                    elif not is_clear and pips > 0:
                        new_sl = round(p.price_open - (pips * pip_val) if p.type == mt5.ORDER_TYPE_BUY else p.price_open + (pips * pip_val), digits)
                    res = mt5.order_send({"action": mt5.TRADE_ACTION_SLTP, "position": p.ticket, "symbol": p.symbol, "sl": new_sl, "tp": p.tp})
                    if res and res.retcode == mt5.TRADE_RETCODE_DONE:
                        updated += 1
                return updated > 0, f"Đã cập nhật SL cho {updated}/{len(targets)} lệnh", {"updated": updated}
            ok, msg, payload = execute_with_temp_algo_trading(_do)
            self._send_api(ok, msg, data=payload, extra=payload)

        else:
            self._send_api(False, "Unknown command", code="UNKNOWN_COMMAND", status=404)


_log_callback = None
_server_instance = None
_server_thread = None


def set_log_callback(cb):
    global _log_callback
    _log_callback = cb


def log_msg(text):
    line = f"[{time.strftime('%H:%M:%S')}] {text}"
    print(line)
    if _log_callback:
        try:
            _log_callback(line)
        except Exception:
            pass


def apply_vps_settings(new_settings):
    global VPS_SETTINGS, MT5_PATH, MT5_LOGIN, MT5_PASSWORD, MT5_SERVER
    global BRIDGE_PORT, AUTO_LAUNCH_MT5, ALLOWED_IPS, SSL_CERT_FILE, SSL_KEY_FILE

    VPS_SETTINGS.update(new_settings)
    save_json_file(VPS_SETTINGS_FILE, VPS_SETTINGS)

    MT5_PATH = str(VPS_SETTINGS.get("mt5_path", MT5_PATH))
    login_raw = str(VPS_SETTINGS.get("mt5_login", "")).strip()
    MT5_LOGIN = int(login_raw) if login_raw.isdigit() else None
    MT5_PASSWORD = str(VPS_SETTINGS.get("mt5_password", ""))
    MT5_SERVER = str(VPS_SETTINGS.get("mt5_server", ""))
    BRIDGE_PORT = int(VPS_SETTINGS.get("bridge_port", 8000))
    AUTO_LAUNCH_MT5 = bool(VPS_SETTINGS.get("auto_launch_mt5", True))
    ALLOWED_IPS = {ip.strip() for ip in str(VPS_SETTINGS.get("allowed_ips", "")).split(",") if ip.strip()}
    SSL_CERT_FILE = str(VPS_SETTINGS.get("ssl_cert_file", "")).strip()
    SSL_KEY_FILE = str(VPS_SETTINGS.get("ssl_key_file", "")).strip()

    BRIDGE_SECRETS["require_hmac"] = bool(VPS_SETTINGS.get("require_hmac", True))
    save_json_file(SECRETS_FILE, BRIDGE_SECRETS)

    with config_lock:
        BRIDGE_CONFIG["default_tp_pips"] = float(VPS_SETTINGS.get("default_tp_pips", 30.0))
        BRIDGE_CONFIG["default_sl_pips"] = float(VPS_SETTINGS.get("default_sl_pips", 25.0))
        BRIDGE_CONFIG["default_sl_be"] = bool(VPS_SETTINGS.get("default_sl_be", True))
        BRIDGE_CONFIG["deviation"] = int(VPS_SETTINGS.get("deviation", 20))
        BRIDGE_CONFIG["magic"] = int(VPS_SETTINGS.get("magic", 100000))
        BRIDGE_CONFIG["comment"] = str(VPS_SETTINGS.get("comment", "ForexAssistant"))[:31]
        save_json_file(CONFIG_FILE, BRIDGE_CONFIG)

    with signal_lock:
        SIGNAL_CONFIG["symbol"] = str(VPS_SETTINGS.get("signal_symbol", "XAUUSDc")).strip() or "XAUUSDc"
        save_json_file(SIGNAL_CONFIG_FILE, SIGNAL_CONFIG)


def send_telegram_notify(text: str):
    if not VPS_SETTINGS.get("telegram_enabled"):
        return False, "Telegram chưa bật"
    token = str(VPS_SETTINGS.get("telegram_bot_token", "")).strip()
    users = [u.strip() for u in str(VPS_SETTINGS.get("telegram_allowed_users", "")).split(",") if u.strip()]
    if not token or not users:
        return False, "Thiếu Token hoặc Chat ID Telegram"
    ok_any = False
    last_err = ""
    for chat_id in users:
        try:
            payload = json.dumps({"chat_id": chat_id, "text": text}).encode("utf-8")
            req = urllib.request.Request(
                f"https://api.telegram.org/bot{token}/sendMessage",
                data=payload,
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=6, context=CLIENT_SSL_CTX) as resp:
                if resp.status == 200:
                    ok_any = True
        except Exception as e:
            last_err = str(e)
            log_msg(f"[-] Lỗi gửi Telegram ({chat_id}): {e}")
    return ok_any, "Đã gửi Telegram" if ok_any else f"Gửi Telegram thất bại: {last_err}"


def send_zalo_notify(text: str, force_chat_id: str = None):
    if not force_chat_id and not VPS_SETTINGS.get("zalo_enabled"):
        return False, "Zalo chưa bật"
    token = str(VPS_SETTINGS.get("zalo_bot_token", "")).strip()
    users = [force_chat_id] if force_chat_id else [u.strip() for u in str(VPS_SETTINGS.get("zalo_allowed_users", "")).split(",") if u.strip()]
    if not token or not users:
        return False, "Thiếu Token hoặc User ID Zalo"
    ok_any = False
    last_err = ""
    for uid in users:
        try:
            payload = json.dumps({"chat_id": uid, "text": text}).encode("utf-8")
            req = urllib.request.Request(
                f"https://bot-api.zaloplatforms.com/bot{token}/sendMessage",
                data=payload,
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=6, context=CLIENT_SSL_CTX) as resp:
                resp_data = json.loads(resp.read().decode("utf-8"))
                if resp.status in (200, 201) and resp_data.get("ok", True):
                    ok_any = True
                else:
                    last_err = str(resp_data)
        except Exception as e:
            last_err = str(e)
            log_msg(f"[-] Lỗi gửi Zalo ({uid}): {e}")
    return ok_any, "Đã gửi Zalo" if ok_any else f"Gửi Zalo thất bại: {last_err}"


def broadcast_bot_notify(text: str):
    if VPS_SETTINGS.get("telegram_enabled"):
        threading.Thread(target=send_telegram_notify, args=(text,), daemon=True).start()
    if VPS_SETTINGS.get("zalo_enabled"):
        threading.Thread(target=send_zalo_notify, args=(text,), daemon=True).start()


def execute_bot_command(cmd_text: str) -> str:
    cmd = cmd_text.strip().split()[0].lower() if cmd_text.strip() else ""
    if "@" in cmd:
        cmd = cmd.split("@", 1)[0]
    if cmd and not cmd.startswith("/"):
        cmd = "/" + cmd

    acc = ensure_mt5_connected()
    positions = mt5.positions_get() or ()

    if cmd in ("/start", "/help"):
        return (
            "📋 Danh sách lệnh MT5 Bot:\n"
            "/status - Xem tài khoản & lệnh mở\n"
            "/close_all - Đóng tất cả lệnh\n"
            "/close_buy - Đóng tất cả BUY\n"
            "/close_buy_profit - Chốt lời BUY (+)\n"
            "/close_sell - Đóng tất cả SELL\n"
            "/close_sell_profit - Chốt lời SELL (+)\n"
            "/bot_on - Bật Bot\n"
            "/bot_off - Tắt Bot"
        )
    if cmd == "/status":
        st = get_effective_bot_status()
        if not acc:
            return f"⚠️ MT5 chưa kết nối.\n🤖 Bot: {'BẬT' if st['bot_enabled'] else 'TẮT'}"
        total_pnl = sum(p.profit for p in positions)
        return (
            f"📊 {acc.server} (#{acc.login})\n"
            f"💰 Balance: {acc.balance:.2f} {acc.currency} | Equity: {acc.equity:.2f}\n"
            f"📈 Lệnh mở: {len(positions)} | P/L: {total_pnl:.2f}\n"
            f"🤖 Bot: {'BẬT' if st['bot_enabled'] else 'TẮT'} ({st['status_reason']})"
        )
    if cmd == "/bot_on":
        ok_mt5, mt5_msg = set_mt5_algo_trading(True)
        with bot_lock:
            BOT_STATE["bot_enabled"] = True
            save_json_file(BOT_STATE_FILE, BOT_STATE)
        return f"✅ {mt5_msg}" if ok_mt5 else f"⚠️ {mt5_msg}"
    if cmd == "/bot_off":
        ok_mt5, mt5_msg = set_mt5_algo_trading(False)
        with bot_lock:
            BOT_STATE["bot_enabled"] = False
            save_json_file(BOT_STATE_FILE, BOT_STATE)
        return f"⏸️ {mt5_msg}" if ok_mt5 else f"⚠️ {mt5_msg}"
    if cmd == "/close_all":
        if not positions:
            return "ℹ️ Không có lệnh nào đang mở."
        _, msg, _ = execute_with_temp_algo_trading(lambda: (
            lambda c, pnl, err: (c > 0, f"⚡ Đã đóng {c}/{len(positions)} lệnh (P/L: {pnl:.2f})" + (f" — {err}" if c == 0 and err else ""), {})
        )(*close_positions_batch(positions)))
        return msg
    if cmd == "/close_buy":
        targets = [p for p in positions if p.type == mt5.ORDER_TYPE_BUY]
        if not targets:
            return "ℹ️ Không có lệnh BUY nào đang mở."
        _, msg, _ = execute_with_temp_algo_trading(lambda: (
            lambda c, pnl, err: (c > 0, f"⚡ Đã đóng {c}/{len(targets)} lệnh BUY (P/L: {pnl:.2f})" + (f" — {err}" if c == 0 and err else ""), {})
        )(*close_positions_batch(targets)))
        return msg
    if cmd in ("/close_buy_profit", "/close_buy_plus"):
        targets = [p for p in positions if p.type == mt5.ORDER_TYPE_BUY and p.profit > 0]
        if not targets:
            return "ℹ️ Không có lệnh BUY nào đang có lãi (+)."
        _, msg, _ = execute_with_temp_algo_trading(lambda: (
            lambda c, pnl, err: (c > 0, f"⚡ Đã chốt lời {c} lệnh BUY (+{pnl:.2f})" if c > 0 else f"⚠️ Chốt lời BUY+ thất bại ({err})", {})
        )(*close_positions_batch(targets)))
        return msg
    if cmd == "/close_sell":
        targets = [p for p in positions if p.type == mt5.ORDER_TYPE_SELL]
        if not targets:
            return "ℹ️ Không có lệnh SELL nào đang mở."
        _, msg, _ = execute_with_temp_algo_trading(lambda: (
            lambda c, pnl, err: (c > 0, f"⚡ Đã đóng {c}/{len(targets)} lệnh SELL (P/L: {pnl:.2f})" + (f" — {err}" if c == 0 and err else ""), {})
        )(*close_positions_batch(targets)))
        return msg
    if cmd in ("/close_sell_profit", "/close_sell_plus"):
        targets = [p for p in positions if p.type == mt5.ORDER_TYPE_SELL and p.profit > 0]
        if not targets:
            return "ℹ️ Không có lệnh SELL nào đang có lãi (+)."
        _, msg, _ = execute_with_temp_algo_trading(lambda: (
            lambda c, pnl, err: (c > 0, f"⚡ Đã chốt lời {c} lệnh SELL (+{pnl:.2f})" if c > 0 else f"⚠️ Chốt lời SELL+ thất bại ({err})", {})
        )(*close_positions_batch(targets)))
        return msg
    return "❓ Lệnh không hợp lệ. Gõ /help để xem danh sách lệnh."


_bot_stop_event = threading.Event()


def _telegram_polling_loop():
    offset = 0
    log_msg("[*] Telegram Bot polling đã khởi động.")
    while not _bot_stop_event.is_set():
        if not VPS_SETTINGS.get("telegram_enabled"):
            _bot_stop_event.wait(3)
            continue
        token = str(VPS_SETTINGS.get("telegram_bot_token", "")).strip()
        if not token:
            _bot_stop_event.wait(3)
            continue
        allowed = {u.strip() for u in str(VPS_SETTINGS.get("telegram_allowed_users", "")).split(",") if u.strip()}
        try:
            url = f"https://api.telegram.org/bot{token}/getUpdates?timeout=10&offset={offset}"
            with urllib.request.urlopen(url, timeout=15, context=CLIENT_SSL_CTX) as resp:
                data = json.loads(resp.read().decode("utf-8"))
                for upd in data.get("result", []):
                    offset = max(offset, upd.get("update_id", 0) + 1)
                    msg = upd.get("message") or {}
                    text = msg.get("text", "")
                    chat_id = str((msg.get("chat") or {}).get("id", ""))
                    if not text or not chat_id:
                        continue
                    log_msg(f"[Telegram] Tin nhắn từ Chat ID: {chat_id} | Text: {text}")
                    if text.strip().lower() in ("/id", "/myid"):
                        payload = json.dumps({"chat_id": chat_id, "text": f"🆔 Telegram Chat ID của bạn: {chat_id}"}).encode("utf-8")
                        req = urllib.request.Request(
                            f"https://api.telegram.org/bot{token}/sendMessage",
                            data=payload, headers={"Content-Type": "application/json"}, method="POST"
                        )
                        urllib.request.urlopen(req, timeout=5, context=CLIENT_SSL_CTX).close()
                        continue
                    if allowed and chat_id not in allowed:
                        continue
                    reply = execute_bot_command(text)
                    payload = json.dumps({"chat_id": chat_id, "text": reply}).encode("utf-8")
                    req = urllib.request.Request(
                        f"https://api.telegram.org/bot{token}/sendMessage",
                        data=payload, headers={"Content-Type": "application/json"}, method="POST"
                    )
                    urllib.request.urlopen(req, timeout=5, context=CLIENT_SSL_CTX).close()
        except Exception:
            _bot_stop_event.wait(3)


def _zalo_polling_loop():
    log_msg("[*] Zalo Bot polling đã khởi động.")
    while not _bot_stop_event.is_set():
        if not VPS_SETTINGS.get("zalo_enabled"):
            _bot_stop_event.wait(3)
            continue
        token = str(VPS_SETTINGS.get("zalo_bot_token", "")).strip()
        if not token:
            _bot_stop_event.wait(3)
            continue
        allowed = {u.strip() for u in str(VPS_SETTINGS.get("zalo_allowed_users", "")).split(",") if u.strip()}
        try:
            req = urllib.request.Request(
                f"https://bot-api.zaloplatforms.com/bot{token}/getUpdates",
                data=json.dumps({"timeout": 10}).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(req, timeout=15, context=CLIENT_SSL_CTX) as resp:
                data = json.loads(resp.read().decode("utf-8"))
                res = data.get("result")
                updates = res if isinstance(res, list) else ([res] if isinstance(res, dict) else [])
                for upd in updates:
                    msg = upd.get("message") or upd
                    text = msg.get("text", "")
                    chat_id = str((msg.get("chat") or {}).get("id") or (msg.get("from") or {}).get("id") or "")
                    if not text or not chat_id:
                        continue
                    log_msg(f"[Zalo] Tin nhắn từ Chat ID: {chat_id} | Text: {text}")
                    if text.strip().lower() in ("/id", "/myid"):
                        send_zalo_notify(f"🆔 Zalo Chat ID của bạn: {chat_id}", force_chat_id=chat_id)
                        continue
                    if allowed and chat_id not in allowed:
                        continue
                    reply = execute_bot_command(text)
                    send_zalo_notify(reply, force_chat_id=chat_id)
        except Exception:
            _bot_stop_event.wait(4)


def regenerate_secrets():
    BRIDGE_SECRETS["api_key"] = secrets.token_urlsafe(24)
    BRIDGE_SECRETS["hmac_secret"] = secrets.token_hex(32)
    save_json_file(SECRETS_FILE, BRIDGE_SECRETS)
    return dict(BRIDGE_SECRETS)


def start_bridge_server(blocking=True):
    global _server_instance, _server_thread
    if _server_instance is not None:
        return True

    if not init_mt5(allow_launch=True):
        log_msg("[-] Cảnh báo: Không thể kết nối MT5 ngay lúc khởi động. Bridge sẽ tự thử kết nối lại.")
    else:
        log_msg(f"[+] MT5 đã kết nối: {MT5_SERVER}")

    log_msg(f"API Key: {BRIDGE_SECRETS['api_key']}")
    log_msg(f"HMAC Secret: {BRIDGE_SECRETS['hmac_secret']}")

    srv = ThreadingHTTPServer(("0.0.0.0", BRIDGE_PORT), MT5Handler)
    if SSL_CERT_FILE and SSL_KEY_FILE and os.path.exists(SSL_CERT_FILE) and os.path.exists(SSL_KEY_FILE):
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.load_cert_chain(certfile=SSL_CERT_FILE, keyfile=SSL_KEY_FILE)
        srv.socket = ctx.wrap_socket(srv.socket, server_side=True)
        log_msg(f"[*] MT5 Bridge Server v2.2 (HTTPS) đang chạy tại https://0.0.0.0:{BRIDGE_PORT}")
    else:
        log_msg(f"[*] MT5 Bridge Server v2.2 (HTTP+HMAC) đang chạy tại http://0.0.0.0:{BRIDGE_PORT}")

    _bot_stop_event.clear()
    threading.Thread(target=_telegram_polling_loop, daemon=True).start()
    threading.Thread(target=_zalo_polling_loop, daemon=True).start()

    _server_instance = srv
    if blocking:
        try:
            srv.serve_forever()
        except KeyboardInterrupt:
            stop_bridge_server()
    else:
        _server_thread = threading.Thread(target=srv.serve_forever, daemon=True)
        _server_thread.start()
    return True


def stop_bridge_server():
    global _server_instance, _server_thread
    _bot_stop_event.set()
    if _server_instance is not None:
        try:
            _server_instance.shutdown()
            _server_instance.server_close()
        except Exception:
            pass
        _server_instance = None
        _server_thread = None
        mt5.shutdown()
        log_msg("[*] MT5 Bridge Server đã dừng.")


if __name__ == "__main__":
    start_bridge_server(blocking=True)
