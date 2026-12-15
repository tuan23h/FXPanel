namespace FXTradePanel.Wpf.Models;

public class VpsProfile
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N")[..8];
    public string Name { get; set; } = "VPS Cá nhân";
    public string Url { get; set; } = "";
    public string ApiKey { get; set; } = "";
    public string HmacSecret { get; set; } = "";

    public override string ToString() => $"{Name} ({Url})";
}

public class TradePosition
{
    public long Ticket { get; set; }
    public string Symbol { get; set; } = "";
    public string Type { get; set; } = "BUY";
    public double Volume { get; set; }
    public double OpenPrice { get; set; }
    public double CurrentPrice { get; set; }
    public double Sl { get; set; }
    public double Tp { get; set; }
    public double Profit { get; set; }
}

public class AccountInfo
{
    public long Login { get; set; }
    public string Server { get; set; } = "";
    public double Balance { get; set; }
    public double Equity { get; set; }
    public double Margin { get; set; }
    public double FreeMargin { get; set; }
    public double Profit { get; set; }
    public string Currency { get; set; } = "USC";
    public bool IsConnected { get; set; }
}

public class SignalStatus
{
    public string Symbol { get; set; } = "XAUUSDc";
    public string SuperTrend { get; set; } = "SIDEWAY";
    public string ShortTrend { get; set; } = "SIDEWAY";
    public string Recommendation { get; set; } = "STOP_TRADING";
    public string Reason { get; set; } = "Đang chờ dữ liệu từ VPS...";
    public double Adx { get; set; }
    public double Atr { get; set; }
    public string Source { get; set; } = "BRIDGE_CALC";
    public string SuperTrendTf { get; set; } = "M15";
    public string ShortTrendTf { get; set; } = "M5";
    public int AtrPeriod { get; set; } = 10;
    public double AtrMultiplier { get; set; } = 3.0;
    public double MinAdx { get; set; } = 20.0;
    public int MinConsecutiveBars { get; set; } = 2;
    public bool ConfirmClosedBar { get; set; } = true;
}

public class BotStatus
{
    public bool BotEnabled { get; set; } = true;
    public bool ScheduleEnabled { get; set; }
    public string StartTime { get; set; } = "08:00";
    public string StopTime { get; set; } = "22:30";
    public bool AutoPauseOnSideway { get; set; }
    public bool EffectiveActive { get; set; } = true;
    public string StatusReason { get; set; } = "Đang chờ kết nối";
}

public class NewsItem
{
    public string Title { get; set; } = "";
    public string Currency { get; set; } = "USD";
    public string Impact { get; set; } = "Medium";
    public string TimeLabel { get; set; } = "";
    public string Forecast { get; set; } = "";
    public string Previous { get; set; } = "";
}

public class ClientSettings
{
    public List<VpsProfile> Profiles { get; set; } = new();
    public string ActiveProfileId { get; set; } = "";
    public int SyncIntervalMs { get; set; } = 5000;
    public string DefaultSymbol { get; set; } = "XAUUSDc";
    public double DefaultTpPips { get; set; } = 30.0;
    public double DefaultSlPips { get; set; } = 25.0;
    public bool DefaultSlBe { get; set; } = true;
    public int Deviation { get; set; } = 20;
    public long Magic { get; set; } = 100000;
    public string Comment { get; set; } = "FXTradePanel";
}
