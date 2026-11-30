import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { IconComponent } from '../components/icon.component';
import { CandleChartComponent } from '../components/candle-chart.component';
import { ApiService } from '../core/api.service';
import { Candle, LiveFeed, Order, PaperSummary, TradingProfile, WatchSymbol } from '../models/overview';

@Component({
  imports: [CurrencyPipe, DatePipe, DecimalPipe, RouterLink, MatButtonModule, MatCardModule, IconComponent, CandleChartComponent],
  templateUrl: './overview.page.html',
  styleUrl: './overview.page.scss'
})
export class OverviewPage {
  private readonly api = inject(ApiService);
  readonly profile = signal<TradingProfile | null>(null);
  readonly summary = signal<PaperSummary | null>(null);
  readonly feed = signal<LiveFeed | null>(null);
  readonly watchlist = signal<WatchSymbol[]>([]);
  readonly orders = signal<Order[]>([]);
  readonly candles = signal<Candle[]>([]);
  readonly selectedToken = signal<number | null>(null);
  readonly errors = signal<string[]>([]);
  readonly loading = signal(false);
  readonly selected = computed(() => this.watchlist().find(row => row.instrumentToken === this.selectedToken()));
  readonly selectedCandles = computed(() => this.candles().filter(c => c.instrumentToken === this.selectedToken()));
  readonly metrics = computed(() => [
    { label: 'Capital', icon: 'wallet', value: this.profile()?.allocatedCapital },
    { label: 'Risk per trade', icon: 'shield', value: this.profile()?.maxLossPerTrade },
    { label: 'Daily loss limit', icon: 'flag', value: this.profile()?.maxDailyLoss }
  ]);
  private disposed = false;

  constructor() {
    const timer = window.setInterval(() => void this.refresh(), 15000);
    inject(DestroyRef).onDestroy(() => { this.disposed = true; window.clearInterval(timer); });
    void this.refresh();
  }

  async refresh() {
    if (this.loading() || this.disposed) return;
    this.loading.set(true);
    const errors: string[] = [];
    const load = async <T>(path: string, name: string, update: (data: T) => void) => {
      try {
        const data = await this.api.request<T>(path);
        if (!this.disposed) update(data);
      } catch {
        errors.push(name);
      }
    };
    try {
      await Promise.all([
        load<TradingProfile>('profile', 'trading profile', data => this.profile.set(data)),
        load<PaperSummary>('paper-trades/summary', 'paper journal', data => this.summary.set(data)),
        load<LiveFeed>('live-market/status', 'market feed', data => this.feed.set(data)),
        load<WatchSymbol[]>('live-market/watchlist', 'watchlist', data => {
          this.watchlist.set(data);
          if (!this.selected()) this.selectedToken.set(data[0]?.instrumentToken ?? null);
        }),
        load<{ items: Order[] }>('execution/orders/history/page?days=7&page=0&pageSize=5', 'orders', data => this.orders.set(data.items)),
        load<Candle[]>('live-market/candles', 'candles', data => this.candles.set(data))
      ]);
    } finally {
      if (!this.disposed) {
        this.errors.set(errors);
        this.loading.set(false);
      }
    }
  }

  orderStatus(status: string) {
    switch (status) {
      case 'COMPLETE': return 'Filled';
      case 'PARTIALLY_FILLED': return 'Partially filled';
      case 'PENDING': return 'Pending';
      default: return status;
    }
  }
}
