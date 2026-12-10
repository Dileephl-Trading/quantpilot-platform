import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class SignalsPage {
  readonly definition: Workspace = {
  "title": "Trade setup history",
  "pdfTitle": "Scanner history",
  "pdfSetupSummary": true,
  "tradingDates": true,
  "datasets": [
    {
      "title": "Trade setups",
      "endpoint": "live-market/history/page?days=7",
      "pageKey": "watchSetups",
      "columns": [
        {
          "key": "symbol",
          "label": "Symbol"
        },
        {
          "key": "evaluationType",
          "label": "Signal"
        },
        {
          "key": "candleStart",
          "label": "Candle start (IST)",
          "format": "time"
        },
        {
          "key": "reasons",
          "label": "Reason"
        }
      ],
      "paginated": true
    },
    {
      "title": "Signal verification",
      "endpoint": "live-market/verifications/page?days=7",
      "columns": [
        {
          "key": "symbol",
          "label": "Symbol"
        },
        { "key": "candleStart", "label": "Candle start (IST)", "format": "time" },
        { "key": "updatedAt", "label": "Decision updated (IST)", "format": "time" },
        {
          "key": "decision",
          "label": "Decision",
          "format": "decision"
        },
        {
          "key": "analysis",
          "label": "Analysis",
          "format": "verification"
        },
        {
          "key": "orderId",
          "label": "Order ID"
        }
      ],
      "paginated": true
    }
  ]
};
}
