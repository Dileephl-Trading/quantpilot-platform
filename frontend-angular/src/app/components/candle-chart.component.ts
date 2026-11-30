import { DatePipe, DecimalPipe } from '@angular/common';
import { Component, computed, input } from '@angular/core';
import { Candle } from '../models/overview';

@Component({
  selector: 'qp-candle-chart',
  imports: [DatePipe, DecimalPipe],
  templateUrl: './candle-chart.component.html',
  styleUrl: './candle-chart.component.scss'
})
export class CandleChartComponent {
  readonly candles = input.required<Candle[]>();
  readonly plot = computed(() => {
    const rows = this.candles().filter(c => [c.low, c.high, c.open, c.close].every(Number.isFinite))
      .sort((a, b) => Date.parse(a.candleStart) - Date.parse(b.candleStart)).slice(-60);
    if (!rows.length) return null;
    const low = Math.min(...rows.map(row => row.low));
    const high = Math.max(...rows.map(row => row.high));
    const padding = Math.max((high - low) * .06, .01);
    const maximum = high + padding;
    const minimum = low - padding;
    const y = (price: number) => 100 * (maximum - price) / (maximum - minimum);
    return {
      ticks: [0, 1, 2, 3, 4].map(i => maximum - i * (maximum - minimum) / 4),
      start: rows[0].candleStart,
      end: rows[rows.length - 1].candleStart,
      bars: rows.map((row, index) => ({
        time: row.candleStart, x: (index + .5) * 100 / rows.length,
        wickTop: y(row.high), wickHeight: y(row.low) - y(row.high),
        bodyTop: y(Math.max(row.open, row.close)), bodyHeight: Math.abs(y(row.open) - y(row.close)),
        rising: row.close >= row.open, title: row.candleStart + ' · O ' + row.open + ' H ' + row.high + ' L ' + row.low + ' C ' + row.close
      }))
    };
  });
}
