import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatSelectModule } from '@angular/material/select';
import { ApiService } from '../core/api.service';
import { navigation } from '../app.routes';

@Component({
  selector: 'qp-shell',
  imports: [FormsModule, RouterLink, RouterLinkActive, RouterOutlet, MatButtonModule, MatFormFieldModule, MatInputModule, MatSelectModule],
  templateUrl: './shell.component.html',
  styleUrl: './shell.component.scss'
})
export class ShellComponent {
  readonly api = inject(ApiService);
  readonly navigation = navigation;
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly error = signal('');
  username = '';
  password = '';
  theme = localStorage.getItem('quantpilot-angular-theme') ?? 'slate';
  constructor() {
    this.setTheme(this.theme);
    void this.restore();
  }
  async restore() {
    try { await this.api.request('auth/me'); this.api.authenticated.set(true); }
    catch { this.api.authenticated.set(false); }
    finally { this.loading.set(false); }
  }
  setTheme(value: string) {
    this.theme = ['slate', 'daylight', 'cvd'].includes(value) ? value : 'slate';
    document.documentElement.dataset['theme'] = this.theme;
    localStorage.setItem('quantpilot-angular-theme', this.theme);
  }
  async login() {
    this.busy.set(true); this.error.set('');
    try {
      await this.api.request('auth/login', 'POST', { username: this.username, password: this.password });
      this.api.authenticated.set(true);
    } catch (error) { this.error.set(String(error instanceof Error ? error.message : error)); }
    finally { this.password = ''; this.busy.set(false); }
  }
  async logout() {
    try { await this.api.request('auth/logout', 'POST'); this.api.authenticated.set(false); }
    catch (error) { this.error.set(String(error instanceof Error ? error.message : error)); }
  }
}
