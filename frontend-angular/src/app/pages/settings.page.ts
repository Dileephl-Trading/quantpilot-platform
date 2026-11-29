import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class SettingsPage {
  readonly definition: Workspace = {
  "title": "Trading profile",
  "datasets": [],
  "tasks": [
    {
      "label": "Save profile",
      "endpoint": "profile",
      "method": "PUT",
      "fields": [
        {
          "key": "mode",
          "label": "Mode",
          "options": [
            "PAPER",
            "DRY_RUN",
            "LIVE"
          ]
        },
        {
          "key": "broker",
          "label": "Broker",
          "optional": false
        },
        {
          "key": "exchange",
          "label": "Exchange",
          "optional": false
        },
        {
          "key": "segment",
          "label": "Segment",
          "optional": false
        },
        {
          "key": "product",
          "label": "Product",
          "optional": false
        },
        {
          "key": "allocatedCapital",
          "label": "Capital",
          "type": "number"
        },
        {
          "key": "maxLossPerTrade",
          "label": "Risk per trade",
          "type": "number"
        },
        {
          "key": "maxDailyLoss",
          "label": "Daily loss limit",
          "type": "number"
        },
        {
          "key": "maxTradesPerDay",
          "label": "Trades per day",
          "type": "number"
        },
        {
          "key": "maxOpenPositions",
          "label": "Open positions",
          "type": "number"
        },
        {
          "key": "cooldownSeconds",
          "label": "Cooldown seconds",
          "type": "number"
        },
        {
          "key": "killSwitchEnabled",
          "label": "Kill switch",
          "type": "boolean"
        }
      ],
      "load": true,
      "confirm": "Apply these profile settings?"
    }
  ]
};
}
