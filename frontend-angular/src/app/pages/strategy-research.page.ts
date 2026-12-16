import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { timer } from 'rxjs';
import { istTradingDate } from '../components/trading-date-picker.component';
import { ApiService } from '../core/api.service';

interface Breakdown { name: string; trades: number; netPnl: number; }
interface Metrics {
  sessions: number;
  candidates: number;
  trades: number;
  wins: number;
  netPnl: number;
  netPerTrade: number;
  netPerSession: number;
  maxDailyDrawdown: number;
  worstSession: number;
  earlyStops: number;
  exitsWithMissingData: number;
  bySide: Breakdown[];
  bySector: Breakdown[];
}

interface Report {
  request: { symbols: string[]; from: string; to: string; validationFrom: string; slippageBps: number; };
  strategies: { strategy: string; development: Metrics; validation: Metrics; }[];
  missingMinuteBars: number;
  symbolsWithNoData: number;
  assumptions: string[];
}

interface ReplayJob { status: string; message: string | null; report: Report | null; }

interface VolumeAudit {
  symbol: string;
  date: string;
  recordedBars: number;
  matchedBars: number;
  volumeMismatches: number;
  comparableSignals: number;
  signalMismatches: number;
  bars: {
    candleStart: string;
    recordedVolume: number;
    historicalVolume: number | null;
    recordedSignal: string;
    historicalSignal: string | null;
  }[];
}

interface PaperStatus {
  status: string;
  date: string | null;
  strategies: { strategy: string; openPositions: number; results: Metrics; }[];
}

const strategyNames: Record<string, string> = {
  CURRENT_SCANNER: 'Current scanner',
  FRESH_BREAKOUT: 'Fresh breakout',
  CONFIRMED_RETEST: 'Confirmed retest',
  FILTERED_RETEST: 'Confirmed retest with entry filters',
  FIVE_MINUTE_OPENING_BREAKOUT: 'Five-minute opening breakout',
  TIME_MATCHED_VOLUME: 'Fresh + time-matched volume',
  SECTOR_RANKED: 'Fresh + volume + sector rank',
  FAILED_BREAKOUT_REVERSAL: 'Failed breakout reversal'
};

@Component({
  imports: [FormsModule, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, CurrencyPipe, DatePipe, DecimalPipe],
  templateUrl: './strategy-research.page.html',
  styleUrl: './strategy-research.page.scss'
})
export class StrategyResearchPage {
  private readonly api = inject(ApiService);
  readonly mode = signal<'replay' | 'volume' | 'paper'>('replay');
  readonly job = signal<ReplayJob | null>(null);
  readonly audit = signal<VolumeAudit | null>(null);
  readonly paper = signal<PaperStatus | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly maxDate = this.daysAgo(1);
  readonly firstAuditDate = this.daysAgo(6);
  readonly today = istTradingDate();
  readonly strategyNames = strategyNames;

  symbols = 'HDFCBANK, ICICIBANK, AXISBANK, SBIN';
  from = this.daysAgo(90);
  to = this.maxDate;
  validationFrom = this.daysAgo(30);
  slippageBps = 3;
  period: 'development' | 'validation' = 'validation';
  auditSymbol = 'HDFCBANK';
  auditDate = this.today;

  constructor() {
    void this.refresh();
    timer(5000, 5000).pipe(takeUntilDestroyed()).subscribe(() => {
      if (this.mode() === 'paper' || this.job()?.status === 'RUNNING') void this.refresh();
    });
  }

  selectMode(mode: 'replay' | 'volume' | 'paper') {
    this.mode.set(mode);
    this.error.set('');
    if (mode !== 'volume') void this.refresh();
  }

  async runReplay() {
    const symbols = this.symbols.split(/[\s,]+/).map(symbol => symbol.trim()).filter(Boolean);
    await this.run(async () => {
      this.job.set(await this.api.request<ReplayJob>('scanner/research/replay', 'POST', {
        symbols, from: this.from, to: this.to, validationFrom: this.validationFrom, slippageBps: this.slippageBps
      }));
    });
  }

  async compareVolume() {
    await this.run(async () => {
      const params = new URLSearchParams({ symbol: this.auditSymbol, date: this.auditDate });
      this.audit.set(await this.api.request<VolumeAudit>('scanner/research/volume?' + params));
    });
  }

  async setPaper(enabled: boolean) {
    await this.run(async () => {
      this.paper.set(await this.api.request<PaperStatus>('scanner/research/paper/' + (enabled ? 'start' : 'stop'), 'POST'));
    });
  }

  private async refresh() {
    if (this.busy()) return;
    if (this.mode() === 'paper') {
      await this.run(async () => this.paper.set(await this.api.request<PaperStatus>('scanner/research/paper')));
    } else if (this.mode() === 'replay') {
      await this.run(async () => this.job.set(await this.api.request<ReplayJob>('scanner/research/replay')));
    }
  }

  private async run(action: () => Promise<void>) {
    if (this.busy()) return;
    this.error.set('');
    this.busy.set(true);
    try {
      await action();
    } catch (error) {
      this.error.set(error instanceof Error ? error.message : String(error));
    } finally {
      this.busy.set(false);
    }
  }

  private daysAgo(days: number) {
    return istTradingDate(new Date(Date.now() - days * 86_400_000));
  }
}
