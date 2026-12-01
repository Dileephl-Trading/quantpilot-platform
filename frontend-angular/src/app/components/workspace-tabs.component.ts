import { Component, inject } from '@angular/core';
import { ActivatedRoute, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';

interface WorkspaceTab { path: string; label: string; }

@Component({
  imports: [RouterLink, RouterLinkActive, RouterOutlet, MatButtonModule],
  template: `
    <nav [attr.aria-label]="label">
      @for (tab of tabs; track tab.path) {
        <a mat-button [routerLink]="tab.path" routerLinkActive="selected" ariaCurrentWhenActive="page">{{tab.label}}</a>
      }
    </nav>
    <router-outlet />
  `,
  styles: `
    nav { display:flex; flex-wrap:wrap; gap:4px; margin-bottom:12px; border-bottom:1px solid var(--border-hairline); }
    .selected { background:var(--accent-subtle); color:var(--accent-primary); }
  `
})
export class WorkspaceTabsComponent {
  private readonly data = inject(ActivatedRoute).snapshot.data;
  readonly label: string = this.data['label'];
  readonly tabs: WorkspaceTab[] = this.data['tabs'];
}
