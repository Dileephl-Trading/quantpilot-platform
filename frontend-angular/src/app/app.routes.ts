import { Routes } from '@angular/router';

export const navigation = [
  {
    "path": "/overview",
    "label": "Overview"
  },
  {
    "path": "/scanner",
    "label": "Scanner"
  },
  {
    "path": "/market-data",
    "label": "Market data"
  },
  {
    "path": "/signals",
    "label": "Signal history"
  },
  {
    "path": "/execution",
    "label": "Execution"
  },
  {
    "path": "/orders",
    "label": "Placed orders"
  },
  {
    "path": "/journal",
    "label": "Paper journal"
  },
  {
    "path": "/settings",
    "label": "Trading profile"
  },
  {
    "path": "/audit",
    "label": "Audit log"
  }
];
export const routes: Routes = [
  { path: '', redirectTo: 'overview', pathMatch: 'full' },
  { path: 'overview', loadComponent: () => import('./pages/overview.page').then(m => m.OverviewPage) },
  { path: 'scanner', loadComponent: () => import('./pages/scanner.page').then(m => m.ScannerPage) },
  { path: 'market-data', loadComponent: () => import('./pages/market-data.page').then(m => m.MarketDataPage) },
  { path: 'signals', loadComponent: () => import('./pages/signals.page').then(m => m.SignalsPage) },
  { path: 'execution', loadComponent: () => import('./pages/execution.page').then(m => m.ExecutionPage) },
  { path: 'orders', loadComponent: () => import('./pages/orders.page').then(m => m.OrdersPage) },
  { path: 'journal', loadComponent: () => import('./pages/journal.page').then(m => m.JournalPage) },
  { path: 'settings', loadComponent: () => import('./pages/settings.page').then(m => m.SettingsPage) },
  { path: 'audit', loadComponent: () => import('./pages/audit.page').then(m => m.AuditPage) },
  { path: '**', redirectTo: 'overview' }
];
