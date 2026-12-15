using System.IO;
using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using FXTradePanel.Wpf.Models;

namespace FXTradePanel.Wpf.Services;

public class SyncSnapshot
{
    public bool Connected { get; set; }
    public AccountInfo Account { get; set; } = new();
    public List<TradePosition> Positions { get; set; } = new();
    public SignalStatus Signal { get; set; } = new();
    public BotStatus Bot { get; set; } = new();
}

public class VpsApiClient
{
    private static readonly string SettingsDir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "FXTradePanel");
    private static readonly string SettingsPath = Path.Combine(SettingsDir, "client_settings.json");

    private readonly HttpClient _http;
    private readonly HttpClient _streamHttp;
    public ClientSettings Settings { get; private set; }

    public event Action<SyncSnapshot>? OnSyncUpdated;
    public event Action<string>? OnDisconnected;

    private CancellationTokenSource? _streamCts;

    public VpsApiClient()
    {
        _http = new HttpClient { Timeout = TimeSpan.FromSeconds(6) };
        _streamHttp = new HttpClient { Timeout = TimeSpan.FromSeconds(75) };
        Settings = LoadSettings();
    }

    public VpsProfile? ActiveProfile =>
        Settings.Profiles.FirstOrDefault(p => p.Id == Settings.ActiveProfileId);

    public bool HasConfiguredServer =>
        ActiveProfile is { Url: var u } &&
        (u.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
         u.StartsWith("https://", StringComparison.OrdinalIgnoreCase));

    private ClientSettings LoadSettings()
    {
        try
        {
            if (File.Exists(SettingsPath))
            {
                var json = File.ReadAllText(SettingsPath, Encoding.UTF8);
                var cfg = JsonSerializer.Deserialize<ClientSettings>(json);
                if (cfg != null)
                {
                    foreach (var p in cfg.Profiles)
                    {
                        p.ApiKey = UnprotectString(p.ApiKey);
                        p.HmacSecret = UnprotectString(p.HmacSecret);
                    }
                    return cfg;
                }
            }
        }
        catch { }
        return new ClientSettings();
    }

    public void SaveSettings()
    {
        Directory.CreateDirectory(SettingsDir);
        var clone = JsonSerializer.Deserialize<ClientSettings>(JsonSerializer.Serialize(Settings)) ?? new ClientSettings();
        foreach (var p in clone.Profiles)
        {
            p.ApiKey = ProtectString(p.ApiKey);
            p.HmacSecret = ProtectString(p.HmacSecret);
        }
        var json = JsonSerializer.Serialize(clone, new JsonSerializerOptions { WriteIndented = true });
        File.WriteAllText(SettingsPath, json, Encoding.UTF8);
    }

    private static string ProtectString(string plain)
    {
        if (string.IsNullOrEmpty(plain)) return "";
        try
        {
            var bytes = ProtectedData.Protect(Encoding.UTF8.GetBytes(plain), null, DataProtectionScope.CurrentUser);
            return "DPAPI:" + Convert.ToBase64String(bytes);
        }
        catch { return plain; }
    }

    private static string UnprotectString(string stored)
    {
        if (string.IsNullOrEmpty(stored) || !stored.StartsWith("DPAPI:")) return stored;
        try
        {
            var raw = Convert.FromBase64String(stored[6..]);
            var bytes = ProtectedData.Unprotect(raw, null, DataProtectionScope.CurrentUser);
            return Encoding.UTF8.GetString(bytes);
        }
        catch { return ""; }
    }

    private HttpRequestMessage BuildSignedRequest(HttpMethod method, string endpoint, string rawBody = "")
    {
        var profile = ActiveProfile ?? throw new InvalidOperationException("Chưa cấu hình Server VPS.");
        var fullUrl = $"{profile.Url.TrimEnd('/')}{endpoint}";
        var req = new HttpRequestMessage(method, fullUrl);

        if (!string.IsNullOrWhiteSpace(profile.ApiKey))
            req.Headers.Add("X-API-Key", profile.ApiKey.Trim());

        if (!string.IsNullOrWhiteSpace(profile.HmacSecret))
        {
            var uri = new Uri(fullUrl);
            var path = uri.AbsolutePath.TrimEnd('/');
            if (string.IsNullOrEmpty(path)) path = "/";

            var ts = DateTimeOffset.UtcNow.ToUnixTimeSeconds().ToString();
            var nonce = Guid.NewGuid().ToString("N");
            var canonical = $"{method.Method}|{path}|{ts}|{nonce}|{rawBody}";

            using var hmac = new HMACSHA256(Encoding.UTF8.GetBytes(profile.HmacSecret.Trim()));
            var hash = hmac.ComputeHash(Encoding.UTF8.GetBytes(canonical));
            var sig = Convert.ToHexString(hash).ToLowerInvariant();

            req.Headers.Add("X-Timestamp", ts);
            req.Headers.Add("X-Nonce", nonce);
            req.Headers.Add("X-Signature", sig);
        }

        if (method == HttpMethod.Post)
            req.Content = new StringContent(rawBody, Encoding.UTF8, "application/json");

        return req;
    }

    public void StartStreamLoop()
    {
        StopStreamLoop();
        if (!HasConfiguredServer) return;

        _streamCts = new CancellationTokenSource();
        var ct = _streamCts.Token;

        Task.Run(async () =>
        {
            int failCount = 0;
            while (!ct.IsCancellationRequested)
            {
                if (!HasConfiguredServer)
                {
                    await Task.Delay(2000, ct);
                    continue;
                }

                try
                {
                    var intervalSec = Math.Clamp(Settings.SyncIntervalMs / 1000.0, 1.0, 60.0);
                    using var req = BuildSignedRequest(HttpMethod.Get, $"/api/stream?interval={intervalSec:F1}");
                    using var resp = await _streamHttp.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct);
                    if (!resp.IsSuccessStatusCode)
                    {
                        failCount++;
                        if (failCount >= 2) OnDisconnected?.Invoke($"HTTP {(int)resp.StatusCode}");
                        await Task.Delay(3000, ct);
                        continue;
                    }

                    failCount = 0;
                    await using var stream = await resp.Content.ReadAsStreamAsync(ct);
                    using var reader = new StreamReader(stream, Encoding.UTF8);

                    while (!ct.IsCancellationRequested)
                    {
                        var line = await reader.ReadLineAsync(ct);
                        if (line == null) break;
                        if (line.StartsWith("data:"))
                        {
                            var json = line[5..].Trim();
                            if (!string.IsNullOrEmpty(json))
                            {
                                var snap = ParseStreamPayload(json);
                                if (snap != null) OnSyncUpdated?.Invoke(snap);
                            }
                        }
                    }
                }
                catch (OperationCanceledException) { break; }
                catch (Exception ex)
                {
                    failCount++;
                    if (failCount >= 2) OnDisconnected?.Invoke(ex.Message);
                }

                try { await Task.Delay(3000, ct); } catch { break; }
            }
        }, ct);
    }

    public void StopStreamLoop()
    {
        try { _streamCts?.Cancel(); } catch { }
        _streamCts = null;
    }

    private SyncSnapshot? ParseStreamPayload(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            var snap = new SyncSnapshot
            {
                Connected = root.TryGetProperty("connected", out var c) && c.GetBoolean()
            };

            if (root.TryGetProperty("account", out var acc) && acc.ValueKind == JsonValueKind.Object)
            {
                snap.Account = new AccountInfo
                {
                    IsConnected = snap.Connected,
                    Login = acc.TryGetProperty("login", out var l) ? l.GetInt64() : 0,
                    Server = acc.TryGetProperty("server", out var s) ? s.GetString() ?? "" : "",
                    Balance = acc.TryGetProperty("balance", out var b) ? b.GetDouble() : 0,
                    Equity = acc.TryGetProperty("equity", out var eq) ? eq.GetDouble() : 0,
                    Margin = acc.TryGetProperty("margin", out var m) ? m.GetDouble() : 0,
                    FreeMargin = acc.TryGetProperty("free_margin", out var fm) ? fm.GetDouble() : 0,
                    Profit = acc.TryGetProperty("profit", out var p) ? p.GetDouble() : 0,
                    Currency = acc.TryGetProperty("currency", out var cur) ? cur.GetString() ?? "USC" : "USC"
                };
            }

            if (root.TryGetProperty("positions", out var posArr) && posArr.ValueKind == JsonValueKind.Array)
            {
                foreach (var el in posArr.EnumerateArray())
                {
                    snap.Positions.Add(new TradePosition
                    {
                        Ticket = el.GetProperty("ticket").GetInt64(),
                        Symbol = el.GetProperty("symbol").GetString() ?? "",
                        Type = el.GetProperty("type").GetString() ?? "BUY",
                        Volume = el.GetProperty("volume").GetDouble(),
                        OpenPrice = el.GetProperty("open_price").GetDouble(),
                        CurrentPrice = el.GetProperty("current_price").GetDouble(),
                        Sl = el.GetProperty("sl").GetDouble(),
                        Tp = el.GetProperty("tp").GetDouble(),
                        Profit = el.GetProperty("profit").GetDouble()
                    });
                }
            }

            if (root.TryGetProperty("signal", out var sig) && sig.ValueKind == JsonValueKind.Object)
            {
                snap.Signal.Symbol = sig.TryGetProperty("symbol", out var ss) ? ss.GetString() ?? "XAUUSDc" : "XAUUSDc";
                snap.Signal.SuperTrend = sig.TryGetProperty("supertrend", out var st) ? st.GetString() ?? "SIDEWAY" : "SIDEWAY";
                snap.Signal.ShortTrend = sig.TryGetProperty("short_trend", out var sh) ? sh.GetString() ?? "SIDEWAY" : "SIDEWAY";
                snap.Signal.Recommendation = sig.TryGetProperty("recommendation", out var rec) ? rec.GetString() ?? "STOP_TRADING" : "STOP_TRADING";
                snap.Signal.Reason = sig.TryGetProperty("reason", out var rsn) ? rsn.GetString() ?? "" : "";
                snap.Signal.Adx = sig.TryGetProperty("adx", out var adx) ? adx.GetDouble() : 0;
                snap.Signal.Atr = sig.TryGetProperty("atr", out var atr) ? atr.GetDouble() : 0;
                snap.Signal.Source = sig.TryGetProperty("source", out var src) ? src.GetString() ?? "BRIDGE_CALC" : "BRIDGE_CALC";
                if (sig.TryGetProperty("config", out var sc) && sc.ValueKind == JsonValueKind.Object)
                {
                    snap.Signal.SuperTrendTf = sc.TryGetProperty("supertrend_tf", out var tf1) ? tf1.GetString() ?? "M15" : "M15";
                    snap.Signal.ShortTrendTf = sc.TryGetProperty("short_trend_tf", out var tf2) ? tf2.GetString() ?? "M5" : "M5";
                    snap.Signal.AtrPeriod = sc.TryGetProperty("atr_period", out var ap) ? ap.GetInt32() : 10;
                    snap.Signal.AtrMultiplier = sc.TryGetProperty("atr_multiplier", out var am) ? am.GetDouble() : 3.0;
                    snap.Signal.MinAdx = sc.TryGetProperty("min_adx", out var ma) ? ma.GetDouble() : 20.0;
                    snap.Signal.MinConsecutiveBars = sc.TryGetProperty("min_consecutive_bars", out var mb) ? mb.GetInt32() : 2;
                    snap.Signal.ConfirmClosedBar = !sc.TryGetProperty("confirm_closed_bar", out var cb) || cb.GetBoolean();
                }
            }

            if (root.TryGetProperty("bot", out var bot) && bot.ValueKind == JsonValueKind.Object)
            {
                snap.Bot.BotEnabled = bot.TryGetProperty("bot_enabled", out var be) && be.GetBoolean();
                snap.Bot.ScheduleEnabled = bot.TryGetProperty("schedule_enabled", out var se) && se.GetBoolean();
                snap.Bot.StartTime = bot.TryGetProperty("start_time", out var stt) ? stt.GetString() ?? "08:00" : "08:00";
                snap.Bot.StopTime = bot.TryGetProperty("stop_time", out var spt) ? spt.GetString() ?? "22:30" : "22:30";
                snap.Bot.AutoPauseOnSideway = bot.TryGetProperty("auto_pause_on_sideway", out var apw) && apw.GetBoolean();
                snap.Bot.EffectiveActive = bot.TryGetProperty("effective_active", out var ea) && ea.GetBoolean();
                snap.Bot.StatusReason = bot.TryGetProperty("status_reason", out var sr) ? sr.GetString() ?? "" : "";
            }

            return snap;
        }
        catch
        {
            return null;
        }
    }

    public async Task<(bool Ok, string Message)> SendCommandAsync(string endpoint, object? body = null)
    {
        if (!HasConfiguredServer)
            return (false, "Chưa cấu hình Server VPS trong Cài đặt.");

        try
        {
            var rawBody = body == null ? "{}" : JsonSerializer.Serialize(body);
            using var req = BuildSignedRequest(HttpMethod.Post, endpoint, rawBody);
            using var resp = await _http.SendAsync(req);
            var text = await resp.Content.ReadAsStringAsync();

            using var doc = JsonDocument.Parse(text);
            var ok = doc.RootElement.TryGetProperty("success", out var s) && s.GetBoolean();
            var msg = doc.RootElement.TryGetProperty("message", out var m) ? m.GetString() ?? "Hoàn tất" : "Hoàn tất";
            return (resp.IsSuccessStatusCode && ok, msg);
        }
        catch (TaskCanceledException)
        {
            return (false, "Không có tín hiệu từ server (Quá thời gian phản hồi)");
        }
        catch (Exception ex)
        {
            return (false, $"Lỗi kết nối server: {ex.Message}");
        }
    }

    public async Task<(bool Ok, string Message)> TestHealthAsync()
    {
        if (!HasConfiguredServer) return (false, "Vui lòng nhập URL Server VPS.");
        try
        {
            using var req = BuildSignedRequest(HttpMethod.Get, "/api/health");
            using var resp = await _http.SendAsync(req);
            var text = await resp.Content.ReadAsStringAsync();
            if (!resp.IsSuccessStatusCode) return (false, $"HTTP {(int)resp.StatusCode}: Sai API Key / HMAC Secret");
            using var doc = JsonDocument.Parse(text);
            var msg = doc.RootElement.TryGetProperty("message", out var m) ? m.GetString() ?? "Kết nối thành công" : "Kết nối thành công";
            var mt5Ok = doc.RootElement.TryGetProperty("mt5_connected", out var mc) && mc.GetBoolean();
            return (true, mt5Ok ? $"✅ {msg} (MT5 sẵn sàng)" : $"⚠️ {msg} (MT5 chưa đăng nhập)");
        }
        catch (Exception ex)
        {
            return (false, $"❌ Không thể kết nối VPS: {ex.Message}");
        }
    }

    public async Task<List<NewsItem>> FetchNewsAsync()
    {
        var list = new List<(DateTimeOffset Dt, NewsItem Item)>();
        try
        {
            var vnTz = TimeZoneInfo.FindSystemTimeZoneById("SE Asia Standard Time");
            var json = await _http.GetStringAsync("https://nfs.faireconomy.media/ff_calendar_thisweek.json");
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.ValueKind != JsonValueKind.Array) return new();

            foreach (var el in doc.RootElement.EnumerateArray())
            {
                var impact = el.TryGetProperty("impact", out var imp) ? imp.GetString() ?? "Low" : "Low";
                var ccy = el.TryGetProperty("country", out var c) ? c.GetString() ?? "" : "";
                if (impact == "Low" && ccy is not ("USD" or "EUR" or "GBP" or "JPY")) continue;

                var dateRaw = el.TryGetProperty("date", out var d) ? d.GetString() ?? "" : "";
                DateTimeOffset dto = DateTimeOffset.TryParse(dateRaw, out var parsed)
                    ? TimeZoneInfo.ConvertTime(parsed, vnTz)
                    : DateTimeOffset.UtcNow.ToOffset(TimeSpan.FromHours(7));

                list.Add((dto, new NewsItem
                {
                    Title = el.TryGetProperty("title", out var t) ? t.GetString() ?? "" : "",
                    Currency = ccy,
                    Impact = impact,
                    TimeLabel = dto.ToString("dd/MM HH:mm") + " (VN)",
                    Forecast = el.TryGetProperty("forecast", out var f) ? f.GetString() ?? "" : "",
                    Previous = el.TryGetProperty("previous", out var p) ? p.GetString() ?? "" : ""
                }));
            }
        }
        catch { }

        return list
            .OrderByDescending(x => x.Item.Impact.Equals("High", StringComparison.OrdinalIgnoreCase))
            .ThenBy(x => x.Dt)
            .Select(x => x.Item)
            .ToList();
    }
}
