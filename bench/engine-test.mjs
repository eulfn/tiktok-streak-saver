// Runs the shipped (old) and new automation scripts against mock.html in headless Chrome.
// Virtual time makes a 3-hour run finish in seconds. Usage: CHROME=chromium node bench/engine-test.mjs [--old]
import { execFile } from 'node:child_process';
import { readFileSync, writeFileSync, mkdtempSync, existsSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';

const here = dirname(fileURLToPath(import.meta.url));
const chrome = process.env.CHROME || 'google-chrome';
const mock = readFileSync(join(here, 'mock.html'), 'utf8');
const engine = readFileSync(join(here, '../app/src/main/assets/engine.js'), 'utf8');
const oldPath = join(here, 'legacy_automation.js');
const work = mkdtempSync(join(tmpdir(), 'feener-'));

const newDriver = (job) => `${engine}
;(() => { const out = { results: {}, learned: {}, logs: [], gap: 0 }, t0 = performance.now(); let last = t0;
  const done = () => { out.ms = Math.round(performance.now() - t0); out.opened = mock.opened.length; out.sent = mock.sent; report(out); };
  feenerRun(${JSON.stringify(job)}, (m) => {
    out.gap = Math.max(out.gap, performance.now() - last); last = performance.now();
    if (m.t === 'result') out.results[m.key] = m.status + (m.error ? ': ' + m.error : '');
    if (m.t === 'learn') out.learned[m.id] = m.user;
    if (m.t === 'renamed') out.renamed = m;
    if (m.t === 'log') out.logs.push(m.m);
    if (m.t === 'done') { out.done = m; done(); }
  }).catch((e) => { out.crash = String(e.stack); done(); }); })();`;

// Mirrors StreakService.cs: 3 s after load, 3 s between friends, up to 4 attempts, stop on first failure.
const oldDriver = (job) => {
  const js = readFileSync(oldPath, 'utf8');
  return `const base = ${JSON.stringify(js)}, targets = ${JSON.stringify(job.targets)}; let i = 0, tries = 0;
  const out = { results: {} }, t0 = performance.now();
  const end = () => { out.ms = Math.round(performance.now() - t0); out.opened = mock.opened.length; out.sent = mock.sent; report(out); };
  const go = () => { if (i >= targets.length) return end(); const t = targets[i];
    (0, eval)(base.replace('[UserName]', t.name).replace('[Message]', t.message).replace('[IsGroup]', String(t.group))); };
  window.StreakApp = { log() {}, onMessageSent(user, ok, error) {
    if (!ok && ++tries < 4 && error !== 'User not found in chat list') return void setTimeout(go, 3000);
    out.results[targets[i].key] = ok ? 'sent' : 'error: ' + error; tries = 0; i++;
    if (!ok) return void setTimeout(end, 3000);
    setTimeout(go, 3000); } };
  setTimeout(go, 3000);`;
};

let n = 0;
function run(driver, query, job) {
  const file = join(work, `${n++}.html`);
  const report = `window.report = (o) => { const p = document.createElement('pre'); p.id = 'result'; p.textContent = 'RESULT' + btoa(unescape(encodeURIComponent(JSON.stringify(o)))) + 'END'; document.body.appendChild(p); };`;
  writeFileSync(file, `${mock}<script>${report}</script><script>${driver(job).replaceAll('</script', '<\\/script')}</script>`);
  return new Promise((resolve, reject) => execFile(chrome, ['--headless', '--no-sandbox', '--disable-gpu', '--window-size=1920,1080',
    `--user-data-dir=${file}.profile`, '--virtual-time-budget=20000000', '--dump-dom', `file://${file}?${query}`],
    { maxBuffer: 1 << 26, timeout: 110000 }, (err, stdout) => {
      const m = stdout.match(/RESULT([A-Za-z0-9+/=]+)END/);
      m ? resolve(JSON.parse(Buffer.from(m[1], 'base64').toString('utf8'))) : reject(new Error(`no result for ${query}: ${err ? err.message.slice(0, 300) : stdout.slice(-300)}`));
    }));
}

const dm = (i, message = 'Streak') => ({ key: 'user_' + i, name: 'user_' + i, group: false, message });
const grp = (i, name = 'Group ' + i) => ({ key: 'g' + i, name, group: true, message: 'Streak' });
const spread = (count, chats) => Array.from({ length: count }, (_, k) => Math.floor(((k + 0.5) * chats) / count)).map((i) => dm(i % 10 === 9 ? i - 1 : i));
const job = (targets, extra = {}) => ({ targets, known: {}, paceMs: 3000, dryRun: false, ...extra });
const learnedFor = (chats) => Object.fromEntries(Array.from({ length: chats }, (_, i) => i).filter((i) => i % 10 !== 9).map((i) => ['0:1:' + i, 'user_' + i]));

const tests = {
  async 'sends to each target once and nobody else'() {
    const r = await run(newDriver, 'chats=60', job([dm(2), dm(35), grp(19), dm(58)]));
    assert.deepEqual(r.sent.map((s) => s.to).sort(), ['Group 19', 'user_2', 'user_35', 'user_58']);
  },
  async 'known chats are opened directly'() {
    const r = await run(newDriver, 'chats=60', job([dm(2), dm(35), dm(58)], { known: learnedFor(60) }));
    assert.equal(r.sent.length, 3); assert.equal(r.opened, 3); assert.deepEqual(r.learned, {});
  },
  async 'stale map never causes a wrong recipient'() {
    const r = await run(newDriver, 'chats=30&plain', job([dm(5)], { known: { 'Nick 3': 'user_5', 'Nick 5': 'user_3' } }));
    assert.deepEqual(r.sent.map((s) => s.to), ['user_5']);
  },
  async 'group name in a message preview is not a match'() {
    const r = await run(newDriver, 'chats=30&decoy=2', job([grp(9)]));
    assert.deepEqual(r.sent.map((s) => s.to), ['Group 9']);
  },
  async 'ambiguous partial group name is refused'() {
    const r = await run(newDriver, 'chats=40', job([grp(0, 'Group')]));
    assert.match(r.results.g0, /Several chats/); assert.equal(r.sent.length, 0);
  },
  async 'unique partial group name still works'() {
    const r = await run(newDriver, 'chats=30', job([grp(0, 'oup 19')]));
    assert.deepEqual(r.sent.map((s) => s.to), ['Group 19']);
  },
  async 'a missing friend does not block the others'() {
    const r = await run(newDriver, 'chats=20', job([{ key: 'ghost', name: 'ghost', group: false, message: 'x' }, dm(4), dm(12)]));
    assert.match(r.results.ghost, /^notfound/); assert.equal(r.sent.length, 2);
  },
  async 'rejected message is reported as failed, once'() {
    const r = await run(newDriver, 'chats=20&fail=user_4', job([dm(4), dm(6)]));
    assert.match(r.results.user_4, /rejected/); assert.equal(r.results.user_6, 'sent');
  },
  async 'lost confirmation is never reported as sent'() {
    const r = await run(newDriver, 'chats=20&send=60000', job([dm(4)]));
    assert.match(r.results.user_4, /^unconfirmed/);
  },
  async 'slow rendering never skips a chat'() {
    const r = await run(newDriver, 'chats=60&lag=900', job([dm(2), dm(28), dm(41), dm(58)]));
    assert.equal(r.sent.length, 4);
  },
  async 'nickname that is a prefix of another is not confused'() {
    const r = await run(newDriver, 'chats=20&open=900&plain', job([dm(10), dm(1)], { known: { 'Nick 10': 'user_10', 'Nick 1': 'user_1' } }));
    assert.deepEqual(r.sent.map((s) => s.to).sort(), ['user_1', 'user_10']);
    assert.deepEqual(r.learned, {});
  },
  async 'two friends with the same nickname both get their message'() {
    const r = await run(newDriver, 'chats=20&dup=3,7', job([dm(3), dm(7)]));
    assert.deepEqual(r.sent.map((s) => s.to).sort(), ['user_3', 'user_7']);
  },
  async 'a friend who changed their username is still found'() {
    const r = await run(newDriver, 'chats=20', job([{ ...dm(5), key: 'k', name: 'old_name' }], { known: { ...learnedFor(20), '0:1:5': 'old_name' } }));
    assert.deepEqual(r.sent.map((s) => s.to), ['user_5']); assert.equal(r.opened, 1); assert.equal(r.renamed.user, 'user_5');
  },
  async 'a friend who is gone does not make later runs open every chat'() {
    const r = await run(newDriver, 'chats=200', job([{ ...dm(0), key: 'ghost', name: 'ghost' }], { known: learnedFor(200) }));
    assert.match(r.results.ghost, /^notfound/); assert.ok(r.opened <= 40, r.opened + ' opened');
  },
  async 'groups are never opened while looking for a friend'() {
    const r = await run(newDriver, 'chats=30', job([dm(28)]));
    assert.equal(r.sent.length, 1); assert.equal(r.opened, 27);   // 0 to 28 without groups 9 and 19
  },
  async 'a message TikTok never acknowledges is not reported as sent'() {
    const r = await run(newDriver, 'chats=20&ack=60000', job([dm(4)]));
    assert.match(r.results.user_4, /^unconfirmed/);
  },
  async 'a message TikTok marks as received counts as sent'() {
    const r = await run(newDriver, 'chats=20&received', job([dm(4)]));
    assert.equal(r.results.user_4, 'sent');
  },
  async 'without page data the text-based checks still work'() {
    const r = await run(newDriver, 'chats=40&plain&fail=user_4', job([dm(4), dm(35), grp(19)]));
    assert.match(r.results.user_4, /rejected/); assert.deepEqual(r.sent.map((s) => s.to).sort(), ['Group 19', 'user_35']);
  },
  async 'chats that load late, above the current position, are found'() {
    const targets = [dm(0), dm(2), dm(35), dm(58), grp(19)];
    const [daily, first] = await Promise.all([run(newDriver, 'chats=60&grow=1000&names=1500', job(targets, { known: learnedFor(60) })), run(newDriver, 'chats=60&grow=1000&names=1500', job(targets))]);
    assert.equal(daily.sent.length, 5); assert.equal(daily.opened, 5); assert.equal(first.sent.length, 5);
  },
  async 'a list shorter than the screen works'() {
    const r = await run(newDriver, 'chats=4', job([dm(1), { ...dm(0), key: 'ghost', name: 'ghost' }], { known: { ...learnedFor(4), 'x': 'ghost' } }));
    assert.equal(r.results.user_1, 'sent'); assert.match(r.results.ghost, /^notfound/);
  },
  async 'known friends are messaged before TikTok has loaded the names'() {
    const r = await run(newDriver, 'chats=60&names=60000', job([dm(2), dm(35), dm(58)], { known: learnedFor(60) }));
    assert.deepEqual(r.sent.map((s) => s.to).sort(), ['user_2', 'user_35', 'user_58']); assert.equal(r.opened, 3); assert.ok(r.ms < 30000, r.ms + ' ms');
  },
  async 'without a name, a chat whose username does not match is left until the name is there'() {
    const r = await run(newDriver, 'chats=20&names=15000', job([{ ...dm(5), key: 'k', name: 'old_name' }, dm(7)], { known: { ...learnedFor(20), '0:1:5': 'old_name' } }));
    assert.deepEqual(r.sent.map((s) => s.to), ['user_7', 'user_5']); assert.equal(r.renamed.user, 'user_5');
  },
  async 'the app hears from the engine during a long search'() {
    const r = await run(newDriver, 'chats=350&grow=1500&names=1500', job([dm(348), { ...dm(0), key: 'ghost', name: 'ghost' }], { known: { ...learnedFor(350), 'x': 'ghost' } }));
    assert.equal(r.results.user_348, 'sent'); assert.match(r.results.ghost, /^notfound/); assert.ok(r.gap < 30000, r.gap + ' ms without a word');
  },
  async 'page that never loads ends with an error'() {
    const r = await run(newDriver, 'chats=20&silent', job([dm(4)]));
    assert.equal(r.done.error, 'nochats');
  },
  async 'dry run sends nothing'() {
    const r = await run(newDriver, 'chats=20', job([dm(4), dm(6)], { dryRun: true }));
    assert.equal(r.sent.length, 0); assert.equal(r.results.user_4, 'dry');
  },
  async 'quotes, newlines and emoji survive'() {
    const text = `it's "ok" \\ </script> 🔥`;
    const r = await run(newDriver, 'chats=10', job([dm(4, text)]));
    assert.equal(r.sent[0].text, text);
  },
};

let failedCount = 0;
const only = process.argv.includes('--bench') ? [] : Object.entries(tests);
await Promise.all([0, 1, 2].map(async (w) => {
  for (let k = w; k < only.length; k += 3) {
    const [name, fn] = only[k];
    try { await fn(); console.log('ok   ' + name); } catch (e) { failedCount++; console.log('FAIL ' + name + '\n     ' + e.message.split('\n').slice(0, 6).join('\n     ')); }
  }
}));

if (process.argv.includes('--bench')) {
  for (const [f, c] of [[5, 20], [20, 60], [50, 200]]) {
    const targets = spread(f, c);
    const [first, daily, old] = await Promise.all([
      run(newDriver, `chats=${c}`, job(targets)),
      run(newDriver, `chats=${c}`, job(targets, { known: learnedFor(c) })),
      existsSync(oldPath) ? run(oldDriver, `chats=${c}&over=30`, job(targets)).catch((e) => ({ ms: NaN, opened: NaN, sent: [], note: e.message })) : null,
    ]);
    const s = (r) => r ? `${(r.ms / 1000).toFixed(0)}s, ${r.opened} opened, ${r.sent.length} sent` : '-';
    console.log(`${f} friends / ${c} chats | old: ${s(old)} | new first run: ${s(first)} | new daily: ${s(daily)}${!old ? '' : old.sent.length < f ? ` | old run gave up after ${old.sent.length} of ${f}` : ` | ${(old.ms / daily.ms).toFixed(1)}x`}`);
    for (const [label, r] of [['first', first], ['daily', daily]]) if (r.sent.length !== f) {
      failedCount++;
      console.log(`  FAIL ${label}: ${r.crash || ''} ${JSON.stringify(r.done)} not sent: ${targets.filter((t) => r.results[t.key] !== 'sent').map((t) => t.key + '=' + r.results[t.key]).join('; ')}`);
      const wrong = Object.entries(r.learned).filter(([t, u]) => t.replace('Nick ', 'user_') !== u);
      if (wrong.length) console.log('  wrong map entries: ' + JSON.stringify(wrong));
    }
  }
}
rmSync(work, { recursive: true, force: true });
process.exit(failedCount ? 1 : 0);
