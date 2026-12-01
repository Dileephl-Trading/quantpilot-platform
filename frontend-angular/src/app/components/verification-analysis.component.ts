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
    } @else { <span>—</span> }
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
  readonly sections = computed(() => {
    const analysis = this.analysis().trim();
    return !analysis || analysis === '—' ? [] : analysis.split(/\r?\n\s*\r?\n/);
  });
  private readonly decisionReason = computed(() => {
    const decision = this.sections().at(-1);
    return decision?.startsWith('Decision:') ? decision.match(/^Reason: (.+)$/m)?.[1]?.trim() : undefined;
  });
  private readonly preflightPrefix = 'Live execution preflight failed: ';
  readonly reason = computed(() => {
    const reason = this.decisionReason();
    return reason?.startsWith(this.preflightPrefix) ? 'Live execution preflight failed' : reason;
  });
  readonly blockers = computed(() => {
    const reason = this.decisionReason();
    return reason?.startsWith(this.preflightPrefix) ? reason.slice(this.preflightPrefix.length).split('; ') : [];
  });
}
