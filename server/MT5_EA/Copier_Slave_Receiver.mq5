//+------------------------------------------------------------------+
//|                                       Copier_Slave_Receiver.mq5  |
//|      EA Slave CopyTrade nội bộ (Exness 1000 USC - XAUUSDc)       |
//+------------------------------------------------------------------+
#property copyright "FX Trade Panel"
#property version   "1.00"
#property strict

#include <Trade\Trade.mqh>

input string InpChannelName         = "FinlabX_Copy";       // Tên kênh (giống bên Master)
input long   InpSlaveMagic          = 999001;               // Magic Number riêng của Slave
input string InpSymbolMap           = "XAUUSD.sc=XAUUSDc";  // Ánh xạ cặp tiền (Master=Slave)
input double InpLotMultiplier       = 0.10;                 // Hệ số nhân Lot (0.10 = chia 10)
input double InpMinLot              = 0.01;                 // Lot tối thiểu trên Slave
input double InpMaxLot              = 0.0;                  // Lot tối đa mỗi lệnh (0 = không giới hạn)
input bool   InpCopySLTP            = true;                 // Copy SL / TP từ Master
input int    InpSlippagePoints      = 40;                   // Trượt giá tối đa (points)
input int    InpMaxOpenOrders       = 0;                    // Số lệnh mở tối đa (0 = copy tất cả)
input double InpMaxFloatingLossUSC  = 500.0;                // Cắt lỗ bảo vệ rổ (USC, 0 = tắt)
input int    InpPauseMinutesOnStop  = 60;                   // Tạm dừng sau khi cắt lỗ bảo vệ (phút)
input int    InpTimerMs             = 100;                  // Tốc độ đồng bộ (ms)

CTrade trade;

struct MasterOrder
{
   ulong  ticket;
   string symbol;
   int    type;
   double volume;
   double openPrice;
   double sl;
   double tp;
   long   openTime;
};

datetime pauseUntil = 0;

//+------------------------------------------------------------------+
int OnInit()
{
   trade.SetExpertMagicNumber(InpSlaveMagic);
   trade.SetDeviationInPoints(InpSlippagePoints);
   EventSetMillisecondTimer(MathMax(50, InpTimerMs));
   Print("[+] Copier Slave Receiver khoi dong. Channel=", InpChannelName, " Mult=", InpLotMultiplier, " MaxLoss=", InpMaxFloatingLossUSC);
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
   // 1. Kiểm tra cắt lỗ bảo vệ rổ (Equity / Floating Stop Loss)
   if(InpMaxFloatingLossUSC > 0 && CheckAndTriggerBasketStopLoss())
      return;

   // 2. Đọc snapshot từ Master
   MasterOrder masterList[];
   datetime hbTime = 0;
   if(!ReadMasterSnapshot(masterList, hbTime))
      return;

   // 3. Nếu đang tạm dừng sau khi cắt lỗ bảo vệ: chỉ đóng nếu Master đã đóng hết
   if(TimeLocal() < pauseUntil)
   {
      if(ArraySize(masterList) == 0)
         pauseUntil = 0; // Master đã xả xong rổ cũ -> cho phép chạy lại chu kỳ mới
      return;
   }

   // 4. Đóng các lệnh Slave mà Master đã đóng
   CloseOrphanedSlaveOrders(masterList);

   // 5. Mở lệnh mới hoặc đồng bộ SL/TP theo Master
   int mCount = ArraySize(masterList);
   for(int i = 0; i < mCount; i++)
   {
      string slaveSym = MapSymbol(masterList[i].symbol);
      if(StringLen(slaveSym) == 0) continue;

      ulong slaveTicket = FindSlavePositionByMasterTicket(masterList[i].ticket);
      if(slaveTicket == 0)
      {
         // Bỏ qua nếu đã mở quá số lệnh tối đa cho phép
         if(InpMaxOpenOrders > 0 && CountSlavePositions() >= InpMaxOpenOrders)
            continue;

         // Chỉ copy lệnh mới (hoặc đồng bộ toàn bộ khi vừa khởi động)
         OpenCopiedOrder(slaveSym, masterList[i]);
      }
      else if(InpCopySLTP)
      {
         SyncOrderSLTP(slaveTicket, slaveSym, masterList[i].sl, masterList[i].tp);
      }
   }
}

//+------------------------------------------------------------------+
bool CheckAndTriggerBasketStopLoss()
{
   double totalFloating = 0.0;
   int count = 0;
   for(int i = PositionsTotal() - 1; i >= 0; i--)
   {
      ulong tk = PositionGetTicket(i);
      if(tk == 0) continue;
      if(PositionGetInteger(POSITION_MAGIC) != InpSlaveMagic) continue;
      totalFloating += PositionGetDouble(POSITION_PROFIT) + PositionGetDouble(POSITION_SWAP);
      count++;
   }

   if(count > 0 && totalFloating <= -InpMaxFloatingLossUSC)
   {
      Print("[!] KICH HOAT CAT LO BAO VE RO: Floating=", DoubleToString(totalFloating, 2), " USC <= -", InpMaxFloatingLossUSC);
      for(int i = PositionsTotal() - 1; i >= 0; i--)
      {
         ulong tk = PositionGetTicket(i);
         if(tk == 0) continue;
         if(PositionGetInteger(POSITION_MAGIC) != InpSlaveMagic) continue;
         trade.PositionClose(tk, InpSlippagePoints);
      }
      pauseUntil = TimeLocal() + InpPauseMinutesOnStop * 60;
      return true;
   }
   return false;
}

//+------------------------------------------------------------------+
bool ReadMasterSnapshot(MasterOrder &outList[], datetime &outHb)
{
   string fileName = InpChannelName + "_positions.txt";
   int fh = FileOpen(fileName, FILE_READ | FILE_TXT | FILE_COMMON | FILE_ANSI);
   if(fh == INVALID_HANDLE) return false;

   ArrayResize(outList, 0);
   bool hasHeader = false;

   while(!FileIsEnding(fh))
   {
      string line = FileReadString(fh);
      StringTrimRight(line);
      StringTrimLeft(line);
      if(StringLen(line) == 0) continue;

      string parts[];
      int n = StringSplit(line, '|', parts);
      if(n >= 2 && parts[0] == "HEARTBEAT")
      {
         outHb = (datetime)StringToInteger(parts[1]);
         hasHeader = true;
         continue;
      }

      if(n >= 8)
      {
         int idx = ArraySize(outList);
         ArrayResize(outList, idx + 1);
         outList[idx].ticket    = (ulong)StringToInteger(parts[0]);
         outList[idx].symbol    = parts[1];
         outList[idx].type      = (int)StringToInteger(parts[2]);
         outList[idx].volume    = StringToDouble(parts[3]);
         outList[idx].openPrice = StringToDouble(parts[4]);
         outList[idx].sl        = StringToDouble(parts[5]);
         outList[idx].tp        = StringToDouble(parts[6]);
         outList[idx].openTime  = (long)StringToInteger(parts[7]);
      }
   }
   FileClose(fh);
   return hasHeader;
}

//+------------------------------------------------------------------+
string MapSymbol(string masterSym)
{
   if(StringLen(InpSymbolMap) == 0) return masterSym;
   string pairs[];
   int n = StringSplit(InpSymbolMap, ',', pairs);
   for(int i = 0; i < n; i++)
   {
      string kv[];
      if(StringSplit(pairs[i], '=', kv) == 2)
      {
         StringTrimLeft(kv[0]); StringTrimRight(kv[0]);
         StringTrimLeft(kv[1]); StringTrimRight(kv[1]);
         if(kv[0] == masterSym) return kv[1];
      }
   }
   return masterSym;
}

//+------------------------------------------------------------------+
ulong FindSlavePositionByMasterTicket(ulong masterTicket)
{
   string tag = "CPY#" + IntegerToString((long)masterTicket);
   for(int i = PositionsTotal() - 1; i >= 0; i--)
   {
      ulong tk = PositionGetTicket(i);
      if(tk == 0) continue;
      if(PositionGetInteger(POSITION_MAGIC) != InpSlaveMagic) continue;
      if(PositionGetString(POSITION_COMMENT) == tag) return tk;
   }
   return 0;
}

//+------------------------------------------------------------------+
int CountSlavePositions()
{
   int c = 0;
   for(int i = PositionsTotal() - 1; i >= 0; i--)
   {
      ulong tk = PositionGetTicket(i);
      if(tk > 0 && PositionGetInteger(POSITION_MAGIC) == InpSlaveMagic) c++;
   }
   return c;
}

//+------------------------------------------------------------------+
void CloseOrphanedSlaveOrders(const MasterOrder &masterList[])
{
   int mCount = ArraySize(masterList);
   for(int i = PositionsTotal() - 1; i >= 0; i--)
   {
      ulong tk = PositionGetTicket(i);
      if(tk == 0) continue;
      if(PositionGetInteger(POSITION_MAGIC) != InpSlaveMagic) continue;

      string cmt = PositionGetString(POSITION_COMMENT);
      if(StringFind(cmt, "CPY#") != 0) continue;
      ulong masterTk = (ulong)StringToInteger(StringSubstr(cmt, 4));

      bool stillOpen = false;
      for(int j = 0; j < mCount; j++)
      {
         if(masterList[j].ticket == masterTk)
         {
            stillOpen = true;
            break;
         }
      }
      if(!stillOpen)
         trade.PositionClose(tk, InpSlippagePoints);
   }
}

//+------------------------------------------------------------------+
double CalcScaledLot(string sym, double masterVol)
{
   double step = SymbolInfoDouble(sym, SYMBOL_VOLUME_STEP);
   double minV = MathMax(InpMinLot, SymbolInfoDouble(sym, SYMBOL_VOLUME_MIN));
   double maxV = SymbolInfoDouble(sym, SYMBOL_VOLUME_MAX);
   if(step <= 0) step = 0.01;

   double raw = masterVol * InpLotMultiplier;
   double lot = MathRound(raw / step) * step;
   if(lot < minV) lot = minV;
   if(InpMaxLot > 0 && lot > InpMaxLot) lot = InpMaxLot;
   if(lot > maxV) lot = maxV;
   return NormalizeDouble(lot, 2);
}

//+------------------------------------------------------------------+
void OpenCopiedOrder(string sym, const MasterOrder &mo)
{
   SymbolSelect(sym, true);
   double lot = CalcScaledLot(sym, mo.volume);
   int digits = (int)SymbolInfoInteger(sym, SYMBOL_DIGITS);
   double sl  = InpCopySLTP ? NormalizeDouble(mo.sl, digits) : 0.0;
   double tp  = InpCopySLTP ? NormalizeDouble(mo.tp, digits) : 0.0;
   string cmt = "CPY#" + IntegerToString((long)mo.ticket);

   trade.SetTypeFillingBySymbol(sym);
   if(mo.type == POSITION_TYPE_BUY)
      trade.Buy(lot, sym, 0.0, sl, tp, cmt);
   else
      trade.Sell(lot, sym, 0.0, sl, tp, cmt);
}

//+------------------------------------------------------------------+
void SyncOrderSLTP(ulong slaveTicket, string sym, double masterSL, double masterTP)
{
   if(!PositionSelectByTicket(slaveTicket)) return;
   int digits = (int)SymbolInfoInteger(sym, SYMBOL_DIGITS);
   double point = SymbolInfoDouble(sym, SYMBOL_POINT);
   double curSL = PositionGetDouble(POSITION_SL);
   double curTP = PositionGetDouble(POSITION_TP);
   double newSL = NormalizeDouble(masterSL, digits);
   double newTP = NormalizeDouble(masterTP, digits);

   if(MathAbs(curSL - newSL) > point * 2.0 || MathAbs(curTP - newTP) > point * 2.0)
      trade.PositionModify(slaveTicket, newSL, newTP);
}
//+------------------------------------------------------------------+
