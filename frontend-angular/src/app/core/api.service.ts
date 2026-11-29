import { Injectable, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';

@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);
  readonly authenticated = signal(false);
  async request<T>(path: string, method = 'GET', body?: unknown, headers?: Record<string, string>): Promise<T> {
    try {
      return await firstValueFrom(this.http.request<T>(method, '/api/v1/' + path, { body, headers, withCredentials: true }));
    } catch (error) {
      if (error instanceof HttpErrorResponse) {
        if (error.status === 401) this.authenticated.set(false);
        throw new Error(error.error?.message || (error.status ? 'Request failed (' + error.status + ')' : 'Backend unavailable'));
      }
      throw error;
    }
  }
}
