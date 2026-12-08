import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { IconComponent } from '../components/icon.component';
import { ApiService } from '../core/api.service';
import { LiveFeed, Order, PaperSummary, TradingProfile } from '../models/overview';

import { istTradingDate, TradingDatePickerComponent } from '../components/trading-date-picker.component';

@Component({
  imports: [TradingDatePickerComponent, CurrencyPipe, DatePipe, DecimalPipe, RouterLink, MatButtonModule, MatCardModule, IconComponent],
  templateUrl: './overview.page.html',
  styleUrl: './overview.page.scss'
})
export class OverviewPage {
  private readonly api = inject(ApiService);
  readonly profile = signal<TradingProfile | null>(null);
  readonly summary = signal<PaperSummary | null>(null);
  readonly feed = signal<LiveFeed | null>(null);
  readonly tradingDate = signal(istTradingDate());

  changeTradingDate(date: string) {
    this.tradingDate.set(date);
    this.orders.set([]);
    this.ordersLoaded.set(false);
    void this.refresh();
  }

  readonly orders = signal<Order[]>([]);
  readonly ordersLoaded = signal(false);
  readonly errors = signal<string[]>([]);
  readonly loading = signal(false);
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
        load<LiveFeed>('live-market/status', 'market feed', data => this.feed.set(data)),
        load<{ items: Order[] }>('execution/orders/history/page?page=0&pageSize=5&date=' + this.tradingDate(), 'orders', data => {
          this.orders.set(data.items);
          this.ordersLoaded.set(true);
        }),
        (async () => {
          await load<TradingProfile>('profile', 'trading profile', data => this.profile.set(data));
          if (!this.disposed && this.profile()?.mode === 'PAPER') {
            await load<PaperSummary>('paper-trades/summary', 'paper journal', data => this.summary.set(data));
          }
        })()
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
