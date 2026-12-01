import { inject } from '@angular/core';
import { Router, Routes } from '@angular/router';
import type { RedirectFunction } from '@angular/router';
import { WorkspaceTabsComponent } from './components/workspace-tabs.component';

export const navigation = [
  { path: '/overview', label: 'Overview', icon: 'grid' },
  { path: '/scanner', label: 'Live Monitor', icon: 'scan' },
  { path: '/market', label: 'Market', icon: 'chart' },
  { path: '/scanner-history', label: 'Scanner History', icon: 'trend' },
  { path: '/orders', label: 'Orders', icon: 'orders' },
  { path: '/journal', label: 'Paper Journal', icon: 'book' },
  { path: '/settings', label: 'Settings', icon: 'settings' }
];

const forwardTo = (path: string): RedirectFunction => ({ queryParams, fragment }) =>
  inject(Router).createUrlTree([path], { queryParams, fragment: fragment ?? undefined });

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: ({ fragment }) => {
    const result = /^integration\?kite=(connected|error)$/.exec(fragment ?? '')?.[1];
    return result ? inject(Router).createUrlTree(['/market/kite'], { queryParams: { kite: result } }) : 'overview';
  } },
  { path: 'overview', loadComponent: () => import('./pages/overview.page').then(m => m.OverviewPage) },
  { path: 'scanner', loadComponent: () => import('./pages/scanner.page').then(m => m.ScannerPage) },
  {
    path: 'market', component: WorkspaceTabsComponent,
    data: { label: 'Market views', tabs: [
      { path: 'watchlist', label: 'Watchlist' },
      { path: 'instruments', label: 'Instrument explorer' },
      { path: 'kite', label: 'Kite connection' }
    ] },
    children: [
      { path: '', redirectTo: 'watchlist', pathMatch: 'full' },
      { path: 'watchlist', loadComponent: () => import('./pages/watchlist.page').then(m => m.WatchlistPage) },
      { path: 'instruments', loadComponent: () => import('./pages/market-data.page').then(m => m.MarketDataPage) },
      { path: 'kite', data: { connection: true }, loadComponent: () => import('./pages/market-data.page').then(m => m.MarketDataPage) }
    ]
  },
  {
    path: 'scanner-history', component: WorkspaceTabsComponent,
    data: { label: 'Scanner History views', tabs: [
      { path: 'setups', label: 'Trade setups' },
      { path: 'candles', label: 'Candle evaluations' }
    ] },
    children: [
      { path: '', redirectTo: 'setups', pathMatch: 'full' },
      { path: 'setups', loadComponent: () => import('./pages/signals.page').then(m => m.SignalsPage) },
      { path: 'candles', loadComponent: () => import('./pages/candle-evaluations.page').then(m => m.CandleEvaluationsPage) }
    ]
  },
  {
    path: 'orders', component: WorkspaceTabsComponent,
    data: { label: 'Orders views', tabs: [
      { path: 'history', label: 'Order history' },
      { path: 'manual', label: 'Manual order' },
      { path: 'automation', label: 'Automation status' }
    ] },
    children: [
      { path: '', redirectTo: 'history', pathMatch: 'full' },
      { path: 'history', loadComponent: () => import('./pages/orders.page').then(m => m.OrdersPage) },
      { path: 'manual', loadComponent: () => import('./pages/execution.page').then(m => m.ExecutionPage) },
      { path: 'automation', data: { automation: true }, loadComponent: () => import('./pages/execution.page').then(m => m.ExecutionPage) }
    ]
  },
  { path: 'journal', loadComponent: () => import('./pages/journal.page').then(m => m.JournalPage) },
  {
    path: 'settings', component: WorkspaceTabsComponent,
    data: { label: 'Settings views', tabs: [
      { path: 'profile', label: 'Trading profile' },
      { path: 'scanner', label: 'Scanner settings' },
      { path: 'audit', label: 'Audit log' }
    ] },
    children: [
      { path: '', redirectTo: 'profile', pathMatch: 'full' },
      { path: 'profile', loadComponent: () => import('./pages/settings.page').then(m => m.SettingsPage) },
      { path: 'scanner', loadComponent: () => import('./components/scanner-settings.component').then(m => m.ScannerSettingsComponent) },
      { path: 'audit', loadComponent: () => import('./pages/audit.page').then(m => m.AuditPage) }
    ]
  },
  { path: 'watchlist', pathMatch: 'full', redirectTo: forwardTo('/market/watchlist') },
  { path: 'market-data', pathMatch: 'full', redirectTo: forwardTo('/market/instruments') },
  { path: 'signals/candles', pathMatch: 'full', redirectTo: forwardTo('/scanner-history/candles') },
  { path: 'signals', pathMatch: 'full', redirectTo: forwardTo('/scanner-history/setups') },
  { path: 'execution', pathMatch: 'full', redirectTo: forwardTo('/orders/manual') },
  { path: 'audit', pathMatch: 'full', redirectTo: forwardTo('/settings/audit') },
  { path: '**', redirectTo: 'overview' }
];
