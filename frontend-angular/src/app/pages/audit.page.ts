import { timedFeedback, ERROR_MS } from '../core/feedback';
import { DatePipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatPaginatorModule } from '@angular/material/paginator';
import { ApiService } from '../core/api.service';
import { IconComponent } from '../components/icon.component';

interface AuditEvent { occurredAt: string; eventType: string; aggregateId: string; aggregateType: string; details: string; }
interface AuditPageData { items: AuditEvent[]; totalElements: number; page: number; }

@Component({
  imports: [DatePipe, MatButtonModule, MatPaginatorModule, IconComponent],
  templateUrl: './audit.page.html',
  styleUrl: './audit.page.scss'
})
export class AuditPage {
  private readonly api = inject(ApiService);
  readonly data = signal<AuditPageData | null>(null);
  readonly busy = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  readonly pageSize = 10;

  constructor() { void this.load(0); }

  async load(page = this.data()?.page ?? 0) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    try { this.data.set(await this.api.request<AuditPageData>('audit/events/page?page=' + page + '&pageSize=' + this.pageSize)); }
    catch (error) { this.error.set(error instanceof Error ? error.message : 'Could not load audit events.'); }
    finally { this.busy.set(false); }
  }
}
