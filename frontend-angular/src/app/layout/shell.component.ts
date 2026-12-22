import { timedFeedback, ERROR_MS } from '../core/feedback';
import { Component, effect, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MatDialog } from '@angular/material/dialog';
import { MatMenuModule } from '@angular/material/menu';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { IconComponent } from '../components/icon.component';
import { ApiService } from '../core/api.service';
import { WatchAlertsService } from '../core/watch-alerts.service';
import { navigation } from '../app.routes';

interface AppSession { sessionTimeoutSeconds?: number | null; }

const activityKey = 'quantpilot:last-user-activity';

@Component({
  selector: 'qp-shell',
  imports: [FormsModule, RouterLink, RouterLinkActive, RouterOutlet, MatButtonModule, MatMenuModule, MatFormFieldModule, MatInputModule, IconComponent],
  host: {
    '(document:pointerdown)': 'recordActivity()',
    '(document:keydown)': 'recordActivity()',
    '(document:wheel)': 'recordActivity()',
    '(document:visibilitychange)': 'checkIdle()',
    '(window:storage)': 'syncActivity($event)'
  },
  templateUrl: './shell.component.html',
  styleUrl: './shell.component.scss'
})
export class ShellComponent {
  readonly api = inject(ApiService);
  private readonly router = inject(Router);
  private readonly dialogs = inject(MatDialog);
  readonly sessionEnded = signal('');
  private idleTimeout = 0;
  private lastActivity = 0;
  private idleTimer: ReturnType<typeof setTimeout> | undefined;
  readonly navigation = navigation;
  readonly primaryNavigation = navigation.filter(item => ['/overview', '/live-monitor', '/market', '/orders'].includes(item.path));
  readonly secondaryNavigation = navigation.filter(item => !this.primaryNavigation.includes(item));
  readonly loading = signal(true);
  readonly busy = signal(false);
  readonly error = timedFeedback('', ERROR_MS);
  username = '';
  password = '';
  readonly passwordVisible = signal(false);
  constructor() {
    document.documentElement.dataset['theme'] = 'aurora';
    inject(WatchAlertsService);
    this.router.events.pipe(takeUntilDestroyed()).subscribe(event => {
      if (event instanceof NavigationEnd) this.syncRoute();
    });
    effect(() => {
      if (this.loading()) return;
      if (!this.api.authenticated()) {
        if (this.api.sessionExpired()) {
          this.sessionEnded.set('Your session expired. Sign in to continue.');
          this.api.sessionExpired.set(false);
          localStorage.removeItem(activityKey);
        }
        clearTimeout(this.idleTimer);
        this.dialogs.closeAll();
      }
      this.syncRoute();
    });
    void this.restore();
  }

  private syncRoute() {
    if (this.loading()) return;
    const onLogin = this.router.url.split(/[?#]/, 1)[0] === '/login';
    if (!this.api.authenticated() && !onLogin) void this.router.navigateByUrl('/login', { replaceUrl: true });
    if (this.api.authenticated() && onLogin) void this.router.navigateByUrl('/overview', { replaceUrl: true });
  }

  async restore() {
    try {
      const session = await this.api.request<AppSession>('auth/me');
      this.startIdleTimer(session, false);
      this.api.authenticated.set(true);
    } catch { this.api.authenticated.set(false); }
    finally { this.loading.set(false); }
  }

  async login() {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.sessionEnded.set('');
    try {
      const session = await this.api.request<AppSession>('auth/login', 'POST', { username: this.username, password: this.password });
      this.startIdleTimer(session, true);
      this.api.authenticated.set(true);
      await this.router.navigateByUrl('/overview', { replaceUrl: true });
    } catch (error) { this.error.set(error instanceof Error ? error.message : String(error)); }
    finally { this.password = ''; this.passwordVisible.set(false); this.busy.set(false); }
  }

  async logout(message = '') {
    clearTimeout(this.idleTimer);
    this.sessionEnded.set(message);
    this.api.authenticated.set(false);
    localStorage.removeItem(activityKey);
    this.busy.set(true);
    try { await this.api.request('auth/logout', 'POST'); }
    catch (error) { this.error.set(error instanceof Error ? error.message : String(error)); }
    finally { this.busy.set(false); }
  }

  private startIdleTimer(session: AppSession, newLogin: boolean) {
    this.idleTimeout = Math.max(0, (session.sessionTimeoutSeconds ?? 0) * 1000);
    if (this.idleTimeout <= 0) return;
    this.lastActivity = (!newLogin && Number(localStorage.getItem(activityKey))) || Date.now();
    localStorage.setItem(activityKey, String(this.lastActivity));
    this.scheduleIdleCheck();
  }

  private scheduleIdleCheck() {
    clearTimeout(this.idleTimer);
    if (!this.idleTimeout) return;
    this.idleTimer = setTimeout(() => this.checkIdle(), Math.max(0, this.lastActivity + this.idleTimeout - Date.now()));
  }

  checkIdle() {
    if (!this.api.authenticated() || !this.idleTimeout) return;
    if (Date.now() - this.lastActivity >= this.idleTimeout) {
      void this.logout('You were signed out after a period of inactivity.');
    } else this.scheduleIdleCheck();
  }

  recordActivity() {
    if (!this.api.authenticated() || !this.idleTimeout) return;
    const now = Date.now();
    if (now - this.lastActivity >= this.idleTimeout) {
      this.checkIdle();
      return;
    }
    if (now - this.lastActivity < 1000) return;
    this.lastActivity = now;
    localStorage.setItem(activityKey, String(now));
    this.scheduleIdleCheck();
  }

  syncActivity(event: StorageEvent) {
    if (event.key !== activityKey || !this.api.authenticated()) return;
    if (event.newValue === null) {
      this.sessionEnded.set('Your session ended.');
      this.api.authenticated.set(false);
      return;
    }
    this.lastActivity = Math.max(this.lastActivity, Number(event.newValue));
    this.checkIdle();
  }
}
