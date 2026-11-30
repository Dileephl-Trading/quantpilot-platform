import { Component, input } from '@angular/core';

const paths: Record<string, string> = {
  grid: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
  scan: 'M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14z M16 16l5 5 M8 11h6',
  chart: 'M4 3v17h17 M8 15l4-5 4 2 5-6',
  trend: 'M3 17l6-6 4 4 8-9 M16 6h5v5',
  bolt: 'M13 2L4 14h7l-1 8 10-12h-7z',
  orders: 'M8 5h13 M8 12h13 M8 19h13 M3 5h1 M3 12h1 M3 19h1',
  book: 'M5 3h14v18H5z M3 7h4 M3 12h4 M3 17h4',
  settings: 'M12 3l2 2 3 0 1 3 3 2v4l-3 2-1 3h-3l-2 2-2-2H7l-1-3-3-2v-4l3-2 1-3h3z M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z',
  audit: 'M5 3h14v18H5z M8 8h8 M8 12h8 M8 16h5',
  logout: 'M11 4H4v16h7 M10 12h11m-4-4 4 4-4 4',
  wallet: 'M3 6h17v14H3z M4 6l12-3v3 M20 11h-6v4h6',
  shield: 'M12 3l8 3v6c0 4-4 7-8 9-4-2-8-5-8-9V6z M8 12l3 3 5-6',
  flag: 'M5 21V4c5-4 9 4 15 0v11c-6 4-10-4-15 0',
  check: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0z M8 12l3 3 5-6',
  clock: 'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0z M12 7v5l3 2'
};

@Component({
  selector: 'qp-icon',
  template: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path [attr.d]="path" /></svg>',
  styles: [':host { display:inline-flex; vertical-align:middle; width:1.15em; height:1.15em; flex:none; } svg { width:100%; height:100%; }']
})
export class IconComponent {
  readonly name = input.required<string>();
  get path() { return paths[this.name()] ?? paths['grid']; }
}
