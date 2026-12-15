using System.ComponentModel;
using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using FXTradePanel.Wpf.Models;
using FXTradePanel.Wpf.Services;
using Microsoft.Win32;
using Forms = System.Windows.Forms;

namespace FXTradePanel.Wpf;

public partial class MainWindow : Window
{
    private readonly VpsApiClient _client = new();
    private List<NewsItem> _allNews = new();
    private bool _suppressProfileChange;
    private bool _suppressAutoStartEvent;
    private bool _botEnabled = true;
    private bool _forceExit;
    private Forms.NotifyIcon? _trayIcon;

    public MainWindow()
    {
        InitializeComponent();

        var tfs = new[] { "M1", "M5", "M15", "M30", "H1", "H4", "D1" };
        CmbStTf.ItemsSource = tfs;
        CmbShortTf.ItemsSource = tfs;
        CmbStTf.SelectedItem = "M15";
        CmbShortTf.SelectedItem = "M5";

        _client.OnSyncUpdated += snap => Dispatcher.Invoke(() => ApplySyncSnapshot(snap));
        _client.OnDisconnected += err => Dispatcher.Invoke(() => ApplyDisconnected(err));

        RefreshSettingsUi();
        UpdateServerRequiredState();
        SetupTrayIcon();
        LoadAutoStartCheckbox();
        Loaded += (_, _) => ApplyPinMode(BtnPinTop.IsChecked == true);

        if (_client.HasConfiguredServer)
        {
            TxtVpsStatus.Text = "● Đang kết nối VPS...";
            _client.StartStreamLoop();
        }
        _ = LoadNewsAsync();
    }

    private void SetupTrayIcon()
    {
        try
        {
            var iconStream = Application.GetResourceStream(new Uri("pack://application:,,,/Assets/fx.ico"))?.Stream;
            var menu = new Forms.ContextMenuStrip();
            menu.Items.Add("Mở FX Trade Panel", null, (_, _) => Dispatcher.Invoke(RestoreFromTray));
            menu.Items.Add("Đóng tất cả lệnh", null, (_, _) => _ = ExecuteAndShowAsync("/api/orders/close_all"));
            menu.Items.Add(new Forms.ToolStripSeparator());
            menu.Items.Add("Thoát hoàn toàn", null, (_, _) => Dispatcher.Invoke(() =>
            {
                _forceExit = true;
                Close();
            }));

            _trayIcon = new Forms.NotifyIcon
            {
                Text = "FX Trade Panel",
                Icon = iconStream != null ? new System.Drawing.Icon(iconStream) : System.Drawing.SystemIcons.Application,
                ContextMenuStrip = menu,
                Visible = true
            };
            _trayIcon.DoubleClick += (_, _) => Dispatcher.Invoke(RestoreFromTray);
        }
        catch { }
    }

    private void SnapToBottomRight()
    {
        var workArea = SystemParameters.WorkArea;
        const double margin = 12;
        var w = ActualWidth > 0 ? ActualWidth : Width;
        var h = ActualHeight > 0 ? ActualHeight : Height;
        Left = Math.Max(workArea.Left, workArea.Right - w - margin);
        Top = Math.Max(workArea.Top, workArea.Bottom - h - margin);
        Topmost = BtnPinTop.IsChecked == true;
    }

    private void RestoreFromTray()
    {
        Show();
        WindowState = WindowState.Normal;
        if (BtnPinTop.IsChecked == true)
            SnapToBottomRight();
        Activate();
    }

    private void BtnMinimizeTray_Click(object s, RoutedEventArgs e)
    {
        Hide();
        _trayIcon?.ShowBalloonTip(1500, "FX Trade Panel", "Ứng dụng đang chạy gọn trong khay hệ thống.", Forms.ToolTipIcon.Info);
    }

    protected override void OnClosing(CancelEventArgs e)
    {
        if (!_forceExit && ChkMinimizeToTray.IsChecked == true)
        {
            e.Cancel = true;
            Hide();
            return;
        }
        base.OnClosing(e);
    }

    protected override void OnClosed(EventArgs e)
    {
        _client.StopStreamLoop();
        if (_trayIcon != null)
        {
            _trayIcon.Visible = false;
            _trayIcon.Dispose();
        }
        base.OnClosed(e);
    }

    private void LoadAutoStartCheckbox()
    {
        _suppressAutoStartEvent = true;
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Run", false);
            ChkAutoStartWindows.IsChecked = key?.GetValue("FXTradePanel") != null;
        }
        catch { }
        _suppressAutoStartEvent = false;
    }

    private void ChkAutoStartWindows_Changed(object s, RoutedEventArgs e)
    {
        if (_suppressAutoStartEvent) return;
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"SOFTWARE\Microsoft\Windows\CurrentVersion\Run", true);
            if (key == null) return;
            if (ChkAutoStartWindows.IsChecked == true)
            {
                var exePath = Process.GetCurrentProcess().MainModule?.FileName ?? "";
                if (!string.IsNullOrEmpty(exePath))
                    key.SetValue("FXTradePanel", $"\"{exePath}\"");
                TxtStatusBar.Text = "✅ Đã bật tự động khởi động cùng Windows.";
            }
            else
            {
                key.DeleteValue("FXTradePanel", false);
                TxtStatusBar.Text = "⏸️ Đã tắt tự động khởi động cùng Windows.";
            }
        }
        catch (Exception ex)
        {
            MessageBox.Show($"Không thể cập nhật Registry: {ex.Message}", "Lỗi", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void UpdateServerRequiredState()
    {
        CardServerRequired.Visibility = _client.HasConfiguredServer ? Visibility.Collapsed : Visibility.Visible;
        if (!_client.HasConfiguredServer)
        {
            TxtVpsStatus.Text = "● Chưa cấu hình VPS";
            TxtVpsStatus.Foreground = new SolidColorBrush(Color.FromRgb(251, 169, 55));
        }
    }

    private void ApplySyncSnapshot(SyncSnapshot snap)
    {
        BannerVpsError.Visibility = Visibility.Collapsed;
        TxtVpsStatus.Text = snap.Connected ? "● MT5 VPS: Đã kết nối" : "⚠️ VPS Online (MT5 chưa mở)";
        TxtVpsStatus.Foreground = new SolidColorBrush(snap.Connected ? Color.FromRgb(102, 187, 106) : Color.FromRgb(251, 169, 55));

        var acc = snap.Account;
        TxtHeaderAccount.Text = snap.Connected
            ? $"{acc.Server} (#{acc.Login})  •  {acc.Currency}"
            : "MT5 chưa đăng nhập";

        TxtAccountBalance.Text = $"Balance: {acc.Balance:N2} {acc.Currency}  •  Equity: {acc.Equity:N2}  •  Free Margin: {acc.FreeMargin:N2}";

        // Buy / Sell / Total Stats
        var buys = snap.Positions.Where(p => p.Type == "BUY").ToList();
        var sells = snap.Positions.Where(p => p.Type == "SELL").ToList();

        double buyLots = buys.Sum(p => p.Volume);
        double sellLots = sells.Sum(p => p.Volume);
        double buyPnl = buys.Sum(p => p.Profit);
        double sellPnl = sells.Sum(p => p.Profit);
        double totalPnl = buyPnl + sellPnl;

        TxtBuyCount.Text = $"Số lệnh: {buys.Count}";
        TxtBuyLot.Text = $"Số lot: {buyLots:F2}";
        TxtBuyPnl.Text = $"PnL: {FormatPnl(buyPnl)}";
        TxtBuyPnl.Foreground = PnlBrush(buyPnl);

        TxtSellCount.Text = $"Số lệnh: {sells.Count}";
        TxtSellLot.Text = $"Số lot: {sellLots:F2}";
        TxtSellPnl.Text = $"PnL: {FormatPnl(sellPnl)}";
        TxtSellPnl.Foreground = PnlBrush(sellPnl);

        TxtTotalPnl.Text = $"PnL Tổng: {FormatPnl(totalPnl)}";
        TxtTotalPnl.Foreground = PnlBrush(totalPnl);
        TxtTotalOrdersLots.Text = $"Tổng: {snap.Positions.Count} lệnh  •  {buyLots + sellLots:F2} lot";

        TxtPanelSellLot.Text = $"Sell: {sellLots:F2} lot";
        TxtPanelBuyLot.Text = $"Buy: {buyLots:F2} lot";
        TxtPanelPnl.Text = FormatPnl(totalPnl);
        TxtPanelPnl.Foreground = PnlBrush(totalPnl);

        GridPositions.ItemsSource = snap.Positions;

        // Bot status
        _botEnabled = snap.Bot.BotEnabled;
        TxtBotStatusReason.Text = snap.Bot.StatusReason;
        TxtBotStatusReason.Foreground = new SolidColorBrush(snap.Bot.EffectiveActive ? Color.FromRgb(102, 187, 106) : Color.FromRgb(239, 83, 80));

        if (snap.Bot.BotEnabled)
        {
            BtnToggleBotPanel.Content = snap.Bot.EffectiveActive ? "Bot: BẬT" : "Bot: TẠM DỪNG";
            BtnToggleBotPanel.Background = new SolidColorBrush(snap.Bot.EffectiveActive ? Color.FromRgb(40, 160, 55) : Color.FromRgb(251, 169, 55));
        }
        else
        {
            BtnToggleBotPanel.Content = "Bot: TẮT";
            BtnToggleBotPanel.Background = new SolidColorBrush(Color.FromRgb(200, 20, 39));
        }

        // Signals
        TxtSigSource.Text = $"{snap.Signal.Symbol}  •  Nguồn: {snap.Signal.Source}";
        TxtSigMetrics.Text = $"ADX: {snap.Signal.Adx:F1}  •  ATR: {snap.Signal.Atr:F4}";
        ApplySignalLabel(TxtSuperTrendDir, snap.Signal.SuperTrend);
        ApplySignalLabel(TxtShortTrendDir, snap.Signal.ShortTrend);

        if (snap.Signal.Recommendation == "BUY")
        {
            BoxRecommendation.Background = new SolidColorBrush(Color.FromRgb(20, 51, 28));
            TxtRecTitle.Text = "🟢 ĐỀ XUẤT: NÊN GIAO DỊCH BUY";
            TxtRecTitle.Foreground = new SolidColorBrush(Color.FromRgb(102, 187, 106));
        }
        else if (snap.Signal.Recommendation == "SELL")
        {
            BoxRecommendation.Background = new SolidColorBrush(Color.FromRgb(58, 22, 24));
            TxtRecTitle.Text = "🔴 ĐỀ XUẤT: NÊN GIAO DỊCH SELL";
            TxtRecTitle.Foreground = new SolidColorBrush(Color.FromRgb(239, 83, 80));
        }
        else
        {
            BoxRecommendation.Background = new SolidColorBrush(Color.FromRgb(51, 42, 20));
            TxtRecTitle.Text = "🟡 ĐỀ XUẤT: NGỪNG GIAO DỊCH";
            TxtRecTitle.Foreground = new SolidColorBrush(Color.FromRgb(251, 169, 55));
        }
        TxtRecReason.Text = snap.Signal.Reason;
    }

    private void ApplyDisconnected(string err)
    {
        if (!_client.HasConfiguredServer) return;
        BannerVpsError.Visibility = Visibility.Visible;
        TxtVpsError.Text = $"⚠️ Mất kết nối tới Server VPS: {err}";
        TxtVpsStatus.Text = "● MẤT KẾT NỐI VPS!";
        TxtVpsStatus.Foreground = new SolidColorBrush(Color.FromRgb(239, 83, 80));
    }

    private static void ApplySignalLabel(TextBlock tb, string dir)
    {
        if (dir == "UP")
        {
            tb.Text = "TĂNG ▲";
            tb.Foreground = new SolidColorBrush(Color.FromRgb(102, 187, 106));
        }
        else if (dir == "DOWN")
        {
            tb.Text = "GIẢM ▼";
            tb.Foreground = new SolidColorBrush(Color.FromRgb(239, 83, 80));
        }
        else
        {
            tb.Text = "SIDEWAY ▬";
            tb.Foreground = new SolidColorBrush(Color.FromRgb(251, 169, 55));
        }
    }

    private static string FormatPnl(double val) => $"{(val >= 0 ? "+" : "-")}${Math.Abs(val):F2}";
    private static SolidColorBrush PnlBrush(double val) =>
        new(val >= 0 ? Color.FromRgb(102, 187, 106) : Color.FromRgb(239, 83, 80));

    private async Task ExecuteAndShowAsync(string endpoint, object? body = null)
    {
        TxtStatusBar.Text = "Đang gửi lệnh lên VPS...";
        var (ok, msg) = await _client.SendCommandAsync(endpoint, body);
        TxtStatusBar.Text = (ok ? "⚡ " : "⚠️ ") + msg;
    }

    // --- PANEL BUTTONS ---
    private void BtnCloseAll_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/close_all");
    private void BtnCloseSell_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/close_sell");
    private void BtnCloseSellPlus_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/close_sell_plus");
    private void BtnCloseBuy_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/close_buy");
    private void BtnCloseBuyPlus_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/close_buy_plus");
    private void BtnTpSell_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/modify_tp", new { scope = "sell", pips = _client.Settings.DefaultTpPips });
    private void BtnTpBuy_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/modify_tp", new { scope = "buy", pips = _client.Settings.DefaultTpPips });
    private void BtnSlSell_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/modify_sl", new { scope = "sell", be = _client.Settings.DefaultSlBe, pips = _client.Settings.DefaultSlPips });
    private void BtnSlBuy_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/orders/modify_sl", new { scope = "buy", be = _client.Settings.DefaultSlBe, pips = _client.Settings.DefaultSlPips });
    private void BtnToggleBot_Click(object s, RoutedEventArgs e) => _ = ExecuteAndShowAsync("/api/bot/toggle", new { enabled = !_botEnabled });

    private void BtnModifyTp_Click(object s, RoutedEventArgs e)
    {
        var dlg = new ModifyTpSlDialog(true) { Owner = this };
        if (dlg.ShowDialog() == true)
            _ = ExecuteAndShowAsync("/api/orders/modify_tp", new { scope = dlg.SelectedScope, clear = dlg.IsClear, pips = dlg.Pips ?? 0 });
    }

    private void BtnModifySl_Click(object s, RoutedEventArgs e)
    {
        var dlg = new ModifyTpSlDialog(false) { Owner = this };
        if (dlg.ShowDialog() == true)
            _ = ExecuteAndShowAsync("/api/orders/modify_sl", new { scope = dlg.SelectedScope, clear = dlg.IsClear, be = dlg.IsBe, pips = dlg.Pips ?? 0 });
    }

    // --- BOT & SIGNALS ---
    private void BtnSaveSchedule_Click(object s, RoutedEventArgs e) =>
        _ = ExecuteAndShowAsync("/api/bot/schedule", new
        {
            schedule_enabled = ChkScheduleEnabled.IsChecked == true,
            start_time = TxtBotStart.Text.Trim(),
            stop_time = TxtBotStop.Text.Trim(),
            auto_pause_on_sideway = ChkAutoPauseSideway.IsChecked == true
        });

    private void BtnSaveSignalConfig_Click(object s, RoutedEventArgs e) =>
        _ = ExecuteAndShowAsync("/api/signals/config", new
        {
            symbol = TxtSigSymbol.Text.Trim(),
            supertrend_tf = CmbStTf.SelectedItem?.ToString() ?? "M15",
            short_trend_tf = CmbShortTf.SelectedItem?.ToString() ?? "M5",
            atr_period = int.TryParse(TxtSigAtrP.Text, out var ap) ? ap : 10,
            atr_multiplier = double.TryParse(TxtSigAtrM.Text, out var am) ? am : 3.0,
            min_adx = double.TryParse(TxtSigMinAdx.Text, out var ma) ? ma : 20.0,
            min_consecutive_bars = int.TryParse(TxtSigMinBars.Text, out var mb) ? mb : 2,
            confirm_closed_bar = ChkSigClosedBar.IsChecked == true
        });

    // --- NEWS ---
    private async Task LoadNewsAsync()
    {
        _allNews = await _client.FetchNewsAsync();
        GridNews.ItemsSource = _allNews;
    }

    private void BtnRefreshNews_Click(object s, RoutedEventArgs e) => _ = LoadNewsAsync();

    private void BtnFilterNews_Click(object s, RoutedEventArgs e)
    {
        if (s is not Button btn || btn.Tag is not string tag) return;
        GridNews.ItemsSource = tag switch
        {
            "HIGH" => _allNews.Where(n => n.Impact.Equals("High", StringComparison.OrdinalIgnoreCase)).ToList(),
            "USD" => _allNews.Where(n => n.Currency == "USD").ToList(),
            _ => _allNews
        };
    }

    // --- SETTINGS ---
    private void RefreshSettingsUi()
    {
        _suppressProfileChange = true;
        CmbVpsProfiles.ItemsSource = null;
        CmbVpsProfiles.ItemsSource = _client.Settings.Profiles;
        var active = _client.ActiveProfile;
        CmbVpsProfiles.SelectedItem = active;
        _suppressProfileChange = false;

        TxtProfileName.Text = active?.Name ?? "";
        TxtVpsUrl.Text = active?.Url ?? "";
        TxtApiKey.Password = active?.ApiKey ?? "";
        TxtHmacSecret.Password = active?.HmacSecret ?? "";
        TxtSyncInterval.Text = _client.Settings.SyncIntervalMs.ToString();

        TxtDefaultSymbol.Text = _client.Settings.DefaultSymbol;
        TxtDefaultTp.Text = _client.Settings.DefaultTpPips.ToString();
        ChkDefaultSlBe.IsChecked = _client.Settings.DefaultSlBe;
        TxtDefaultSl.Text = _client.Settings.DefaultSlPips.ToString();
        TxtDeviation.Text = _client.Settings.Deviation.ToString();
        TxtMagic.Text = _client.Settings.Magic.ToString();
        TxtComment.Text = _client.Settings.Comment;
    }

    private void CmbVpsProfiles_SelectionChanged(object s, SelectionChangedEventArgs e)
    {
        if (_suppressProfileChange) return;
        if (CmbVpsProfiles.SelectedItem is VpsProfile p)
        {
            _client.Settings.ActiveProfileId = p.Id;
            _client.SaveSettings();
            RefreshSettingsUi();
            UpdateServerRequiredState();
            _client.StartStreamLoop();
        }
    }

    private void BtnDeleteProfile_Click(object s, RoutedEventArgs e)
    {
        if (_client.ActiveProfile == null) return;
        _client.Settings.Profiles.RemoveAll(p => p.Id == _client.ActiveProfile.Id);
        _client.Settings.ActiveProfileId = _client.Settings.Profiles.FirstOrDefault()?.Id ?? "";
        _client.SaveSettings();
        RefreshSettingsUi();
        UpdateServerRequiredState();
        _client.StopStreamLoop();
    }

    private async void BtnTestVps_Click(object s, RoutedEventArgs e)
    {
        SaveProfileInternal(startStream: false);
        var (_, msg) = await _client.TestHealthAsync();
        TxtStatusBar.Text = msg;
        MessageBox.Show(msg, "Kiểm tra VPS", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    private void BtnSaveProfile_Click(object s, RoutedEventArgs e)
    {
        if (SaveProfileInternal(startStream: true))
            TxtStatusBar.Text = "✅ Đã lưu hồ sơ VPS (mã hóa DPAPI) và bắt đầu đồng bộ SSE!";
    }

    private bool SaveProfileInternal(bool startStream)
    {
        var url = TxtVpsUrl.Text.Trim();
        if (!url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) &&
            !url.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
        {
            MessageBox.Show("URL VPS phải bắt đầu bằng http:// hoặc https://", "Lỗi", MessageBoxButton.OK, MessageBoxImage.Warning);
            return false;
        }

        var name = string.IsNullOrWhiteSpace(TxtProfileName.Text) ? "VPS Cá nhân" : TxtProfileName.Text.Trim();
        var existing = _client.Settings.Profiles.FirstOrDefault(p => p.Name.Equals(name, StringComparison.OrdinalIgnoreCase));
        if (existing == null)
        {
            existing = new VpsProfile { Name = name };
            _client.Settings.Profiles.Add(existing);
        }
        existing.Url = url;
        existing.ApiKey = TxtApiKey.Password.Trim();
        existing.HmacSecret = TxtHmacSecret.Password.Trim();

        _client.Settings.ActiveProfileId = existing.Id;
        if (int.TryParse(TxtSyncInterval.Text, out var ms))
            _client.Settings.SyncIntervalMs = Math.Clamp(ms, 1000, 60000);

        _client.SaveSettings();
        RefreshSettingsUi();
        UpdateServerRequiredState();
        if (startStream) _client.StartStreamLoop();
        return true;
    }

    private async void BtnSyncMt5Config_Click(object s, RoutedEventArgs e)
    {
        _client.Settings.DefaultSymbol = TxtDefaultSymbol.Text.Trim();
        if (double.TryParse(TxtDefaultTp.Text, out var tp)) _client.Settings.DefaultTpPips = tp;
        _client.Settings.DefaultSlBe = ChkDefaultSlBe.IsChecked == true;
        if (double.TryParse(TxtDefaultSl.Text, out var sl)) _client.Settings.DefaultSlPips = sl;
        if (int.TryParse(TxtDeviation.Text, out var dev)) _client.Settings.Deviation = dev;
        if (long.TryParse(TxtMagic.Text, out var mag)) _client.Settings.Magic = mag;
        _client.Settings.Comment = TxtComment.Text.Trim();
        _client.SaveSettings();

        var (_, msg) = await _client.SendCommandAsync("/api/config", new
        {
            default_tp_pips = _client.Settings.DefaultTpPips,
            default_sl_pips = _client.Settings.DefaultSlPips,
            default_sl_be = _client.Settings.DefaultSlBe,
            deviation = _client.Settings.Deviation,
            magic = _client.Settings.Magic,
            comment = _client.Settings.Comment
        });
        TxtStatusBar.Text = msg;
    }

    private void BtnPinTop_Changed(object s, RoutedEventArgs e) => ApplyPinMode(BtnPinTop.IsChecked == true);
    private void BtnRestoreFull_Click(object s, RoutedEventArgs e) => BtnPinTop.IsChecked = false;

    private void FloatingPanelHeader_MouseLeftButtonDown(object s, System.Windows.Input.MouseButtonEventArgs e)
    {
        if (e.LeftButton == System.Windows.Input.MouseButtonState.Pressed)
            DragMove();
    }

    private void ApplyPinMode(bool pinned)
    {
        if (!IsLoaded) return;

        if (pinned)
        {
            MainTabs.SelectedIndex = 0;
            foreach (TabItem item in MainTabs.Items)
                item.Visibility = Visibility.Collapsed;

            HeaderBar.Visibility = Visibility.Collapsed;
            StatusBarBorder.Visibility = Visibility.Collapsed;
            StatsCardsGrid.Visibility = Visibility.Collapsed;
            PositionsCard.Visibility = Visibility.Collapsed;
            FloatingPanelHeader.Visibility = Visibility.Visible;

            MainTabs.Margin = new Thickness(0);
            TabControlScroll.Padding = new Thickness(0);
            TabControlScroll.VerticalScrollBarVisibility = ScrollBarVisibility.Disabled;
            ColCommandPanel.Width = new GridLength(1, GridUnitType.Star);
            ColPositions.Width = new GridLength(0);
            CommandPanelCard.Margin = new Thickness(0);
            CommandPanelCard.CornerRadius = new CornerRadius(0);

            WindowStyle = WindowStyle.None;
            ResizeMode = ResizeMode.NoResize;
            MinWidth = 340;
            MinHeight = 200;
            Width = 360;
            SizeToContent = SizeToContent.Height;
            Topmost = true;

            Dispatcher.BeginInvoke(new Action(SnapToBottomRight), System.Windows.Threading.DispatcherPriority.Loaded);
        }
        else
        {
            foreach (TabItem item in MainTabs.Items)
                item.Visibility = Visibility.Visible;

            HeaderBar.Visibility = Visibility.Visible;
            StatusBarBorder.Visibility = Visibility.Visible;
            StatsCardsGrid.Visibility = Visibility.Visible;
            PositionsCard.Visibility = Visibility.Visible;
            FloatingPanelHeader.Visibility = Visibility.Collapsed;

            MainTabs.Margin = new Thickness(12, 8, 12, 4);
            TabControlScroll.Padding = new Thickness(4, 10, 4, 10);
            TabControlScroll.VerticalScrollBarVisibility = ScrollBarVisibility.Auto;
            ColCommandPanel.Width = new GridLength(360);
            ColPositions.Width = new GridLength(1, GridUnitType.Star);
            CommandPanelCard.Margin = new Thickness(0, 0, 12, 0);
            CommandPanelCard.CornerRadius = new CornerRadius(20);

            Topmost = false;
            SizeToContent = SizeToContent.Manual;
            WindowStyle = WindowStyle.SingleBorderWindow;
            ResizeMode = ResizeMode.CanResize;
            MinWidth = 900;
            MinHeight = 680;
            Width = 1060;
            Height = 780;

            Dispatcher.BeginInvoke(new Action(() =>
            {
                var workArea = SystemParameters.WorkArea;
                Left = Math.Max(workArea.Left, workArea.Left + (workArea.Width - Width) / 2);
                Top = Math.Max(workArea.Top, workArea.Top + (workArea.Height - Height) / 2);
            }), System.Windows.Threading.DispatcherPriority.Loaded);
        }
    }

    private void BtnGoSettings_Click(object s, RoutedEventArgs e) => MainTabs.SelectedIndex = 3;
    private void BtnRetryVps_Click(object s, RoutedEventArgs e) => _client.StartStreamLoop();
}
