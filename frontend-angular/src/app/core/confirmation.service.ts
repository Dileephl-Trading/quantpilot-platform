import { Injectable, inject } from '@angular/core';
import { MatDialog } from '@angular/material/dialog';
import { firstValueFrom } from 'rxjs';
import { Confirmation, ConfirmationDialogComponent } from '../components/confirmation-dialog.component';

@Injectable({ providedIn: 'root' })
export class ConfirmationService {
  private readonly dialog = inject(MatDialog);

  async confirm(data: Confirmation): Promise<boolean> {
    const id = 'workspace-confirmation';
    if (this.dialog.getDialogById(id)) return false;
    const dialog = this.dialog.open<ConfirmationDialogComponent, Confirmation, boolean>(ConfirmationDialogComponent, {
      id, data, width: '420px', maxWidth: 'calc(100vw - 32px)', autoFocus: 'first-tabbable', closeOnNavigation: true
    });
    return await firstValueFrom(dialog.afterClosed()) === true;
  }
}
