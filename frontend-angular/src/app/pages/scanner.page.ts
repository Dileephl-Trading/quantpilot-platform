import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class ScannerPage {
  readonly definition: Workspace = {
  "title": "Scanner",
  "refreshMs": 10000,
  "datasets": [
    {
      "title": "Market monitor",
      "endpoint": "live-market/status",
      "columns": [
        {
          "key": "running",
          "label": "Running"
        },
        {
          "key": "state",
          "label": "Connected"
        },
        {
          "key": "message",
          "label": "Status"
        }
      ],
      "paginated": false
    },
    {
      "title": "Watchlist",
      "endpoint": "live-market/watchlist",
      "columns": [
        {
          "key": "symbol",
          "label": "Symbol"
        },
        {
          "key": "instrumentToken",
          "label": "Instrument token"
        },
        {
          "key": "exchange",
          "label": "Exchange"
        }
      ],
      "paginated": false
    },
    {
      "title": "Signals",
      "endpoint": "live-market/signals/page",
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
          "key": "reason",
          "label": "Reason"
        },
        {
          "key": "candleStart",
          "label": "Time IST",
          "format": "time"
        }
      ],
      "paginated": true
    },
    {
      "title": "Completed candles",
      "endpoint": "live-market/candles/page",
      "columns": [
        {
          "key": "symbol",
          "label": "Symbol"
        },
        {
          "key": "open",
          "label": "Open"
        },
        {
          "key": "high",
          "label": "High"
        },
        {
          "key": "low",
          "label": "Low"
        },
        {
          "key": "close",
          "label": "Close"
        },
        {
          "key": "volume",
          "label": "Volume"
        }
      ],
      "paginated": true
    }
  ],
  "tasks": [
    {
      "label": "Start monitor",
      "endpoint": "live-market/start",
      "method": "POST",
      "fields": []
    },
    {
      "label": "Stop monitor",
      "endpoint": "live-market/stop",
      "method": "POST",
      "fields": []
    },
    {
      "label": "Add symbol",
      "endpoint": "live-market/watchlist",
      "method": "POST",
      "fields": [
        {
          "key": "instrumentToken",
          "label": "Instrument token",
          "type": "number"
        }
      ]
    },
    {
      "label": "Remove symbol",
      "endpoint": "live-market/watchlist/:id",
      "method": "DELETE",
      "fields": [
        {
          "key": "instrumentToken",
          "label": "Instrument token",
          "type": "number"
        }
      ],
      "rowKey": "instrumentToken"
    },
    {
      "label": "Save scanner settings",
      "endpoint": "scanner/config",
      "method": "PUT",
      "fields": [
        {
          "key": "enabled",
          "label": "Enabled",
          "type": "boolean"
        },
        {
          "key": "candleInterval",
          "label": "Interval",
          "options": [
            "THREE_MINUTE",
            "FIVE_MINUTE",
            "FIFTEEN_MINUTE"
          ]
        },
        {
          "key": "openingRangeCandles",
          "label": "Opening range candles",
          "type": "number"
        },
        {
          "key": "volumeLookback",
          "label": "Volume lookback",
          "type": "number"
        },
        {
          "key": "volumeMultiplier",
          "label": "Volume multiplier",
          "type": "number"
        },
        {
          "key": "minimumCandles",
          "label": "Minimum candles",
          "type": "number"
        }
      ],
      "load": true
    }
  ]
};
}
