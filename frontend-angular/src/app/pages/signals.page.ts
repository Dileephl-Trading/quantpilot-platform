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
  "datasets": [
    {
      "title": "Watch setups",
      "endpoint": "live-market/history/page?days=7",
      "columns": [
        {
          "key": "symbol",
          "label": "Symbol"
        },
        {
          "key": "type",
          "label": "Signal"
        },
        {
          "key": "candleStart",
          "label": "Time IST",
          "format": "time"
        },
        {
          "key": "reason",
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
        {
          "key": "decision",
          "label": "Decision"
        },
        {
          "key": "analysis",
          "label": "Analysis"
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
