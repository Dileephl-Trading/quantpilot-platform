import { Component, inject } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule } from '@angular/material/dialog';

export interface Confirmation {
  title: string;
  message: string;
  confirmLabel: string;
}

@Component({
  imports: [MatButtonModule, MatDialogModule],
  template: `
    <h2 mat-dialog-title>{{data.title}}</h2>
    <mat-dialog-content>{{data.message}}</mat-dialog-content>
    <mat-dialog-actions align="end">
      <button type="button" mat-button [mat-dialog-close]="false">Cancel</button>
      <button type="button" mat-flat-button [mat-dialog-close]="true">{{data.confirmLabel}}</button>
    </mat-dialog-actions>
  `
})
export class ConfirmationDialogComponent {
  readonly data = inject<Confirmation>(MAT_DIALOG_DATA);
}
