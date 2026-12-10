import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class OrdersPage {
  readonly definition: Workspace = {
  "title": "Order history",
  "pdfTitle": "Order history",
  "refreshMs": 5000,
  "tradingDates": true,
  "datasets": [
    {
      "title": "Order lifecycle",
      "endpoint": "execution/orders/history/page?days=7",
      "showRealisedPnlTotal": true,
      "pdfColumns": [
        { "key": "createdAt", "label": "Placed (IST)", "format": "time" },
        { "key": "symbol", "label": "Symbol" },
        { "key": "orderId", "label": "Order ID" },
        { "key": "entrySide", "label": "Side" },
        { "key": "entryStatus", "label": "Entry status" },
        { "key": "entryFilledQuantity", "label": "Filled qty" },
        { "key": "entryAveragePrice", "label": "Entry avg", "format": "money" },
        { "key": "stopTriggerPrice", "label": "Stop trigger", "format": "money" },
        { "key": "exitFilledQuantity", "label": "Exit qty" },
        { "key": "exitAveragePrice", "label": "Exit avg", "format": "money" },
        { "key": "exitCompletedAt", "label": "Exit (IST)", "format": "time" },
        { "key": "exitSource", "label": "Exit source" },
        { "key": "realisedPnl", "label": "Realised P&L", "format": "money" }
      ],
      "columns": [
        { "key": "positionStatus", "label": "Position" },
        { "key": "exitSource", "label": "Exit source" },
        {
          "key": "symbol",
          "label": "Symbol"
        },
        {
          "key": "orderId",
          "label": "Order ID"
        },
        {
          "key": "entrySide",
          "label": "Side"
        },
        {
          "key": "entryStatus",
          "label": "Entry"
        },
        {
          "key": "entryFilledQuantity",
          "label": "Filled"
        },
        {
          "key": "stopStatus",
          "label": "Stop"
        },
        { "key": "stopOrderId", "label": "Stop order ID" },
        { "key": "stopMessage", "label": "Stop details" },
        { "key": "protectionIncident", "label": "Protection alert" },
        {
          "key": "targetStatus",
          "label": "Target"
        },
        {
          "key": "exitAveragePrice",
          "label": "Exit average",
          "format": "money"
        },
        {
          "key": "exitFilledQuantity",
          "label": "Exit quantity"
        },
        {
          "key": "realisedPnl",
          "label": "Realised P&L",
          "format": "money"
        },
        {
          "key": "createdAt",
          "label": "Placed IST",
          "format": "time"
        }
      ],
      "paginated": true
    }
  ],
  "tasks": [
    {
      "label": "Reconcile broker orders",
      "endpoint": "execution/orders/reconcile",
      "method": "POST",
      "fields": [],
      "confirm": "Run broker reconciliation? The deployed backend determines whether this action can submit or cancel orders."
    }
  ]
};
}
