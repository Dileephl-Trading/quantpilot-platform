import type { HistoryReportSection } from './history-pdf';
import type { Row } from '../models/workspace';

function number(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) ? value : undefined;
}

function candleKey(symbol: unknown, at: unknown): string {
  return `${symbol}|${typeof at === 'string' ? Date.parse(at) : NaN}`;
}

const outcomePriority = new Map([
  ['WAITING_FOR_RETEST', 0],
  ['RETEST_EXPIRED', 1],
  ['RETEST_INVALIDATED', 1],
  ['BLOCKED', 2],
  ['ORDER_REJECTED', 2],
  ['ORDER_UNCERTAIN', 2],
  ['ORDER_SUBMITTED', 3],
]);

export function breakoutSummary(setups: Row[], verification: Row[], orders: Row[]): HistoryReportSection {
  const candles = new Map(setups.map(row => [candleKey(row['symbol'], row['candleStart']), row]));
  const ordersById = new Map(orders.filter(row => row['orderId'] != null).map(row => [String(row['orderId']), row]));
  const outcomes = new Map<string, { at: string; result: Row }>();
  for (const row of verification) {
    const analysis = String(row['analysis'] ?? '');
    const at = analysis.match(/(?:Breakout candle |Fresh, volume-confirmed breakout at )(\d{4}-\d\d-\d\dT[\d:.]+(?:[+-]\d\d:\d\d|Z))/)?.[1];
    const priority = outcomePriority.get(String(row['decision']));
    if (!at || priority === undefined) continue;
    const key = candleKey(row['symbol'], at);
    const existing = outcomes.get(key);
    const previousPriority = existing ? outcomePriority.get(String(existing.result['decision'])) ?? 0 : -1;
    if (priority > previousPriority) outcomes.set(key, { at, result: row });
  }

  const rows = [...outcomes.values()]
    .sort((a, b) => Date.parse(a.at) - Date.parse(b.at))
    .map(({at, result}) => {
      const candle = candles.get(candleKey(result['symbol'], at));
      const baseline = number(candle?.['averageVolume']);
      const required = number(candle?.['volumeThreshold']);
      const actual = number(candle?.['volume']);
      const order = ordersById.get(String(result['orderId']));
      const resultText = String(result['analysis'] ?? '');
      return {
        symbol: result['symbol'],
        at,
        side: result['signalType'] ?? candle?.['evaluationType'],
        volume: actual !== undefined && required !== undefined ? `${actual} / ${required}` : undefined,
        multiplier: baseline && required !== undefined ? `${Number((required / baseline).toFixed(4))}x` : undefined,
        decision: result['decision'],
        detail: resultText.match(/^Reason: (.+)$/m)?.[1],
        orderId: result['orderId'],
        realisedPnl: order?.['realisedPnl'],
      };
    });

  return {
    title: 'Breakout outcomes with a recorded breakout time',
    columns: [
      { key: 'symbol', label: 'Symbol' },
      { key: 'at', label: 'Breakout (IST)', format: 'time' },
      { key: 'side', label: 'Signal' },
      { key: 'volume', label: 'Breakout volume / required' },
      { key: 'multiplier', label: 'Volume multiplier' },
      { key: 'decision', label: 'Outcome', format: 'decision' },
      { key: 'detail', label: 'Reason' },
      { key: 'orderId', label: 'Order ID' },
      { key: 'realisedPnl', label: 'Realised P&L', format: 'money' },
    ],
    rows,
  };
}
