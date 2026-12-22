import { Injectable, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom, timeout, TimeoutError } from 'rxjs';
import { InstrumentMatch } from '../models/overview';

@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);
  readonly authenticated = signal(false);
  readonly sessionExpired = signal(false);
  searchNseInstruments(query: string): Promise<InstrumentMatch[]> {
    return this.request<InstrumentMatch[]>('market-data/instruments?query=' + encodeURIComponent(query.trim()));
  }

  async request<T>(path: string, method = 'GET', body?: unknown, headers?: Record<string, string>): Promise<T> {
    try {
      return await firstValueFrom(this.http.request<T>(method, '/api/v1/' + path, { body, headers, withCredentials: true }).pipe(timeout(method === 'GET' ? 15000 : 60000)));
    } catch (error) {
      if (error instanceof TimeoutError) {
        throw new Error(method === 'GET' ? 'Request timed out. Try refreshing.' : 'Request timed out. Check the current status before retrying.');
      }
      if (error instanceof HttpErrorResponse) {
        if (error.status === 401 && path !== 'auth/login' && this.authenticated()) {
          this.sessionExpired.set(true);
          this.authenticated.set(false);
        }
        throw new Error(error.error?.message || (error.status ? 'Request failed (' + error.status + ')' : 'Backend unavailable'));
      }
      throw error;
    }
  }
}
