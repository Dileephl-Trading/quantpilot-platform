import { Injectable, computed, effect, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { ApiService } from './api.service';

interface WatchAlert {
  instrumentToken: number;
  symbol: string;
  type: 'WATCH_LONG' | 'WATCH_SHORT';
  candleStart: string;
  referencePrice: number | null;
  invalidationReference: number | null;
}

const preferenceKey = 'quantpilot:desktop-watch-alerts';
const pollMs = 10_000;
const price = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });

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
  readonly message = computed(() => {
    if (!this.supported) return 'Desktop alerts are unavailable in this browser.';
    if (this.error()) return this.error();
    if (this.permission() === 'denied') return 'Allow notifications in your browser’s site settings to use alerts.';
    if (this.enabled()) return this.listening() ? 'Desktop alerts are on.' : 'Connecting to the live signal feed…';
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
                this.show(row, key);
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
      this.error.set('Could not enable desktop alerts in this browser.');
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
    return `quantpilot:${row.instrumentToken}:${row.candleStart}:${row.type}`;
  }

  private show(row: WatchAlert, tag: string) {
    const levels = [
      row.referencePrice == null ? '' : `Signal price ${price.format(row.referencePrice)}`,
      row.invalidationReference == null ? '' : `Invalidation ${price.format(row.invalidationReference)}`
    ].filter(Boolean);
    try {
      const notification = new Notification(`${row.symbol} · ${row.type.replace('_', ' ')}`, {
        body: levels.join(' · '),
        tag
      });
      notification.onclick = () => {
        window.focus();
        void this.router.navigateByUrl('/live-monitor');
        notification.close();
      };
    } catch {
      this.error.set('This browser could not display a desktop alert.');
    }
  }
}
