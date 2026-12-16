import { ConfirmationService } from '../core/confirmation.service';
import { timedFeedback, SUCCESS_MS } from '../core/feedback';
import { CurrencyPipe } from '@angular/common';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { IconComponent } from '../components/icon.component';

interface Automation {
  enabled: boolean;
  sessionConnected: boolean;
  killSwitchEnabled: boolean;
  uncertainBrokerState: boolean;
  maxOrderQuantity?: number | null;
}
interface Preview { allowed: boolean; maxAllowedQuantity: number; proposedRisk: number; reasons: string[]; executionMode: string; }

@Component({
  imports: [FormsModule, CurrencyPipe, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, IconComponent],
  templateUrl: './execution.page.html',
  styleUrl: './execution.page.scss'
})
export class ExecutionPage {
  private readonly api = inject(ApiService);
  private readonly confirmation = inject(ConfirmationService);
  readonly automationView = inject(ActivatedRoute).snapshot.data['automation'] === true;
  readonly status = signal<Automation | null>(null);
  readonly preview = signal<Preview | null>(null);
  readonly action = signal('');
  readonly error = signal('');
  readonly notice = timedFeedback('', SUCCESS_MS);
  readonly sides = ['BUY', 'SELL'];
  readonly orderTypes = ['LIMIT', 'MARKET', 'SL', 'SL-M'];
  readonly exchanges = ['NSE', 'BSE'];
  readonly products = ['MIS', 'CNC'];
  readonly prices = [{ key: 'price', label: 'Expected entry (₹)' }, { key: 'stopPrice', label: 'Protective stop (₹)' }] as const;
  readonly ticket = { symbol: 'SBIN', side: 'BUY', quantity: 1, orderType: 'LIMIT', price: null as number | null,
    stopPrice: null as number | null, triggerPrice: null as number | null, product: 'MIS', exchange: 'NSE', validity: 'DAY' };
  cancelId = '';
  private pendingSubmission: { fingerprint: string; key: string } | null = null;

  constructor() { if (this.automationView) void this.refresh(); }
  get needsTrigger() { return this.ticket.orderType === 'SL' || this.ticket.orderType === 'SL-M'; }

  refresh() {
    return this.run('status', async () => this.status.set(await this.api.request<Automation>('automation/status')));
  }

  checkRisk() {
    this.preview.set(null);
    const { symbol, side, quantity, price, stopPrice } = this.ticket;
    return this.run('preview', async () => {
      const result = await this.api.request<Preview>('execution/preview', 'POST',
        { symbol: symbol.trim().toUpperCase(), side, quantity, entryPrice: price, stopPrice });
      if (this.ticket.symbol === symbol && this.ticket.side === side && this.ticket.quantity === quantity &&
          this.ticket.price === price && this.ticket.stopPrice === stopPrice) this.preview.set(result);
    });
  }

  async submit() {
    const order = { ...this.ticket, symbol: this.ticket.symbol.trim().toUpperCase(),
      triggerPrice: this.needsTrigger ? this.ticket.triggerPrice : null };
    if (this.action() || !await this.confirmation.confirm({
      title: 'Submit live order', message: `Send a live ${order.side} order for ${order.quantity} ${order.symbol} to Kite?`,
      confirmLabel: 'Submit live order'
    })) return;
    return this.run('submit', async () => {
      const [profile, broker] = await Promise.all([
        this.api.request<{ mode: string; killSwitchEnabled: boolean }>('profile'),
        this.api.request<{ executionState: string; accessTokenConfigured: boolean }>('integrations/zerodha/status')
      ]);
      if (profile.mode !== 'LIVE' || profile.killSwitchEnabled ||
          broker.executionState !== 'CONFIGURED_BUT_GATED' || !broker.accessTokenConfigured) {
        throw new Error('Live execution is locked by the current profile or broker configuration.');
      }
      const fingerprint = JSON.stringify(order);
      const key = this.pendingSubmission?.fingerprint === fingerprint ? this.pendingSubmission.key : crypto.randomUUID();
      this.pendingSubmission = { fingerprint, key };
      const result = await this.api.request<{ orderId: string }>('execution/orders', 'POST', order, { 'Idempotency-Key': key });
      this.pendingSubmission = null;
      this.notice.set('Order submitted · ' + result.orderId + '. Check Order history for broker status.');
    });
  }

  async cancel() {
    const orderId = this.cancelId.trim();
    if (!orderId || this.action() || !await this.confirmation.confirm({
      title: 'Cancel broker order', message: `Request cancellation of broker order ${orderId}?`,
      confirmLabel: 'Request cancellation'
    })) return;
    return this.run('cancel', async () => {
      await this.api.request('execution/orders/' + encodeURIComponent(orderId), 'DELETE');
      this.cancelId = '';
      this.notice.set('Cancellation requested. Check Order history for broker status.');
    });
  }

  private async run(action: string, work: () => Promise<void>) {
    if (this.action()) return;
    this.action.set(action);
    this.error.set('');
    this.notice.set('');
    try { await work(); }
    catch (error) { this.error.set(error instanceof Error ? error.message : String(error)); }
    finally { this.action.set(''); }
  }
}
