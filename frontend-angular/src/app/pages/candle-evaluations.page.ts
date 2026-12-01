import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatPaginatorModule } from '@angular/material/paginator';
import { SignalHistoryNavComponent } from '../components/signal-history-nav.component';
import { ApiService } from '../core/api.service';
import { Candle } from '../models/overview';

interface Evaluation extends Candle { volume: number; evaluationType: string; reasons: string | null; }
interface EvaluationPage { items: Evaluation[]; totalElements: number; page: number; }

@Component({
  imports: [DatePipe, DecimalPipe, RouterLink, MatButtonModule, MatPaginatorModule, SignalHistoryNavComponent],
  templateUrl: './candle-evaluations.page.html',
  styleUrl: './candle-evaluations.page.scss'
})
export class CandleEvaluationsPage {
  private readonly api = inject(ApiService);
  readonly candles = signal<EvaluationPage | null>(null);
  readonly filter = signal<{symbol: string; candleStart: string} | null>(null);
  readonly refreshing = signal(false);
  readonly error = signal('');
  readonly pageSize = 10;
  private requestId = 0;

  constructor() {
    inject(ActivatedRoute).queryParamMap.pipe(takeUntilDestroyed()).subscribe(params => {
      const symbol = params.get('symbol');
      const candleStart = params.get('candleStart');
      this.filter.set(symbol && candleStart ? { symbol, candleStart } : null);
      this.candles.set(null);
      void this.refresh(0);
    });
  }

  async refresh(page = this.candles()?.page ?? 0) {
    const request = ++this.requestId;
    this.refreshing.set(true);
    this.error.set('');
    const params = new URLSearchParams({ page: String(page), pageSize: String(this.pageSize) });
    const filter = this.filter();
    if (filter) {
      params.set('symbol', filter.symbol);
      params.set('candleStart', filter.candleStart);
    }
    try {
      const result = await this.api.request<EvaluationPage>('live-market/candles/page?' + params);
      if (request === this.requestId) this.candles.set(result);
    } catch (error) {
      if (request === this.requestId) this.error.set(error instanceof Error ? error.message : String(error));
    } finally {
      if (request === this.requestId) this.refreshing.set(false);
    }
  }
}
