// Gom test mới (từ 01/12) theo từng dòng chức năng của bảng 80. File test mới: lấy mọi test của file trong lần chạy.
// File test đã có: chỉ lấy test có tiêu đề nằm trên dòng `+` của git diff (it/test/def/@Test mới thêm).
const fs = require('fs'), p = require('path'), { execFileSync } = require('child_process');
// UT_DIR: thư mục chứa ba bản checkout (be, fe, mobile) và kết quả chạy (fe-vitest.json, mobile-jest.json, py-junit.xml).
const B = process.env.UT_DIR ?? process.cwd();
const git = (r, args) => execFileSync('git', ['-C', `${B}/${r}`, ...args], { maxBuffer: 1e8 }).toString();
const bases = {};
const base = (r) => (bases[r] ??= git(r, ['rev-list', '-1', '--before=2026-12-01 23:59', 'HEAD']).trim());
const added = (r, f) => git(r, ['diff', '--diff-filter=A', '--name-only', base(r), 'HEAD', '--', f]).trim() !== '';
const plusLines = (r, f) => git(r, ['diff', base(r), 'HEAD', '--', f]).split('\n').filter((l) => l.startsWith('+') && !l.startsWith('+++'));
const unxml = (s) => s.replace(/&quot;/g, '"').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&#39;/g, "'");
const esc = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

// Kết quả lần chạy, theo file
const runs = {};
const put = (repo, file, name, status) => ((runs[repo + ':' + file] ??= []).push({ name, status }));
for (const [repo, json, root] of [['fe', 'fe-vitest.json', 'fe'], ['mobile', 'mobile-jest.json', 'mobile']]) {
  const j = JSON.parse(fs.readFileSync(`${B}/${json}`, 'utf8'));
  for (const t of j.testResults) {
    const rel = p.relative(`${B}/${root}`, t.name).split(p.sep).join('/');
    for (const a of t.assertionResults) put(repo, rel, a.title, a.status);
  }
}
const sd = `${B}/be/LoadMasterService/target/surefire-reports`;
for (const x of fs.readdirSync(sd).filter((x) => x.startsWith('TEST-'))) {
  const s = fs.readFileSync(p.join(sd, x), 'utf8');
  const rel = 'LoadMasterService/src/test/java/' + x.slice(5, -4).split('$')[0].replace(/\./g, '/') + '.java';
  for (const m of s.matchAll(/<testcase name="([^"]*)" classname="[^"]*"[^>]*?(\/>|>([\s\S]*?)<\/testcase>)/g))
    put('be', rel, unxml(m[1]), /<skipped/.test(m[3] || '') ? 'skipped' : /<failure|<error/.test(m[3] || '') ? 'failed' : 'passed');
}
const py = fs.readFileSync(`${B}/py-junit.xml`, 'utf8');
for (const m of py.matchAll(/<testcase classname="([^"]*)" name="([^"]*)"[^>]*?(\/>|>([\s\S]*?)<\/testcase>)/g)) {
  const mod = m[1].split('.');
  let rel = m[1];
  for (let i = mod.length; i > 0; i--) {
    const c = 'OptimizeService/' + mod.slice(0, i).join('/') + '.py';
    if (fs.existsSync(`${B}/be/${c}`)) { rel = c; break; }
  }
  put('be', rel, unxml(m[2]), /<skipped/.test(m[4] || '') ? 'skipped' : /<failure|<error/.test(m[4] || '') ? 'failed' : 'passed');
}

// Tiêu đề test mới thêm trong một file đã có, đổi thành mẫu khớp tên trong lần chạy
function newMatchers(repo, file) {
  const ms = [];
  for (const l of plusLines(repo, file)) {
    let m = l.match(/^\+\s*(?:it|test)(?:\.each\([^)]*\))?\(\s*(['"`])(.*?)\1/);
    if (m) {
      const parts = m[2].split(/%[sdifjo#]|\$\{[^}]*\}|\$[a-zA-Z]+/).map(esc);
      ms.push(new RegExp('^' + parts.join('.*') + '$'));
      continue;
    }
    m = l.match(/^\+\s*(?:async\s+)?def\s+(test_\w+)\s*\(/) || l.match(/^\+\s*(?:public\s+)?void\s+(\w+)\s*\(/);
    if (m) ms.push(new RegExp('^' + esc(m[1]) + '(\\b|\\[|\\()'));
  }
  return ms;
}

const ROWS = JSON.parse(fs.readFileSync(p.join(__dirname, 'rows-map.json'), 'utf8'));
const result = [];
for (const row of ROWS) {
  const tests = [];
  for (const [repo, file] of row.files) {
    const all = runs[repo + ':' + file] ?? [];
    if (all.length === 0) console.error('KHÔNG CÓ KẾT QUẢ', repo, file);
    const isNew = added(repo, file);
    const ms = isNew ? null : newMatchers(repo, file);
    for (const t of all) if (isNew || ms.some((r) => r.test(t.name))) tests.push({ repo, file, ...t });
  }
  result.push({ ...row, tests });
  const st = tests.reduce((a, t) => ((a[t.status] = (a[t.status] || 0) + 1), a), {});
  console.log(row.code, tests.length, JSON.stringify(st));
}
fs.writeFileSync(p.join(__dirname, 'rows-tests.json'), JSON.stringify(result, null, 1));
