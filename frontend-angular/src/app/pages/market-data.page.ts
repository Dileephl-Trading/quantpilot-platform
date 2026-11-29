import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class MarketDataPage {
  readonly definition: Workspace = {
  "title": "Market data",
  "datasets": [
    {
      "title": "Kite connection",
      "endpoint": "integrations/zerodha/status",
      "columns": [
        {
          "key": "provider",
          "label": "Provider"
        },
        {
          "key": "accessTokenConfigured",
          "label": "Session connected"
        },
        {
          "key": "executionState",
          "label": "Execution"
        }
      ],
      "paginated": false
    }
  ],
  "tasks": [
    {
      "label": "Connect Kite",
      "endpoint": "integrations/zerodha/login-url",
      "method": "GET",
      "fields": []
    },
    {
      "label": "Sync instruments",
      "endpoint": "market-data/instruments/sync",
      "method": "POST",
      "fields": []
    },
    {
      "label": "Search instruments",
      "endpoint": "market-data/instruments",
      "method": "GET",
      "fields": [
        {
          "key": "query",
          "label": "Symbol or name",
          "optional": true
        },
        {
          "key": "sector",
          "label": "Sector",
          "optional": true
        }
      ],
      "query": true
    },
    {
      "label": "Fetch historical candles",
      "endpoint": "market-data/historical-candles",
      "method": "GET",
      "fields": [
        {
          "key": "instrumentToken",
          "label": "Instrument token",
          "type": "number"
        },
        {
          "key": "interval",
          "label": "Interval",
          "options": [
            "FIVE_MINUTE"
          ]
        },
        {
          "key": "from",
          "label": "From (ISO timestamp)",
          "optional": false
        },
        {
          "key": "to",
          "label": "To (ISO timestamp)",
          "optional": false
        }
      ],
      "query": true,
      "defaults": {
        "interval": "FIVE_MINUTE"
      }
    }
  ]
};
}
