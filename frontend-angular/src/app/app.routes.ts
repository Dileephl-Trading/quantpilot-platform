import { inject } from '@angular/core';
import { Router, Routes } from '@angular/router';
import type { RedirectFunction } from '@angular/router';
import { WorkspaceTabsComponent } from './components/workspace-tabs.component';

export const navigation = [
  { path: '/overview', label: 'Overview', icon: 'grid' },
  { path: '/live-monitor', label: 'Live Monitor', icon: 'scan' },
  { path: '/market', label: 'Market', icon: 'chart' },
  { path: '/scanner-history', label: 'Scanner History', icon: 'trend' },
  { path: '/orders', label: 'Orders', icon: 'orders' },
  { path: '/paper-journal', label: 'Paper Journal', icon: 'book' },
  { path: '/settings', label: 'Settings', icon: 'settings' }
];

const forwardTo = (path: string): RedirectFunction => ({ queryParams, fragment }) =>
  inject(Router).createUrlTree([path], { queryParams, fragment: fragment ?? undefined });

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: ({ fragment }) => {
    const result = /^integration\?kite=(connected|error)$/.exec(fragment ?? '')?.[1];
    return result ? inject(Router).createUrlTree(['/market/kite-connection'], { queryParams: { kite: result } }) : 'overview';
  } },
  { path: 'overview', loadComponent: () => import('./pages/overview.page').then(m => m.OverviewPage) },
  { path: 'live-monitor', loadComponent: () => import('./pages/scanner.page').then(m => m.ScannerPage) },
  {
    path: 'market', component: WorkspaceTabsComponent,
    data: { label: 'Market views', tabs: [
      { path: 'watchlist', label: 'Watchlist' },
      { path: 'instrument-explorer', label: 'Instrument explorer' },
      { path: 'kite-connection', label: 'Kite connection' }
    ] },
    children: [
      { path: '', redirectTo: 'watchlist', pathMatch: 'full' },
      { path: 'watchlist', loadComponent: () => import('./pages/watchlist.page').then(m => m.WatchlistPage) },
      { path: 'instrument-explorer', loadComponent: () => import('./pages/market-data.page').then(m => m.MarketDataPage) },
      { path: 'kite-connection', data: { connection: true }, loadComponent: () => import('./pages/market-data.page').then(m => m.MarketDataPage) },
      { path: 'instruments', pathMatch: 'full', redirectTo: forwardTo('/market/instrument-explorer') },
      { path: 'kite', pathMatch: 'full', redirectTo: forwardTo('/market/kite-connection') }
    ]
  },
  {
    path: 'scanner-history', component: WorkspaceTabsComponent,
    data: { label: 'Scanner History views', tabs: [
      { path: 'suggestion-trial', label: 'Suggestion trial' },
      { path: 'trade-setups', label: 'Trade setups' },
      { path: 'candle-evaluations', label: 'Candle evaluations' },
      { path: 'strategy-research', label: 'Strategy research' },
      { path: 'monthly-momentum', label: 'Monthly momentum' }
    ] },
    children: [
      { path: '', redirectTo: 'trade-setups', pathMatch: 'full' },
      { path: 'suggestion-trial', loadComponent: () => import('./pages/watch-trial.page').then(m => m.WatchTrialPage) },
      { path: 'trade-setups', loadComponent: () => import('./pages/signals.page').then(m => m.SignalsPage) },
      { path: 'candle-evaluations', loadComponent: () => import('./pages/candle-evaluations.page').then(m => m.CandleEvaluationsPage) },
      { path: 'strategy-research', loadComponent: () => import('./pages/strategy-research.page').then(m => m.StrategyResearchPage) },
      { path: 'monthly-momentum', loadComponent: () => import('./pages/momentum-paper.page').then(m => m.MomentumPaperPage) },
      { path: 'setups', pathMatch: 'full', redirectTo: forwardTo('/scanner-history/trade-setups') },
      { path: 'candles', pathMatch: 'full', redirectTo: forwardTo('/scanner-history/candle-evaluations') }
    ]
  },
  {
    path: 'orders', component: WorkspaceTabsComponent,
    data: { label: 'Orders views', tabs: [
      { path: 'order-history', label: 'Order history' },
      { path: 'manual-order', label: 'Manual order' },
      { path: 'automation-status', label: 'Automation status' }
    ] },
    children: [
      { path: '', redirectTo: 'order-history', pathMatch: 'full' },
      { path: 'order-history', loadComponent: () => import('./pages/orders.page').then(m => m.OrdersPage) },
      { path: 'manual-order', loadComponent: () => import('./pages/execution.page').then(m => m.ExecutionPage) },
      { path: 'automation-status', data: { automation: true }, loadComponent: () => import('./pages/execution.page').then(m => m.ExecutionPage) },
      { path: 'history', pathMatch: 'full', redirectTo: forwardTo('/orders/order-history') },
      { path: 'manual', pathMatch: 'full', redirectTo: forwardTo('/orders/manual-order') },
      { path: 'automation', pathMatch: 'full', redirectTo: forwardTo('/orders/automation-status') }
    ]
  },
  { path: 'paper-journal', loadComponent: () => import('./pages/journal.page').then(m => m.JournalPage) },
  {
    path: 'settings', component: WorkspaceTabsComponent,
    data: { label: 'Settings views', tabs: [
      { path: 'trading-profile', label: 'Trading profile' },
      { path: 'scanner-settings', label: 'Scanner settings' },
      { path: 'audit-log', label: 'Audit log' }
    ] },
    children: [
      { path: '', redirectTo: 'trading-profile', pathMatch: 'full' },
      { path: 'trading-profile', loadComponent: () => import('./pages/settings.page').then(m => m.SettingsPage) },
      { path: 'scanner-settings', loadComponent: () => import('./components/scanner-settings.component').then(m => m.ScannerSettingsComponent) },
      { path: 'audit-log', loadComponent: () => import('./pages/audit.page').then(m => m.AuditPage) },
      { path: 'profile', pathMatch: 'full', redirectTo: forwardTo('/settings/trading-profile') },
      { path: 'scanner', pathMatch: 'full', redirectTo: forwardTo('/settings/scanner-settings') },
      { path: 'audit', pathMatch: 'full', redirectTo: forwardTo('/settings/audit-log') }
    ]
  },
  { path: 'watchlist', pathMatch: 'full', redirectTo: forwardTo('/market/watchlist') },
  { path: 'market-data', pathMatch: 'full', redirectTo: forwardTo('/market/instrument-explorer') },
  { path: 'signals/candles', pathMatch: 'full', redirectTo: forwardTo('/scanner-history/candle-evaluations') },
  { path: 'signals', pathMatch: 'full', redirectTo: forwardTo('/scanner-history/trade-setups') },
  { path: 'execution', pathMatch: 'full', redirectTo: forwardTo('/orders/manual-order') },
  { path: 'audit', pathMatch: 'full', redirectTo: forwardTo('/settings/audit-log') },
  { path: 'login', children: [] },
  { path: 'scanner', pathMatch: 'full', redirectTo: forwardTo('/live-monitor') },
  { path: 'journal', pathMatch: 'full', redirectTo: forwardTo('/paper-journal') },
  { path: '**', redirectTo: 'overview' }
];
