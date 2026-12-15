//+------------------------------------------------------------------+
//|                                        Copier_Master_Sender.mq5  |
//|        EA Master CopyTrade nội bộ (Vantage MT5 -> FILE_COMMON)   |
//+------------------------------------------------------------------+
#property copyright "FX Trade Panel"
#property version   "1.00"
#property strict

input string InpChannelName  = "FinlabX_Copy"; // Tên kênh đồng bộ (giống bên Slave)
input long   InpMagicFilter  = 888;            // Magic Number cần copy (-1 = tất cả)
input string InpSymbolFilter = "";             // Lọc cặp tiền (trống = tất cả)
input int    InpTimerMs      = 100;            // Tốc độ quét lệnh (ms)

string lastSnapshot = "";
datetime lastHeartbeat = 0;

//+------------------------------------------------------------------+
int OnInit()
{
   EventSetMillisecondTimer(MathMax(50, InpTimerMs));
   WriteSnapshot(true);
   Print("[+] Copier Master Sender khoi dong. Channel=", InpChannelName, " MagicFilter=", InpMagicFilter);
   return(INIT_SUCCEEDED);
}

//+------------------------------------------------------------------+
void OnDeinit(const int reason)
{
   EventKillTimer();
}

//+------------------------------------------------------------------+
void OnTimer()
{
   WriteSnapshot(false);
}

//+------------------------------------------------------------------+
void OnTrade()
{
   WriteSnapshot(false);
}

//+------------------------------------------------------------------+
void WriteSnapshot(bool force)
{
   int total = PositionsTotal();
   string lines = "";
   int count = 0;

   for(int i = 0; i < total; i++)
   {
      ulong ticket = PositionGetTicket(i);
      if(ticket == 0) continue;

      long magic = PositionGetInteger(POSITION_MAGIC);
      if(InpMagicFilter >= 0 && magic != InpMagicFilter) continue;

      string sym = PositionGetString(POSITION_SYMBOL);
      if(StringLen(InpSymbolFilter) > 0 && sym != InpSymbolFilter) continue;

      long   ptype  = PositionGetInteger(POSITION_TYPE);
      double vol    = PositionGetDouble(POSITION_VOLUME);
      double openP  = PositionGetDouble(POSITION_PRICE_OPEN);
      double sl     = PositionGetDouble(POSITION_SL);
      double tp     = PositionGetDouble(POSITION_TP);
      long   otime  = PositionGetInteger(POSITION_TIME);
      int    digits = (int)SymbolInfoInteger(sym, SYMBOL_DIGITS);

      lines += StringFormat("%I64u|%s|%d|%.2f|%s|%s|%s|%I64d\n",
         ticket, sym, (int)ptype, vol,
         DoubleToString(openP, digits),
         DoubleToString(sl, digits),
         DoubleToString(tp, digits),
         otime
      );
      count++;
   }

   datetime now = TimeLocal();
   if(!force && lines == lastSnapshot && (now - lastHeartbeat) < 2)
      return;

   lastSnapshot  = lines;
   lastHeartbeat = now;

   string tmpFile   = InpChannelName + "_positions.tmp";
   string finalFile = InpChannelName + "_positions.txt";

   int fh = FileOpen(tmpFile, FILE_WRITE | FILE_TXT | FILE_COMMON | FILE_ANSI);
   if(fh == INVALID_HANDLE) return;

   FileWriteString(fh, StringFormat("HEARTBEAT|%I64d|%d\n", (long)now, count));
   if(StringLen(lines) > 0)
      FileWriteString(fh, lines);
   FileClose(fh);

   FileMove(tmpFile, FILE_COMMON, finalFile, FILE_COMMON | FILE_REWRITE);
}
//+------------------------------------------------------------------+
