import { timedFeedback, ERROR_MS } from '../core/feedback';
import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { MatMenuModule } from '@angular/material/menu';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { IconComponent } from '../components/icon.component';
import { ApiService } from '../core/api.service';
import { navigation } from '../app.routes';

@Component({
  selector: 'qp-shell',
  imports: [FormsModule, RouterLink, RouterLinkActive, RouterOutlet, MatButtonModule, MatMenuModule, MatFormFieldModule, MatInputModule, IconComponent],
  templateUrl: './shell.component.html',
  styleUrl: './shell.component.scss'
})
export class ShellComponent {
  readonly api = inject(ApiService);
  readonly navigation = navigation;
  readonly primaryNavigation = navigation.filter(item => ['/overview', '/scanner', '/market', '/orders'].includes(item.path));
  readonly secondaryNavigation = navigation.filter(item => !this.primaryNavigation.includes(item));
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  username = '';
  password = '';
  readonly passwordVisible = signal(false);
  constructor() {
    document.documentElement.dataset['theme'] = 'aurora';
    void this.restore();
  }
  async restore() {
    try { await this.api.request('auth/me'); this.api.authenticated.set(true); }
    catch { this.api.authenticated.set(false); }
    finally { this.loading.set(false); }
  }
  async login() {
    this.busy.set(true); this.error.set('');
    try {
      await this.api.request('auth/login', 'POST', { username: this.username, password: this.password });
      this.api.authenticated.set(true);
    } catch (error) { this.error.set(String(error instanceof Error ? error.message : error)); }
    finally { this.password = ''; this.passwordVisible.set(false); this.busy.set(false); }
  }
  async logout() {
    try { await this.api.request('auth/logout', 'POST'); this.api.authenticated.set(false); }
    catch (error) { this.error.set(String(error instanceof Error ? error.message : error)); }
  }
}
