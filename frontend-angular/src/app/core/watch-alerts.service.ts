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
const pushHeaders = { 'X-Requested-With': 'QuantPilot' };
type PushConfiguration = { enabled: boolean; publicKey: string | null };
const price = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 4 });

@Injectable({ providedIn: 'root' })
export class WatchAlertsService {
  private readonly api = inject(ApiService);
  private readonly router = inject(Router);
  readonly supported = window.isSecureContext && typeof window.Notification === 'function';
  readonly mobileSupported = this.supported && 'serviceWorker' in navigator && 'PushManager' in window;
  readonly mobileEnabled = signal(false);
  readonly mobileBusy = signal(false);
  private readonly pushConfig = signal<PushConfiguration | null>(null);
  private readonly pushError = signal('');
  readonly mobileAvailable = computed(() => this.mobileSupported && this.pushConfig()?.enabled === true);
  readonly mobileMessage = computed(() => {
    if (this.pushError()) return this.pushError();
    if (this.mobileEnabled()) return 'Mobile push is on for this device, including when QuantPilot is closed.';
    if (!this.mobileSupported) return 'Background alerts require a compatible Android browser or the iPhone Home Screen app.';
    if (this.pushConfig()?.enabled === false) return 'Mobile push is disabled on the server.';
    return '';
  });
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
    if (this.enabled() && this.mobileEnabled()) return 'Mobile push also covers alerts while this page is open.';
    if (this.enabled()) return this.listening() ? 'Browser alerts are on.' : 'Connecting to the live signal feed…';
    return '';
  });

  constructor() {
    effect(onCleanup => {
      if (!this.api.authenticated() || !this.mobileSupported) {
        this.mobileEnabled.set(false);
        this.pushConfig.set(null);
        this.pushError.set('');
        return;
      }

      let active = true;
      onCleanup(() => { active = false; });
      void (async () => {
        try {
          const config = await this.api.request<PushConfiguration>('watch-push');
          if (!active) return;
          if (config.enabled) {
            const worker = await this.getWorker();
            if (!active) return;
            if (!worker) {
              this.pushError.set('Could not load the mobile notification service.');
              return;
            }
            const subscription = await worker.pushManager.getSubscription();
            if (subscription && config.publicKey && Notification.permission === 'granted'
                && this.matchesApplicationKey(subscription, this.decodePublicKey(config.publicKey))) {
              const status = await this.api.request<{ active: boolean }>(
                'watch-push/status', 'POST', { endpoint: subscription.endpoint }, pushHeaders
              );
              if (active) this.mobileEnabled.set(status.active);
            }
          }
          if (active) this.pushConfig.set(config);
        } catch {
          if (active) this.pushError.set('Could not load mobile alert settings. Refresh to try again.');
        }
      })();
    });

    effect(onCleanup => {
      if (!this.api.authenticated() || !this.enabled() || this.mobileEnabled()) return;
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
          if (!active || !this.api.authenticated() || !this.enabled() || this.mobileEnabled()) return;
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

  async enableMobile() {
    const config = this.pushConfig();
    if (!this.mobileAvailable() || !config?.publicKey || this.mobileBusy()) return;
    this.mobileBusy.set(true);
    this.pushError.set('');
    try {
      const permission = await Notification.requestPermission();
      this.permission.set(permission);
      if (permission !== 'granted') {
        this.pushError.set('Allow QuantPilot notifications in your browser’s site settings and try again.');
        return;
      }
      const worker = await this.getWorker();
      if (!worker) throw new Error('Could not load the mobile notification service.');
      const publicKey = this.decodePublicKey(config.publicKey);
      let subscription = await worker.pushManager.getSubscription();
      if (subscription && !this.matchesApplicationKey(subscription, publicKey)) {
        await this.removeMobileSubscription(subscription);
        subscription = null;
      }
      subscription ??= await worker.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: publicKey });
      await this.api.request('watch-push/subscription', 'POST', subscription.toJSON(), pushHeaders);
      if (this.api.authenticated()) this.mobileEnabled.set(true);
    } catch (error) {
      this.pushError.set(error instanceof Error ? error.message : 'Could not enable mobile alerts.');
    } finally {
      this.mobileBusy.set(false);
    }
  }

  async disableMobile() {
    if (this.mobileBusy()) return;
    this.mobileBusy.set(true);
    this.pushError.set('');
    try {
      const worker = await this.getWorker();
      if (!worker) throw new Error('Could not load the mobile notification service.');
      const subscription = await worker.pushManager.getSubscription();
      if (subscription) await this.removeMobileSubscription(subscription);
      this.mobileEnabled.set(false);
    } catch (error) {
      this.pushError.set(error instanceof Error ? error.message : 'Could not turn off mobile alerts.');
    } finally {
      this.mobileBusy.set(false);
    }
  }

  private async removeMobileSubscription(subscription: PushSubscription) {
    await this.api.request('watch-push/subscription', 'DELETE', { endpoint: subscription.endpoint }, pushHeaders);
    await subscription.unsubscribe();
  }

  private decodePublicKey(publicKey: string) {
    return Uint8Array.from(atob(publicKey.replace(/-/g, '+').replace(/_/g, '/')), character => character.charCodeAt(0));
  }

  private matchesApplicationKey(subscription: PushSubscription, publicKey: Uint8Array) {
    const key = subscription.options.applicationServerKey;
    if (!key) return false;
    const current = new Uint8Array(key);
    return current.length === publicKey.length && current.every((byte, index) => byte === publicKey[index]);
  }

  private getWorker() {
    this.worker ??= navigator.serviceWorker.register('/watch-notifications.js')
      .then(registration => registration.active ? registration : navigator.serviceWorker.ready)
      .catch(() => {
        this.worker = undefined;
        return null;
      });
    return this.worker;
  }

  private key(row: WatchAlert) {
    return `quantpilot:${row.instrumentToken}:${new Date(row.candleStart).getTime()}:${row.type}:${row.strategy ?? 'scanner'}`;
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
        const worker = await this.getWorker();
        if (!this.api.authenticated() || !this.enabled() || this.mobileEnabled()) return;
        if (worker) {
          await worker.showNotification(title, options);
          return;
        }
      }
      if (!this.api.authenticated() || !this.enabled() || this.mobileEnabled()) return;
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
