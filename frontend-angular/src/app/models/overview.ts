export interface TradingProfile {
  mode: string;
  allocatedCapital: number;
  maxLossPerTrade: number;
  maxDailyLoss: number;
  killSwitchEnabled: boolean;
}
export interface InstrumentMatch { instrumentToken: number; tradingsymbol: string; name: string; }
export interface WatchSymbol { instrumentToken: number; symbol: string; enabled: boolean; autoManaged?: boolean; }
export interface LiveFeed { state: string; latestPrices: Record<string, number>; }
export interface Candle {
  instrumentToken: number; symbol: string; candleStart: string;
  open: number; high: number; low: number; close: number;
}
export interface Order {
  orderId: string; symbol: string; entrySide: string; entryStatus: string;
  entryQuantity: number; entryFilledQuantity: number; entryAveragePrice: number | null;
  entryRequestedPrice: number | null; createdAt: string;
}
export interface PaperSummary { initiatedTrades: number; realisedPnl: number; remainingDailyRiskCapacity: number; }
