import { timedFeedback, ERROR_MS, SUCCESS_MS } from '../core/feedback';
import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatPaginatorModule } from '@angular/material/paginator';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { IconComponent } from '../components/icon.component';
import { Candle, LiveFeed, WatchSymbol } from '../models/overview';

interface StartupStatus {
  enabled: boolean; kiteConnected: boolean; instrumentsSynced: boolean; watchlistPrepared: boolean;
  marketOpen: boolean; sessionReason: string; manuallyStopped: boolean; blockedStep: string | null;
}
interface Feed extends LiveFeed { lastTickAt: string | null; lastError: string | null; }
interface Setup { symbol: string; candleStart: string; type: string; referencePrice: number; reasons: string; }
interface Evaluation extends Candle { volume: number; evaluationType: string; }
interface Page<T> { items: T[]; totalElements: number; page: number; }
interface Instrument { instrumentToken: number; tradingsymbol: string; name: string; }

@Component({
  selector: 'qp-live-monitor',
  imports: [CurrencyPipe, DatePipe, DecimalPipe, FormsModule, RouterLink, MatButtonModule, MatFormFieldModule,
    MatInputModule, MatPaginatorModule, MatSelectModule, IconComponent],
  templateUrl: './scanner.page.html',
  styleUrl: './scanner.page.scss'
})
export class ScannerPage {
  private readonly api = inject(ApiService);
  readonly kiteConnected = signal<boolean | null>(null);
  readonly sectors = [['banking','Banking'], ['it','IT'], ['auto','Auto'], ['energy','Energy'], ['pharma','Pharma'], ['fmcg','FMCG']];
  sector = '';
  readonly feed = signal<Feed | null>(null);
  readonly startup = signal<StartupStatus | null>(null);
  readonly startupSteps = computed(() => {
    const startup = this.startup();
    const state = this.feed()?.state;
    return [
      { id: 'kite', label: 'Kite connected', done: startup?.kiteConnected === true },
      { id: 'sync', label: 'NSE synced', done: startup?.instrumentsSynced === true },
      { id: 'watchlist', label: 'Banking added', done: startup?.watchlistPrepared === true },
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
      case 'watchlist': return 'Banking watchlist setup failed. Retrying automatically.';
      case 'monitor': return 'Monitor could not start. Retrying automatically.';
    }
    switch (this.feed()?.state) {
      case 'STALE': return 'Waiting for fresh ticks';
      case 'RECONNECTING': return 'Reconnecting to Kite';
      case 'CONNECTED': return '';
      default: return 'Waiting for monitoring to start';
    }
  });
  readonly watchlist = signal<WatchSymbol[]>([]);
  readonly signals = signal<Page<Setup> | null>(null);
  readonly candles = signal<Page<Evaluation> | null>(null);
  readonly instruments = signal<Instrument[]>([]);
  readonly busy = signal('');
  readonly refreshing = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  readonly refreshError = signal('');
  readonly notice = timedFeedback('', SUCCESS_MS);
  readonly monitorPanels = [
    { id: 'watchlist', label: 'Watchlist' },
    { id: 'setups', label: 'Trade setups' },
    { id: 'candles', label: 'Candles' }
  ] as const;
  readonly activePanel = signal<(typeof this.monitorPanels)[number]['id']>('watchlist');
  readonly pageSize = 10;
  readonly watchlistPage = signal(0);
  readonly watchlistToolsOpen = signal(false);
  readonly watchlistPageIndex = computed(() => Math.min(this.watchlistPage(),
    Math.max(0, Math.ceil(this.watchlist().length / this.pageSize) - 1)));
  readonly watchlistRows = computed(() => {
    const start = this.watchlistPageIndex() * this.pageSize;
    return this.watchlist().slice(start, start + this.pageSize);
  });
  searchText = '';
  token: number | null = null;

  constructor() {
    void this.refresh();
    const timer = window.setInterval(() => { if (!this.busy()) void this.refresh(); }, 10000);
    inject(DestroyRef).onDestroy(() => window.clearInterval(timer));
  }

  async refresh(signalPage = this.signals()?.page ?? 0, candlePage = this.candles()?.page ?? 0) {
    if (this.refreshing()) return;
    this.refreshing.set(true);
    const read = async <T>(path: string, update: (value: T) => void) => update(await this.api.request<T>('live-market/' + path));
    try {
      const results = await Promise.allSettled([
        this.checkKite(),
        read<Feed>('status', value => this.feed.set(value)),
        read<StartupStatus>('startup-status', value => this.startup.set(value)),
        read<WatchSymbol[]>('watchlist', value => this.updateWatchlist(value)),
        read<Page<Setup>>('signals/page?page=' + signalPage + '&pageSize=' + this.pageSize, value => this.signals.set(value)),
        read<Page<Evaluation>>('candles/page?page=' + candlePage + '&pageSize=' + this.pageSize, value => this.candles.set(value))
      ]);
      this.refreshError.set(results.flatMap(result => result.status === 'rejected' ? [String(result.reason?.message ?? result.reason)] : []).join(' · '));
    } finally { this.refreshing.set(false); }
  }

  monitor(command: 'start' | 'stop') {
    return this.run(command, async () => {
      this.feed.set(await this.api.request<Feed>('live-market/' + command, 'POST'));
      await this.refresh(0, 0);
    });
  }

  search() {
    return this.run('search', async () => {
      await this.requireKite();
      this.token = null;
      this.instruments.set(await this.api.request<Instrument[]>('market-data/instruments?query=' + encodeURIComponent(this.searchText.trim())));
      if (!this.instruments().length) this.notice.set('No synced instruments match this search.');
    });
  }

  add() {
    if (this.token == null) return;
    return this.run('add', async () => {
      await this.requireKite();
      const added = await this.api.request<WatchSymbol>('live-market/watchlist', 'POST', { instrumentToken: this.token });
      this.watchlist.update(rows => [...rows.filter(row => row.instrumentToken !== added.instrumentToken), added]);
      this.token = null;
      this.notice.set('Symbol added.');
    });
  }

  addSector() {
    if (!this.sector) return;
    return this.run('sector', async () => {
      await this.requireKite();
      const group = this.sector;
      const rows = await this.api.request<WatchSymbol[]>('live-market/watchlist/groups/' + encodeURIComponent(group), 'POST');
      this.updateWatchlist(rows);
      this.notice.set('Watchlist updated for ' + (this.sectors.find(option => option[0] === group)?.[1] ?? group) + '.');
    });
  }

  private async checkKite() {
    try {
      const kite = await this.api.request<{ accessTokenConfigured: boolean }>('integrations/zerodha/status');
      this.kiteConnected.set(kite.accessTokenConfigured);
    } catch (error) {
      this.kiteConnected.set(null);
      throw error;
    }
  }

  private async requireKite() {
    await this.checkKite();
    if (!this.kiteConnected()) throw new Error('Connect Kite first from Market data.');
  }

  remove(row: WatchSymbol) {
    return this.run('remove', async () => {
      await this.api.request('live-market/watchlist/' + row.instrumentToken, 'DELETE');
      this.updateWatchlist(await this.api.request<WatchSymbol[]>('live-market/watchlist'));
      this.notice.set(row.symbol + ' removed.');
    });
  }

  private updateWatchlist(rows: WatchSymbol[]) {
    this.watchlist.set(rows);
    this.watchlistPage.set(this.watchlistPageIndex());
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
