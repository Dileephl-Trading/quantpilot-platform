import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class JournalPage {
  readonly definition: Workspace = {
  "title": "Paper journal",
  "datasets": [
    {
      "title": "Trade history",
      "endpoint": "paper-trades",
      "columns": [
        {
          "key": "id",
          "label": "Trade ID"
        },
        {
          "key": "symbol",
          "label": "Symbol"
        },
        {
          "key": "side",
          "label": "Side"
        },
        {
          "key": "status",
          "label": "Status"
        },
        {
          "key": "intendedEntryPrice",
          "label": "Intended entry",
          "format": "money"
        },
        {
          "key": "actualEntryPrice",
          "label": "Actual entry",
          "format": "money"
        },
        {
          "key": "netPnl",
          "label": "Net P&L",
          "format": "money"
        }
      ],
      "paginated": false
    },
    {
      "title": "Session summary",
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
  ],
  "tasks": [
    {
      "label": "Record intent",
      "endpoint": "paper-trades",
      "method": "POST",
      "fields": [
        {
          "key": "symbol",
          "label": "Symbol",
          "optional": false
        },
        {
          "key": "side",
          "label": "Side",
          "options": [
            "BUY",
            "SELL"
          ]
        },
        {
          "key": "intendedEntryPrice",
          "label": "Intended price",
          "type": "number"
        },
        {
          "key": "stopPrice",
          "label": "Stop price",
          "type": "number"
        },
        {
          "key": "intendedQuantity",
          "label": "Intended quantity",
          "type": "number"
        },
        {
          "key": "strategy",
          "label": "Strategy",
          "optional": true
        },
        {
          "key": "notes",
          "label": "Notes",
          "optional": true
        }
      ],
      "defaults": {
        "side": "BUY"
      }
    },
    {
      "label": "Record fill",
      "endpoint": "paper-trades/:id/fill",
      "method": "POST",
      "fields": [
        {
          "key": "id",
          "label": "Trade ID",
          "optional": false
        },
        {
          "key": "actualEntryPrice",
          "label": "Actual entry",
          "type": "number"
        },
        {
          "key": "filledQuantity",
          "label": "Fill quantity",
          "type": "number"
        }
      ],
      "rowKey": "id"
    },
    {
      "label": "Record exit",
      "endpoint": "paper-trades/:id/close",
      "method": "POST",
      "fields": [
        {
          "key": "id",
          "label": "Trade ID",
          "optional": false
        },
        {
          "key": "actualExitPrice",
          "label": "Exit price",
          "type": "number"
        },
        {
          "key": "brokerage",
          "label": "Brokerage",
          "type": "number"
        },
        {
          "key": "exitReason",
          "label": "Exit reason",
          "optional": false
        }
      ],
      "rowKey": "id",
      "defaults": {
        "exitReason": "MANUAL",
        "brokerage": 0
      }
    },
    {
      "label": "Cancel intent",
      "endpoint": "paper-trades/:id/cancel",
      "method": "POST",
      "fields": [
        {
          "key": "id",
          "label": "Trade ID",
          "optional": false
        }
      ],
      "rowKey": "id"
    },
    {
      "label": "Replay trade",
      "endpoint": "paper-trades/:id/replay",
      "method": "GET",
      "fields": [
        {
          "key": "id",
          "label": "Trade ID",
          "optional": false
        }
      ],
      "rowKey": "id"
    }
  ]
};
}
