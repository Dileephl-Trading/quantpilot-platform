import { Routes } from '@angular/router';

export const navigation = [
  {
    "path": "/overview",
    "label": "Overview",
    "icon": "grid"
  },
  {
    "path": "/scanner",
    "label": "Live Monitor",
    "icon": "scan"
  },
  {
    "path": "/watchlist",
    "label": "Watchlist",
    "icon": "orders"
  },
  {
    "path": "/market-data",
    "label": "Market data",
    "icon": "chart"
  },
  {
    "path": "/signals",
    "label": "Signal history",
    "icon": "trend"
  },
  {
    "path": "/execution",
    "label": "Execution",
    "icon": "bolt"
  },
  {
    "path": "/orders",
    "label": "Placed orders",
    "icon": "orders"
  },
  {
    "path": "/journal",
    "label": "Paper journal",
    "icon": "book"
  },
  {
    "path": "/settings",
    "label": "Trading profile",
    "icon": "settings"
  },
  {
    "path": "/audit",
    "label": "Audit log",
    "icon": "audit"
  }
];
export const routes: Routes = [
  { path: '', redirectTo: 'overview', pathMatch: 'full' },
  { path: 'overview', loadComponent: () => import('./pages/overview.page').then(m => m.OverviewPage) },
  { path: 'scanner', loadComponent: () => import('./pages/scanner.page').then(m => m.ScannerPage) },
  { path: 'watchlist', loadComponent: () => import('./pages/watchlist.page').then(m => m.WatchlistPage) },
  { path: 'market-data', loadComponent: () => import('./pages/market-data.page').then(m => m.MarketDataPage) },
  { path: 'signals/candles', loadComponent: () => import('./pages/candle-evaluations.page').then(m => m.CandleEvaluationsPage) },
  { path: 'signals', loadComponent: () => import('./pages/signals.page').then(m => m.SignalsPage) },
  { path: 'execution', loadComponent: () => import('./pages/execution.page').then(m => m.ExecutionPage) },
  { path: 'orders', loadComponent: () => import('./pages/orders.page').then(m => m.OrdersPage) },
  { path: 'journal', loadComponent: () => import('./pages/journal.page').then(m => m.JournalPage) },
  { path: 'settings', loadComponent: () => import('./pages/settings.page').then(m => m.SettingsPage) },
  { path: 'audit', loadComponent: () => import('./pages/audit.page').then(m => m.AuditPage) },
  { path: '**', redirectTo: 'overview' }
];
