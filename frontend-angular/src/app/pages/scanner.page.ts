import { timedFeedback, ERROR_MS, SUCCESS_MS } from '../core/feedback';
import { CurrencyPipe, DatePipe } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatPaginatorModule } from '@angular/material/paginator';
import { ApiService } from '../core/api.service';
import { WatchAlertsService, WatchAlert, suggestionNames } from '../core/watch-alerts.service';
import { IconComponent } from '../components/icon.component';
import { Candle, LiveFeed } from '../models/overview';

interface StartupStatus {
  enabled: boolean; kiteConnected: boolean; instrumentsSynced: boolean; watchlistPrepared: boolean;
  marketOpen: boolean; sessionReason: string; manuallyStopped: boolean; blockedStep: string | null;
}
interface Feed extends LiveFeed { lastTickAt: string | null; lastError: string | null; }
interface Setup { symbol: string; candleStart: string; type: string; referencePrice: number; reasons: string; }
interface Evaluation extends Candle { volume: number; evaluationType: string; }
interface Page<T> { items: T[]; totalElements: number; page: number; }

@Component({
  selector: 'qp-live-monitor',
  imports: [CurrencyPipe, DatePipe, RouterLink, MatButtonModule, MatPaginatorModule, IconComponent],
  templateUrl: './scanner.page.html',
  styleUrl: './scanner.page.scss'
})
export class ScannerPage {
  private readonly api = inject(ApiService);
  readonly watchAlerts = inject(WatchAlertsService);
  readonly manualSetups = signal<WatchAlert[] | null>(null);
  readonly suggestionNames = suggestionNames;
  readonly feed = signal<Feed | null>(null);
  readonly startup = signal<StartupStatus | null>(null);
  readonly startupSteps = computed(() => {
    const startup = this.startup();
    const state = this.feed()?.state;
    return [
      { id: 'kite', label: 'Kite connected', done: startup?.kiteConnected === true },
      { id: 'sync', label: 'NSE synced', done: startup?.instrumentsSynced === true },
      { id: 'watchlist', label: 'Watchlist ready', done: startup?.watchlistPrepared === true },
      { id: 'monitor', label: 'Monitoring live', done: state === 'CONNECTED' }
    ];
  });
  readonly startupNote = computed(() => {
    const status = this.startup();
    if (!status) return 'Startup status unavailable';
    if (!status.enabled) return 'Kite market data is disabled';
    if (!status.marketOpen) return status.sessionReason;
    if (!status.kiteConnected) return 'Connect Kite to start';
    if (status.manuallyStopped) return 'Stopped manually';
    switch (status.blockedStep) {
      case 'sync': return 'Instrument sync failed. Retrying automatically.';
      case 'watchlist': return 'Watchlist setup failed. Retrying automatically.';
      case 'monitor': return 'Monitor could not start. Retrying automatically.';
    }
    switch (this.feed()?.state) {
      case 'STALE': return 'Waiting for fresh ticks';
      case 'RECONNECTING': return 'Reconnecting to Kite';
      case 'CONNECTED': return '';
      default: return 'Waiting for monitoring to start';
    }
  });
  readonly watchlistCount = signal<number | null>(null);
  readonly signals = signal<Page<Setup> | null>(null);
  readonly latestCandle = signal<Evaluation | null>(null);
  readonly busy = signal('');
  readonly refreshing = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  readonly refreshError = signal('');
  readonly notice = timedFeedback('', SUCCESS_MS);
  readonly pageSize = 10;

  constructor() {
    void this.refresh();
    const timer = window.setInterval(() => { if (!this.busy()) void this.refresh(); }, 10000);
    inject(DestroyRef).onDestroy(() => window.clearInterval(timer));
  }

  async refresh(signalPage = this.signals()?.page ?? 0) {
    if (this.refreshing()) return;
    this.refreshing.set(true);
    const read = async <T>(path: string, update: (value: T) => void) => update(await this.api.request<T>('live-market/' + path));
    try {
      const results = await Promise.allSettled([
        read<Feed>('status', value => this.feed.set(value)),
        read<WatchAlert[]>('manual-setups', value => this.manualSetups.set(value)),
        read<StartupStatus>('startup-status', value => this.startup.set(value)),
        read<unknown[]>('watchlist', value => this.watchlistCount.set(value.length)),
        read<Page<Setup>>('signals/page?page=' + signalPage + '&pageSize=' + this.pageSize, value => this.signals.set(value)),
        read<Page<Evaluation>>('candles/page?page=0&pageSize=1', value => this.latestCandle.set(value.items[0] ?? null))
      ]);
      this.refreshError.set(results.flatMap(result => result.status === 'rejected' ? [String(result.reason?.message ?? result.reason)] : []).join(' · '));
    } finally { this.refreshing.set(false); }
  }

  entryStatus(row: WatchAlert) {
    const expiry = row.strategy === 'INTRADAY_PULLBACK' ? Date.parse(row.candleStart) + 10 * 60_000
      : row.strategy === 'SWING_PULLBACK' ? Infinity : Date.parse(row.generatedAt) + 6 * 60_000;
    if (Date.now() >= expiry) {
      return 'Expired';
    }
    const latest = this.feed()?.latestPrices?.[row.instrumentToken];
    if (this.feed()?.state !== 'CONNECTED' || latest == null) {
      return 'Quote unavailable';
    }
    if (row.type === 'WATCH_LONG' ? latest > row.entryHigh : latest < row.entryLow) {
      return 'SKIP — ENTRY PASSED';
    }
    return latest >= row.entryLow && latest <= row.entryHigh ? 'In range' : 'Outside range';
  }

  monitor(command: 'start' | 'stop') {
    return this.run(command, async () => {
      this.feed.set(await this.api.request<Feed>('live-market/' + command, 'POST'));
      await this.refresh();
    });
  }

  private async run(action: string, operation: () => Promise<void>) {
    if (this.busy() || this.refreshing()) return;
    this.busy.set(action);
    this.error.set('');
    this.notice.set('');
    try { await operation(); }
    catch (error) { this.error.set(this.message(error)); }
    finally { this.busy.set(''); }
  }

  private message(error: unknown) { return error instanceof Error ? error.message : String(error); }
}
