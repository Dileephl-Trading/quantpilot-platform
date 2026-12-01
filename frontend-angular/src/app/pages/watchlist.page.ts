import { timedFeedback, ERROR_MS, SUCCESS_MS } from '../core/feedback';
import { CurrencyPipe } from '@angular/common';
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
import { LiveFeed, WatchSymbol } from '../models/overview';

interface Instrument { instrumentToken: number; tradingsymbol: string; name: string; }

@Component({
  imports: [CurrencyPipe, FormsModule, RouterLink, MatButtonModule, MatFormFieldModule, MatInputModule,
    MatPaginatorModule, MatSelectModule, IconComponent],
  templateUrl: './watchlist.page.html',
  styleUrl: './watchlist.page.scss'
})
export class WatchlistPage {
  private readonly api = inject(ApiService);
  readonly kiteConnected = signal<boolean | null>(null);
  readonly sectors = [['banking','Banking'], ['it','IT'], ['auto','Auto'], ['energy','Energy'], ['pharma','Pharma'], ['fmcg','FMCG']];
  sector = '';
  readonly feed = signal<LiveFeed | null>(null);
  readonly watchlist = signal<WatchSymbol[]>([]);
  readonly instruments = signal<Instrument[]>([]);
  readonly busy = signal('');
  readonly refreshing = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  readonly refreshError = signal('');
  readonly notice = timedFeedback('', SUCCESS_MS);
  readonly pageSize = 10;
  readonly watchlistPage = signal(0);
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

  async refresh() {
    if (this.refreshing()) return;
    this.refreshing.set(true);
    try {
      const results = await Promise.allSettled([
        this.checkKite(),
        this.api.request<LiveFeed>('live-market/status').then(feed => this.feed.set(feed)),
        this.api.request<WatchSymbol[]>('live-market/watchlist').then(rows => this.updateWatchlist(rows))
      ]);
      this.refreshError.set(results.flatMap(result => result.status === 'rejected' ? [this.message(result.reason)] : []).join(' · '));
    } finally { this.refreshing.set(false); }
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
