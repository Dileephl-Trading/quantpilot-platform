import { ConfirmationService } from '../core/confirmation.service';
import { timedFeedback, ERROR_MS, SUCCESS_MS } from '../core/feedback';
import { CurrencyPipe, DatePipe, JsonPipe } from '@angular/common';
import { Component, DestroyRef, inject, input, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatPaginatorModule } from '@angular/material/paginator';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { VerificationAnalysisComponent } from './verification-analysis.component';
import { Dataset, Row, Task, Workspace } from '../models/workspace';
import type { HistoryReportSection } from '../core/history-pdf';

import { istTradingDate, TradingDatePickerComponent } from './trading-date-picker.component';

interface TableState { rows: Row[]; count: number; page: number; totalRealisedPnl?: number | null; error?: string; }
type DatasetQuery = Pick<Dataset, 'endpoint' | 'paginated' | 'pageKey'>;

@Component({
  selector: 'qp-workspace',
  imports: [CurrencyPipe, DatePipe, JsonPipe, FormsModule, MatButtonModule, MatCardModule,
    MatFormFieldModule, MatInputModule, MatPaginatorModule, MatProgressBarModule, MatSelectModule, VerificationAnalysisComponent, TradingDatePickerComponent],
  templateUrl: './workspace.component.html',
  styleUrl: './workspace.component.scss'
})
export class WorkspaceComponent implements OnInit {
  private readonly api = inject(ApiService);
  private readonly confirmation = inject(ConfirmationService);
  private readonly destroy = inject(DestroyRef);
  readonly definition = input.required<Workspace>();
  readonly states = signal<Record<string, TableState>>({});
  readonly loadingForms = signal(new Set<string>());
  readonly values: Record<string, Row> = {};
  readonly busy = signal<string | null>(null);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly feedback = timedFeedback('', ERROR_MS);
  readonly success = timedFeedback('', SUCCESS_MS);
  readonly result = signal<unknown>(undefined);
  private destroyed = false;
  readonly tradingDate = signal(istTradingDate());
  readonly downloadingPdf = signal(false);
  readonly pdfError = signal('');

  changeTradingDate(date: string) {
    this.tradingDate.set(date);
    this.pdfError.set('');
    this.states.set({});
    void this.reload();
  }

  ngOnInit() {
    this.destroy.onDestroy(() => { this.destroyed = true; });
    for (const task of this.definition().tasks ?? []) {
      this.values[task.label] = { ...task.defaults };
      if (task.load) void this.loadForm(task);
    }
    void this.reload();
    const refreshMs = this.definition().refreshMs;
    if (refreshMs) {
      const timer = window.setInterval(() => {
        if (!document.hidden && !this.busy() && !this.downloadingPdf()) void this.reload();
      }, refreshMs);
      this.destroy.onDestroy(() => window.clearInterval(timer));
    }
  }

  async loadForm(task: Task) {
    this.loadingForms.update(existing => new Set(existing).add(task.label));
    try {
      const values = await this.api.request<Row>(task.endpoint);
      for (const field of task.fields ?? []) {
        const value = values[field.key];
        this.values[task.label][field.key] = field.type === 'boolean' && value != null ? String(value) : value;
      }
    } catch (error) { this.error.set(this.message(error)); }
    finally { this.loadingForms.update(existing => new Set([...existing].filter(label => label !== task.label))); }
  }

  async reload() {
    if (this.loading() || !this.definition().datasets.length) return;
    this.loading.set(true);
    try { await Promise.all(this.definition().datasets.map(d => this.read(d, this.states()[d.endpoint]?.page ?? 0))); }
    finally { this.loading.set(false); }
  }

  async read(dataset: Dataset, page = 0) {
    const date = this.tradingDate();
    try {
      const result = await this.readDataset(dataset, date, page, 10);
      if (date !== this.tradingDate() || this.destroyed) return;
      this.states.update(states => ({ ...states, [dataset.endpoint]: { ...result, page } }));
    } catch (error) { if (date !== this.tradingDate() || this.destroyed) return; this.states.update(states => ({ ...states, [dataset.endpoint]: { rows: [], count: 0, page, error: this.message(error) } })); }
  }

  private async readDataset(dataset: DatasetQuery, date: string, page: number, pageSize: number) {
    const params = new URLSearchParams();
    if (dataset.paginated) {
      params.set('page', String(page));
      params.set('pageSize', String(pageSize));
    }
    if (this.definition().tradingDates) params.set('date', date);
    const separator = dataset.endpoint.includes('?') ? '&' : '?';
    const path = params.size ? dataset.endpoint + separator + params : dataset.endpoint;
    const payload = await this.api.request<Row[] | Row>(path);
    const data = dataset.pageKey ? (payload as Row)[dataset.pageKey] as Row : payload;
    const rows = Array.isArray(data) ? data : dataset.paginated ? (data['items'] as Row[] ?? []) : [data];
    return {
      rows,
      count: dataset.paginated ? Number((data as Row)['totalElements'] ?? rows.length) : rows.length,
      totalPages: Number((data as Row)['totalPages'] ?? 1),
      totalRealisedPnl: 'totalRealisedPnl' in data ? this.numeric((data as Row)['totalRealisedPnl']) : undefined,
    };
  }

  private async readAllPages(dataset: DatasetQuery, date: string) {
    const first = await this.readDataset(dataset, date, 0, 50);
    const rows = [...first.rows];
    for (let page = 1; page < first.totalPages; page++) {
      if (this.destroyed) return null;
      const next = await this.readDataset(dataset, date, page, 50);
      if (next.count !== first.count || next.totalRealisedPnl !== first.totalRealisedPnl) {
        throw new Error('History changed during export. Download again.');
      }
      rows.push(...next.rows);
    }
    if (rows.length !== first.count) throw new Error('History changed during export. Download again.');
    return { rows, totalRealisedPnl: first.totalRealisedPnl };
  }

  async downloadPdf() {
    const { pdfTitle, datasets, pdfSetupSummary } = this.definition();
    if (!pdfTitle || this.downloadingPdf()) return;
    const date = this.tradingDate();
    this.downloadingPdf.set(true);
    this.pdfError.set('');
    try {
      const { createHistoryPdf } = await import('../core/history-pdf');
      const sections: HistoryReportSection[] = [];
      for (const dataset of datasets) {
        const data = await this.readAllPages(dataset, date);
        if (!data || this.destroyed) return;
        if (dataset.showRealisedPnlTotal && data.totalRealisedPnl === undefined) {
          throw new Error('The backend did not return the total realised P&L.');
        }
        sections.push({
          title: dataset.title, columns: dataset.pdfColumns ?? dataset.columns, rows: data.rows,
          totalRealisedPnl: dataset.showRealisedPnlTotal ? data.totalRealisedPnl : undefined,
        });
      }
      if (pdfSetupSummary) {
        const orderHistory = await this.readAllPages({ endpoint: 'execution/orders/history/page?days=7', paginated: true }, date);
        if (!orderHistory || this.destroyed) return;
        const { breakoutSummary } = await import('../core/scanner-report');
        const setups = sections.find(section => section.columns.some(column => column.key === 'evaluationType'));
        const verification = sections.find(section => section.columns.some(column => column.format === 'verification'));
        sections.unshift(breakoutSummary(setups?.rows ?? [], verification?.rows ?? [], orderHistory.rows));
      }
      if (!this.destroyed) {
        const filename = pdfTitle.toLowerCase().replaceAll(' ', '-');
        createHistoryPdf(pdfTitle, date, sections).save(`quantpilot-${filename}-${date}.pdf`);
      }
    } catch (error) {
      if (!this.destroyed) this.pdfError.set(this.message(error));
    } finally {
      this.downloadingPdf.set(false);
    }
  }

  async run(task: Task) {
    if (this.busy() || this.loadingForms().has(task.label)) return;
    if (task.confirm && !await this.confirmation.confirm({
      title: task.label, message: task.confirm, confirmLabel: 'Confirm'
    })) return;
    this.error.set(''); this.feedback.set(''); this.success.set(''); this.result.set(undefined); this.busy.set(task.label);
    try {
      const values = this.values[task.label];
      const body: Row = {};
      for (const field of task.fields ?? []) {
        const value = values[field.key];
        if (value === '' || value === undefined || value === null) {
          if (field.optional) continue;
          throw new Error(field.label + ' is required');
        }
        if (field.type === 'number' && !Number.isFinite(Number(value))) throw new Error(field.label + ' must be numeric');
        body[field.key] = field.type === 'number' ? Number(value) : field.type === 'boolean' ? value === true || value === 'true' : value;
      }
      let path = task.endpoint;
      if (task.rowKey) {
        path = path.replace(':id', encodeURIComponent(String(body[task.rowKey])));
        delete body[task.rowKey];
      }
      if (task.query) {
        const query = new URLSearchParams();
        for (const [key, value] of Object.entries(body)) query.set(key, String(value));
        path += '?' + query;
      }
      if (path === 'execution/orders' && task.method === 'POST') {
        const [profile, broker] = await Promise.all([
          this.api.request<Row>('profile'), this.api.request<Row>('integrations/zerodha/status')
        ]);
        if (profile['mode'] !== 'LIVE' || profile['killSwitchEnabled'] ||
            broker['executionState'] !== 'CONFIGURED_BUT_GATED' || !broker['accessTokenConfigured']) {
          throw new Error('Live execution is locked by the current profile or broker configuration');
        }
      }
      const result = await this.api.request<Row>(path, task.method,
        task.method === 'GET' || !Object.keys(body).length ? undefined : body,
        path === 'execution/orders' && task.method === 'POST' ? { 'Idempotency-Key': crypto.randomUUID() } : undefined);
      const url = path === 'integrations/zerodha/login-url' ? result?.['loginUrl'] ?? result?.['url'] : null;
      if (typeof url === 'string' && !this.destroyed) window.location.assign(url);
      if (result != null) this.result.set(result);
      if (task.method !== 'GET') this.success.set(task.label + ' completed.');
      if (task.method !== 'GET') await this.reload();
    } catch (error) {
      if (task.endpoint.startsWith('execution/orders')) this.error.set(this.message(error));
      else this.feedback.set(this.message(error));
    }
    finally { this.busy.set(null); }
  }
  scalar(value: unknown): string { return value == null ? '—' : typeof value === 'object' ? JSON.stringify(value) : String(value); }
  numeric(value: unknown): number | null { return value == null || !Number.isFinite(Number(value)) ? null : Number(value); }
  date(value: unknown): string | null {
    return typeof value === 'string' && Number.isFinite(Date.parse(value)) ? value : null;
  }
  private message(error: unknown) { return error instanceof Error ? error.message : String(error); }
}
