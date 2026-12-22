import { CurrencyPipe, DatePipe, DecimalPipe } from '@angular/common';
import { Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { timer } from 'rxjs';
import { ApiService } from '../core/api.service';

interface MomentumPaper {
  status: 'NOT_STARTED' | 'RUNNING' | 'UPDATING' | 'PAUSED';
  lastUpdateFailed: boolean;
  message: string | null;
  startedOn: string | null;
  valuedOn: string | null;
  lastReview: string | null;
  sessionsToReview: number;
  startingCapital: number | null;
  cash: number | null;
  portfolioValue: number | null;
  benchmarkValue: number | null;
  portfolioReturnPercent: number | null;
  benchmarkReturnPercent: number | null;
  deepestFallPercent: number | null;
  totalCharges: number | null;
  holdings: {
    symbol: string; quantity: number; boughtOn: string; cost: number;
    lastPrice: number; lastPriceOn: string; value: number; unrealisedPnl: number;
  }[];
  trades: {
    date: string; symbol: string; side: string; quantity: number;
    price: number; charges: number; realisedPnl: number | null;
  }[];
  values: { date: string; portfolio: number; benchmark: number; }[];
}

const WIDTH = 720;
const HEIGHT = 220;

@Component({
  imports: [FormsModule, MatButtonModule, MatFormFieldModule, MatInputModule, CurrencyPipe, DatePipe, DecimalPipe],
  templateUrl: './momentum-paper.page.html',
  styleUrl: './momentum-paper.page.scss'
})
export class MomentumPaperPage {
  private readonly api = inject(ApiService);
  readonly view = signal<MomentumPaper | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly hovered = signal<number | null>(null);
  readonly viewBox = `0 0 ${WIDTH} ${HEIGHT}`;
  readonly width = WIDTH;
  readonly height = HEIGHT;
  capital = 200000;

  readonly chart = computed(() => {
    const view = this.view();
    const start = view?.startingCapital;
    if (!view || !start || view.values.length < 2) return null;
    const percent = (value: number) => (value / start - 1) * 100;
    const points = view.values.map(value => ({
      date: value.date, portfolio: percent(value.portfolio), benchmark: percent(value.benchmark)
    }));
    const all = points.flatMap(point => [point.portfolio, point.benchmark]);
    const low = Math.min(0, ...all);
    const high = Math.max(0, ...all);
    const padding = Math.max((high - low) * .06, .1);
    const top = high + padding;
    const span = top - (low - padding);
    const x = (index: number) => index * WIDTH / (points.length - 1);
    const y = (value: number) => (top - value) / span * HEIGHT;
    const line = (key: 'portfolio' | 'benchmark') =>
      points.map((point, index) => `${index ? 'L' : 'M'}${x(index).toFixed(1)} ${y(point[key]).toFixed(1)}`).join('');
    return { points, x, y, zero: y(0), ticks: [0, 1, 2, 3].map(step => top - step * span / 3),
      portfolio: line('portfolio'), benchmark: line('benchmark') };
  });

  readonly hoveredPoint = computed(() => {
    const chart = this.chart();
    const index = this.hovered();
    if (!chart || index === null || !chart.points[index]) return null;
    const point = chart.points[index];
    return { ...point, x: chart.x(index), portfolioY: chart.y(point.portfolio), benchmarkY: chart.y(point.benchmark) };
  });

  constructor() {
    timer(0, 10000).pipe(takeUntilDestroyed()).subscribe(() => void this.refresh());
  }

  start() {
    return this.run(() => this.api.request<MomentumPaper>('momentum-paper/start', 'POST', { capital: this.capital }));
  }

  pause() {
    return this.run(() => this.api.request<MomentumPaper>('momentum-paper/pause', 'POST'));
  }

  hover(event: PointerEvent) {
    const chart = this.chart();
    if (!chart) return;
    const box = (event.currentTarget as Element).getBoundingClientRect();
    const share = Math.min(1, Math.max(0, (event.clientX - box.left) / box.width));
    this.hovered.set(Math.round(share * (chart.points.length - 1)));
  }

  step(offset: number, event: Event) {
    const last = (this.chart()?.points.length ?? 0) - 1;
    if (last < 0) return;
    event.preventDefault();
    this.hovered.update(index => Math.min(last, Math.max(0, (index ?? last) + offset)));
  }

  private refresh() {
    return this.run(() => this.api.request<MomentumPaper>('momentum-paper'));
  }

  private async run(action: () => Promise<MomentumPaper>) {
    if (this.busy()) return;
    this.busy.set(true);
    try {
      this.view.set(await action());
      this.error.set('');
    } catch (error) {
      this.error.set(error instanceof Error ? error.message : String(error));
    } finally {
      this.busy.set(false);
    }
  }
}
