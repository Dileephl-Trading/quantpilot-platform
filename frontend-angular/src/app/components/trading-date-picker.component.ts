import { Component, input, output } from '@angular/core';

const istDateFormat = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit'
});

export function istTradingDate(value = new Date()): string {
  const parts = istDateFormat.formatToParts(value);
  return ['year', 'month', 'day'].map(type => parts.find(part => part.type === type)?.value).join('-');
}

@Component({
  selector: 'qp-trading-date-picker',
  template: `
    <label>Trading date (IST)
      <select [value]="date()" [disabled]="disabled()" (change)="changed.emit($any($event.target).value)">
        @for (day of dates; track day) { <option [value]="day" [selected]="day === date()">{{day}}</option> }
      </select>
    </label>
  `,
  styles: [`label { display: inline-flex; align-items: center; gap: .5rem; margin-block: .5rem; }
    select { font: inherit; color: inherit; background: transparent; border: 1px solid currentColor;
      border-radius: .4rem; padding: .35rem; }`]
})
export class TradingDatePickerComponent {
  readonly date = input.required<string>();
  readonly disabled = input(false);
  readonly changed = output<string>();

  get dates(): string[] {
    const today = new Date(istTradingDate() + 'T12:00:00+05:30');
    return Array.from({ length: 7 }, (_, index) =>
      istTradingDate(new Date(today.getTime() - index * 86_400_000)));
  }
}
