//+------------------------------------------------------------------+
//|                            SuperTrend_ShortTrend_Notifier.mq5    |
//|         EA Chỉ Báo SuperTrend & Trend Ngắn Hạn (Chống Nhiễu)     |
//+------------------------------------------------------------------+
#property copyright "Forex Assistant"
#property version   "1.00"
#property strict

input string          InpBridgeUrl         = "http://127.0.0.1:8000/api/signals/push"; // URL MT5 Bridge Server
input string          InpApiKey            = "";           // API Key của Bridge Server
input int             InpTimerSeconds      = 5;            // Chu kỳ kiểm tra (giây)

input group           "=== CÀI ĐẶT SUPERTREND ==="
input ENUM_TIMEFRAMES InpSuperTrendTF      = PERIOD_M15;   // Khung thời gian SuperTrend
input int             InpATRPeriod         = 10;           // Chu kỳ ATR
input double          InpATRMultiplier     = 3.0;          // Hệ số nhân ATR

input group           "=== CÀI ĐẶT TREND NGẮN HẠN ==="
input ENUM_TIMEFRAMES InpShortTrendTF      = PERIOD_M5;    // Khung thời gian Trend ngắn hạn
input int             InpFastEMA           = 9;            // EMA Nhanh
input int             InpSlowEMA           = 21;           // EMA Chậm
input int             InpADXPeriod         = 14;           // Chu kỳ ADX (Lọc Sideway)
input double          InpMinADX            = 20.0;         // ADX tối thiểu (dưới mức này = Sideway)

input group           "=== BỘ LỌC CHỐNG NHIỄU ==="
input bool            InpConfirmClosedBar  = true;         // Chỉ xác nhận khi nến đã đóng
input int             InpMinConsecutive    = 2;            // Số nến liên tiếp xác nhận xu hướng
input int             InpCooldownSeconds   = 30;           // Thời gian chờ giữa 2 lần đẩy thông báo

int hAtrST = INVALID_HANDLE;
int hFastEMA = INVALID_HANDLE;
int hSlowEMA = INVALID_HANDLE;
int hADX = INVALID_HANDLE;

ENUM_TIMEFRAMES activeStTF;
ENUM_TIMEFRAMES activeShortTF;
int activeAtrPeriod;
double activeAtrMult;
double activeMinAdx;
bool activeClosedBar;
int activeMinConsec;

string lastRecommendation = "";
datetime lastPushTime = 0;

//+------------------------------------------------------------------+
ENUM_TIMEFRAMES ParseTF(string tf)
{
   if(tf == "M1")  return PERIOD_M1;
   if(tf == "M5")  return PERIOD_M5;
   if(tf == "M15") return PERIOD_M15;
   if(tf == "M30") return PERIOD_M30;
   if(tf == "H1")  return PERIOD_H1;
   if(tf == "H4")  return PERIOD_H4;
   if(tf == "D1")  return PERIOD_D1;
   return activeStTF;
}

string ExtractJsonString(string json, string key, string defVal)
{
   int pos = StringFind(json, "\"" + key + "\"");
   if(pos < 0) return defVal;
   int colon = StringFind(json, ":", pos);
   int q1 = StringFind(json, "\"", colon);
   int q2 = StringFind(json, "\"", q1 + 1);
   if(q1 >= 0 && q2 > q1) return StringSubstr(json, q1 + 1, q2 - q1 - 1);
   return defVal;
}

double ExtractJsonNumber(string json, string key, double defVal)
{
   int pos = StringFind(json, "\"" + key + "\"");
   if(pos < 0) return defVal;
   int colon = StringFind(json, ":", pos);
   if(colon < 0) return defVal;
   string tail = StringSubstr(json, colon + 1, 20);
   StringTrimLeft(tail);
   return StringToDouble(tail);
}

void InitIndicatorHandles()
{
   if(hAtrST != INVALID_HANDLE)   IndicatorRelease(hAtrST);
   if(hFastEMA != INVALID_HANDLE) IndicatorRelease(hFastEMA);
   if(hSlowEMA != INVALID_HANDLE) IndicatorRelease(hSlowEMA);
   if(hADX != INVALID_HANDLE)     IndicatorRelease(hADX);

   hAtrST   = iATR(_Symbol, activeStTF, activeAtrPeriod);
   hFastEMA = iMA(_Symbol, activeShortTF, InpFastEMA, 0, MODE_EMA, PRICE_CLOSE);
   hSlowEMA = iMA(_Symbol, activeShortTF, InpSlowEMA, 0, MODE_EMA, PRICE_CLOSE);
   hADX     = iADX(_Symbol, activeShortTF, InpADXPeriod);
}

void SyncConfigFromApp()
{
   int fh = FileOpen("forex_signal_config.json", FILE_READ | FILE_TXT | FILE_COMMON | FILE_ANSI);
   if(fh == INVALID_HANDLE) return;
   string content = "";
   while(!FileIsEnding(fh)) content += FileReadString(fh);
   FileClose(fh);
   if(StringLen(content) < 10) return;

   ENUM_TIMEFRAMES newStTF    = ParseTF(ExtractJsonString(content, "supertrend_tf", ""));
   ENUM_TIMEFRAMES newShortTF = ParseTF(ExtractJsonString(content, "short_trend_tf", ""));
   int newAtrP                = (int)ExtractJsonNumber(content, "atr_period", activeAtrPeriod);
   double newAtrM             = ExtractJsonNumber(content, "atr_multiplier", activeAtrMult);
   double newMinAdx           = ExtractJsonNumber(content, "min_adx", activeMinAdx);
   int newMinConsec           = (int)ExtractJsonNumber(content, "min_consecutive_bars", activeMinConsec);
   bool newClosedBar          = (StringFind(content, "\"confirm_closed_bar\": false") < 0);

   bool needReinit = (newStTF != activeStTF || newShortTF != activeShortTF || newAtrP != activeAtrPeriod);
   activeStTF      = newStTF;
   activeShortTF   = newShortTF;
   activeAtrPeriod = MathMax(2, newAtrP);
   activeAtrMult   = MathMax(0.5, newAtrM);
   activeMinAdx    = MathMax(0.0, newMinAdx);
   activeMinConsec = MathMax(1, newMinConsec);
   activeClosedBar = newClosedBar;

   if(needReinit)
   {
      InitIndicatorHandles();
      Print("[*] EA da dong bo khung thoi gian moi tu App Android");
   }
}

//+------------------------------------------------------------------+
int OnInit()
{
   activeStTF      = InpSuperTrendTF;
   activeShortTF   = InpShortTrendTF;
   activeAtrPeriod = InpATRPeriod;
   activeAtrMult   = InpATRMultiplier;
   activeMinAdx    = InpMinADX;
   activeClosedBar = InpConfirmClosedBar;
   activeMinConsec = InpMinConsecutive;

   InitIndicatorHandles();
   if(hAtrST == INVALID_HANDLE || hFastEMA == INVALID_HANDLE || hSlowEMA == INVALID_HANDLE || hADX == INVALID_HANDLE)
   {
      Print("[-] Loi khoi tao indicator handles");
      return(INIT_FAILED);
   }

   EventSetTimer(MathMax(2, InpTimerSeconds));
   Print("[+] SuperTrend_ShortTrend_Notifier khoi dong thanh cong tren ", _Symbol);
   return(INIT_SUCCEEDED);
}

//+------------------------------------------------------------------+
void OnDeinit(const int reason)
{
   EventKillTimer();
   if(hAtrST != INVALID_HANDLE)   IndicatorRelease(hAtrST);
   if(hFastEMA != INVALID_HANDLE) IndicatorRelease(hFastEMA);
   if(hSlowEMA != INVALID_HANDLE) IndicatorRelease(hSlowEMA);
   if(hADX != INVALID_HANDLE)     IndicatorRelease(hADX);
}

//+------------------------------------------------------------------+
void OnTimer()
{
   SyncConfigFromApp();
   double atrVal = 0.0;
   double adxVal = 0.0;

   string stDir    = EvaluateSuperTrend(atrVal);
   string shortDir = EvaluateShortTrend(adxVal);
   string rec      = "STOP_TRADING";
   string reason   = "Thi truong Sideway hoac Nhieu -> De xuat NGUNG giao dich";

   if(stDir == "UP" && shortDir == "UP")
   {
      rec    = "BUY";
      reason = "SuperTrend & Trend ngan han dong thuan TANG -> De xuat BUY";
   }
   else if(stDir == "DOWN" && shortDir == "DOWN")
   {
      rec    = "SELL";
      reason = "SuperTrend & Trend ngan han dong thuan GIAM -> De xuat SELL";
   }

   datetime now = TimeCurrent();
   if(rec != lastRecommendation || (now - lastPushTime) >= InpCooldownSeconds)
   {
      PushSignalToBridge(stDir, shortDir, rec, reason, adxVal, atrVal);
      lastRecommendation = rec;
      lastPushTime = now;
   }
}

//+------------------------------------------------------------------+
string EvaluateSuperTrend(double &outAtr)
{
   int bars = 120;
   MqlRates rates[];
   double atr[];
   ArraySetAsSeries(rates, false);
   ArraySetAsSeries(atr, false);

   if(CopyRates(_Symbol, activeStTF, 0, bars, rates) < bars) return "SIDEWAY";
   if(CopyBuffer(hAtrST, 0, 0, bars, atr) < bars) return "SIDEWAY";

   double upper[], lower[];
   int trend[];
   ArrayResize(upper, bars);
   ArrayResize(lower, bars);
   ArrayResize(trend, bars);
   ArrayInitialize(upper, 0.0);
   ArrayInitialize(lower, 0.0);
   ArrayInitialize(trend, 1);

   for(int i = 1; i < bars; i++)
   {
      double hl2 = (rates[i].high + rates[i].low) / 2.0;
      double bUpper = hl2 + activeAtrMult * atr[i];
      double bLower = hl2 - activeAtrMult * atr[i];

      upper[i] = (bUpper < upper[i-1] || rates[i-1].close > upper[i-1]) ? bUpper : upper[i-1];
      lower[i] = (bLower > lower[i-1] || rates[i-1].close < lower[i-1]) ? bLower : lower[i-1];

      if(trend[i-1] == 1)
         trend[i] = (rates[i].close < lower[i]) ? -1 : 1;
      else
         trend[i] = (rates[i].close > upper[i]) ? 1 : -1;
   }

   int endIdx = activeClosedBar ? (bars - 2) : (bars - 1);
   int needed = MathMax(1, activeMinConsec);
   if(endIdx < needed) return "SIDEWAY";

   outAtr = atr[endIdx];
   bool allUp = true, allDown = true;
   for(int k = 0; k < needed; k++)
   {
      if(trend[endIdx - k] != 1)  allUp = false;
      if(trend[endIdx - k] != -1) allDown = false;
   }

   if(allUp)   return "UP";
   if(allDown) return "DOWN";
   return "SIDEWAY";
}

//+------------------------------------------------------------------+
string EvaluateShortTrend(double &outAdx)
{
   int bars = 30;
   MqlRates rates[];
   double fast[], slow[], adx[];
   ArraySetAsSeries(rates, true);
   ArraySetAsSeries(fast, true);
   ArraySetAsSeries(slow, true);
   ArraySetAsSeries(adx, true);

   if(CopyRates(_Symbol, activeShortTF, 0, bars, rates) < bars) return "SIDEWAY";
   if(CopyBuffer(hFastEMA, 0, 0, bars, fast) < bars) return "SIDEWAY";
   if(CopyBuffer(hSlowEMA, 0, 0, bars, slow) < bars) return "SIDEWAY";
   if(CopyBuffer(hADX, 0, 0, bars, adx) < bars) return "SIDEWAY";

   int startBar = activeClosedBar ? 1 : 0;
   outAdx = adx[startBar];

   if(outAdx < activeMinAdx)
      return "SIDEWAY";

   int needed = MathMax(1, activeMinConsec);
   bool allUp = true, allDown = true;
   for(int i = startBar; i < startBar + needed; i++)
   {
      if(!(fast[i] > slow[i] && rates[i].close > fast[i])) allUp = false;
      if(!(fast[i] < slow[i] && rates[i].close < fast[i])) allDown = false;
   }

   if(allUp)   return "UP";
   if(allDown) return "DOWN";
   return "SIDEWAY";
}

//+------------------------------------------------------------------+
void PushSignalToBridge(string stDir, string shortDir, string rec, string reason, double adxVal, double atrVal)
{
   string json = StringFormat(
      "{\"symbol\":\"%s\",\"supertrend\":\"%s\",\"short_trend\":\"%s\",\"recommendation\":\"%s\",\"reason\":\"%s\",\"adx\":%.2f,\"atr\":%.5f}",
      _Symbol, stDir, shortDir, rec, reason, adxVal, atrVal
   );

   char postData[];
   char result[];
   string resultHeaders;
   StringToCharArray(json, postData, 0, StringLen(json), CP_UTF8);

   string headers = "Content-Type: application/json\r\n";
   if(StringLen(InpApiKey) > 0)
      headers += "X-API-Key: " + InpApiKey + "\r\n";

   ResetLastError();
   int res = WebRequest("POST", InpBridgeUrl, headers, 3000, postData, result, resultHeaders);
   if(res == -1)
   {
      int err = GetLastError();
      if(err == 4014)
         Print("[!] Vui long them URL vao MT5 -> Tools -> Options -> Expert Advisors -> Allow WebRequest: ", InpBridgeUrl);
   }
}
//+------------------------------------------------------------------+
