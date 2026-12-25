// Drives tiktok.com/messages. Injected once per run; one shared pass over the chat list serves every target.
// job:  { targets: [{ key, chat, name, group, message, ifQuiet }], known: { chatId: username }, paceMs, dryRun, scan, bare }
//       ifQuiet: only send when nobody has written in that group today. scan: { chatId: { n, day } }, the last known streaks
//       bare: IDs of friends' chats the app has no picture for. groups: [{ key, name }], switched off and never found so far
// post: receives { t: 'alive' | 'log' | 'learn' | 'renamed' | 'next' | 'sending' | 'result' | 'streak' | 'scanned' | 'faces' | 'group' | 'done', ... }
window.feenerRun = async function (job, post) {
  const ROWS = ["[data-e2e*='dm-new-conversation-item']", "[data-e2e*='chat-list-item']", "[data-e2e*='chat-item-wrapper']"], LABELLED = ROWS.join();
  // Since 2026-12-24 TikTok's classes have no readable names, so there the friend's or group's name in the header stands for it.
  const HEADER = '[data-e2e="chat-header"], [class*="ChatHeader"], [class*="chatHeader"], [data-e2e="dm-new-chat-nickname"]';
  const USERNAME = '[data-e2e="chat-uniqueid"]';
  const TITLE = '[data-e2e="dm-new-conversation-nickname"], [class*="InfoNickname"], [class*="Nickname"]';
  const COMPOSER = '[class*="DraftEditor-root"] [contenteditable="true"], div[contenteditable="true"][role="textbox"]';
  const EDITABLE = '[contenteditable="true"]';
  const SEND = '[data-e2e="message-send"], [data-e2e*="send"], [data-e2e*="Send"]';
  const BUBBLE = '[data-e2e="dm-new-chat-item"], [data-e2e="chat-item"], [data-e2e*="message-item"]';

  const $ = (s, root = document) => root.querySelector(s);
  const norm = (s) => (s || '').normalize('NFC').replace(/\s+/g, ' ').trim().toLowerCase();
  const squash = (s) => (s || '').replace(/\s+/g, '');
  const log = (m) => post({ t: 'log', m });
  // TikTok may rename any part of its page. Each one that a message needs is then found by what it does, and the report says so.
  const spares = new Set();
  const spare = (part) => { if (!spares.has(part)) { spares.add(part); log('TikTok renamed the ' + part + ', found it another way'); } };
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

  // TikTok's own object behind an element, read from React's state: the chat it belongs to or the message it shows.
  // Every use has a fallback for when TikTok changes this.
  const fiber = (el) => { const k = el && Object.keys(el).find((k) => k.startsWith('__reactFiber$') || k.startsWith('__reactInternalInstance$')); return k ? el[k] : null; };
  const holding = (el, has, levels) => {
    for (let f = fiber(el), i = 0; f && i < levels; f = f.return, i++)
      for (let h = f.memoizedState; h && typeof h === 'object' && 'next' in h; h = h.next)
        for (const v of [h.memoizedState, h.memoizedState && h.memoizedState.current]) if (v && typeof v === 'object' && has(v)) return { v, at: f };
    return null;
  };
  const model = (...what) => { const h = holding(...what); return h && h.v; };
  const selfIn = (c) => String(c.ctx && c.ctx.option && c.ctx.option.userId);   // the user's own account number
  const isChat = (v) => 'isGroupChat' in v && 'id' in v;
  const chatOf = (el, levels = 25) => model(el, isChat, levels);
  const messageOf = (el) => model(el, (v) => 'flightStatus' in v && 'clientId' in v, 20);

  // Rows without their label: the outermost element of each chat, i.e. its parent belongs to another chat or to none.
  // On 2026-12-25 that gave exactly the 25 labelled rows of the real page, and the open chat, which is the one to write in.
  const unlabelled = () => {
    const found = new Map(), list = listEl && listEl.isConnected ? listEl : document.body;
    for (const el of list.querySelectorAll('div, li, a')) {
      const own = holding(el, isChat, 8), above = own && holding(el.parentElement, isChat, 9);
      if (own && !(above && (above.at === own.at || above.at.alternate === own.at)) && !found.has(own.v.id) && !$(EDITABLE, el)) found.set(own.v.id, el);
    }
    return [...found.values()];
  };
  let unnamed = false;   // looked for that way only when no labelled row came, because it is slow
  const rows = () => {
    let found = [];
    for (const s of [...ROWS, '[data-conv-id]']) if ((found = [...document.querySelectorAll(s)]).length) break;
    if (!found.length && unnamed) found = unlabelled();
    if (found.length && !found[0].matches(LABELLED)) spare('chat rows');
    return found.sort((a, b) => a.getBoundingClientRect().top - b.getBoundingClientRect().top);
  };
  const titleIn = (row) => $(TITLE, row) || [...row.querySelectorAll('*')].find((e) => !e.firstElementChild && e.textContent.trim());
  const titleOf = (row) => {
    const el = titleIn(row);
    return ((el ? el.textContent : (row.innerText || row.textContent).trim().split('\n')[0]) || '').trim();
  };
  // The conversation ID holds both accounts' permanent user IDs, so it survives nickname and username changes.
  const convOf = (row) => {
    if (row.dataset.convId) return row.dataset.convId;
    const c = chatOf(row, 8);
    if (c) spare('chat ID');
    return c ? String(c.id) : '';
  };
  const idOf = (row) => convOf(row) || titleOf(row);
  const isGroup = (row) => { const c = chatOf(row); return c ? !!c.isGroupChat : null; };   // null: unknown
  // Goes through what the page keeps beside a name, near things first, because the place differs between versions of the page.
  const beside = (row, has) => {
    for (const reach of [1, 3]) {
      const seen = new Set();
      const look = (v, depth) => {
        if (!v || typeof v !== 'object' || v instanceof Node || seen.has(v) || seen.size > 5000) return null;
        seen.add(v);
        try {
          if (has(v)) return v;
          if (depth) for (const x of Object.values(v)) { const hit = look(x, depth - 1); if (hit) return hit; }
        } catch { }   // some objects refuse to be read
        return null;
      };
      for (let f = fiber(titleIn(row)), i = 0; f && i < 12; f = f.return, i++) {
        let hit = look(f.memoizedProps, reach);
        for (let h = f.memoizedState; !hit && h && typeof h === 'object' && 'next' in h; h = h.next) hit = look(h.memoizedState, reach);
        if (hit) return hit;
      }
    }
    return null;
  };
  // The username behind a chat, from TikTok's own list, so that no chat has to be opened to find out. The account number
  // beside it must be the other one in the chat's ID, not the user's own. '' when the page does not say.
  const userOf = (row) => {
    const c = chatOf(row), self = c && c.instance ? selfIn(c.instance) : '', ids = convOf(row).split(':').filter((id) => id !== self);
    const u = c && !c.isGroupChat && beside(row, (v) => typeof v.uniqueId === 'string' && ids.includes(String(v.id)));
    return u ? u.uniqueId.toLowerCase() : '';
  };
  // The first usernames come a moment after the names. If none come, the report lists which fields there are beside a name
  // (? for an empty one), never what is in them.
  const usernames = async () => {
    const people = () => rows().filter((r) => isGroup(r) === false && titleOf(r));
    if (await until(() => people().every(userOf), 3000) || people().some(userOf)) return;
    const row = people()[0], fields = new Set();
    beside(row, (v) => {
      if (Object.values(v).includes(titleOf(row))) fields.add(Object.keys(v).filter((k) => /^[a-z]\w*$/i.test(k)).map((k) => k + (v[k] ? '' : '?')).join(' '));   // no account numbers
    });
    log('No usernames in the list. Beside a name: ' + ([...fields].filter(Boolean).join(' | ') || 'nothing'));
  };
  // Chat ID -> name, username and address of the profile picture, and when its row first had a name. The other two often come a moment later.
  const names = new Map(), users = new Map(), faces = {}, titled = {};
  const see = (row) => {
    const id = idOf(row), img = $('img', row);
    titled[id] = titled[id] || Date.now(); names.set(id, titleOf(row)); faces[id] = img && img.getAttribute('src') || faces[id] || '';
    if (!users.get(id)) users.set(id, userOf(row));
  };
  let listEl = null;
  const scroller = () => {
    if (listEl && listEl.isConnected) return listEl;
    for (let el = rows()[0]; el && el !== document.body; el = el.parentElement)
      if (el.scrollHeight > el.clientHeight + 10 && /auto|scroll|overlay/.test(getComputedStyle(el).overflowY)) return listEl = el;
    return null;   // the list is still shorter than the screen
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
    post({ t: 'alive' });   // a long search is not a dead page
    const last = rows().at(-1);
    if (last) last.scrollIntoView({ block: 'start', behavior: 'instant' });
    return until(() => settled() && (found() || !atEnd()), atEnd() ? 1500 : 5000);
  };
  // TikTok adds the chat list in steps for up to a minute, some chats above ones already shown and some before
  // their name. So the list counts as complete only after 5 s without growth, or 20 s if names are still missing.
  let size = 0, grew = Date.now(), nameless = false;
  const loading = () => {
    const l = scroller(), now = l ? l.scrollHeight : rows().length;
    if (now !== size) { size = now; grew = Date.now(); }
    return Date.now() - grew < (nameless ? 20000 : 5000);
  };
  const userIn = (el) => {
    const name = $(USERNAME);
    if (name) return name.textContent.trim().replace(/^@/, '').toLowerCase();
    const link = el && ($('a[href*="/@"]', el) || el.closest('a[href*="/@"]'));
    const m = link && link.getAttribute('href').match(/\/@([^/?#]+)/);
    return m ? decodeURIComponent(m[1]).toLowerCase() : '';
  };
  // The header, once there is a name in it.
  const header = () => { const h = $(HEADER); return h && h.textContent.trim() ? h : null; };
  // Without its label the message box is the place to type in that belongs to a chat, or the only one on the page.
  const composer = () => {
    const box = $(COMPOSER);
    if (box) return box;
    const all = [...document.querySelectorAll(EDITABLE)], other = all.find((e) => chatOf(e, 60)) || (all.length === 1 ? all[0] : null);
    if (other) spare('message box');
    return other;
  };
  // On 2026-12-25 the ID was 24 levels above the message box.
  const openChat = () => chatOf(composer(), 60) || chatOf($(HEADER), 60);
  // Whether the open chat is the given one: true, false, or null when the page does not say.
  const isOpen = (id) => { const c = openChat(); return c ? c.id === id : null; };
  // The ID decides. TikTok may rename the header, but one that shows another name contradicts the ID, and then nobody gets anything.
  // Only where the page gives no ID, the name has to do. A name read from a row without labels may be something else, like the
  // last message, so it cannot contradict.
  const shown = (id, title) => { const open = isOpen(id), h = header(); return open && !$(TITLE) || open !== false && (h && (title || open) ? norm(h.textContent).includes(norm(title)) : !!open); };

  // Clicks a row and waits until that chat is showing. Returns { user, group } or null.
  const openRow = async (row, id, title, group) => {
    const listed = userOf(row), signature = () => { const h = header(); return h ? userIn(h) + '|' + norm(h.textContent) : ''; };
    const before = signature();
    row.click();
    await until(() => isOpen(id) !== null || shown(id, title), 5000);
    if (isOpen(id) !== null) {
      // The ID is right within 0.1 s. The name follows up to 0.7 s later, and in the same moment TikTok replaces the message box.
      // Where the name cannot tell that this is over, a box that has stayed the same for 2 s does: there is no name, or it was the
      // same in the chat before.
      let box, since;
      const steady = () => { const b = composer(); if (b !== box) { box = b; since = Date.now(); } return !!b && Date.now() - since >= 2000; };
      const ready = () => { const h = header(); return h && title && signature() !== before ? true : h && !title && known[id] ? userIn(h) === known[id] : steady(); };
      if (!(await until(() => shown(id, title) && ready(), 7000))) return null;
    } else {
      // "Nick 1" is also part of "Nick 10", so an unchanged header only counts once it has had time to update.
      if (!title || !(await until(() => signature() !== before && shown(id, title), before.includes(norm(title)) ? 1500 : 5000) || shown(id, title))) return null;
    }
    const c = openChat();
    if (group === null && c) group = !!c.isGroupChat;
    const user = group ? '' : await until(() => userIn(header()), listed ? 0 : 3000) || listed;
    return { user, group: group === null ? !user : group };
  };

  // For the report when TikTok has changed its page: what is still found, and TikTok's own names for the parts of the page.
  // Only names made of letters and dashes, and nothing that is written in a chat.
  const marks = () => {
    const count = (s) => document.querySelectorAll(s).length;
    const parts = [...document.querySelectorAll('[data-e2e]')].filter((e) => !e.closest(LABELLED)).map((e) => e.dataset.e2e).filter((n) => /^[a-z-]+$/i.test(n));
    return 'ID ' + (openChat() ? '' : 'not ') + 'readable, header ' + count(HEADER) + ', username ' + count(USERNAME) + ', message box ' + count(COMPOSER) +
      ' of ' + count('[contenteditable="true"]') + ', send button ' + count(SEND) + ', messages ' + count(BUBBLE) + '. Parts: ' + [...new Set(parts)].slice(0, 40).join(' ');
  };

  const clear = (box) => {
    box.focus();
    document.execCommand('selectAll');
    document.execCommand('delete');
  };
  const draftEditor = (box) => {
    for (let f = fiber(box); f; f = f.return) if (f.stateNode && f.stateNode.editor && f.stateNode._onPaste) return f.stateNode;
    return null;
  };
  const type = async (box, text) => {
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

  const mine = (text) => {
    const says = (b) => squash(b.textContent).includes(squash(text)), labelled = document.querySelectorAll(BUBBLE);
    if (labelled.length) return [...labelled].filter((b) => { const m = messageOf(b); return (!m || m.isFromMe) && says(b); });
    const found = [...document.querySelectorAll('div, p, span')].filter((e) => says(e) && ![...e.children].some(says) && (messageOf(e) || {}).isFromMe);
    if (found.length) spare('sent message');
    return found;
  };
  const nameOf = (bubble) => { const m = messageOf(bubble); return m ? m.clientId : bubble; };
  const stateOf = (bubble) => {
    const m = bubble && messageOf(bubble);
    if (m) return m.isFailed || m.isRejected || m.isSelfVisible ? 'failed' : m.isSucceeded || m.isReceived ? 'sent' : 'sending';
    return bubble && (/fail|error/i.test(bubble.className) || $('[class*="Fail"], [class*="fail"], [class*="Error"]', bubble)) ? 'failed' : 'unknown';
  };

  // Buttons beside the message box. TikTok shows the one for sending only once there is text in the box.
  const buttons = (box) => {
    const at = box.getBoundingClientRect(), BUTTON = 'button, [role="button"], svg';
    return [...document.querySelectorAll(BUTTON)].filter((e) => {
      const r = e.getBoundingClientRect();
      return r.width && r.left >= at.left && Math.abs(r.top + r.bottom - at.top - at.bottom) < 120 && !e.parentElement.closest(BUTTON);
    });
  };
  let unsent = false;   // no labelled send button in this run, so no long wait for it in the next chat
  const press = (button, box) => button
    ? button.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }))   // an SVG has no click()
    : box.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));

  // The caller has already verified the header.
  const deliver = async (target, stillOpen) => {
    const box = await until(composer, 5000);
    if (!box) return ['error', 'Message box not found'];
    if (squash(box.textContent)) clear(box);
    let idle = buttons(box);
    if (!(await type(box, target.message))) { clear(box); return ['error', 'Could not type the message']; }
    let button = await until(() => $(SEND, $('[data-e2e="dm-new-chatbox"]') || document), unsent ? 300 : 2000);
    if (!button) {
      unsent = true;
      const fresh = () => buttons(box).filter((b) => !idle.includes(b));
      if (fresh().length !== 1) {   // the other buttons may have come late, so once more from an empty box
        clear(box); await sleep(300); idle = buttons(box);
        if (!(await type(box, target.message))) { clear(box); return ['error', 'Could not type the message']; }
        await until(() => fresh().length, 1000);
      }
      button = fresh().length === 1 ? fresh()[0] : null;   // still unclear: the Enter key sends too, and cannot hit a wrong button
      spare(button ? 'send button' : 'send button (Enter key)');
    }
    if (job.dryRun) { clear(box); return ['dry', '']; }
    if (!box.isConnected || !stillOpen()) { clear(box); return ['error', 'Chat changed before sending']; }
    const before = new Set(mine(target.message).map(nameOf));
    const added = () => mine(target.message).find((b) => !before.has(nameOf(b)));
    post({ t: 'sending', key: target.key });   // lets the app know not to retry if the page dies now
    press(button, box);
    // Past this point the message may be out, so nothing below may lead to a resend.
    // About 10 s after it opened, the page loses its live connection and needs 5 s to get it back. A message sent just then
    // was confirmed after 7 s on good Wi-Fi, so both waits are long. Together they stay below the app's 45 s of silence.
    const bubble = await until(added, 20000);
    if (!bubble) {
      // TikTok empties the box when it accepts a message, so text still in the open chat's box was never sent.
      if (box.isConnected && stillOpen() && squash(box.textContent) === squash(target.message)) { clear(box); return ['error', 'TikTok ignored the send button']; }
      return ['unconfirmed', 'TikTok did not confirm the message'];
    }
    await until(() => /sent|failed/.test(stateOf(added())), messageOf(bubble) ? 20000 : 700);
    const state = stateOf(added());
    if (state === 'failed') return ['error', 'TikTok rejected the message'];
    return state === 'sending' ? ['unconfirmed', 'TikTok did not confirm the message'] : ['sent', ''];
  };

  // ── Streaks ──
  // The website never shows streaks, but TikTok's own chat objects behind the list hold every message, including the
  // notes the phone app writes when a streak reaches a goal, ends or is restored. Between two notes the count goes up
  // by one for each day on which both people wrote; in a group, on which anyone wrote. Checked on 2026-12-23 against
  // 171 real notes: 151 exact, the rest 1 to 3 too low.
  const DAY = 864e5;
  const dayOf = (t) => { const d = new Date(t); return Math.floor(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / DAY); };
  const service = (name) => { for (const r of rows()) { const c = chatOf(r), i = c && c.instance; if (i && i.resolve) return i.resolve(name); } return null; };
  const allChats = () => { const m = service('conversationManager'); return m && m.conversations ? m.conversations.toArray() : []; };
  const messages = (c) => { const l = service('messageManager').getList(c.id); return [...(l && l.toArray ? l.toArray() : l || [])].sort((a, b) => b.createdAt - a.createdAt); };
  const groupChat = (c) => c.type === 2;
  // TikTok also writes cards in both people's names, each shown to only one of them, and it can hide a message from the
  // other person. Neither is a message that somebody got.
  const isNote = (m) => m.type === 1 || !!m.ext && !!(m.ext['s:visible'] || m.ext['s:invisible']);
  const mineIn = (c) => { const me = selfIn(c); return (m) => String(m.sender) === me; };

  // The newest note that settles the count: { day, kind: 'goal' | 'back' | 'end', n, till }. Newest first in, null if none.
  const verdict = (list) => {
    const read = (m) => {
      const kind = /milestone_(upgrade|unlock)|group_upgrade|interaction_unlock|egg_hatched/.test(m.scene) ? 'goal' : /recover/.test(m.scene) ? 'back' : /streak.*_end/.test(m.scene) ? 'end' : '';
      if (!kind || !/streak/.test(m.scene)) return null;
      const text = ((typeof m.content === 'string' ? m.content : JSON.stringify(m.content || '')) + JSON.stringify(m.ext || {})).replace(/\\+"/g, '"');
      const value = (k) => Number((text.match(new RegExp('streak_badge_' + k + '"?\\s*:\\s*"?(\\d+)')) || [])[1]) || 0;
      return { day: dayOf(m.createdAt), kind, n: value(kind === 'goal' ? 'streak_level' : 'streak_num'), till: value('restorable_before') * 1000 };
    };
    const notes = list.filter(isNote).map(read).filter(Boolean), v = notes[0];
    // "Restored, but only a few restores left" has no number; the end note just before it does.
    if (v && !v.n && v.kind === 'back') v.n = (notes.slice(1).find((o) => o.kind === 'end') || {}).n || 0;
    return v && v.n ? v : null;
  };

  const older = async (c) => {
    post({ t: 'alive' });
    const before = messages(c).length, more = () => messages(c).length > before;
    await service('coreInstance').getMessagesByConversation({ conversation: c });   // what the page does when you scroll up
    await until(() => more() || c.hasMoreMessages === false, 1000);
    return more();
  };

  // Reads one chat back to the last known count or note, whichever is newer. deadline: when to give up.
  const review = async (c, base, today, deadline) => {
    const group = groupChat(c), wrote = new Map(), isMine = mineIn(c);
    let list, note, gap, idle, oldest, whole;
    const both = (d) => (wrote.get(d) || 0) >= (group ? 1 : 3);
    const seen = (d) => whole || d > oldest;     // the oldest day may be only half loaded
    for (let pulls = 0; ; pulls++) {
      list = messages(c); wrote.clear();
      for (const m of list) if (!isNote(m)) { const d = dayOf(m.createdAt); wrote.set(d, (wrote.get(d) || 0) | (isMine(m) ? 1 : 2)); }
      oldest = list.length ? dayOf(list.at(-1).createdAt) : today;
      whole = c.hasMoreMessages === false;
      const last = verdict(list);
      note = base && last && last.day <= base.day ? null : last;
      gap = today - 1;
      while (seen(gap) && both(gap)) gap--;
      // Days since the streak was last kept going; a goal or a restore counts too. The app takes more than 3 as over, so
      // even when the number is known, the messages must reach back to the last good day.
      const kept = (d) => both(d) || last && last.day === d;
      idle = 0;
      while (idle < 4 && seen(today - idle) && !kept(today - idle)) idle++;
      if ((idle > 3 || kept(today - idle)) && (note || whole || base && oldest <= base.day)) break;
      if (!base && seen(gap)) break;             // a missed day and no note since: no streak goes back further
      if (pulls >= (group ? 60 : 30) || Date.now() > deadline || !(await older(c)) && c.hasMoreMessages !== false) break;
    }
    const week = {};
    for (let d = today - 6; d <= today; d++) if (seen(d) || d === today) week[d] = wrote.get(d) || 0;
    const out = { id: c.id, group, me: !!((wrote.get(today) || 0) & 1), them: !!((wrote.get(today) || 0) & 2), idle, week, n: null, day: today - 1, more: false, ended: false, till: 0 };
    const from = note || base;
    if (note && note.kind === 'end' || !note && base && base.ended) return { ...out, ended: true, n: from.n, till: from.till || 0, day: from.day };
    if (from) {
      let n = from.n;
      if (n !== null) for (let d = from.day + 1; d < today; d++) if (both(d)) n++;
      return { ...out, n, day: Math.max(from.day, today - 1), more: !note && !!base.more };
    }
    const run = today - 1 - gap;
    // A private streak always leaves a note at 3 days, so without one the number stays unknown. Groups may have none.
    // shortcut: a group that wrote more than 60 loads can hold is shown as "run+", until TikTok's next note.
    return { ...out, n: group ? run : null, run: run + (both(today) ? 1 : 0), more: group && !seen(gap) };
  };

  // TikTok loads the chats in steps, the ones with the latest messages first, and with 351 chats that takes 20 s or more.
  // A running streak has messages from the last days, so after a whole step of chats that were quiet for longer, none is
  // left to come. The first step does not count: pinned chats are in it, however old. Known streaks are always waited for.
  const recentChats = async () => {
    const core = service('coreInstance'), came = new Set(), known = Object.keys(job.scan);
    const quiet = (c) => { const m = messages(c)[0]; return !!m && Date.now() - m.createdAt > 4 * DAY; };
    const enough = () => {
      const first = !came.size, step = allChats().filter((c) => !came.has(c.id));
      step.forEach((c) => came.add(c.id));
      return !core || core.isInitLoadDone !== false || !first && step.length > 0 && step.every(quiet) && known.every((id) => came.has(id));
    };
    for (let i = 0; i < 12 && !(await until(enough, 5000)); i++) post({ t: 'alive' });
  };

  // Four chats at a time, because reading one for the first time can take dozens of loads.
  const each = (list, read) => {
    const rest = [...list], work = async () => { while (rest.length) await read(rest.shift()); };
    return Promise.all([work(), work(), work(), work()]);
  };

  const scan = async () => {
    const began = Date.now(), deadline = began + (job.scanMs || 240000);
    if (!allChats().length) return log('This page does not show the chat details needed for streaks');
    await recentChats();
    const today = dayOf(Date.now()), fresh = (m) => Date.now() - m.createdAt < 2 * DAY;
    const picked = [];
    await each(allChats().filter((c) => !c.isStrangerConversation), async (c) => {
      const base = job.scan[c.id], isMine = mineIn(c);
      let recent = messages(c).filter((m) => !isNote(m) && fresh(m));
      // Five messages in a row from one person hide whether the other one wrote.
      if (!base && !groupChat(c) && recent.length > 4 && new Set(recent.map(isMine)).size < 2 && await older(c).catch(() => false)) recent = messages(c).filter((m) => !isNote(m) && fresh(m));
      const news = messages(c).some((m) => isNote(m) && fresh(m) && /streak/.test(m.scene));   // it may have ended just now
      if (base || news || (groupChat(c) ? recent.length : new Set(recent.map(isMine)).size > 1)) picked.push(c);
    });
    // Only rows on screen have a nickname and a picture, but chats with a streak are recent and so at the top of the list.
    // For the streaks it knows, the app has the name already, and gets the current one when the row happens to be there.
    const unknown = picked.filter((c) => !groupChat(c) && !job.scan[c.id]);
    const collect = () => rows().filter(titleOf).forEach(see);
    const search = async (found) => {
      const all = () => { collect(); return found(); };
      await toTop();
      for (let i = 1; i < 16; i++) {
        await until(() => all() || rows().every(titleOf), 2500);
        if (all()) return;
        i % 5 ? await next(all) : await toTop();
      }
    };
    collect();
    const titles = !unknown.length ? null : toTop().then(usernames).then(() => search(() => unknown.every((c) => names.has(c.id))));
    const shown = [];
    await each(picked.sort((a, b) => groupChat(a) - groupChat(b)), async (c) => {
      try {
        const r = await review(c, job.scan[c.id], today, deadline);
        if (!job.scan[c.id] && !r.ended && r.n === null && r.run < 3 || r.group && !job.scan[c.id] && r.run < 3 && r.n < 3) return;
        if (!job.scan[c.id]) await titles;
        shown.push(c.id);
        const user = users.get(c.id);
        if (user && known[c.id] !== user) { known[c.id] = user; post({ t: 'learn', id: c.id, user }); }
        post({ t: 'streak', name: (groupChat(c) ? c.coreInfo && c.coreInfo.name : names.get(c.id)) || '', user: users.get(c.id) || known[c.id] || '', ...r });
      } catch (e) { log('Could not read one chat: ' + e.message); }
    });
    log('Read ' + shown.length + ' streaks in ' + Math.round((Date.now() - began) / 1000) + ' s');
    post({ t: 'scanned', count: shown.length });
    const bare = shown.filter((id) => !job.scan[id] || (job.bare || []).includes(id));
    const lacking = () => { collect(); return bare.filter((id) => !faces[id] && !(titled[id] < Date.now() - 3000)); };   // after 3 s without one there is none
    if (lacking().length) {
      await titles;
      await until(() => lacking().every((id) => !titled[id]), 3500);   // in sight already, only the picture is late
      await search(() => !lacking().length);
    }
    const me = $('[data-e2e="nav-profile"] img');
    post({ t: 'faces', urls: { ...faces, me: me && me.getAttribute('src') || '' } });
  };

  // A group is known by its name only until its chat has been found. For those that are switched off nobody looks, so an old
  // name would stay on the user's list for good. All groups together tell whether one still has it. id: '' if none does.
  const oldNames = async () => {
    const core = service('coreInstance'), all = () => allChats().filter(groupChat), nameOf = (c) => norm(c.coreInfo && c.coreInfo.name);
    for (let i = 0; core && i < 12 && !(await until(() => core.isInitLoadDone === true, 5000)); i++) post({ t: 'alive' });
    if (!core || core.isInitLoadDone !== true || !all().length || !all().every(nameOf)) return;   // without all names nobody can say that one is gone
    for (const g of job.groups) {
      const same = all().filter((c) => nameOf(c) === norm(g.name));
      if (same.length < 2) post({ t: 'group', key: g.key, id: same.length ? same[0].id : '' });
    }
  };

  // A group streak only needs somebody to write, so a group that is already active today is left alone.
  const skipActiveGroups = async () => {
    for (const t of [...pending.values()].filter((t) => t.ifQuiet)) {
      post({ t: 'alive' });
      const find = () => allChats().find((c) => groupChat(c) && (t.chat ? c.id === t.chat : norm(c.coreInfo && c.coreInfo.name) === norm(t.name)));
      const c = await until(find, 20000);
      if (!c || !messages(c).some((m) => !isNote(m) && dayOf(m.createdAt) === dayOf(Date.now()))) continue;
      pending.delete(t.key);
      post({ t: 'result', key: t.key, status: 'quiet', error: '' });
    }
  };

  // ── Run ──
  if (/\/login/.test(location.pathname)) return post({ t: 'done', error: 'login' });
  const captcha = () => $('#captcha-verify-container, [class*="captcha-verify"], [class*="captcha_verify"]');
  const ready = () => rows().length || captcha() || /\/login/.test(location.pathname);
  unnamed = !(await until(ready, 12000));   // the list takes 5 to 7 s on good Wi-Fi
  if (unnamed) await until(ready, 13000);
  log('Chat list ready after ' + Math.round(performance.now()) + ' ms');
  if (!rows().length) {
    const error = captcha() ? 'captcha' : /\/login/.test(location.pathname) ? 'login' : 'nochats';
    if (error === 'nochats') log('No chat list. ' + marks());
    return post({ t: 'done', error });
  }

  const known = Object.assign({}, job.known);
  const pending = new Map(job.targets.map((t) => [t.key, t]));
  const done = new Set();   // opened this run
  let lastSend = 0, opened = 0;
  let useless = 0, useful = 0, late = null, found = '';   // chats that could not be used and could be; whether the last one is there after all
  const target = (test) => [...pending.values()].find(test);
  const byChat = (id) => target((t) => t.chat && t.chat === id);
  // A chat ID is proof of who somebody is, so a name only counts for those without one: names change, and somebody else may
  // have taken over the old one. Only when the whole list has been searched for the ID in vain, the name has to do.
  let searched = false;
  const isNamed = (t, name, group) => t.group === group && (searched || !t.chat) && norm(t.name) === name;
  const named = (name, group = false) => name && target((t) => isNamed(t, name, group));

  const handle = async (row, pick) => {
    const id = idOf(row), title = titleOf(row), user = userOf(row), permanent = !!convOf(row);
    const t0 = Date.now();
    const chat = await openRow(row, id, title, isGroup(row));
    log('Opened chat ' + ++opened + ' in ' + (Date.now() - t0) + ' ms');
    if (!chat && !title) return early.add(id);   // looked at again once its name is there
    done.add(id);
    if (!chat) {
      log('Chat did not open in time');
      useless++; late = () => shown(id, title); found = marks();
      // Not the same as "not found", which turns a friend off after three runs.
      const t = pick || byChat(id) || isGroup(row) !== false && named(norm(title), true) || permanent && named(known[id]) || named(user);
      if (t) { pending.delete(t.key); post({ t: 'result', key: t.key, status: 'error', error: 'Chat did not open' }); }
      return;
    }
    // A known chat ID is proof of who this is, even if the friend has changed their username since.
    let t = pick || byChat(id) || (chat.group ? named(norm(title), true)
      : permanent && named(known[id]) || named(chat.user));
    if (pick && !chat.group) t = null;
    if (!chat.group && known[id] !== chat.user && (chat.user || permanent && !(id in known) && header())) {
      if (t && permanent && norm(t.name) !== chat.user) post({ t: 'renamed', key: t.key, user: chat.user });
      known[id] = chat.user;
      post({ t: 'learn', id, user: chat.user });
    }
    if (!t) return useful++;
    const after = rows().map(knownFriend).find((o) => o && o !== t);   // a guess, only for the app's screen
    post({ t: 'next', key: t.key, after: after ? after.key : '' });
    await sleep(Math.max(0, lastSend + job.paceMs - Date.now()));
    // A username that is not there says nothing as long as the ID is right.
    const stillOpen = () => { const user = userIn(header()); return shown(id, title) && (chat.group || user === chat.user || !user && !!isOpen(id)); };
    const [status, error] = stillOpen() ? await deliver(t, stillOpen) : ['error', 'Chat changed before sending'];
    lastSend = Date.now();
    if (/not found|ignored/.test(error)) { useless++; late = null; found = marks(); } else useful++;
    // The same person may be on the list twice, once found and once typed in. One message is enough.
    const same = (o) => o.chat === id || !!chat.user && isNamed(o, chat.user, false);
    for (const o of [t, ...[...pending.values()].filter((o) => o !== t && same(o))]) {
      pending.delete(o.key);
      post({ t: 'result', key: o.key, status, error });
    }
  };

  // Names can take most of a minute to load. A friend's chat that is already known by its ID can be opened without:
  // openRow then insists on the exact chat ID, and on the username if it is known.
  const early = new Set();   // tried that way without success
  const knownFriend = (row) => { const id = convOf(row); return isGroup(row) === false && !early.has(id) && (byChat(id) || named(known[id]) || named(userOf(row))); };

  // Goes through the list from the top, opening only rows that want({ id, title, group, user }, position) accepts.
  // Repeats while the list is still loading and needed() says it could still hold someone.
  const walk = async (needed, want) => {
    const passed = new Map();
    const unseen = () => rows().find((r) => !passed.has(idOf(r)) && (titleOf(r) || knownFriend(r)));
    for (;;) {
      await toTop();
      nameless = false;
      while (pending.size) {
        const row = unseen();
        if (row) {
          const id = idOf(row), title = titleOf(row), group = isGroup(row), chat = { id, title, group, user: userOf(row) };
          passed.set(id, chat);
          if (title) see(row);
          if (!done.has(id) && want(chat, passed.size)) await handle(row);
          if (!title && !done.has(id)) passed.delete(id);
          continue;
        }
        nameless = nameless || rows().some((r) => !titleOf(r));
        if (!(await next(unseen))) break;
      }
      if (!needed() || !loading()) return passed;
      await sleep(500);
    }
  };
  const dmPending = () => target((t) => !t.group);

  await skipActiveGroups();

  const learned = new Set(Object.values(known));
  if (target((t) => !t.group && !t.chat && !learned.has(norm(t.name)))) await usernames();   // somebody can only be found by theirs
  // 1: chats that belong to a target: by their ID, or by a username learned earlier or given in the list.
  const wanted = (c) => byChat(c.id) || c.group !== false && named(norm(c.title), true) || c.group !== true && (named(known[c.id]) || named(c.user));
  const all = await walk(() => pending.size, wanted);
  searched = true;
  if ([...all.values()].some(wanted)) await walk(() => false, wanted);   // e.g. a list that was made with another TikTok account
  // Only where the list gives no username, chats have to be opened to find out. 2: those never identified.
  const unsure = [...all.values()].some((c) => c.group !== true && !c.user);
  if (unsure && dmPending()) await walk(dmPending, (c) => c.group !== true && (c.user ? named(c.user) : !(c.id in known)));
  // 3: a target may be a known chat under a new username. shortcut: checks only the 40 most recent chats, because
  // a friend who is gone for good would otherwise make every run open hundreds.
  if (unsure && dmPending()) await walk(dmPending, (c, position) => c.group !== true && (c.user ? named(c.user) : position <= 40));

  // Older versions accepted part of a group's name. Honour that only when it is unambiguous.
  for (const t of [...pending.values()].filter((t) => t.group && !t.chat)) {
    const hits = [...all].filter(([id, c]) => (c.group === null ? !known[id] : c.group) && norm(c.title).includes(norm(t.name)));
    if (hits.length > 1) {
      pending.delete(t.key);
      post({ t: 'result', key: t.key, status: 'error', error: 'Several chats match this group name; enter the full name' });
    } else if (hits.length === 1) {
      const row = () => rows().find((r) => idOf(r) === hits[0][0]);
      await toTop();
      while (!row() && await next(row));
      if (row()) await handle(row(), t);
    }
  }

  for (const t of pending.values()) post({ t: 'result', key: t.key, status: 'notfound', error: 'User not found in chat list' });
  log('Opened ' + opened + ' chats');
  if (job.scan) await scan().catch((e) => log('Could not read the streaks: ' + e.message));   // never spoils a finished run
  if (job.groups && job.groups.length) await oldNames().catch((e) => log('Could not look at the groups: ' + e.message));
  // Several chats and not one of them could be used: TikTok has changed its page, unless the last one only took longer.
  if (useless > 2 && !useful) {
    const inTime = late && await until(() => captcha() || late(), 15000);
    if (captcha()) return post({ t: 'done', opened, error: 'captcha' });   // it lies over the chats, so none of them opens
    if (!inTime) {
      log('TikTok changed its page. ' + found);
      return post({ t: 'done', opened, error: 'changed' });
    }
  }
  post({ t: 'done', opened });
};
