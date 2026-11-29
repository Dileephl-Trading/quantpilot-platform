import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class ExecutionPage {
  readonly definition: Workspace = {
  "title": "Execution",
  "datasets": [
    {
      "title": "Automation",
      "endpoint": "automation/status",
      "columns": [
        {
          "key": "enabled",
          "label": "Enabled"
        },
        {
          "key": "sessionConnected",
          "label": "Kite connected"
        },
        {
          "key": "killSwitchEnabled",
          "label": "Kill switch"
        },
        {
          "key": "uncertainBrokerState",
          "label": "Broker state uncertain"
        }
      ],
      "paginated": false
    }
  ],
  "tasks": [
    {
      "label": "Preview risk",
      "endpoint": "execution/preview",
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
          "key": "entryPrice",
          "label": "Entry price",
          "type": "number"
        },
        {
          "key": "stopPrice",
          "label": "Stop price",
          "type": "number"
        },
        {
          "key": "quantity",
          "label": "Quantity",
          "type": "number"
        }
      ],
      "defaults": {
        "symbol": "SBIN",
        "side": "BUY",
        "quantity": 1
      }
    },
    {
      "label": "Submit live order",
      "endpoint": "execution/orders",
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
          "key": "quantity",
          "label": "Quantity",
          "type": "number"
        },
        {
          "key": "orderType",
          "label": "Order type",
          "options": [
            "LIMIT",
            "MARKET",
            "SL",
            "SL-M"
          ]
        },
        {
          "key": "price",
          "label": "Expected entry price",
          "type": "number"
        },
        {
          "key": "triggerPrice",
          "label": "Trigger price",
          "type": "number",
          "optional": true
        },
        {
          "key": "stopPrice",
          "label": "Stop price",
          "type": "number"
        },
        {
          "key": "product",
          "label": "Product",
          "options": [
            "MIS",
            "CNC"
          ]
        },
        {
          "key": "exchange",
          "label": "Exchange",
          "options": [
            "NSE",
            "BSE"
          ]
        },
        {
          "key": "validity",
          "label": "Validity",
          "options": [
            "DAY"
          ]
        }
      ],
      "defaults": {
        "side": "BUY",
        "quantity": 1,
        "orderType": "LIMIT",
        "product": "MIS",
        "exchange": "NSE",
        "validity": "DAY"
      },
      "confirm": "Submit this live order to Kite?"
    },
    {
      "label": "Cancel broker order",
      "endpoint": "execution/orders/:id",
      "method": "DELETE",
      "fields": [
        {
          "key": "id",
          "label": "Order ID",
          "optional": false
        }
      ],
      "rowKey": "id",
      "confirm": "Request cancellation of this broker order?"
    }
  ]
};
}
