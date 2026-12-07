// Ghi bảng 79, bảng 80 và danh sách test mới theo từng dòng chức năng ra CSV (cạnh README).
// Chạy: node scripts/build-tables.cjs
const fs = require('fs');
const path = require('path');
const { t79, OLD, NEW } = require('./report-data.cjs');

const out = path.join(__dirname, '..');
const csvCell = (v) => {
  const s = String(v);
  return /[",\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
};
const writeCsv = (file, rows) =>
  fs.writeFileSync(path.join(out, file), '﻿' + rows.map((r) => r.map(csvCell).join(',')).join('\r\n') + '\r\n');

writeCsv('table-79.csv', t79);

const all = [...OLD, ...NEW];
const sum = (k) => all.reduce((s, r) => s + r[k], 0);
writeCsv('table-80.csv', [
  ['No', 'Function code', 'Use case (SRS)', 'Passed', 'Failed', 'Untested', 'N', 'A', 'B', 'Total Test Cases', 'Version'],
  ...all.map((r, i) => [i + 1, r[0], r[1], r[2], 0, 0, r[3], r[4], r[5], r[2], i < OLD.length ? 'v1.0' : 'v1.1 (new)']),
  ['Total', 'All mapped functions', '', sum(2), 0, 0, sum(3), sum(4), sum(5), sum(2), ''],
]);

// Danh sách test mới (sau 01/12/2026) của từng dòng, lấy từ rows-tests.json do rows.cjs sinh ra.
const REPO = { be: 'LoadMaster_BE', fe: 'LoadMaster_FE', mobile: 'LoadMaster_Mobile' };
const rowsFile = path.join(__dirname, 'rows-tests.json');
if (fs.existsSync(rowsFile)) {
  const rows = JSON.parse(fs.readFileSync(rowsFile, 'utf8'));
  const lines = [['Function code', 'Use case (SRS)', 'Repository', 'Test file', 'Test name', 'Status']];
  for (const row of rows) for (const t of row.tests) lines.push([row.code, row.uc, REPO[t.repo] ?? t.repo, t.file, t.name, t.status]);
  writeCsv(path.join('evidence', 'new-tests-by-function.csv'), lines);
  console.log('new tests', lines.length - 1);
}
console.log('ok');
