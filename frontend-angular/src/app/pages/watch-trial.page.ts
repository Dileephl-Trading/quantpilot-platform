import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { timer } from 'rxjs';
import { ApiService } from '../core/api.service';
import { suggestionNames } from '../core/watch-alerts.service';

interface Score { suggestions: number; traded: number; open: number; winners: number; charges: number; netPnl: number; }
interface WatchTrial {
  startedOn: string | null;
  endsOn: string | null;
  finished: boolean;
  message: string | null;
  orderSettingsOn: string[];
  amountPerTrade: number;
  total: Score;
  capital: number;
  benchmarkPercent: number | null;
  benchmarkOn: string | null;
  strategies: {
    strategy: string; score: Score;
    past: { trades: number; winPercent: number; averageNetPnl: number; } | null;
  }[];
  suggestions: {
    suggestedAt: string; symbol: string; type: 'WATCH_LONG' | 'WATCH_SHORT'; strategy: string;
    entryLow: number; entryHigh: number; stop: number; target: number; status: string;
    entry: number | null; exit: number | null; exitedAt: string | null; quantity: number;
    charges: number | null; netPnl: number | null;
  }[];
}

@Component({
  imports: [CurrencyPipe, DatePipe, DecimalPipe, MatButtonModule, RouterLink],
  templateUrl: './watch-trial.page.html',
  styleUrl: './watch-trial.page.scss'
})
export class WatchTrialPage {
  private readonly api = inject(ApiService);
  readonly view = signal<WatchTrial | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly confirming = signal(false);
  readonly names = suggestionNames;
  readonly statuses: Record<string, string> = {
    WAITING: 'Waiting for entry', MISSED: 'Entry missed', OPEN: 'Open', TARGET: 'Target hit',
    STOP: 'Stop hit', TIME_EXIT: 'Closed on time'
  };

  constructor() {
    timer(0, 30000).pipe(takeUntilDestroyed()).subscribe(() => void this.load('watch-trial', 'GET'));
  }

  restart() {
    this.confirming.set(false);
    return this.load('watch-trial/restart', 'POST');
  }

  private async load(path: string, method: 'GET' | 'POST') {
    if (this.busy()) return;
    this.busy.set(true);
    try {
      this.view.set(await this.api.request<WatchTrial>(path, method));
      this.error.set('');
    } catch (error) {
      this.error.set(error instanceof Error ? error.message : String(error));
    } finally {
      this.busy.set(false);
    }
  }
}
