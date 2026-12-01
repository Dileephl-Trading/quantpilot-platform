import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { IconComponent } from '../components/icon.component';

interface Instrument { instrumentToken: number; tradingsymbol: string; name: string; exchange: string; sector: string; }
interface KiteStatus { accessTokenConfigured: boolean; executionState: string; }
interface HistoricalCandle { timestamp: string; open: number; high: number; low: number; close: number; volume: number; }

@Component({
  imports: [RouterLink, FormsModule, DatePipe, DecimalPipe, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, IconComponent],
  templateUrl: './market-data.page.html',
  styleUrl: './market-data.page.scss'
})
export class MarketDataPage {
  private readonly api = inject(ApiService);
  readonly status = signal<KiteStatus | null>(null);
  readonly instruments = signal<Instrument[]>([]);
  readonly page = signal(0);
  readonly pageSize = 10;
  readonly pageCount = computed(() => Math.ceil(this.instruments().length / this.pageSize));
  readonly visibleInstruments = computed(() => this.instruments().slice(this.page() * this.pageSize, (this.page() + 1) * this.pageSize));
  readonly notice = signal('');
  readonly evaluation = signal<{ type: string; reasons?: string | string[] } | null>(null);
  readonly selected = signal<Instrument | null>(null);
  readonly candles = signal<HistoricalCandle[] | null>(null);
  readonly action = signal<string | null>(null);
  readonly error = signal('');
  readonly query = signal('');
  readonly sector = signal('');
  readonly sectors = ['AUTO', 'BANKING', 'ENERGY', 'FMCG', 'IT', 'PHARMA', 'OTHER'];
  readonly intervals = [
    ['MINUTE', '1 minute'], ['THREE_MINUTE', '3 minutes'], ['FIVE_MINUTE', '5 minutes'],
    ['TEN_MINUTE', '10 minutes'], ['FIFTEEN_MINUTE', '15 minutes'], ['THIRTY_MINUTE', '30 minutes'],
    ['SIXTY_MINUTE', '1 hour'], ['DAY', 'Daily']
  ];
  interval = 'FIVE_MINUTE';
  from = '';
  to = '';

  constructor() {
    const date = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Kolkata' }).format(new Date());
    this.from = date + 'T09:15';
    this.to = date + 'T15:30';
    void this.refresh();
  }

  search() { return this.run('search', () => this.loadInstruments()); }

  refresh() { return this.run('refresh', () => this.load()); }
  sync() {
    return this.run('sync', async () => {
      await this.api.request('market-data/instruments/sync', 'POST');
      await this.load();
    });
  }

  connect() {
    return this.run('connect', async () => {
      const response = await this.api.request<{ loginUrl: string }>('integrations/zerodha/login-url');
      if (!response.loginUrl) throw new Error('Kite login URL was unavailable.');
      window.location.assign(response.loginUrl);
    });
  }

  select(row: Instrument) {
    this.selected.set(row);
    this.evaluation.set(null);
    this.notice.set('');
    this.candles.set(null);
  }

  fetchCandles() {
    const instrument = this.selected();
    if (!instrument || !this.status()?.accessTokenConfigured || !this.from || !this.to) return;
    return this.run('candles', async () => {
      this.candles.set(null);
      this.evaluation.set(null);
      const from = this.from + ':00+05:30';
      const to = this.to + ':00+05:30';
      if (Date.parse(to) <= Date.parse(from)) throw new Error('To must be later than From.');
      const params = new URLSearchParams({ instrumentToken: String(instrument.instrumentToken), interval: this.interval, from, to });
      this.candles.set(await this.api.request<HistoricalCandle[]>('market-data/historical-candles?' + params));
    });
  }

  addToWatchlist() {
    const instrument = this.selected();
    if (!instrument) return;
    return this.run('watchlist', async () => {
      await this.api.request('live-market/watchlist', 'POST', { instrumentToken: instrument.instrumentToken });
      this.notice.set(instrument.tradingsymbol + ' added to the Scanner watchlist.');
    });
  }

  evaluate() {
    const instrument = this.selected();
    const candles = this.candles();
    if (!instrument || !candles?.length) return;
    return this.run('evaluate', async () => {
      this.evaluation.set(await this.api.request('signals/evaluate', 'POST', { symbol: instrument.tradingsymbol, candles }));
    });
  }

  private async load() {
    const results = await Promise.allSettled([
      this.api.request<KiteStatus>('integrations/zerodha/status').then(value => this.status.set(value)),
      this.loadInstruments()
    ]);
    const errors = results.flatMap(result => result.status === 'rejected' ? [String(result.reason?.message ?? result.reason)] : []);
    if (errors.length) throw new Error(errors.join(' '));
  }

  private async loadInstruments() {
    const params = new URLSearchParams({ query: this.query().trim(), sector: this.sector() });
    this.instruments.set(await this.api.request<Instrument[]>('market-data/instruments?' + params));
    this.page.set(0);
  }

  private async run(action: string, work: () => Promise<void>) {
    if (this.action()) return;
    this.error.set('');
    this.notice.set('');
    this.action.set(action);
    try { await work(); }
    catch (error) { this.error.set(error instanceof Error ? error.message : String(error)); }
    finally { this.action.set(null); }
  }
}
