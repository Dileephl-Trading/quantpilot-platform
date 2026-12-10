export type Row = Record<string, unknown>;
export interface Column { key: string; label: string; format?: 'money' | 'time' | 'decision' | 'verification'; }
export interface Dataset {
  title: string;
  endpoint: string;
  columns: Column[];
  paginated?: boolean;
  pageKey?: string;
  pdfColumns?: Column[];
  showRealisedPnlTotal?: boolean;
}
export interface Field { key: string; label: string; type?: 'number' | 'boolean'; options?: string[]; optional?: boolean; }
export interface Task {
  label: string;
  endpoint: string;
  method: string;
  fields?: Field[];
  confirm?: string;
  defaults?: Row;
  query?: boolean;
  load?: boolean;
  rowKey?: string;
}
export interface Workspace {
  title: string;
  pdfTitle?: string;
  pdfSetupSummary?: boolean;
  refreshMs?: number;
  tradingDates?: boolean;
  datasets: Dataset[];
  tasks?: Task[];
}
