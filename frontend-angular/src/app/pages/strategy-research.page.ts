import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatChipsModule } from '@angular/material/chips';
import { provideNativeDateAdapter } from '@angular/material/core';
import { MatDatepickerModule } from '@angular/material/datepicker';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { timer } from 'rxjs';
import { istTradingDate } from '../components/trading-date-picker.component';
import { ApiService } from '../core/api.service';
import { InstrumentMatch, WatchSymbol } from '../models/overview';

interface Breakdown { name: string; trades: number; netPnl: number; }
interface Metrics {
  sessions: number;
  candidates: number;
  trades: number;
  wins: number;
  winningTradesPnl: number;
  losingTradesPnl: number;
  grossPnl: number;
  charges: number;
  netPnl: number;
  sessionTStat: number | null;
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
  request: { symbols: string[]; from: string; to: string; validationFrom: string | null; slippageBps: number; };
  strategies: { strategy: string; development: Metrics; validation: Metrics; fullRange: Metrics; }[];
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
  CURRENT_SCANNER: 'Raw scanner breakout',
  FRESH_BREAKOUT: 'Fresh breakout',
  CONFIRMED_RETEST: 'Confirmed retest (live baseline)',
  RETEST_STRUCTURE_STOP: 'Retest with structure stop',
  VWAP_PULLBACK: 'VWAP pullback (long)',
  TIME_MATCHED_VOLUME: 'Fresh + time-matched volume',
  SECTOR_RANKED: 'Fresh + volume + sector rank',
  FAILED_BREAKOUT_REVERSAL: 'Failed breakout reversal',
  DONCHIAN_BREAKOUT: '12-bar channel breakout',
  VWAP_CROSSOVER: 'Session VWAP crossover',
  INSIDE_BAR_BREAKOUT: 'Inside-bar breakout',
  EMA_CROSSOVER: '9/20 EMA crossover',
  RSI_RECOVERY: '14-bar RSI recovery',
  FIVE_MINUTE_OPENING_BREAKOUT: '5-minute Opening Range Breakout',
  OPENING_VOLUME_RANKED_BREAKOUT: '5-minute Breakout + Opening Volume Top 5',
  RELATIVE_STRENGTH_CONTINUATION: 'Relative-Strength Continuation',
  PRICE_SHOCK_REVERSAL: 'Price-Shock Reversal'
};


const strategyRules: Record<string, string> = {
  CURRENT_SCANNER: 'Opening-range breakout with VWAP and recent-volume confirmation.',
  FRESH_BREAKOUT: 'Takes a fresh break with a strong close near the opening-range level.',
  CONFIRMED_RETEST: 'Waits for a later bar to retest the breakout level and close back in the breakout direction.',
  RETEST_STRUCTURE_STOP: 'Takes the confirmed retest setup with the stop beyond the confirmation candle.',
  VWAP_PULLBACK: 'Looks for a higher low near rising VWAP and targets the prior swing high.',
  TIME_MATCHED_VOLUME: 'Confirms a fresh break with volume from the same time of day on prior sessions.',
  SECTOR_RANKED: 'Ranks time-matched volume breakouts against peers in the same sector.',
  FAILED_BREAKOUT_REVERSAL: 'Trades a return inside the opening range toward VWAP after a failed breakout.',
  DONCHIAN_BREAKOUT: 'Trades a close beyond the high or low of the previous 12 completed bars.',
  VWAP_CROSSOVER: 'Trades when the close crosses session VWAP from one side to the other.',
  INSIDE_BAR_BREAKOUT: 'Trades a close beyond a bar whose price range sits inside the preceding bar.',
  EMA_CROSSOVER: 'Trades when the 9-bar EMA crosses the 20-bar EMA.',
  RSI_RECOVERY: 'Trades when the 14-bar RSI moves back above 30 or below 70.',
  FIVE_MINUTE_OPENING_BREAKOUT: 'Trades a later break of the first five-minute range in the direction of the opening bar.',
  OPENING_VOLUME_RANKED_BREAKOUT: 'Uses the same breakout rules for the five stocks with the highest opening volume relative to their last 14 sessions.',
  RELATIVE_STRENGTH_CONTINUATION: 'Follows a strong 15-minute move vs the watchlist median when same-time volume confirms it.',
  PRICE_SHOCK_REVERSAL: 'Looks for a retracement toward the midpoint of an extreme 15-minute move after a five-minute confirmation.'
};

@Component({
  imports: [FormsModule, MatButtonModule, MatChipsModule, MatFormFieldModule, MatInputModule,
    MatSelectModule, MatDatepickerModule, CurrencyPipe, DatePipe, DecimalPipe],
  providers: [provideNativeDateAdapter()],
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
  readonly maxDate = this.pickerDate(this.daysAgo(1));
  readonly firstAuditDate = this.pickerDate(this.daysAgo(6));
  readonly today = this.pickerDate(istTradingDate());
  readonly watchlistLoading = signal(true);
  readonly watchlistError = signal('');
  readonly defaultSymbols = signal<string[]>([]);
  readonly symbols = signal<string[]>([]);
  readonly searching = signal(false);
  readonly searchComplete = signal(false);
  readonly searchError = signal('');
  readonly instrumentMatches = signal<InstrumentMatch[]>([]);
  readonly availableInstruments = computed(() => {
    const selected = new Set(this.symbols());
    return this.instrumentMatches().filter(instrument => !selected.has(instrument.tradingsymbol));
  });
  readonly strategyNames = strategyNames;
  readonly strategyRules = strategyRules;

  symbolQuery = '';
  selectedSymbol: string | null = null;
  from: Date | null = this.pickerDate(this.daysAgo(90));
  to: Date | null = this.maxDate;
  validationFrom: Date | null = null;
  slippageBps = 3;
  period: 'fullRange' | 'development' | 'validation' = 'fullRange';
  auditSymbol = '';
  auditDate: Date | null = this.today;

  constructor() {
    void this.refresh();
    void this.loadDefaults();
    timer(5000, 5000).pipe(takeUntilDestroyed()).subscribe(() => {
      if (this.mode() === 'paper' || this.job()?.status === 'RUNNING') void this.refresh();
    });
  }

  selectMode(mode: 'replay' | 'volume' | 'paper') {
    this.mode.set(mode);
    this.error.set('');
    if (mode !== 'volume') void this.refresh();
  }

  async loadDefaults() {
    this.watchlistLoading.set(true);
    this.watchlistError.set('');
    try {
      const defaults = await this.api.request<WatchSymbol[]>('live-market/watchlist/defaults');
      this.defaultSymbols.set([...new Set(defaults.map(row => row.symbol))]);
      this.symbols.update(symbols => [...new Set([...this.defaultSymbols(), ...symbols])]);
      if (this.selectedSymbol && this.symbols().includes(this.selectedSymbol)) this.selectedSymbol = null;
      if (!this.auditSymbol) this.auditSymbol = this.defaultSymbols()[0] ?? '';
    } catch {
      this.watchlistError.set('Unable to load the saved Live Monitor symbols.');
    } finally {
      this.watchlistLoading.set(false);
    }
  }

  useDefaults() {
    this.symbols.set(this.defaultSymbols());
    this.selectedSymbol = null;
  }

  async searchSymbols() {
    const query = this.symbolQuery.trim();
    if (!query || this.searching()) return;
    this.searching.set(true);
    this.searchError.set('');
    this.searchComplete.set(false);
    this.selectedSymbol = null;
    this.instrumentMatches.set([]);
    try {
      const matches = await this.api.searchNseInstruments(query);
      this.instrumentMatches.set(matches);
      this.searchComplete.set(true);
    } catch (error) {
      this.searchError.set(error instanceof Error ? error.message : String(error));
    } finally {
      this.searching.set(false);
    }
  }

  addSymbol() {
    const symbol = this.selectedSymbol;
    if (!symbol || !this.availableInstruments().some(instrument => instrument.tradingsymbol === symbol)) return;
    this.symbols.update(symbols => [...symbols, symbol]);
    this.selectedSymbol = null;
  }

  removeSymbol(symbol: string) {
    this.symbols.update(symbols => symbols.filter(selected => selected !== symbol));
  }

  async runReplay() {
    const from = this.dateKey(this.from);
    const to = this.dateKey(this.to);
    const symbols = this.symbols();
    if (!from || !to || !symbols.length || this.watchlistLoading() || this.job()?.status === 'RUNNING') return;
    await this.run(async () => {
      this.job.set(await this.api.request<ReplayJob>('scanner/research/replay', 'POST', {
        symbols, from, to, validationFrom: this.dateKey(this.validationFrom), slippageBps: this.slippageBps
      }));
      this.period = 'fullRange';
    });
  }

  async compareVolume() {
    const date = this.dateKey(this.auditDate);
    if (!date) return;
    await this.run(async () => {
      const params = new URLSearchParams({ symbol: this.auditSymbol, date });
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

  private pickerDate(isoDay: string): Date {
    const [year, month, day] = isoDay.split('-').map(Number);
    return new Date(year, month - 1, day);
  }

  private dateKey(day: Date | null): string | null {
    if (!day || Number.isNaN(day.getTime())) return null;
    return [day.getFullYear(), day.getMonth() + 1, day.getDate()]
      .map((part, index) => String(part).padStart(index === 0 ? 4 : 2, '0')).join('-');
  }

  private daysAgo(days: number) {
    return istTradingDate(new Date(Date.now() - days * 86_400_000));
  }
}
