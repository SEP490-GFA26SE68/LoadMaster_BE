// Dựng phần 5.2 Unit Testing Summary Report v1.1 của Report 5 thành file Word để dán vào LoadMaster_SRS.
const fs = require('fs');
const {
  Document, Packer, Paragraph, TextRun, Table, TableRow, TableCell, WidthType, ShadingType,
  AlignmentType, HeadingLevel, PageOrientation, BorderStyle, LevelFormat,
} = require('docx');

const FONT = 'Times New Roman';
const border = { style: BorderStyle.SINGLE, size: 4, color: '808080' };
const borders = { top: border, bottom: border, left: border, right: border };

const p = (text, opts = {}) => new Paragraph({
  spacing: { after: 80 },
  alignment: opts.align,
  numbering: opts.bullet ? { reference: 'bullets', level: 0 } : undefined,
  children: [].concat(text).map((t) => typeof t === 'string' ? new TextRun({ text: t, font: FONT, size: 22, bold: opts.bold, italics: opts.italics }) : t),
});
const caption = (text) => new Paragraph({
  alignment: AlignmentType.CENTER, spacing: { before: 120, after: 120 },
  children: [new TextRun({ text, font: FONT, size: 22, bold: true, italics: true })],
});

function table(widths, rows, { header = 1, highlight = () => false, boldRow = () => false } = {}) {
  const total = widths.reduce((a, b) => a + b, 0);
  return new Table({
    width: { size: total, type: WidthType.DXA },
    columnWidths: widths,
    rows: rows.map((r, i) => new TableRow({
      tableHeader: i < header,
      children: r.map((c, j) => new TableCell({
        width: { size: widths[j], type: WidthType.DXA },
        borders,
        margins: { top: 40, bottom: 40, left: 80, right: 80 },
        shading: i < header ? { type: ShadingType.CLEAR, fill: 'D9E2F3', color: 'auto' }
          : highlight(i) ? { type: ShadingType.CLEAR, fill: 'E2EFDA', color: 'auto' } : undefined,
        children: [new Paragraph({
          alignment: j === 0 || typeof c === 'number' ? AlignmentType.CENTER : AlignmentType.LEFT,
          children: [new TextRun({ text: String(c), font: FONT, size: 20, bold: i < header || boldRow(i) })],
        })],
      })),
    })),
  });
}

const { t79, OLD, NEW } = require('./report-data.cjs');
const all = [...OLD, ...NEW];
for (const [name, , t, n, a, b] of all) if (n + a + b !== t) throw new Error('Sai tổng ' + name);
const sum = (k) => all.reduce((s, r) => s + r[k], 0);
const T = sum(2), N = sum(3), A = sum(4), Bc = sum(5);
if (T !== 1593 || N !== 840 || A !== 401 || Bc !== 352) throw new Error(`Tổng lệch ${T} ${N} ${A} ${Bc}`);
const pct = (x) => (100 * x / T).toFixed(2) + ' %';

const t80 = [
  ['No', 'Function code', 'Use case (SRS)', 'Passed', 'Failed', 'Untested', 'N', 'A', 'B', 'Total Test Cases'],
  ...all.map((r, i) => [i + 1, r[0], r[1], r[2], 0, 0, r[3], r[4], r[5], r[2]]),
  ['Total', 'All mapped functions', '', T, 0, 0, N, A, Bc, T],
];
const firstNew = 1 + OLD.length; // chỉ số dòng 49 trong bảng (dòng 0 là tiêu đề)

const tSum = [
  ['Indicator', 'Value'],
  ['Test coverage (mapped functions with at least one test)', `${all.filter((r) => r[2] > 0).length} / ${all.length - 2} active functions (pickup functions removed)`],
  ['Test successful coverage', '100 % (1,593 / 1,593 passed)'],
  ['Normal case (N)', `${N} (${pct(N)})`],
  ['Abnormal case (A)', `${A} (${pct(A)})`],
  ['Boundary case (B)', `${Bc} (${pct(Bc)})`],
];

const tInfo = [
  ['UNIT TEST REPORT', '', '', ''],
  ['Project Name', 'LoadMaster - A 3D Vehicle Loading Optimization System', 'Creator', 'NamTT'],
  ['Project Code', 'FA26SE165', 'Reviewer', 'Tôn Thất Hoàng Minh'],
  ['Document Code', 'FA26SE165_Test Report_v1.1', 'Issue Date', '05/12/2026'],
];

const tChanges = [
  ['Version', 'Date', 'Change'],
  ['v1.0', '01/12/2026', 'First unit test summary: 10,785 unit tests, 864 tests mapped to 48 functions.'],
  ['v1.1', '05/12/2026', 'Re-ran all four suites on the latest develop branches (11,651 tests, all passed). Added 14 functions built or extended after 01/12 (729 new tests). Use case IDs aligned with the final SRS numbering (UC-1 … UC-115).'],
];

const doc = new Document({
  styles: {
    default: { document: { run: { font: FONT, size: 22 } } },
    paragraphStyles: [
      { id: 'Heading3', name: 'Heading 3', basedOn: 'Normal', next: 'Normal', quickFormat: true,
        run: { font: FONT, size: 26, bold: true }, paragraph: { spacing: { before: 240, after: 120 }, keepNext: true, outlineLevel: 2 } },
    ],
  },
  numbering: { config: [{ reference: 'bullets', levels: [{ level: 0, format: LevelFormat.BULLET, text: '•', alignment: AlignmentType.LEFT, style: { paragraph: { indent: { left: 540, hanging: 270 } } } }] }] },
  sections: [{
    properties: { page: { size: { width: 11906, height: 16838, orientation: PageOrientation.LANDSCAPE }, margin: { top: 1000, bottom: 1000, left: 1000, right: 1000 } } },
    children: [
      new Paragraph({ heading: HeadingLevel.HEADING_3, children: [new TextRun({ text: '5.2 Unit Testing Summary Report (v1.1)', font: FONT })] }),
      table([3000, 5638, 2000, 4200], tInfo, { boldRow: () => false }),
      caption('Table 79. Unit & Automated Test Summary by Subsystem (v1.1)'),
      table([700, 2300, 2000, 2400, 1500, 1500, 1100, 900, 2438], t79, { boldRow: (i) => i === t79.length - 1 }),
      p(''),
      p('All four suites were run in full on 05/12/2026, one after another, on the latest develop branches: backend ./mvnw test (commit 1d324d43), OptimizeService pytest -m "not integration" (commit 1d324d43), web vitest run (commit 04bd9f7e) and mobile jest --ci (commit 4e973cc).'),
      p('Excluded from this table, as in v1.0, because they are not unit tests:', {}),
      p('Backend tests that need Docker / Testcontainers (*PostgresTest, *IntegrationTest, UserTimestampMigrationAuditTest).', { bullet: true }),
      p('The opt-in assistant evaluations against the real AI model (AssistantEvalTest, KnowledgeDraftEvalTest: 10 tests, skipped without ASSISTANT_EVAL).', { bullet: true }),
      p('OptimizeService tests marked integration (17 deselected) and opt-in PostgreSQL tests (30 skipped without a database).', { bullet: true }),
      p('Change since v1.0 (01/12/2026): backend 3,023 → 3,090 tests, OptimizeService 950 → 1,165, web 5,001 → 5,556, mobile 1,811 → 1,840; total 10,785 → 11,651.'),
      caption('Table 80. Function-Level Test Case Execution Matrix (v1.1)'),
      p('Rows 1–48 keep the counts of v1.0; their use case IDs now follow the final SRS numbering. Rows 49–62 (shaded) are functions built or extended after 01/12/2026 and count only the tests added since then. N = normal case, A = abnormal case (invalid input, rejected request, error), B = boundary case (limits, missing optional data, extreme sizes).', { italics: true }),
      table([600, 4600, 1800, 1000, 900, 1000, 800, 800, 800, 1606], t80, {
        highlight: (i) => i >= firstNew && i < t80.length - 1,
        boldRow: (i) => i === t80.length - 1,
      }),
      p(''),
      table([7000, 6906], tSum),
      p(''),
      p('How the new rows were counted: a test is new when it was added after 01/12/2026 (new test files, or new it/test/def/@Test entries in existing files, compared with git). Each counted test passed in the 05/12/2026 run. VanTruck3DModel is large because its geometry checks run once per van body style and cargo size.', { italics: true }),
      caption('Table 80B. Unit Test Report Change Log'),
      table([1500, 2000, 10406], tChanges),
    ],
  }],
});

// Ghi ra thư mục cha của scripts/ (cạnh README). Cần gói docx: npm i docx@9
Packer.toBuffer(doc).then((buf) => {
  fs.writeFileSync(require('path').join(__dirname, '..', 'Report5_UnitTest_v1.1.docx'), buf);
  console.log('ok', T, N, A, Bc, pct(N), pct(A), pct(Bc));
});
