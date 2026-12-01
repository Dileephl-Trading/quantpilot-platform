import { ConfirmationService } from '../core/confirmation.service';
import { timedFeedback, ERROR_MS, SUCCESS_MS } from '../core/feedback';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { MatSlideToggleModule } from '@angular/material/slide-toggle';
import { ApiService } from '../core/api.service';
import { IconComponent } from '../components/icon.component';


interface Profile {
  mode: string; broker: string; exchange: string; segment: string; product: string;
  allocatedCapital: number; maxLossPerTrade: number; maxDailyLoss: number;
  maxTradesPerDay: number; maxOpenPositions: number; cooldownSeconds: number; killSwitchEnabled: boolean;
}

@Component({
  imports: [FormsModule, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, MatSlideToggleModule, IconComponent],
  templateUrl: './settings.page.html',
  styleUrl: './settings.page.scss'
})
export class SettingsPage {
  private readonly api = inject(ApiService);
  private readonly confirmation = inject(ConfirmationService);
  readonly profile = signal<Profile | null>(null);
  readonly busy = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  readonly saved = timedFeedback(false, SUCCESS_MS);
  readonly routing = [
    { key: 'broker', label: 'Broker' }, { key: 'exchange', label: 'Exchange' },
    { key: 'segment', label: 'Segment' }, { key: 'product', label: 'Product' }
  ] as const;
  readonly capital = [
    { key: 'allocatedCapital', label: 'Allocated capital' }, { key: 'maxLossPerTrade', label: 'Risk per trade' },
    { key: 'maxDailyLoss', label: 'Daily loss limit' }
  ] as const;
  readonly limits = [
    { key: 'maxTradesPerDay', label: 'Trades per day', min: 1 },
    { key: 'maxOpenPositions', label: 'Open positions', min: 1 },
    { key: 'cooldownSeconds', label: 'Cooldown (seconds)', min: 0 }
  ] as const;

  constructor() { void this.load(); }

  async load() {
    this.busy.set(true);
    this.error.set('');
    try { this.profile.set(await this.api.request<Profile>('profile')); }
    catch (error) { this.error.set(error instanceof Error ? error.message : 'Could not load profile.'); }
    finally { this.busy.set(false); }
  }

  async save(draft: Profile) {
    if (this.busy() || !await this.confirmation.confirm({
      title: 'Save trading profile', message: 'Apply these trading profile settings?',
      confirmLabel: 'Save profile'
    })) return;
    this.busy.set(true);
    this.error.set('');
    this.saved.set(false);
    try {
      this.profile.set(await this.api.request<Profile>('profile', 'PUT', { ...draft }));
      this.saved.set(true);
    } catch (error) { this.error.set(error instanceof Error ? error.message : 'Could not save profile.'); }
    finally { this.busy.set(false); }
  }
}
