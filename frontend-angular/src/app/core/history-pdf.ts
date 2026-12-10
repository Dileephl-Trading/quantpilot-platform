import { jsPDF } from 'jspdf';
import { autoTable } from 'jspdf-autotable';
import type { Column, Row } from '../models/workspace';

export interface HistoryReportSection {
  title: string;
  columns: Column[];
  rows: Row[];
  totalRealisedPnl?: number | null;
}

const istTime = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Kolkata', hour: '2-digit', minute: '2-digit', second: '2-digit',
});
const amount = new Intl.NumberFormat('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

function pdfText(value: unknown): string {
  if (value == null || value === '') return '-';
  return String(value).replace(/[–—−]/g, '-').replace(/₹/g, 'INR ')
    .replace(/→/g, '->').replace(/≥/g, '>=').replace(/≤/g, '<=').replace(/×/g, 'x');
}

function cell(column: Column, row: Row): string {
  const value = row[column.key];
  if (column.format === 'time' && typeof value === 'string' && Number.isFinite(Date.parse(value))) {
    return istTime.format(new Date(value));
  }
  if (column.format === 'money' && value != null && Number.isFinite(Number(value))) {
    return amount.format(Number(value));
  }
  return column.format === 'decision' ? pdfText(value).replaceAll('_', ' ') : pdfText(value);
}

export function createHistoryPdf(title: string, date: string, sections: HistoryReportSection[]): jsPDF {
  const pdf = new jsPDF({ orientation: 'landscape', unit: 'mm', format: 'a4' });
  const margin = 13;
  const tableTop = 32;
  const width = pdf.internal.pageSize.getWidth();
  const height = pdf.internal.pageSize.getHeight();
  pdf.setProperties({ title: `QuantPilot ${title} - ${date}` });
  let y = tableTop;

  for (const section of sections) {
    if (y > height - 42) {
      pdf.addPage();
      y = tableTop;
    }
    pdf.setFont('helvetica', 'bold').setFontSize(11).setTextColor(45, 25, 64);
    pdf.text(`${section.title} (${section.rows.length})`, margin, y);
    const decisions = new Map<string, number>();
    if (section.columns.some(column => column.format === 'decision')) {
      for (const row of section.rows) {
        const decision = pdfText(row['decision']).replaceAll('_', ' ');
        decisions.set(decision, (decisions.get(decision) ?? 0) + 1);
      }
    }
    if (decisions.size) {
      pdf.setFont('helvetica', 'normal').setFontSize(8);
      const summary = [...decisions].map(([decision, count]) => `${decision} ${count}`).join('  |  ');
      const lines = pdf.splitTextToSize(summary, width - margin * 2) as string[];
      pdf.text(lines, margin, y + 5);
      y += lines.length * 4 + 2;
    }
    const total = section.totalRealisedPnl;
    const footer = total === undefined ? undefined : [[{
      content: total === null
        ? 'Total realised P&L   No recorded exits with P&L'
        : `Total realised P&L (before charges)   INR ${amount.format(total)}`,
      colSpan: section.columns.length,
    }]];
    autoTable(pdf, {
      startY: y + 3,
      margin: { top: tableTop, bottom: 15, left: margin, right: margin },
      head: [section.columns.map(column => column.label + (column.format === 'money' ? ' (INR)' : ''))],
      body: section.rows.length
        ? section.rows.map(row => section.columns.map(column => cell(column, row)))
        : [[{ content: 'No records for this date.', colSpan: section.columns.length }]],
      foot: footer,
      showFoot: 'lastPage',
      rowPageBreak: 'avoid',
      theme: 'striped',
      styles: { fontSize: 8, textColor: [44, 39, 48], cellPadding: 2, overflow: 'linebreak', valign: 'top' },
      columnStyles: Object.fromEntries(section.columns.flatMap((column, index) =>
        column.format === 'money' ? [[index, { halign: 'right' }]] : [])),
      headStyles: { fillColor: [89, 48, 127], textColor: [255, 255, 255] },
      footStyles: { fillColor: [235, 222, 247], textColor: [45, 25, 64], halign: 'right' },
      didDrawPage: ({ cursor }) => { if (cursor) y = cursor.y + 9; },
    });
  }

  const pages = pdf.getNumberOfPages();
  for (let page = 1; page <= pages; page++) {
    pdf.setPage(page);
    pdf.setTextColor(45, 25, 64).setFont('helvetica', 'bold').setFontSize(16);
    pdf.text(`QuantPilot | ${title}`, margin, 15);
    pdf.setFont('helvetica', 'normal').setFontSize(9);
    pdf.text(`Trading date ${date} (IST)`, margin, 22);
    pdf.setDrawColor(215, 199, 228).line(margin, 25, width - margin, 25);
    pdf.text(`Page ${page} of ${pages}`, width - margin, height - 7, { align: 'right' });
  }
  return pdf;
}
