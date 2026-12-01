import { ConfirmationService } from '../core/confirmation.service';
import { timedFeedback, ERROR_MS, SUCCESS_MS } from '../core/feedback';
import { CurrencyPipe, DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { IconComponent } from '../components/icon.component';
import { ApiService } from '../core/api.service';

interface Trade {
  id: string; symbol: string; side: string; status: string; strategy: string; notes: string;
  intendedEntryPrice: number; stopPrice: number; intendedQuantity: number;
  actualEntryPrice: number | null; actualExitPrice: number | null; filledQuantity: number | null;
  netPnl: number | null;
}
interface Summary { initiatedTrades: number; openPositions: number; realisedPnl: number; remainingDailyRiskCapacity: number; }
interface ReplayEvent { event: string; occurredAt: string; details: string; price: number | null; }
type Action = { trade: Trade; type: 'fill' | 'close' | 'replay' };

@Component({
  imports: [FormsModule, CurrencyPipe, DatePipe, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, IconComponent],
  templateUrl: './journal.page.html',
  styleUrl: './journal.page.scss'
})
export class JournalPage {
  private readonly api = inject(ApiService);
  private readonly confirmation = inject(ConfirmationService);
  readonly trades = signal<Trade[]>([]);
  readonly summary = signal<Summary | null>(null);
  readonly busy = signal(false);
  readonly loaded = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  readonly notice = timedFeedback('', SUCCESS_MS);
  readonly action = signal<Action | null>(null);
  readonly replay = signal<ReplayEvent[]>([]);
  readonly intentPrices = [
    { key: 'intendedEntryPrice', label: 'Intended entry (₹)' }, { key: 'stopPrice', label: 'Stop price (₹)' }
  ] as const;
  intent = this.newIntent();
  price: number | null = null;
  quantity: number | null = null;
  brokerage = 0;
  exitReason = 'MANUAL';

  constructor() { void this.refresh(); }
  refresh() { return this.run(() => this.load()); }

  create() {
    return this.run(async () => {
      await this.api.request('paper-trades', 'POST', { ...this.intent, symbol: this.intent.symbol.trim().toUpperCase() });
      this.intent = this.newIntent();
      this.notice.set('Paper trade intent recorded.');
      await this.load();
    });
  }

  select(trade: Trade, type: Action['type']) {
    if (this.busy()) return;
    this.price = type === 'fill' ? trade.intendedEntryPrice : null;
    this.quantity = trade.intendedQuantity;
    this.brokerage = 0;
    this.exitReason = 'MANUAL';
    this.replay.set([]);
    this.error.set('');
    this.action.set({ trade, type });
    if (type === 'replay') void this.run(async () => {
      this.replay.set(await this.api.request<ReplayEvent[]>(this.endpoint(trade, type)));
    });
  }

  record(action: Action) {
    if (action.type === 'replay') return;
    const body = action.type === 'fill' ? { actualEntryPrice: this.price, filledQuantity: this.quantity }
      : { actualExitPrice: this.price, brokerage: this.brokerage, exitReason: this.exitReason };
    return this.mutate(action.trade, action.type, body);
  }

  async cancel(trade: Trade) {
    if (this.busy()) return;
    if (await this.confirmation.confirm({
      title: 'Cancel paper trade intent', message: `Cancel the paper trade intent for ${trade.symbol}?`,
      confirmLabel: 'Cancel intent'
    })) return this.mutate(trade, 'cancel');
  }

  private mutate(trade: Trade, type: 'fill' | 'close' | 'cancel', body?: unknown) {
    return this.run(async () => {
      await this.api.request(this.endpoint(trade, type), 'POST', body);
      this.action.set(null);
      this.notice.set(type === 'fill' ? 'Fill recorded.' : type === 'close' ? 'Trade closed.' : 'Intent cancelled.');
      await this.load();
    });
  }

  private endpoint(trade: Trade, action: string) { return 'paper-trades/' + encodeURIComponent(trade.id) + '/' + action; }

  private async load() {
    const [trades, summary] = await Promise.all([
      this.api.request<Trade[]>('paper-trades'), this.api.request<Summary>('paper-trades/summary')
    ]);
    this.trades.set(trades);
    this.summary.set(summary);
    this.loaded.set(true);
  }

  private async run(work: () => Promise<void>) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    try { await work(); }
    catch (error) { this.error.set(error instanceof Error ? error.message : String(error)); }
    finally { this.busy.set(false); }
  }

  private newIntent() {
    return { symbol: '', side: 'BUY', intendedEntryPrice: null as number | null, stopPrice: null as number | null,
      intendedQuantity: null as number | null, strategy: '', notes: '' };
  }
}
