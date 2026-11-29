import { Component } from '@angular/core';
import { WorkspaceComponent } from '../components/workspace.component';
import { Workspace } from '../models/workspace';

@Component({
  imports: [WorkspaceComponent],
  template: '<qp-workspace [definition]="definition" />'
})
export class AuditPage {
  readonly definition: Workspace = {
  "title": "Audit log",
  "datasets": [
    {
      "title": "Audit events",
      "endpoint": "audit/events/page",
      "columns": [
        {
          "key": "occurredAt",
          "label": "Time IST",
          "format": "time"
        },
        {
          "key": "eventType",
          "label": "Event"
        },
        {
          "key": "aggregateId",
          "label": "Reference"
        },
        {
          "key": "details",
          "label": "Details"
        }
      ],
      "paginated": true
    }
  ]
};
}
