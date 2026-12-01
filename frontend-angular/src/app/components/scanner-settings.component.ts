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

interface Config {
  enabled: boolean; candleInterval: string; openingRangeCandles: number;
  volumeLookback: number; volumeMultiplier: number; minimumCandles: number;
}

@Component({
  selector: 'qp-scanner-settings',
  imports: [FormsModule, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule, MatSlideToggleModule, IconComponent],
  templateUrl: './scanner-settings.component.html',
  styleUrl: './scanner-settings.component.scss'
})
export class ScannerSettingsComponent {
  private readonly api = inject(ApiService);
  private readonly confirmation = inject(ConfirmationService);
  readonly config = signal<Config | null>(null);
  readonly draft = signal<Config | null>(null);
  readonly busy = signal(false);
  readonly configError = signal('');
  readonly saveError = timedFeedback('', ERROR_MS);
  readonly saved = timedFeedback(false, SUCCESS_MS);
  readonly intervals = [['MINUTE','1 minute'],['THREE_MINUTE','3 minutes'],['FIVE_MINUTE','5 minutes'],
    ['TEN_MINUTE','10 minutes'],['FIFTEEN_MINUTE','15 minutes'],['THIRTY_MINUTE','30 minutes'],
    ['SIXTY_MINUTE','1 hour'],['DAY','Daily']];

  constructor() { void this.loadConfig(); }

  async loadConfig() {
    this.configError.set('');
    try { this.config.set(await this.api.request<Config>('scanner/config')); }
    catch (error) { this.configError.set(this.message(error)); }
  }

  edit(config: Config) {
    this.saveError.set('');
    this.saved.set(false);
    this.draft.set({ ...config });
  }

  cancelEdit() {
    this.saveError.set('');
    this.draft.set(null);
  }

  intervalLabel(interval: string) {
    return this.intervals.find(option => option[0] === interval)?.[1] ?? interval;
  }

  async save(config: Config) {
    if (this.busy() || !await this.confirmation.confirm({
      title: 'Save scanner settings', message: 'Apply these changes to scanner evaluation?',
      confirmLabel: 'Save settings'
    })) return;
    this.busy.set(true);
    this.saveError.set('');
    this.saved.set(false);
    try {
      const { enabled, candleInterval, openingRangeCandles, volumeLookback, volumeMultiplier, minimumCandles } = config;
      this.config.set(await this.api.request<Config>('scanner/config', 'PUT',
        { enabled, candleInterval, openingRangeCandles, volumeLookback, volumeMultiplier, minimumCandles }));
      this.draft.set(null);
      this.saved.set(true);
    } catch (error) { this.saveError.set(this.message(error)); }
    finally { this.busy.set(false); }
  }

  private message(error: unknown) { return error instanceof Error ? error.message : String(error); }
}
