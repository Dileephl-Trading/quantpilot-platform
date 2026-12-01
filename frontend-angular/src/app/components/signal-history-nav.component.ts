import { Component } from '@angular/core';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';

@Component({
  selector: 'qp-signal-history-nav',
  imports: [RouterLink, RouterLinkActive, MatButtonModule],
  template: `
    <nav aria-label="Signal history views">
      <a mat-button routerLink="/signals" routerLinkActive="selected"
        [routerLinkActiveOptions]="{exact: true}" ariaCurrentWhenActive="page">Signal history</a>
      <a mat-button routerLink="/signals/candles" routerLinkActive="selected"
        ariaCurrentWhenActive="page">Candle evaluations</a>
    </nav>
  `,
  styles: `
    nav { display:flex; flex-wrap:wrap; gap:4px; margin-bottom:12px; }
    .selected { background:var(--accent-subtle); color:var(--accent-primary); }
  `
})
export class SignalHistoryNavComponent {}
