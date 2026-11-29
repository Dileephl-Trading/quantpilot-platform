import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class OverviewPage {
  readonly definition: Workspace = {
  "title": "Overview",
  "datasets": [
    {
      "title": "Trading profile",
      "endpoint": "profile",
      "columns": [
        {
          "key": "mode",
          "label": "Mode"
        },
        {
          "key": "allocatedCapital",
          "label": "Capital",
          "format": "money"
        },
        {
          "key": "maxLossPerTrade",
          "label": "Risk per trade",
          "format": "money"
        },
        {
          "key": "maxDailyLoss",
          "label": "Daily loss limit",
          "format": "money"
        },
        {
          "key": "killSwitchEnabled",
          "label": "Kill switch"
        }
      ],
      "paginated": false
    },
    {
      "title": "Kite connection",
      "endpoint": "integrations/zerodha/status",
      "columns": [
        {
          "key": "executionState",
          "label": "Execution"
        },
        {
          "key": "accessTokenConfigured",
          "label": "Session connected"
        }
      ],
      "paginated": false
    },
    {
      "title": "Paper performance",
      "endpoint": "paper-trades/summary",
      "columns": [
        {
          "key": "initiatedTrades",
          "label": "Trades"
        },
        {
          "key": "realisedPnl",
          "label": "Realised P&L",
          "format": "money"
        },
        {
          "key": "remainingDailyRiskCapacity",
          "label": "Risk remaining",
          "format": "money"
        }
      ],
      "paginated": false
    }
  ]
};
}
