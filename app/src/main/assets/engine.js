// Drives tiktok.com/messages. Injected once per run; one shared pass over the chat list serves every target.
// job:  { targets: [{ key, name, group, message }], known: { title: username }, paceMs, dryRun }
// post: receives { t: 'log' | 'learn' | 'sending' | 'result' | 'done', ... }
window.feenerRun = async function (job, post) {
  const ROWS = ["[data-e2e*='dm-new-conversation-item']", "[data-e2e*='chat-list-item']", "[data-e2e*='chat-item-wrapper']"];
  const HEADER = '[data-e2e="chat-header"], [class*="ChatHeader"], [class*="chatHeader"]';
  const TITLE = '[class*="InfoNickname"], [class*="Nickname"]';
  const COMPOSER = '[class*="DraftEditor-root"] [contenteditable="true"], div[contenteditable="true"][role="textbox"]';
  const SEND = '[data-e2e="message-send"], [data-e2e*="send"], [data-e2e*="Send"]';

  const $ = (s, root = document) => root.querySelector(s);
  const norm = (s) => (s || '').normalize('NFC').replace(/\s+/g, ' ').trim().toLowerCase();
  const squash = (s) => (s || '').replace(/\s+/g, '');
  const log = (m) => post({ t: 'log', m });
  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

  // Resolves with the first truthy value of test(), re-checked on every DOM change; null on timeout.
  const until = (test, ms) => new Promise((resolve) => {
    const first = test();
    if (first) return resolve(first);
    const finish = (v) => { observer.disconnect(); clearTimeout(timer); clearInterval(poll); resolve(v); };
    const poll = setInterval(() => { const v = test(); if (v) finish(v); }, 250);   // layout changes do not mutate the DOM
    const observer = new MutationObserver(() => { const v = test(); if (v) finish(v); });
    const timer = setTimeout(() => finish(test() || null), ms);
    observer.observe(document, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ['class', 'href'] });
  });

  const rows = () => {
    for (const s of ROWS) {
      const found = document.querySelectorAll(s);
      if (found.length) return [...found].sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
    }
    return [];
  };
  const titleOf = (row) => {
    const el = $(TITLE, row);
    return ((el ? el.textContent : (row.innerText || row.textContent).trim().split('\n')[0]) || '').trim();
  };
  let listEl = null;
  const scroller = () => {
    if (listEl && listEl.isConnected) return listEl;
    const up = [];
    for (let el = rows()[0]; el && el !== document.body; el = el.parentElement) if (el.scrollHeight > el.clientHeight + 10) up.push(el);
    return listEl = up.find((el) => /auto|scroll|overlay/.test(getComputedStyle(el).overflowY)) || up[0] || null;
  };
  const atEnd = () => { const l = scroller(); return !l || l.scrollTop + l.clientHeight >= l.scrollHeight - 2; };
  // True when rendered rows cover the visible part of the list, i.e. it has caught up with the last scroll.
  const settled = () => {
    const list = scroller(), all = rows();
    if (!list || !all.length) return all.length > 0;
    const box = list.getBoundingClientRect(), slack = 3 * all[0].offsetHeight;   // room for a list header or footer
    return all[0].getBoundingClientRect().top <= box.top + (list.scrollTop < 2 ? slack : 2) &&
      all.at(-1).getBoundingClientRect().bottom >= box.bottom - (atEnd() ? slack : 2);
  };
  const toTop = async () => { const l = scroller(); if (l && l.scrollTop) { l.scrollTop = 0; await until(settled, 5000); } };
  // Scrolls only as far as the last rendered row: however slow the page is, no chat can be skipped.
  const next = async (found) => {
    const last = rows().at(-1);
    if (last) last.scrollIntoView({ block: 'start', behavior: 'instant' });
    return until(() => settled() && found(), atEnd() ? 1500 : 5000);
  };
  const userIn = (el) => {
    const link = el && $('a[href*="/@"]', el);
    const m = link && link.getAttribute('href').match(/\/@([^/?#]+)/);
    return m ? decodeURIComponent(m[1]).toLowerCase() : '';
  };

  // Clicks a row and waits until the header shows that chat. Returns { user, group } or null.
  const openRow = async (row, title) => {
    const want = norm(title);
    const signature = () => { const h = $(HEADER); return h ? userIn(h) + '|' + norm(h.textContent) : ''; };
    const before = signature();
    const shows = () => { const h = $(HEADER); return h && norm(h.textContent).includes(want) ? h : null; };
    row.click();
    // "Nick 1" is also part of "Nick 10", so an unchanged header only counts once it has had time to update.
    const header = await until(() => signature() !== before && shows(), before.includes(want) ? 1500 : 5000) || shows();
    if (!header) return null;
    const user = userIn(header);
    return { user, group: !user };
  };

  const clear = (box) => {
    box.focus();
    document.execCommand('selectAll');
    document.execCommand('delete');
  };
  const draftEditor = (box) => {
    const key = Object.keys(box).find((k) => k.startsWith('__reactFiber$') || k.startsWith('__reactInternalInstance$'));
    for (let f = key && box[key]; f; f = f.return) if (f.stateNode && f.stateNode.editor && f.stateNode._onPaste) return f.stateNode;
    return null;
  };
  const type = async (box, text) => {
    if (squash(box.textContent)) clear(box);
    const editor = draftEditor(box);
    if (editor) {
      const data = new DataTransfer();
      data.setData('text/plain', text);
      editor.focus();
      editor._onPaste(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: data }));
    } else {
      box.focus();
      document.execCommand('insertText', false, text);
    }
    return until(() => squash(box.textContent) === squash(text), 2000);
  };

  // Newest-first list of message bubbles holding exactly this text.
  const bubbles = (text) => [...document.querySelectorAll('[data-e2e="chat-item"], [data-e2e*="message-item"]')]
    .filter((b) => squash(b.textContent).includes(squash(text)));
  const failed = (b) => /fail|error/i.test(b.className) || !!$('[class*="Fail"], [class*="fail"], [class*="Error"]', b);

  // The caller has already verified the header.
  const deliver = async (target, stillOpen) => {
    const box = await until(() => $(COMPOSER), 5000);
    if (!box) return ['error', 'Message box not found'];
    if (!(await type(box, target.message))) { clear(box); return ['error', 'Could not type the message']; }
    if (job.dryRun) { clear(box); return ['dry', '']; }

    const button = $(SEND);
    if (!button) { clear(box); return ['error', 'Send button not found']; }
    if (!stillOpen()) { clear(box); return ['error', 'Chat changed before sending']; }
    const before = new Set(bubbles(target.message));
    post({ t: 'sending', key: target.key });   // lets the app know not to retry if the page dies now
    button.click();
    // Past this point the message may be out, so nothing below may lead to a resend.
    const added = await until(() => bubbles(target.message).find((b) => !before.has(b)), 8000);
    if (!added) return ['unconfirmed', 'TikTok did not confirm the message'];
    await until(() => failed(added), 700);
    return failed(added) ? ['error', 'TikTok rejected the message'] : ['sent', ''];
  };

  // ── Run ──
  if (/\/login/.test(location.pathname)) return post({ t: 'done', error: 'login' });
  const captcha = () => $('#captcha-verify-container, [class*="captcha-verify"], [class*="captcha_verify"]');
  await until(() => rows().length || captcha() || /\/login/.test(location.pathname), 25000);
  if (!rows().length) return post({ t: 'done', error: captcha() ? 'captcha' : /\/login/.test(location.pathname) ? 'login' : 'nochats' });

  const known = Object.assign({}, job.known);
  const pending = new Map(job.targets.map((t) => [t.key, t]));
  const seenTitles = new Set();   // opened this run
  let lastSend = 0, opened = 0;

  const match = (chat, title) => [...pending.values()].find((t) =>
    t.group ? chat.group && norm(t.name) === norm(title) : !chat.group && norm(t.name) === chat.user);

  const handle = async (row, title, pick) => {
    const chat = await openRow(row, title);
    opened++;
    seenTitles.add(title);
    if (!chat) { log('Chat did not open in time'); return; }
    if (chat.user && known[title] !== chat.user) { known[title] = chat.user; post({ t: 'learn', title, user: chat.user }); }
    const target = pick ? (chat.group ? pick : null) : match(chat, title);
    if (!target) return;
    await sleep(Math.max(0, lastSend + job.paceMs - Date.now()));
    const stillOpen = () => { const h = $(HEADER); return !!h && userIn(h) === chat.user && norm(h.textContent).includes(norm(title)); };
    const [status, error] = stillOpen() ? await deliver(target, stillOpen) : ['error', 'Chat changed before sending'];
    lastSend = Date.now();
    pending.delete(target.key);
    post({ t: 'result', key: target.key, status, error });
  };

  // Walks the whole list once, opening only rows that want() accepts.
  const walk = async (want) => {
    await toTop();
    const passed = new Set();
    const unseen = () => rows().find((r) => !passed.has(titleOf(r)));
    while (pending.size) {
      const row = unseen();
      if (!row) { if (await next(unseen)) continue; break; }
      const title = titleOf(row);
      passed.add(title);
      if (title && !seenTitles.has(title) && want(title)) await handle(row, title);
    }
    return passed;
  };

  const wantsGroup = (title) => [...pending.values()].some((t) => t.group && norm(t.name) === norm(title));
  const wantsUser = (title) => [...pending.values()].some((t) => !t.group && norm(t.name) === known[title]);
  const dmPending = () => [...pending.values()].some((t) => !t.group);

  // 1: rows already known to belong to a target. 2: rows never identified. 3: everything not opened yet.
  let titles = await walk((title) => wantsGroup(title) || wantsUser(title));
  if (dmPending()) await walk((title) => !known[title]);
  if (dmPending()) await walk(() => true);

  // Older versions accepted part of a group's name. Honour that only when it is unambiguous.
  for (const t of [...pending.values()].filter((t) => t.group)) {
    const hits = [...titles].filter((title) => !known[title] && norm(title).includes(norm(t.name)));
    if (hits.length > 1) {
      pending.delete(t.key);
      post({ t: 'result', key: t.key, status: 'error', error: 'Several chats match this group name; enter the full name' });
    } else if (hits.length === 1) {
      const row = () => rows().find((r) => titleOf(r) === hits[0]);
      await toTop();
      while (!row() && !atEnd()) if (!(await next(() => true))) break;
      if (row()) await handle(row(), hits[0], t);
    }
  }

  for (const t of pending.values()) post({ t: 'result', key: t.key, status: 'notfound', error: 'User not found in chat list' });
  log('Opened ' + opened + ' chats');
  post({ t: 'done', opened });
};
