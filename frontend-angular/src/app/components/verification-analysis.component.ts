import { Component, computed, input } from '@angular/core';

@Component({
  selector: 'qp-verification-analysis',
  template: `
    @if (reason(); as explanation) {
      <p class="reason">{{explanation}}</p>
      @if (blockers().length) {
        <ul>@for (blocker of blockers(); track $index) { <li>{{blocker}}</li> }</ul>
      }
    }
    @if (sections().length) {
      <details [open]="!reason()">
        <summary>Verification details</summary>
        @for (section of sections(); track $index) { <p class="section">{{section}}</p> }
      </details>
    } @else if (!reason()) { <span>—</span> }
  `,
  styles: `
    :host { display:block; line-height:1.5; }
    p { margin:0; }
    ul { margin:4px 0 8px; padding-inline-start:18px; }
    .reason { font-weight:600; }
    summary { color:var(--accent-primary); cursor:pointer; padding-block:3px; }
    .section { white-space:pre-wrap; overflow-wrap:anywhere; padding:8px 10px; margin-top:6px;
      border-radius:6px; background:var(--bg-canvas); }
  `
})
export class VerificationAnalysisComponent {
  readonly analysis = input.required<string>();
  readonly record = input.required<Readonly<Record<string, unknown>>>();
  private readonly rawSections = computed(() => {
    const analysis = this.analysis().trim();
    return !analysis || analysis === '—' ? [] : analysis.split(/\r?\n\s*\r?\n/);
  });
  private readonly legacyRetestMessage = 'A fresh breakout and confirmed retest are required for live entry';
  private readonly isLegacyRetest = computed(() => this.analysis().trim() === this.legacyRetestMessage);
  readonly sections = computed(() => {
    if (!this.isLegacyRetest()) return this.rawSections();
    const fields = [
      ['signalType', 'Signal'],
      ['referencePrice', 'Reference price'],
      ['openingRangeLow', 'Opening-range low'],
      ['openingRangeHigh', 'Opening-range high'],
      ['vwap', 'VWAP'],
      ['averageVolume', 'Volume baseline'],
      ['volumeThreshold', 'Required volume'],
    ];
    const values = fields.flatMap(([key, label]) => {
      const value = this.record()[key];
      return typeof value === 'number' || typeof value === 'string' ? [`${label} ${value}`] : [];
    });
    return values.length ? [`Recorded signal values\n${values.join(' · ')}`] : [];
  });
  private readonly decisionReason = computed(() => {
    const decision = this.sections().at(-1);
    return decision?.startsWith('Decision:') ? decision.match(/^Reason: (.+)$/m)?.[1]?.trim() : undefined;
  });
  private readonly preflightPrefix = 'Live execution preflight failed: ';
  readonly reason = computed(() => {
    if (this.isLegacyRetest()) {
      return 'No confirmed live entry. This older record did not capture which retest check stopped it.';
    }
    const reason = this.decisionReason();
    return reason?.startsWith(this.preflightPrefix) ? 'Live execution preflight failed' : reason;
  });
  readonly blockers = computed(() => {
    const reason = this.decisionReason();
    return reason?.startsWith(this.preflightPrefix) ? reason.slice(this.preflightPrefix.length).split('; ') : [];
  });
}
