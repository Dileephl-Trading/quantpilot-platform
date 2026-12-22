import { Injectable, computed, effect, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { ApiService } from './api.service';

export interface WatchAlert {
  instrumentToken: number;
  symbol: string;
  type: 'WATCH_LONG' | 'WATCH_SHORT';
  candleStart: string;
  generatedAt: string;
  referencePrice: number | null;
  invalidationReference: number | null;
  strategy: string | null;
  timeframe: string | null;
  entryLow: number | null;
  entryHigh: number | null;
  targetPrice: number | null;
  rewardToRisk: number | null;
}

export const pullbackNames: Record<string, string> = {
  INTRADAY_PULLBACK: 'Intraday trend pullback',
  SWING_PULLBACK: 'Daily swing pullback'
};

const preferenceKey = 'quantpilot:desktop-watch-alerts';
const pollMs = 10_000;
const price = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 4 });

@Injectable({ providedIn: 'root' })
export class WatchAlertsService {
  private readonly api = inject(ApiService);
  private readonly router = inject(Router);
  readonly supported = window.isSecureContext && typeof window.Notification === 'function';
  private readonly permission = signal<NotificationPermission>(this.supported ? Notification.permission : 'denied');
  private readonly optedIn = signal(localStorage.getItem(preferenceKey) === 'on');
  readonly requesting = signal(false);
  readonly enabled = computed(() => this.optedIn() && this.permission() === 'granted');
  private readonly error = signal('');
  private readonly listening = signal(false);
  private worker?: Promise<ServiceWorkerRegistration | null>;
  readonly message = computed(() => {
    if (!this.supported) return 'Browser alerts are unavailable in this browser.';
    if (this.error()) return this.error();
    if (this.permission() === 'denied') return 'Allow notifications in your browser’s site settings to use alerts.';
    if (this.enabled()) return this.listening() ? 'Browser alerts are on.' : 'Connecting to the live signal feed…';
    return '';
  });

  constructor() {
    effect(onCleanup => {
      if (!this.api.authenticated() || !this.enabled()) return;
      let active = true;
      let loading = false;
      let seen: Set<string> | undefined;
      const poll = async () => {
        if (!active || loading) return;
        if (Notification.permission !== 'granted') {
          this.permission.set(Notification.permission);
          return;
        }
        loading = true;
        try {
          const rows = await this.api.request<WatchAlert[]>('live-market/watch-alerts');
          if (!active || !this.api.authenticated() || !this.enabled()) return;
          this.error.set('');
          this.listening.set(true);
          // The first response is a snapshot. Alert only on subsequent signals.
          const current = new Set(rows.map(row => this.key(row)));
          if (seen) {
            const announced = seen;
            for (const row of [...rows].reverse()) {
              const key = this.key(row);
              if (!announced.has(key)) {
                announced.add(key);
                await this.show(row, key);
              }
            }
          }
          seen = current;
        } catch {
          if (active && this.api.authenticated() && this.enabled()) {
            this.error.set('Watch alerts are temporarily unavailable. Retrying…');
          }
        } finally {
          loading = false;
        }
      };
      const timer = window.setInterval(() => void poll(), pollMs);
      onCleanup(() => {
        active = false;
        window.clearInterval(timer);
      });
      void poll();
    });
  }

  async enable() {
    if (!this.supported || this.requesting()) return;
    this.requesting.set(true);
    this.error.set('');
    try {
      const permission = await Notification.requestPermission();
      this.permission.set(permission);
      if (permission !== 'granted') return;
      localStorage.setItem(preferenceKey, 'on');
      this.optedIn.set(true);
    } catch {
      this.error.set('Could not enable browser alerts in this browser.');
    } finally {
      this.requesting.set(false);
    }
  }

  disable() {
    this.optedIn.set(false);
    this.listening.set(false);
    this.error.set('');
    localStorage.removeItem(preferenceKey);
  }

  private key(row: WatchAlert) {
    return `quantpilot:${row.instrumentToken}:${row.candleStart}:${row.type}:${row.strategy ?? 'scanner'}`;
  }

  private async show(row: WatchAlert, tag: string) {
    const levels = row.strategy && row.entryLow != null && row.entryHigh != null
        && row.invalidationReference != null && row.targetPrice != null
      ? [
          `${pullbackNames[row.strategy] ?? row.strategy} (${row.timeframe})`,
          `Entry ${price.format(row.entryLow)}–${price.format(row.entryHigh)}`,
          `SL ${price.format(row.invalidationReference)}`,
          `Target ${price.format(row.targetPrice)}`,
          `Est. reward/risk ${row.rewardToRisk}:1`
        ]
      : [
          'Scanner watch',
          row.referencePrice == null ? '' : `Signal price ${price.format(row.referencePrice)}`,
          row.invalidationReference == null ? '' : `Invalidation ${price.format(row.invalidationReference)}`
        ];
    const title = `${row.symbol} · ${row.type.replace('_', ' ')}`;
    const options = { body: levels.filter(Boolean).join(' · '), tag };
    try {
      if ('serviceWorker' in navigator) {
        this.worker ??= navigator.serviceWorker.register('/watch-notifications.js')
          .then(registration => registration.active ? registration : navigator.serviceWorker.ready)
          .catch(() => {
            this.worker = undefined;
            return null;
          });
        const worker = await this.worker;
        if (!this.api.authenticated() || !this.enabled()) return;
        if (worker) {
          await worker.showNotification(title, options);
          return;
        }
      }
      if (!this.api.authenticated() || !this.enabled()) return;
      const notification = new Notification(title, options);
      notification.onclick = () => {
        window.focus();
        void this.router.navigateByUrl('/live-monitor');
        notification.close();
      };
    } catch {
      this.error.set('This browser could not display a watch alert.');
    }
  }
}
