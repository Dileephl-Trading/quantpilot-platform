import { timedFeedback, ERROR_MS, SUCCESS_MS } from '../core/feedback';
import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatPaginatorModule } from '@angular/material/paginator';
import { MatSelectModule } from '@angular/material/select';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { ApiService } from '../core/api.service';
import { IconComponent } from '../components/icon.component';
import { Candle, LiveFeed, WatchSymbol } from '../models/overview';

interface Feed extends LiveFeed { lastTickAt: string | null; lastError: string | null; }
interface Setup { symbol: string; candleStart: string; type: string; referencePrice: number; reasons: string; }
interface Evaluation extends Candle { volume: number; evaluationType: string; }
interface Page<T> { items: T[]; totalElements: number; page: number; }
interface Instrument { instrumentToken: number; tradingsymbol: string; name: string; }
interface Config {
  enabled: boolean; candleInterval: string; openingRangeCandles: number;
  volumeLookback: number; volumeMultiplier: number; minimumCandles: number;
}

@Component({
  imports: [CurrencyPipe, DatePipe, DecimalPipe, FormsModule, RouterLink, MatButtonModule, MatFormFieldModule,
    MatInputModule, MatPaginatorModule, MatSelectModule, MatSlideToggleModule, IconComponent],
  templateUrl: './scanner.page.html',
  styleUrl: './scanner.page.scss'
})
export class ScannerPage {
  private readonly api = inject(ApiService);
  readonly kiteConnected = signal<boolean | null>(null);
  readonly sectors = [['banking','Banking'], ['it','IT'], ['auto','Auto'], ['energy','Energy'], ['pharma','Pharma'], ['fmcg','FMCG']];
  sector = '';
  readonly feed = signal<Feed | null>(null);
  readonly watchlist = signal<WatchSymbol[]>([]);
  readonly signals = signal<Page<Setup> | null>(null);
  readonly candles = signal<Page<Evaluation> | null>(null);
  readonly instruments = signal<Instrument[]>([]);
  readonly config = signal<Config | null>(null);
  readonly busy = signal('');
  readonly refreshing = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  readonly refreshError = signal('');
  readonly configError = signal('');
  readonly notice = timedFeedback('', SUCCESS_MS);
  readonly pageSize = 10;
  searchText = '';
  token: number | null = null;
  readonly intervals = [['MINUTE','1 minute'],['THREE_MINUTE','3 minutes'],['FIVE_MINUTE','5 minutes'],
    ['TEN_MINUTE','10 minutes'],['FIFTEEN_MINUTE','15 minutes'],['THIRTY_MINUTE','30 minutes'],
    ['SIXTY_MINUTE','1 hour'],['DAY','Daily']];
  readonly settings = [
    { key: 'openingRangeCandles', label: 'Opening range candles', step: 1 },
    { key: 'volumeLookback', label: 'Volume lookback', step: 1 },
    { key: 'volumeMultiplier', label: 'Volume multiplier', step: 0.01 },
    { key: 'minimumCandles', label: 'Minimum candles', step: 1 }
  ] as const;

  constructor() {
    void this.refresh();
    void this.loadConfig();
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
        read<WatchSymbol[]>('watchlist', value => this.watchlist.set(value)),
        read<Page<Setup>>('signals/page?page=' + signalPage + '&pageSize=' + this.pageSize, value => this.signals.set(value)),
        read<Page<Evaluation>>('candles/page?page=' + candlePage + '&pageSize=' + this.pageSize, value => this.candles.set(value))
      ]);
      this.refreshError.set(results.flatMap(result => result.status === 'rejected' ? [String(result.reason?.message ?? result.reason)] : []).join(' · '));
    } finally { this.refreshing.set(false); }
  }

  async loadConfig() {
    this.configError.set('');
    try { this.config.set(await this.api.request<Config>('scanner/config')); }
    catch (error) { this.configError.set(this.message(error)); }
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
      this.watchlist.set(rows);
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
      this.watchlist.set(await this.api.request<WatchSymbol[]>('live-market/watchlist'));
      this.notice.set(row.symbol + ' removed.');
    });
  }

  save(config: Config) {
    return this.run('settings', async () => {
      const { enabled, candleInterval, openingRangeCandles, volumeLookback, volumeMultiplier, minimumCandles } = config;
      this.config.set(await this.api.request<Config>('scanner/config', 'PUT',
        { enabled, candleInterval, openingRangeCandles, volumeLookback, volumeMultiplier, minimumCandles }));
      this.notice.set('Scanner settings saved.');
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
