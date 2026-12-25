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
  const done = () => { out.ms = Math.round(performance.now() - t0); out.opened = mock.opened.length; out.sent = mock.sent; out.pulls = mock.pulls; report(out); };
  feenerRun(${JSON.stringify(job)}, (m) => {
    out.gap = Math.max(out.gap, performance.now() - last); last = performance.now();
    if (m.t === 'result') out.results[m.key] = m.status + (m.error ? ': ' + m.error : '');
    if (m.t === 'learn') out.learned[m.id] = m.user;
    if (m.t === 'renamed') out.renamed = m;
    if (m.t === 'next') (out.next ||= []).push(m.key + ' then ' + m.after);
    if (m.t === 'log') out.logs.push(m.m);
    if (m.t === 'streak') (out.streaks ||= {})[m.name] = m;
    if (m.t === 'faces') out.faces = m.urls;
    if (m.t === 'group') (out.groups ||= {})[m.key] = m.id;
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

let n = 0, mode = '', free = 4;   // pages open at the same time
const waiting = [];
async function run(...page) {
  if (free) free--; else await new Promise((go) => waiting.push(go));
  try { return await open(...page); } finally { const go = waiting.shift(); go ? go() : free++; }
}
function open(driver, query, job) {
  const file = join(work, `${n++}.html`);
  const report = `window.report = (o) => { const p = document.createElement('pre'); p.id = 'result'; p.textContent = 'RESULT' + btoa(unescape(encodeURIComponent(JSON.stringify(o)))) + 'END'; document.body.appendChild(p); };`;
  writeFileSync(file, `${mock}<script>${report}</script><script>${driver(job).replaceAll('</script', '<\\/script')}</script>`);
  return new Promise((resolve, reject) => execFile(chrome, ['--headless', '--no-sandbox', '--disable-gpu', '--window-size=1920,1080',
    `--user-data-dir=${file}.profile`, '--virtual-time-budget=20000000', '--dump-dom', `file://${file}?${query}${mode}`],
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

const today = () => { const d = new Date(); return Math.floor(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / 864e5); };
const scan = (chats, known = {}) => run(newDriver, 'chats=30&streaks=' + encodeURIComponent(Object.entries(chats).map(([i, h]) => i + '=' + h).join(';')), job([], { scan: known }));
// '111 +1': 111 days up to yesterday, and today already counts too
const brief = (r) => Object.fromEntries(Object.entries(r.streaks || {}).map(([k, s]) => [k, (s.n ?? '?') + (s.day < today() && (s.group ? s.me || s.them : s.me && s.them) && s.n !== null ? ' +1' : '')]));

const tests = {
  async 'sends to each target once and nobody else'() {
    const r = await run(newDriver, 'chats=60', job([dm(2), dm(35), grp(19), dm(58)]));
    assert.deepEqual(r.sent.map((s) => s.to).sort(), ['Group 19', 'user_2', 'user_35', 'user_58']);
  },
  async 'known chats are opened directly'() {
    const r = await run(newDriver, 'chats=60', job([dm(2), dm(35), dm(58)], { known: learnedFor(60) }));
    assert.equal(r.sent.length, 3); assert.equal(r.opened, 3); assert.deepEqual(r.learned, {});
    assert.ok(r.ms > 7000 && r.ms < 10000, r.ms + ' ms');   // 3 s apart, to protect the account, and done right after the last one
  },
  async 'the app is told who is next'() {
    const r = await run(newDriver, 'chats=60', job([dm(12), dm(2), dm(5)], { known: learnedFor(60) }));
    assert.deepEqual(r.next, ['user_2 then user_5', 'user_5 then user_12', 'user_12 then ']);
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
    assert.match(r.results.ghost, /^notfound/); assert.equal(r.sent.length, 2); assert.equal(r.opened, mode ? 18 : 2);   // nobody else's chat, unless the list gives no usernames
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
    for (const known of [{}, learnedFor(20)]) {   // known chats are opened right after each other, while the page still shows the first
      const r = await run(newDriver, 'chats=20&dup=3,7', job([dm(3), dm(7)], { known }));
      assert.deepEqual(r.sent.map((s) => s.to).sort(), ['user_3', 'user_7']);
    }
  },
  async 'a username is not mixed up with a group or a nickname of the same name'() {
    const person = (key, name) => ({ key, name, group: false, message: 'x' });
    const r = await run(newDriver, 'chats=20', job([person('a', 'Group 9'), person('b', 'Nick 5'), grp(9)]));
    assert.deepEqual(r.sent.map((s) => s.to + ': ' + s.text), ['Group 9: Streak']);
    assert.match(r.results.a, /^notfound/); assert.match(r.results.b, /^notfound/);
  },
  async 'nothing is sent when another chat opens during typing'() {
    const r = await run(newDriver, 'chats=20&jump', job([dm(4)]));
    assert.match(r.results.user_4, /Chat changed/); assert.equal(r.sent.length, 0);
  },
  async 'only the exact message is sent'() {
    const [draft, cut] = await Promise.all(['draft', 'cut=3'].map((q) => run(newDriver, 'chats=10&' + q, job([dm(4)]))));
    assert.equal(draft.sent[0].text, 'Streak'); assert.match(cut.results.user_4, /Could not type/); assert.equal(cut.sent.length, 0);
  },
  async 'the same text from the friend does not count as mine'() {
    const r = await run(newDriver, 'chats=20&send=60000&echo', job([dm(4)]));
    assert.match(r.results.user_4, /^unconfirmed/);
  },
  async 'a friend who changed their username is still found'() {
    const r = await run(newDriver, 'chats=20', job([{ ...dm(5), key: 'k', name: 'old_name' }], { known: { ...learnedFor(20), '0:1:5': 'old_name' } }));
    assert.deepEqual(r.sent.map((s) => s.to), ['user_5']); assert.equal(r.opened, 1); assert.equal(r.renamed.user, 'user_5');
  },
  async 'someone who took over the old username of a friend gets nothing'() {
    // The friend in chat 15 was user_5 before. Now somebody else has that name, further up in the list.
    for (const known of [{}, { '0:1:5': 'user_5' }]) for (const place of ['', '&streaks=' + encodeURIComponent('0=b bx3')]) {
      const r = await run(newDriver, 'chats=20' + place, job([{ key: 'k', chat: '0:1:15', name: 'user_5', group: false, message: 'x' }], { known }));
      assert.deepEqual(r.sent.map((s) => s.to), ['user_15']); assert.equal(r.renamed.user, 'user_15'); assert.equal(r.opened, 1);
    }
    // Both are on the list: each gets their own message.
    const both = await run(newDriver, 'chats=20', job([{ ...dm(5, 'new'), key: 'new' }, { ...dm(5, 'old'), key: 'old', chat: '0:1:15' }]));
    assert.deepEqual(both.sent.map((s) => s.to + ' ' + s.text).sort(), ['user_15 old', 'user_5 new']);
  },
  async 'a group that was renamed or left is not mixed up with one of a similar name'() {
    const group = (key, chat, name) => ({ key, chat, name, group: true, message: 'x' });
    const r = await run(newDriver, 'chats=30', job([group('renamed', '7:2:19', 'Group 9'), group('left', '7:2:99', 'Group 2')]));
    assert.deepEqual(r.sent.map((s) => s.to), ['Group 19']); assert.match(r.results.left, /^notfound/);
  },
  async 'where the chat ID is of no use, the name still finds the friend'() {
    const friend = { ...dm(5), chat: '0:7:5' };   // from another TikTok account; and a page that shows no IDs at all
    for (const q of ['chats=20', 'chats=20&plain']) assert.deepEqual((await run(newDriver, q, job([friend, { ...grp(9), chat: '7:9:9' }]))).sent.map((s) => s.to).sort(), ['Group 9', 'user_5']);
  },
  async 'a friend who is gone does not make later runs open every chat'() {
    const r = await run(newDriver, 'chats=200', job([{ ...dm(0), key: 'ghost', name: 'ghost' }], { known: learnedFor(200) }));
    assert.match(r.results.ghost, /^notfound/); assert.ok(r.opened <= (mode ? 40 : 0), r.opened + ' opened');
  },
  async 'groups are never opened while looking for a friend'() {
    const r = await run(newDriver, 'chats=30', job([dm(28)]));
    assert.equal(r.sent.length, 1); assert.equal(r.opened, mode ? 27 : 1);   // 0 to 28 without groups 9 and 19
  },
  async 'only chats that have no username in the list are opened to look for somebody'() {
    const r = await run(newDriver, 'chats=20&nousers=7', job([{ ...dm(0), key: 'ghost', name: 'ghost' }, dm(4)]));
    assert.equal(r.results.user_4, 'sent'); assert.match(r.results.ghost, /^notfound/); assert.equal(r.opened, 2);   // 4 and 7
  },
  async 'usernames that come later than the names are waited for'() {
    const r = await run(newDriver, 'chats=300&users=1500', job([dm(5), dm(12)]));
    assert.equal(r.sent.length, 2); if (!mode) { assert.equal(r.opened, 2); assert.ok(r.ms < 10000, r.ms + ' ms'); }
  },
  async 'a username in the list only counts next to the account number of that chat'() {
    const r = await run(newDriver, 'chats=20&mixed', job([dm(5)]));
    assert.deepEqual(r.sent.map((s) => s.to), ['user_5']); assert.equal(r.learned['0:1:5'], 'user_5');
  },
  async 'a chat that does not open is not reported as missing'() {
    const r = await run(newDriver, 'chats=20&open=60000', job([dm(5)], { known: mode ? learnedFor(20) : {} }));
    assert.match(r.results.user_5, /did not open/); assert.equal(r.sent.length, 0);
  },
  async 'a message TikTok never acknowledges is not reported as sent'() {
    const r = await run(newDriver, 'chats=20&ack=60000', job([dm(4)]));
    assert.match(r.results.user_4, /^unconfirmed/);
  },
  async 'a message that TikTok confirms late still counts as sent'() {
    const [shown, confirmed] = await Promise.all(['send=15000', 'ack=15000'].map((q) => run(newDriver, 'chats=20&' + q, job([dm(4)]))));
    assert.equal(shown.results.user_4, 'sent'); assert.equal(confirmed.results.user_4, 'sent');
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
    assert.equal(r.done.error, 'nochats'); assert.ok(r.logs.some((l) => /Parts:/.test(l)), r.logs.join(' | '));   // for the report
  },
  async 'a card TikTok writes in both names is not a message'() {
    const r = await scan({ 0: 'c bx2 b:goal/3 b', 1: 'm bx2 b:goal/3 b' });
    assert.deepEqual([r.streaks['Nick 0'].me, r.streaks['Nick 0'].them, r.streaks['Nick 1'].me], [false, false, true]);
  },
  async 'streaks are counted from the last note'() {
    const r = await scan({ 0: 'b bx11 b:goal/100 bx3', 1: 'b b b:back/50+end/50 - bx9', 2: 'm b b:few/30+end/42 m bx9', 3: 't bx4 b:goal/10' });
    assert.deepEqual(brief(r), { 'Nick 0': '111 +1', 'Nick 1': '51 +1', 'Nick 2': '43', 'Nick 3': '14' });
    assert.deepEqual([r.streaks['Nick 0'].user, r.streaks['Nick 3'].user], mode ? ['', ''] : ['user_0', 'user_3']);   // so the app sees that these are already on the list
    assert.deepEqual([r.streaks['Nick 2'].me, r.streaks['Nick 2'].them, r.streaks['Nick 3'].me, r.streaks['Nick 3'].them], [true, false, false, true]);
  },
  async 'a streak comes with the username, even when TikTok loads that later than the name'() {
    const r = await run(newDriver, 'chats=30&users=1500&streaks=' + encodeURIComponent('0=b bx11 b:goal/100 bx3'), job([], { scan: {} }));
    assert.equal(r.streaks['Nick 0'].user, mode ? '' : 'user_0'); assert.ok(r.ms < 8000, r.ms + ' ms');
    assert.deepEqual(r.logs.filter((l) => l.startsWith('No usernames')), mode ? ['No usernames in the list. Beside a name: id nickname'] : []);
  },
  async 'a day on which only one person wrote does not count'() {
    const r = await scan({ 0: 'b bx3 m bx2 b:goal/100' });
    assert.equal(brief(r)['Nick 0'], '105 +1');
  },
  async 'a streak without a note is found but has no number'() {
    const r = await scan({ 0: 'bx17:pet/3 - bx5', 1: 'b b - bx20', 2: '- - m bx20', 3: 'mx30' });
    assert.deepEqual(brief(r), { 'Nick 0': '?' });
  },
  async 'an ended streak is reported with the time left to restore it'() {
    const r = await scan({ 0: 'm:end/204 m bx30', 1: 't:gone/62 m bx9', 2: 'b b m:gone/40 bx9' }, { '0:1:1': { n: 62, day: today() - 2 }, '0:1:2': { n: 40, day: today() - 1, ended: true } });
    assert.equal(r.streaks['Nick 0'].ended, true); assert.equal(r.streaks['Nick 0'].n, 204); assert.ok(r.streaks['Nick 0'].till > Date.now());
    assert.equal(r.streaks['Nick 1'].ended, true); assert.equal(r.streaks['Nick 1'].till, 0);
    assert.equal(r.streaks['Nick 2'].ended, true);   // already known, and nothing new since
  },
  async 'someone who sent the last five messages alone is still found'() {
    const r = await scan({ 0: 'B - bx9', 1: 'B bx3 b:goal/10' });
    assert.deepEqual(brief(r), { 'Nick 1': '13 +1' });
  },
  async 'a group streak counts days on which anyone wrote'() {
    const r = await scan({ 9: 't tx19 -', 19: '- tx4 t:club/200 tx9', 29: 't t - tx5', 0: 'b:goal/3 bx2' });
    assert.deepEqual(brief(r), { 'Group 9': '19 +1', 'Group 19': '204', 'Nick 0': '3' });
  },
  async 'later scans only load what is new'() {
    const r = await scan({ 0: 'b b bx300 b:goal/3', 9: 't tx300' }, { '0:1:0': { n: 250, day: today() - 2 }, '7:2:9': { n: 88, day: today() - 1 } });
    assert.deepEqual(brief(r), { 'Nick 0': '251 +1', 'Group 9': '88 +1' }); assert.ok(r.pulls <= 2, r.pulls + ' loads');
  },
  async 'a later look does not take a streak for over because someone missed yesterday'() {
    const known = (n) => ({ n, day: today() - 1 });
    const r = await scan({ 0: 'm m Bx9', 1: 'm m:back/200 - - - Bx9', 2: 'm - - - - Bx9', 3: 'mx3 Bx9', 4: 'Mx7 Bx9', 9: '- - tx9' }, { '0:1:0': known(100), '0:1:1': known(200), '0:1:2': known(50), '0:1:3': known(60), '0:1:4': known(80), '7:2:9': known(70) });
    assert.deepEqual(['Nick 0', 'Nick 1', 'Nick 2', 'Nick 3', 'Nick 4', 'Group 9'].map((k) => r.streaks[k].idle), [2, 1, 4, 3, 4, 2]);   // the app takes more than 3 as over
  },
  async 'streaks are read without waiting for chats that have been quiet for long'() {
    const look = (chats, known = {}) => run(newDriver, 'chats=400&steps=600&streaks=' + encodeURIComponent(Object.entries(chats).map(([i, h]) => i + '=' + h).join(';')), job([], { scan: known }));
    const busy = Object.fromEntries(Array.from({ length: 30 }, (_, i) => [i, 'm - bx3']));   // more than the 25 chats that come at once
    const r = await look({ ...busy, 3: '-x40 b', 31: 'b bx3 b:goal/10' });
    assert.deepEqual(brief(r), { 'Nick 31': '13 +1' }); assert.ok(r.ms < 9000, r.ms + ' ms');       // loading all 400 takes 24 s
    const pinned = await look({ 26: 'b bx3 b:goal/10' });                                          // old chats first, as when they are pinned
    assert.deepEqual(brief(pinned), { 'Nick 26': '13 +1' });
    const after = await run(newDriver, 'chats=400&steps=600&streaks=' + encodeURIComponent('4=t bx9'), job([{ ...dm(4), chat: '0:1:4' }], { scan: { '0:1:4': { n: 30, day: today() - 1 } } }));
    assert.equal(after.results.user_4, 'sent'); assert.equal(after.streaks['Nick 4'].me, true); assert.ok(after.ms < 8000, after.ms + ' ms');
    const quiet = await look({ 90: '-x6 bx9' }, { '0:1:90': { n: 50, day: today() - 7 } });
    assert.deepEqual(Object.values(quiet.streaks).map((s) => s.idle), [4]);                        // a known one is waited for, or it would never end
  },
  async 'pictures come along with the streaks, and only missing ones are searched for'() {
    const goal = 'b bx9 b:goal/10', known = Object.fromEntries(['0:1:2', '0:1:45', '7:2:49'].map((id) => [id, { n: 20, day: today() - 1 }]));
    const look = (extra) => run(newDriver, 'chats=60&streaks=' + encodeURIComponent(`2=${goal};45=${goal};49=${goal}`), job([], extra));
    const missing = await look({ scan: known, bare: ['0:1:45', '7:2:49'] });
    for (const id of ['0:1:2', '0:1:45', '7:2:49']) assert.match(missing.faces[id], new RegExp('\\?' + id.split(':')[2] + '$'));
    const complete = await look({ scan: known, bare: [] });
    assert.ok(complete.faces['0:1:2'] && !('0:1:45' in complete.faces), 'scrolled although nothing was missing'); assert.ok(complete.ms < 2500, complete.ms + ' ms');
    const first = await run(newDriver, 'chats=60&streaks=' + encodeURIComponent('0=-x9 b;49=' + goal), job([], { scan: {} }));   // a new group
    assert.deepEqual(Object.keys(first.streaks), ['Group 49']); assert.ok(first.faces['7:2:49']);
    const sent = await run(newDriver, 'chats=60&streaks=' + encodeURIComponent('44=-x9 b;45=-x9 b'), job([dm(45)], { scan: {} }));   // no streak, but their row was passed
    assert.equal(sent.results.user_45, 'sent'); assert.ok(sent.faces['0:1:45']);
  },
  async 'the app hears when a friend it knows has changed their name'() {
    const goal = 'b bx9 b:goal/10', n = { n: 20, day: today() - 1 }, known = { '0:1:2': 'old_name', '0:1:45': 'user_45' };
    const look = (targets) => run(newDriver, 'chats=60&steps=100&streaks=' + encodeURIComponent(`2=${goal};45=${goal};9=t tx5`), job(targets, { scan: { '0:1:2': n, '0:1:45': n, '7:2:9': n }, known }));
    const short = await look([]);
    assert.deepEqual(Object.keys(short.streaks).sort(), ['', 'Group 9', 'Nick 2']);   // 45 is out of sight: no name, so the app keeps what it has
    assert.equal(short.streaks['Nick 2'].user, mode ? 'old_name' : 'user_2'); assert.deepEqual(short.learned, mode ? {} : { '0:1:2': 'user_2' });
    const sent = await look([{ ...dm(45), chat: '0:1:45' }]);
    assert.equal(sent.results.user_45, 'sent'); assert.ok(sent.streaks['Nick 45'], 'passed on the way, but not reported');
  },
  async 'an old group name is only given up when no group has it any more'() {
    const groups = [{ key: 'there', name: ' group  19' }, { key: 'gone', name: 'Group 5' }];
    const look = (q, extra = {}) => run(newDriver, 'chats=60' + q + '&steps=600', job([], { scan: {}, groups, ...extra }));
    const [all, slow, twice, unnamed, none] = await Promise.all([look(''), look('&steps=60000'), look('&dup=19,29'), look('&unnamed=39'), look('', { groups: [] })]);
    assert.deepEqual(all.groups, { there: '7:2:19', gone: '' });
    assert.deepEqual(slow.groups, undefined, 'judged before all chats were there'); assert.ok(slow.done && slow.gap < 30000, slow.gap + ' ms without a word');
    assert.deepEqual(twice.groups, { there: '', gone: '' }); assert.equal(unnamed.groups, undefined);
    assert.ok(none.ms < all.ms, 'waited for nothing');
    assert.equal((await look('&dup=19,29', { groups: [{ key: 'which', name: 'Same name' }] })).groups, undefined);
  },
  async 'a picture that comes after the name is waited for, but not forever'() {
    const goal = 'b bx9 b:goal/10', known = Object.fromEntries(['0:1:2', '0:1:3'].map((id) => [id, { n: 20, day: today() - 1 }]));
    const look = (late) => run(newDriver, 'chats=60&picture=' + late + '&streaks=' + encodeURIComponent(`2=${goal};3=${goal}`), job([], { scan: known, bare: Object.keys(known) }));
    const [later, never] = [await look('2:2500'), await look('2:99999')];
    assert.ok(later.faces['0:1:2'] && later.faces['0:1:3']);
    assert.ok(!never.faces['0:1:2'] && never.faces['0:1:3']); assert.ok(never.ms < 6000, never.ms + ' ms');
  },
  async 'several chats are read at the same time'() {
    const ids = [0, 1, 2, 3, 4, 5, 6, 7], r = await scan(Object.fromEntries(ids.map((i) => [i, 'b bx290 b:goal/3'])));
    assert.deepEqual(brief(r), Object.fromEntries(ids.map((i) => ['Nick ' + i, '293 +1']))); assert.ok(r.ms < 6000, r.ms + ' ms for ' + r.pulls + ' loads');
  },
  async 'a page without chat details still finishes the run'() {
    const r = await run(newDriver, 'chats=20', job([dm(4)], { scan: {} }));
    assert.equal(r.results.user_4, 'sent'); assert.equal(r.streaks, undefined); assert.ok(r.done);
  },
  async 'a found friend is messaged by chat ID, without knowing the username'() {
    const r = await run(newDriver, 'chats=60', job([{ key: 'k', chat: '0:1:35', name: '', group: false, message: 'x' }]));
    assert.deepEqual(r.sent.map((s) => s.to), ['user_35']); assert.equal(r.opened, 1); assert.equal(r.learned['0:1:35'], 'user_35');
  },
  async 'someone who is on the list twice gets one message'() {
    const twice = [{ ...dm(35), key: 'typed' }, { key: 'found', chat: '0:1:35', name: '', group: false, message: 'Streak' }];
    for (const targets of [twice, [...twice].reverse()]) for (const known of [{}, { '0:1:35': 'user_35' }]) {
      const r = await run(newDriver, 'chats=60', job(targets, { known }));
      assert.deepEqual(r.sent.map((s) => s.to), ['user_35']); assert.deepEqual(r.results, { typed: 'sent', found: 'sent' });
    }
  },
  async 'a group is only messaged when nobody wrote today'() {
    const q = 'chats=30&streaks=' + encodeURIComponent('9=t tx5;19=- tx5');
    const r = await run(newDriver, q, job([9, 19].map((i) => ({ ...grp(i), chat: '7:2:' + i, ifQuiet: true }))));
    assert.deepEqual(r.sent.map((s) => s.to), ['Group 19']); assert.equal(r.results['g9'] ?? r.results['Group 9'], 'quiet');
  },
  async 'groups that are gone do not keep the app waiting without a word'() {
    const gone = [1, 2, 3].map((i) => ({ ...grp(i, 'Gone ' + i), chat: '7:2:90' + i, ifQuiet: true }));
    const r = await run(newDriver, 'chats=30&streaks=' + encodeURIComponent('19=- tx5'), job([...gone, { ...grp(19), chat: '7:2:19', ifQuiet: true }]));
    assert.ok(r.gap < 30000, r.gap + ' ms without a word'); assert.deepEqual(r.sent.map((s) => s.to), ['Group 19']); assert.match(r.results.g1, /^notfound/);
  },
  async 'one chat that cannot be loaded does not stop the look at the others'() {
    const r = await run(newDriver, 'chats=30&dead=1&streaks=' + encodeURIComponent('0=b bx3 b:goal/5;1=M M b;2=m b b:goal/7'), job([], { scan: {} }));
    assert.deepEqual(Object.keys(r.streaks || {}).sort(), ['Nick 0', 'Nick 2']); assert.ok(r.logs.some((l) => /^Read 2 streaks/.test(l)), r.logs.join(' | '));
  },
  async 'a captcha that comes after the chat list is not a changed page'() {
    const r = await run(newDriver, 'chats=20&blank&captcha=6000', job([dm(2), dm(4), dm(15)], { known: learnedFor(20) }));
    assert.equal(r.sent.length, 0); assert.equal(r.done.error, 'captcha');
  },
  async 'a header without any mark stops nobody'() {
    const r = await run(newDriver, 'chats=20&nohead', job([dm(2), dm(4), dm(15), grp(9)], { known: mode ? learnedFor(20) : {} }));
    assert.deepEqual(r.sent.map((s) => s.to).sort(), ['Group 9', 'user_15', 'user_2', 'user_4']); assert.equal(r.opened, 4);
    assert.deepEqual(r.learned, mode ? {} : { '0:1:2': 'user_2', '0:1:4': 'user_4', '0:1:15': 'user_15' }); assert.equal(r.done.error, undefined);
  },
  async 'a missing header does not make the app forget or invent usernames'() {
    const r = await run(newDriver, 'chats=20&nohead&nousers', job([{ ...dm(4), chat: '0:1:4' }, { ...dm(5), chat: '0:1:5' }], { known: { '0:1:4': 'user_4' } }));
    assert.equal(r.sent.length, 2); assert.deepEqual(r.learned, {}); assert.equal(r.renamed, undefined);
  },
  async 'where the ID and the name contradict each other, nothing is sent'() {
    const r = await run(newDriver, 'chats=20&wrongname', job([dm(4), grp(9)], { known: learnedFor(20) }));
    assert.equal(r.sent.length, 0); assert.match(r.results.user_4, /did not open/);
  },
  async 'nobody gets the message of somebody else while the page still shows the chat before'() {
    const people = [2, 4, 15].map((i) => ({ ...dm(i, 'for ' + i), chat: '0:1:' + i })), right = ['user_15 for 15', 'user_2 for 2', 'user_4 for 4'];
    await Promise.all(['', '&nohead', '&names=90000', '&names=90000&nohead'].flatMap((q) => [{}, learnedFor(20)].map(async (known) => {
      const r = await run(newDriver, 'chats=20&early&open=1400' + q, job(people, { known, paceMs: 0 }));
      assert.deepEqual(r.sent.map((s) => s.to + ' ' + s.text).sort(), right, q); assert.equal(r.renamed, undefined, q);
      for (const [id, user] of Object.entries(r.learned)) assert.equal(user, 'user_' + id.split(':')[2], q);
    })));
  },
  async 'a name that fits already before TikTok has switched is not trusted'() {
    const people = (...ids) => ids.map((i) => ({ ...dm(i, 'for ' + i), chat: '0:1:' + i }));
    const [same, part] = await Promise.all([['&dup=3,7', people(3, 7)], ['', people(10, 1)]].map(([q, list]) => run(newDriver, 'chats=20&early&open=1400&users=90000' + q, job(list, { paceMs: 0 }))));
    assert.deepEqual(same.sent.map((s) => s.to + ' ' + s.text).sort(), ['user_3 for 3', 'user_7 for 7']); assert.deepEqual(same.learned, { '0:1:3': 'user_3', '0:1:7': 'user_7' });
    assert.deepEqual(part.sent.map((s) => s.to + ' ' + s.text).sort(), ['user_1 for 1', 'user_10 for 10']); assert.equal(same.renamed, undefined);
  },
  async 'a chat ID further away from the message box is still found'() {
    const r = await run(newDriver, 'chats=20&nohead&deep=30&fail=user_4', job([dm(4), dm(6)], { known: learnedFor(20) }));
    assert.match(r.results.user_4, /rejected/); assert.equal(r.results.user_6, 'sent');
  },
  async 'when nothing can be recognised, the app hears it and the report names no names'() {
    await Promise.all(['blank', 'readonly', 'wrongname'].map(async (q) => {
      const r = await run(newDriver, 'chats=20&' + q, job([dm(2), dm(4), dm(15)], { known: learnedFor(20) }));
      assert.equal(r.done.error, 'changed', q); assert.equal(r.sent.length, 0); assert.ok(Object.values(r.results).every((x) => x.startsWith('error')), q); assert.ok(r.gap < 30000, r.gap + ' ms without a word');
      const line = r.logs.find((l) => l.startsWith('TikTok changed'));
      assert.match(line, q === 'wrongname' ? /ID readable.*message box 1/ : q === 'readonly' ? /ID readable.*message box 0/ : /ID not readable.*header 0.*message box 0/);
      assert.doesNotMatch(r.logs.join(), /Nick|user_|Group|Somebody|Streak|hello|\d:\d/);
    }));
  },
  async 'TikTok renames one part or all of them: every message arrives once, in the right chat, and the report says what was renamed'() {
    const said = { row: ['chat rows'], id: ['chat ID'], title: [], box: ['message box'], send: ['send button'], sent: ['sent message'] }, all = Object.keys(said).join(), full = [...new Set(Object.values(said).flat())];
    const cases = [...Object.entries(said).map(([part, l]) => ['&rename=' + part, l]), ['&rename=row,id', ['chat rows', 'chat ID']], ['&rename=' + all, full], ['&nohead&rename=' + all, full], ['&nohead&above&early&open=900&rename=' + all, full]];
    const people = [2, 14, 21, 38].map((i) => ({ ...dm(i, 'for ' + i), chat: '0:1:' + i })), group = { ...grp(29), chat: '7:2:29', message: 'for 29' };
    await Promise.all(cases.map(async ([q, expected]) => {
      const r = await run(newDriver, 'chats=40' + q, job([...people, group], { known: learnedFor(40), paceMs: 500 }));
      assert.deepEqual(r.sent.map((s) => s.id + ' ' + s.text).sort(), [2, 14, 21, 29, 38].map((i) => i + ' for ' + i).sort(), q); assert.ok(Object.values(r.results).every((x) => x === 'sent'), q + JSON.stringify(r.results));
      const log = r.logs.filter((l) => l.startsWith('TikTok renamed'));
      assert.deepEqual(log.map((l) => l.match(/the (.*), found/)[1]).sort(), [...expected].sort(), q); assert.doesNotMatch(r.logs.join(), /Nick|user_|Group \d|\d:\d/); assert.ok(r.gap < 30000);
    }));
  },
  async 'TikTok renames nothing: no spare way is used'() {
    const r = await run(newDriver, 'chats=40', job([dm(4), dm(38), grp(9)], { known: learnedFor(40) }));
    assert.equal(r.sent.length, 3); assert.equal(r.logs.filter((l) => /renamed/.test(l)).length, 0);
  },
  async 'TikTok renames the send button and it cannot be told apart: Enter sends, and if that does nothing, nobody gets anything twice'() {
    const people = [dm(2), dm(4), dm(15)], known = learnedFor(20);
    const [enter, none] = await Promise.all(['', '&noenter'].map((q) => run(newDriver, 'chats=20&always&rename=send' + q, job(people, { known }))));
    assert.deepEqual(enter.sent.map((s) => s.id).sort((a, b) => a - b), [2, 4, 15]); assert.ok(enter.logs.some((l) => /Enter key/.test(l)));
    assert.equal(none.sent.length, 0); assert.equal(none.done.error, 'changed'); assert.ok(Object.values(none.results).every((x) => /ignored/.test(x))); assert.ok(none.gap < 30000, none.gap + ' ms without a word');
  },
  async 'TikTok renames everything: another name in the header still stops the message when the names in the list are known'() {
    const r = await run(newDriver, 'chats=20&wrongname&rename=row,id,box,send,sent', job([dm(2), dm(4)], { known: learnedFor(20) }));
    assert.equal(r.sent.length, 0);
  },
  async 'TikTok renames everything and hides the chat IDs: nothing is sent'() {
    const r = await run(newDriver, 'chats=20&plain&rename=row,title,box,send,sent', job([dm(2), dm(4)], { known: learnedFor(20) }));
    assert.equal(r.sent.length, 0); assert.equal(r.done.error, 'nochats');
  },
  async 'TikTok renames everything: the streaks are read all the same'() {
    const history = { 0: 'b bx11 b:goal/100 bx3', 1: 'b b b:back/50+end/50 - bx9', 2: 'm b b:few/30+end/42 m bx9' };
    const query = (q) => run(newDriver, 'chats=30' + q + '&streaks=' + encodeURIComponent(Object.entries(history).map(([i, h]) => i + '=' + h).join(';')), job([], { scan: {} }));
    const [as, renamed] = await Promise.all(['', '&rename=row,id,title,box,send,sent'].map(query)), numbers = (r) => Object.values(r.streaks).map((s) => [s.id, s.n, s.day, s.ended]).sort();
    assert.ok(numbers(as).length >= 2); assert.deepEqual(numbers(renamed), numbers(as));
  },
  async 'a slow page or two closed chats are not taken for a changed page'() {
    const [slow, two] = await Promise.all([run(newDriver, 'chats=20&open=9000', job([dm(2), dm(4), dm(15)], { known: learnedFor(20) })), run(newDriver, 'chats=20&blank', job([dm(2), dm(4)], { known: learnedFor(20) }))]);
    for (const r of [slow, two]) { assert.equal(r.done.error, undefined); assert.match(r.results.user_4, /did not open/); }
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
const only = process.argv.includes('--bench') ? [] : Object.entries(tests).filter(([name]) => name.includes(process.argv[2] || ''));   // node engine-test.mjs streak
// Everything twice: with the usernames in the list, and as if TikTok had taken them out.
// PAGE=new or PAGE=old runs only one of the two, so that both can run at the same time.
for (mode of { new: [''], old: ['&nousers'] }[process.env.PAGE] || ['', '&nousers']) await Promise.all(only.map(async ([name, fn]) => {
  const t0 = Date.now();
  try { await fn(); console.log('ok   ' + name + ' (' + ((Date.now() - t0) / 1000).toFixed(0) + ' s)'); } catch (e) { failedCount++; console.log('FAIL ' + name + mode + '\n     ' + e.message.split('\n').slice(0, 6).join('\n     ')); }
}));
mode = '';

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
