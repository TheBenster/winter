// The launcher's screens. The Kotlin side (WinterActivity) sends the whole state with ui(state), single events with
// ev(name, value) and the controller's buttons with pad(button); the screens answer with App.act(name, json).
const $ = (id) => document.getElementById(id);
const esc = (s) => String(s ?? '').replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));
const act = (name, v) => window.App ? App.act(name, JSON.stringify(v ?? null)) : mock(name, v);

let S = null, T = TEXT.ru;
let at = '', focus = {}, acts = {}, keyActs = {}, modal = null, padMode = false;
const form = { name: '', pass: '', code: '' };
let want = null;      // what to download: app id -> on
let lic = { names: [], on: 0, text: '' };

// ---------------------------------------------------------------- pieces
const SMEAR = '<img class="smear" src="smear.png" alt="">';
const svg = (w, h, d, how) => `<svg width="${w}" height="${h}" viewBox="0 0 ${w} ${h}" aria-hidden="true"><path d="${d}" ${how || 'stroke="currentColor" stroke-width="4" fill="none"'}/></svg>`;
const TICK = svg(30, 30, 'M4 16 L12 24 L26 6'), BANG = svg(30, 30, 'M15 4 V18 M15 23 V27'), PLUS = svg(34, 34, 'M17 4 V30 M4 17 H30');
const arrow = (d) => svg(22, 26, d, 'fill="currentColor"');
/** Marks an element that can be chosen: [k] its name on the screen, [a] what A or a tap does, [l] / [r] left and right. */
const K = (k, a, l, r) => { acts[k] = { a, l, r }; return `data-k="${k}"`; };
const btn = (k, cls, text, a, off) => `<button type="button" class="btn ${cls}" ${off ? 'disabled' : K(k, a)}>${text}</button>`;
const link = (k, text, a) => `<button type="button" class="link" ${K(k, a)}>${text}</button>`;
const key = (letter, text, a, lang) => { keyActs[letter] = a; return `<button type="button" data-key="${letter}"${lang ? ` lang="${lang}"` : ''}><i aria-hidden="true">${letter}</i>${text}</button>`; };
const mark = (ok, text) => `<span class="mark ${ok ? 'ok' : 'warn'}">${ok ? TICK : BANG}${text}</span>`;
const num = (n, d) => n.toFixed(d).replace('.', S.lang === 'ru' ? ',' : '.');
const size = (b) => b >= 1e11 ? `${Math.round(b / 1e9)} ${T.gb}` : b >= 5e7 ? `${num(b / 1e9, 1)} ${T.gb}` : `${Math.round(b / 1e6)} ${T.mb}`;
const pct = (p) => S.lang === 'ru' ? p + ' %' : p + '%';
const share = (j) => j.total ? Math.min(100, Math.floor(j.done * 100 / j.total)) : 0;
const bar = (p) => p == null ? '<div class="bar run"><i></i></div>' : `<div class="bar" role="progressbar" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${Math.floor(p)}"><i style="width: ${p.toFixed(1)}%"></i></div>`;
const art = (file, dim) => `<div style="background-image: url(${file})"></div>${dim}`;
const grad = (a, b, c) => `<div style="background: linear-gradient(90deg, rgba(7,11,21,${a}) 0%, rgba(7,11,21,${b}) ${c}, rgba(7,11,21,0) 70%)"></div><div style="top: auto; height: 22%; background: linear-gradient(0deg, rgba(7,11,21,.88) 0%, rgba(7,11,21,0) 100%)"></div>`;
const shade = '<div style="background: rgba(8, 12, 22, .5)"></div>';
const BG = { set: art('dusk_blur.jpg', shade), drv: art('night_blur.jpg', shade), main: art('dusk.jpg', grad(0.9, 0.72, '30%')), first: art('dusk.jpg', grad(0.94, 0.84, '42%')) };
const page = (crumb, title, left, right, keys) => `<div class="title"><span class="head">${crumb}</span>${svg(18, 22, 'M2 1 L16 11 L2 21 Z', 'fill="#A9B6CC"')}<h1>${title}</h1></div>
<div class="left">${left}</div><div class="right">${right}</div><div class="keys">${keys || ''}${key('B', T.back, back)}</div>`;
const H = (text, warn) => `<h2 class="big2 ${warn ? 'warn' : ''}">${text}</h2>`;
const other = () => S.lang === 'ru' ? 'en' : 'ru';
const subtitle = () => S.experimental
  ? `<span class="warn">${S.lang === 'ru' ? 'Экспериментальная сборка' : 'Experimental'}</span> · ${T.sub}`
  : T.sub;
const langKey = () => key('Y', T.other, () => act('lang', other()), other());
const ready = () => S.sh.total > 0 && S.sh.ready >= S.sh.total;
const need = (ok) => `<h2>${T.need}</h2><div class="huge"><span class="head ${ok ? 'ok' : 'warn'}">2.61</span><span>${T.from}</span></div><p class="pale">${T.why}</p>`;
const field = (k, label, type) => `<label class="field">${label}<input data-in="${k}" type="${type}" autocomplete="off" autocapitalize="off" spellcheck="false" ${K('i' + k, () => { document.querySelector(`[data-in="${k}"]`).focus(); act('keyboard', true); })} value="${esc(form[k])}"></label>`;

// ---------------------------------------------------------------- going around
function go(to) {
  if (to === at) return;
  at = to;
  if (to === 'pick') want = null;
  if (to === 'pw') form.name = form.pass = '';
  if (to === 'code') form.code = '';
  draw();
}
const HOME = { files: 'main', gfx: 'main', drv: 'main', more: 'main', mods: 'more', lic: 'more' };
const base = () => S.game && S.game.ok ? 'files' : 'first';
function back() {
  if (at === 'main' || at === 'first') return act('quit');
  if (at === 'pw') { act('qr'); return go('sign'); }
  if (at === 'sign' || at === 'code') act('signstop');
  go(HOME[at] || base());
}
/** The system's Back: a window over the screen or the keyboard goes first. */
function goBack() {
  const t = document.activeElement;
  if (t && t.dataset.in) t.blur(); else if (modal) keyActs.B(); else back();
}
function steam() {
  if (S.job || S.prep) return go('load');
  if (S.steam.auth === 'SIGNED_IN') { act('library'); return go('pick'); }
  act('qr');
  go('sign');
}
/** The screen that fits the state: where to start, and where a step that has ended leads. */
function route() {
  const signing = at === 'sign' || at === 'pw' || at === 'code', a = S.steam.auth, ok = S.game && S.game.ok;
  const own = ['main', 'files', 'gfx', 'drv', 'more', 'mods', 'lic'].includes(at);
  if (!at) return go(S.game ? (ok ? 'main' : 'wrong') : S.job ? 'load' : 'first');
  if (own && !S.game) return go('first');
  if (own && !ok) return go('wrong');
  if (at === 'wrong' && !S.game) return go('first');
  if (at === 'first' && S.game && !ok) return go('wrong');
  if (ok && (at === 'first' || at === 'wrong')) return go('files');
  if (signing && a === 'SIGNED_IN') return go('pick');
  if (signing && a === 'NEED_CODE' && at !== 'code') return go('code');
  if (at === 'code' && a === 'SIGNED_OUT') return go('pw');
  if (at === 'pick' && (S.job || S.prep)) return go('load');
  if (at === 'load' && !S.job && !S.prep) return go(S.game ? (ok ? 'files' : 'wrong') : a === 'SIGNED_IN' ? 'pick' : 'first');
}
let held = false, waiting = false;  // a finger is down: what it presses must not be drawn anew under it
function ui(state) {
  // With a controller at hand the choice is shown from the start, until the screen is touched.
  if (!S && state.hands) padMode = true;
  S = state;
  T = TEXT[S.lang] || TEXT.en;
  document.documentElement.lang = S.lang;
  if (held) { waiting = true; return; }
  route();
  draw();
}
let toastTimer = 0;
function ev(name, v) {
  if (name === 'toast') {
    $('toast').textContent = v;
    $('toast').hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => { $('toast').hidden = true; }, 4200);
  }
  if (name === 'go') go(v);
  if (name === 'ask') ask(v.title, v.text, v.yes, () => act(v.act, true), T.cancel, () => act(v.act, false), v.act === 'access' ? 'yes' : 'no');
  if (name === 'metered') ask(T.net_q, T.net_t, T.net_yes, () => act('metered', true), T.net_no, () => act('metered', false));
  if (name === 'licence') { lic.text = v; draw(); const t = document.querySelector('.text'); if (t) t.scrollTop = 0; }
}
function ask(title, text, yes, onYes, no, onNo, first = 'no') { modal = { title, text, yes, onYes, no, onNo }; focus.modal = first; draw(); }

// ---------------------------------------------------------------- the screens
const SCREENS = {
  main() {
    const items = ['survival', 'wm14', 'wm5', 'files', 'gfx', 'drv', 'more'].map((id, i) => {
      const part = i < 3 ? S.game.parts[id] : null, off = i < 3 && !part;
      return { id, big: i < 3, off, note: i > 2 ? T.note[id] : off ? T.absent : `${T.note[id]} ${T.ver} ${part}.`,
        a: () => i > 2 ? go(id) : off ? go('files') : act('play', id), act: i > 2 || off ? T.open : S.running ? T.resume : T.play };
    });
    const cur = items.find((m) => m.id === (focus.main || 'survival')) || items[0];
    const row = (m) => `<button type="button" class="item ${m.big ? 'big' : ''} ${m.off ? 'off' : ''}" ${K(m.id, m.a)}>${SMEAR}<span class="head">${T.item[m.id]}</span></button>`;
    const d = S.drivers.find((x) => x.id === S.drv);
    const dots = [S.job && `<span class="dot warn">${T.st_load} ${pct(share(S.job))}</span>`,
      S.sh.total && `<span class="dot ${ready() ? 'ok' : 'warn'}">${ready() ? T.st_ok : T.st_part(S.sh.ready, S.sh.total)}</span>`,
      `<span>${d ? esc(d.name) : T.system}</span>`, `<span>${RES[resAt()][1]}${S.gfx.up ? ', ' + UPS[S.gfx.up] : ''}</span>`];
    return [BG.main, `<div class="name"><h1>${T.name}</h1><span class="soft">${subtitle()}</span></div>
<nav class="menu" aria-label="${T.menu}">${items.slice(0, 3).map(row).join('')}<div class="line"></div>${items.slice(3).map(row).join('')}</nav>
<p class="note">${cur.note}</p><div class="status">${dots.filter(Boolean).join('')}</div>
<div class="keys">${langKey()}${key('A', cur.act, () => cur.a())}${key('B', T.quit, back)}</div>`];
  },
  first() {
    const spec = [[T.store, 'Steam'], [T.version, '2.61'], [T.build, T.mac]].map(([a, b]) => `<div class="spec"><span>${a}</span><span class="head warn">${b}</span></div>`).join('');
    const way = (b, note) => `<div class="way">${b}<span class="soft">${note}</span></div>`;
    return [BG.first, `<div class="small"><span class="head">${T.name}</span><span class="soft">${subtitle()}</span></div>
<div class="start"><h1>${T.head}</h1><div class="specs">${spec}</div><div class="ways">
${way(btn('dl', 'hot wide', S.job || S.prep ? T.dl_on : T.dl, steam), T.dl_note)}
${way(btn('folder', 'wide', S.seek ? T.seek : T.pick, () => act('folder')), S.away ? `<span class="warn">${T.away}: ${esc(S.away)}</span>` : T.pick_note)}</div></div>
<div class="keys">${langKey()}${key('B', T.quit, back)}</div>`];
  },
  files() {
    const g = S.game, v = (x) => x ? `, ${T.ver.toLowerCase()} ${esc(x)}` : '';
    const part = (id, path) => `<div class="part"><div class="two"><b>${T.item[id]}</b><span>${path}${v(g.parts[id])}</span></div>${mark(!!g.parts[id], g.parts[id] ? T.found : T.none)}</div>`;
    return [BG.set, page(T.settings, T.item.files, `${part('survival', 'tld.app')}${part('wm14', 'tld_dlc/wintermute')}${part('wm5', 'tld_dlc/episode5')}<div class="line" style="margin: 22px 0"></div>
<div class="act"><div class="two"><span style="font-size: 24px">${T.folder}</span><b class="one">${esc(g.path)}</b></div>${btn('folder', 'low', S.seek ? T.seek : T.another, () => act('folder'))}</div>`,
      need(g.okVer && g.okStore) + btn('dl', '', S.job || S.prep ? `${T.dl_on}${S.job ? ' ' + pct(share(S.job)) : ''}` : T.dl, steam))];
  },
  wrong() {
    const g = S.game, row = (a, b, ok, n) => `<div class="check"><span>${a}</span><b>${esc(b)}</b>${mark(ok, ok ? T.fits : n)}</div>`;
    return [BG.set, page(T.settings, T.item.files, H(g.okVer ? T.badstore : T.bad, true) + row(T.store, g.store || T.unknown, g.okStore, T.needSteam) + row(T.build, g.arch ? T.mac : T.intel, g.arch, T.needArm) +
      row(T.version, g.ver, g.okVer, T.need261) + `<p class="pale" style="margin-top: 18px">${g.arch ? T.unchecked : ''}</p>
<div class="btns" style="margin-top: 32px">${btn('folder', 'hot', S.seek ? T.seek : T.again, () => act('folder'))}${g.arch ? btn('anyway', '', T.anyway, () => act('anyway')) : ''}</div>`,
      need(false) + btn('dl', '', S.job || S.prep ? T.dl_on : T.dl, steam))];
  },
  sign() {
    const s = S.steam, app = s.auth === 'WAIT_APP', bad = s.error && s.auth === 'SIGNED_OUT';
    return [BG.set, page(T.item.files, 'Steam', `${H(app ? T.app : T.sign)}<p class="pale" style="width: 620px; font-size: 30px">${bad ? `<span class="warn">${esc(s.error)}</span>` : app ? T.app_how : T.sign_how}</p>
${bad ? '' : `<p class="soft dot" style="margin-top: 34px"><span>${esc(s.auth === 'BUSY' ? s.busy : T.wait)}</span></p>`}
<div class="btns" style="position: absolute; top: 408px">${bad ? btn('retry', 'hot', T.retry, () => act('qr')) : ''}${btn('pw', '', T.pw, () => { act('signstop'); go('pw'); })}</div>`,
      s.qr && s.auth === 'QR' ? `<div class="qr">${qr(s.qr)}</div>` : '')];
  },
  pw() {
    const s = S.steam, busy = s.auth === 'BUSY';
    if (s.auth === 'WAIT_APP') return [BG.set, page(T.item.files, 'Steam', `${H(T.app)}<p class="pale" style="font-size: 30px">${T.app_how}</p>`, '')];
    return [BG.set, page(T.item.files, 'Steam', `${s.error ? `<p class="warn" style="margin-bottom: 24px">${esc(s.error)}</p>` : ''}${field('name', T.login, 'text')}${field('pass', T.pass, 'password')}
<div class="btns" style="margin-top: 12px">${btn('enter', 'hot', busy ? esc(s.busy) : T.enter, enter, busy)}${btn('byqr', '', T.byqr, () => { act('qr'); go('sign'); })}</div>`, '')];
  },
  code() {
    const s = S.steam, busy = s.auth === 'BUSY';
    return [BG.set, page(T.item.files, 'Steam', `${H(T.code)}<p class="pale" style="margin-bottom: 28px">${s.wrong ? `<span class="warn">${T.wrong}</span> ` : ''}${s.mailed ? `${T.code_mail} ${esc(s.mailed)}.` : T.code_app}</p>${field('code', T.code, 'text')}
<div class="btns" style="margin-top: 12px">${btn('enter', 'hot', busy ? esc(s.busy) : T.enter, enter, busy)}</div>`, '')];
  },
  pick() {
    const s = S.steam, out = link('out', T.out, () => { act('signout'); go(base()); });
    if (!s.sets.length) return [BG.set, page(T.item.files, 'Steam', `${H(s.loading ? T.reading : s.error ? esc(s.error) : T.notowned, !s.loading && s.error)}
${s.loading ? '' : `<div class="btns" style="margin-top: 40px">${btn('refresh', 'hot', T.refresh, () => act('library', true))}</div>`}`, out)];
    if (!want) { want = {}; for (const x of s.sets) want[x.id] = x.on; }
    const total = s.sets.reduce((a, x) => a + (want[x.id] ? x.bytes : 0), 0), room = s.there || s.free > total;
    const rows = s.sets.map((x, i) => {
      const t = T.sets[x.id] || [x.name, T.addon];
      return `<button type="button" class="set" role="checkbox" aria-checked="${!!want[x.id]}" ${K('s' + x.id, () => { if (i) { want[x.id] = !want[x.id]; draw(); } })}>${SMEAR}<span class="box ${want[x.id] ? 'yes' : ''}">${TICK}</span><span class="two"><b>${esc(t[0])}</b><span>${esc(t[1])}</span></span><span>${size(x.bytes)}</span></button>`;
    }).join('');
    return [BG.set, page(T.item.files, 'Steam', H(T.what) + rows, `<div class="huge"><span class="head">${num(total / 1e9, 1)}</span><span>${T.gb}</span></div>
<p class="pale">${T.free} ${size(s.free)}.<br>${T.into}: ${esc(s.parent)}${room ? '' : `<br><span class="warn">${T.noroom}</span>`}</p>${btn('get', 'hot wide', T.get, () => act('download', s.sets.filter((x) => want[x.id]).map((x) => x.id)), !room)}
<div class="btns" style="gap: 40px">${link('parent', T.another, () => act('parent'))}${out}</div>`)];
  },
  load() {
    const j = S.job, p = S.prep;
    if (!j) return [BG.set, page(T.item.files, 'Steam', `${H(T.load)}<div style="margin: 22px 0 18px">${bar(null)}</div><div class="nums"><span>${esc(p ? p.text : '')}</span></div><div class="btns" style="margin-top: 64px">${btn('stop', '', T.stop, () => act('stop'))}</div>`, '')];
    const run = ['RUNNING', 'PREPARING', 'QUEUED'].includes(j.state), fail = j.state === 'FAILED';
    const m = j.speed > 0 ? Math.round((j.total - j.done) / j.speed / 60) : -1;
    const eta = m < 0 ? '' : m < 1 ? T.less : m < 60 ? `${m} ${T.min}` : `${Math.floor(m / 60)} ${T.hour} ${m % 60} ${T.min}`;
    return [BG.set, page(T.item.files, 'Steam', `${H(fail ? T.failed : run ? T.load : T.paused, fail)}<div style="margin: 22px 0 18px">${bar(run && j.wait ? null : j.total ? j.done * 100 / j.total : 0)}</div>
<div class="nums">${run && j.wait ? `<span>${esc(j.wait)}</span>` : `<span>${num(j.done / 1e9, 1)} ${T.of} ${num(j.total / 1e9, 1)} ${T.gb}</span><span>${run && j.speed ? `${Math.round(j.speed / 1e6)} ${T.mbs}` : ''}</span><span>${run ? eta : ''}</span>`}</div>
<p class="${fail ? 'warn' : 'pale'}" style="margin-top: 20px; min-height: 70px">${esc(j.error || j.note || '')}</p>
<div class="btns" style="margin-top: 24px">${j.stopping ? btn('pause', '', T.stopping, null, true) : run ? btn('pause', '', T.pause, () => act('pause')) : btn('pause', 'hot', T.go, () => act('resume'))}${btn('stop', '', T.stop, () => ask(T.stop_q, T.stop_t, T.stop, () => act('stop'), T.back))}</div>`,
      `<div class="huge"><span class="head ok">${share(j)}</span><span>%</span></div><p class="pale">${run ? T.bg : ''}</p>`)];
  },
  gfx() {
    const g = S.gfx, f = +(focus.gfx || 'g1').slice(1), up = g.up;
    const rows = T.gfx.map((name, i) => `<div class="row ${i === 2 && !up ? 'dim' : ''}" ${K('g' + i, null, () => turn(i, -1), () => turn(i, 1))}>${SMEAR}<span>${name}</span><div><button type="button" data-turn="${i},-1" aria-label="${T.prev}">${arrow('M20 1 L2 13 L20 25 Z')}</button><b>${shown(i)}</b><button type="button" data-turn="${i},1" aria-label="${T.next}">${arrow('M2 1 L20 13 L2 25 Z')}</button></div></div>`).join('');
    const say = [T.g_res, T.g_up[up](`${S.screen.w} × ${S.screen.h}`), T.g_sharp, `${T.g_aspect} ${S.screen.ratio}.`, T.g_fps, T.g_turbo, T.g_heat, T.g_hud][f];
    return [BG.set, page(T.settings, T.item.gfx, rows, `<div class="peek"><img src="up_off.jpg" alt="${T.picture}"><div><img src="${up ? 'up_mid.jpg' : 'up_off.jpg'}" alt=""><img src="up_sharp.jpg" alt="" style="opacity: ${up ? g.sharp / 100 : 0}"></div><i></i>
<span style="left: 0">${T.noup}</span><span style="right: 0">${up ? `${UPS[up]}, ${pct(g.sharp)}` : T.noup}</span></div><div class="say"><h2>${T.gfx[f]}</h2><p class="pale">${say}</p></div>`)];
  },
  drv() {
    const all = [...S.drivers, { id: '', name: T.system, info: `${S.gpu ? S.gpu + ', ' : ''}${T.sysinfo}` }], n = S.sh;
    const rows = all.map((d) => `<button type="button" class="drv ${d.id === S.drv ? 'sel' : ''}" role="radio" aria-checked="${d.id === S.drv}" ${K('d' + d.id, () => act('driver', d.id))}>${SMEAR}<span class="radio"></span><span class="two"><b class="one">${esc(d.name)}</b><span class="one">${esc(d.info)}</span></span></button>`).join('');
    const f = focus.drv || 'd' + S.drv, on = all.find((d) => d.id && 'd' + d.id === f);
    return [BG.drv, page(T.settings, T.item.drv, `<div class="list" role="radiogroup" aria-label="${T.drv}">${rows}</div><div class="line" style="width: 560px; margin: 24px 0"></div>
<button type="button" class="add" ${K('add', () => act('adddriver'))}>${PLUS}${T.addDrv}</button><p class="soft" style="margin-top: 20px; font-size: 24px">${T.fall}</p>`,
      `<h2>${T.sh}</h2><div class="huge"><span class="head ${ready() ? 'ok' : 'warn'}">${n.ready}</span><span class="pale thin">${!n.total || ready() ? T.sh_ok : T.sh_of(n.total)}</span></div>
<p class="pale" style="min-height: 70px">${!n.total ? T.sh_none : ready() ? T.sh_now : T.sh_before}</p><div class="btns">${btn('clear', 'mid', T.clear, () => act('clear'), !n.ready)}</div>`,
      on ? key('X', T.del, () => ask(T.del_q, esc(on.name), T.del, () => act('deldriver', on.id), T.cancel)) : '')];
  },
  more() {
    const tog = (id) => `<button type="button" class="tog" role="switch" aria-checked="${S.ctl[id]}" ${K(id, () => act('toggle', id))}>${SMEAR}<span class="two"><b>${T.tg[id][0]}</b><span>${T.tg[id][1]}</span></span><span class="sw ${S.ctl[id] ? 'yes' : ''}"></span></button>`;
    const line = (a, b) => `<div class="act"><div class="two"><b>${a[0]}</b><span>${a[1]}</span></div><div class="btns" style="gap: 12px">${b}</div></div>`;
    return [BG.set, page(T.settings, T.item.more, `<h2 class="sec">${T.saves}</h2>${line(T.sv, btn('exp', 'low', T.exp, () => act('export'), !S.saves) + btn('imp', 'low', T.imp, () => act('import')))}
<h2 class="sec">${T.ctl}</h2>${tog('pad')}${tog('gyro')}${tog('buzz')}<h2 class="sec">${T.power}</h2>${tog('battery')}<h2 class="sec">${T.broke}</h2>${line(T.log, btn('log', 'low', T.share, () => act('log'), !S.log))}`,
      `<div class="cabin" style="height:180px" role="img" aria-label="${T.cabin}"></div><h2 style="font-size: 60px; font-weight: 900; letter-spacing: .04em">${T.name}</h2><p class="pale">${T.about} ${esc(S.ver)}</p>
${btn('openMods','mid', S.lang === 'ru' ? 'Моды' : 'Mods', () => go('mods'))}
${link('lic', T.lic, () => { lic = { names: S.licences, on: 0, text: '' }; go('lic'); act('licence', lic.names[0]); })}`)];
  },
  mods() {
    const ru = S.lang === 'ru', m = S.mods, locked = m.busy || S.running;
    const t = (en, russian) => ru ? russian : en;
    const toggle = (id, name, detail) => `<button class="tog" role="switch" aria-checked="${m[id]}" ${locked ? 'disabled' : K(id, () => act('mod',id))}>${SMEAR}<span class="two"><b>${name}</b><span>${detail}</span></span><span class="sw ${m[id] ? 'yes' : ''}"></span></button>`;
    const backups = m.backups.map((file,i) => btn('restore'+i,'low',esc(file.slice(6,21).replace(/^(....)(..)(..)_(..)(..)(..)$/, '$1-$2-$3 · $4:$5:$6')), () => act('restoreMod',file),locked)).join('');
    return [BG.set,page(T.item.more,t('Mods','Моды'),
      toggle('safe',t('Safe Mode','Безопасный режим'),t('Skip all plugins without losing settings.','Отключить все моды, сохранив настройки.')) +
      (S.experimental ? toggle('interiors','Seamless Interiors',t('Lake cabins · Next launch uses a temporary save copy','Дома у озера · На один запуск с копией сохранений')) : '') +
      toggle('scene',t('Scene names','Названия сцен'),t('Show the scene ID after traveling.','Показывать название сцены после перехода.')) +
      toggle('windows',t('Window diagnostics','Диагностика окон'),t('Check camera and shader APIs at launch.','Проверить камеру и шейдеры при запуске.')) +
      (S.experimental ? toggle('camera',t('Camera test','Тест камеры'),t('Next launch only · Mystery Lake outdoors · 45 s','Один запуск · На улице у Загадочного озера · 45 с')) : '') +
      `<h2 class="sec">${t('Restore pre-launch saves','Копии перед запуском')}</h2>${backups || t('No backups yet','Копий пока нет')}`,
      `<h2>${m.busy ? t('Backing up…','Копирование…') : locked ? t('Close the game first','Закройте игру') : m.safe ? t('Safe Mode on','Безопасный режим') : t('Survival only','Только выживание')}</h2>
      ${S.experimental ? `<h2>Seamless Interiors</h2>
      <p class="warn">${t('Progress in this mode ends when you quit.','Прогресс в этом режиме теряется при выходе.')}</p>
      <p class="pale">${t('Outdoors in Mystery Lake, tap Travel to cabin, then Enter cabin. Tap Leave cabin to go outside and Return to go back. One cabin per launch.','На улице у Загадочного озера нажмите «К дому», затем «Войти в дом». После выхода нажмите «Вернуться». Один дом на запуск.')}</p>
      <span class="soft">${t('Original mod by karsontr13','Автор мода — karsontr13')}</span>` : ''}
      <p class="soft">${t('Winter keeps three backups before modded launches.','Winter хранит три копии перед запуском с модами.')}</p>`)];
  },
  lic() {
    const names = lic.names.map((n, i) => `<button type="button" class="${i === lic.on ? 'sel' : ''}" ${K('l' + i, () => { lic.on = i; act('licence', n); })}>${esc(n.replace(/\.(txt|md)$/, ''))}</button>`).join('');
    const text = `<div class="text" ${K('text', null)}>${esc(lic.text)}</div>`;
    const scroll = (d) => () => { document.querySelector('.text').scrollTop += d * 260; };
    acts.text.u = scroll(-1);
    acts.text.d = scroll(1);
    return [BG.set, `${page(T.item.more, T.lic, '', '')}<div class="names">${names}</div>${text}`];
  },
};
function enter() {
  if (at === 'code') { if (form.code.trim()) act('code', form.code.trim()); return; }
  if (form.name.trim() && form.pass) act('password', { name: form.name.trim(), pass: form.pass });
}
/** The sign-in address as a picture: rows of "0" and "1" from the launcher's own encoder. */
function qr(rows) {
  let d = '';
  rows.forEach((r, y) => { for (let x = 0; x < r.length; x++) if (r[x] === '1') d += `M${x} ${y}h1v1h-1z`; });
  return `<svg width="432" height="432" viewBox="0 0 ${rows.length} ${rows.length}" shape-rendering="crispEdges" role="img" aria-label="QR"><path d="${d}" fill="#0A101C"/></svg>`;
}

// ---------------------------------------------------------------- graphics settings
const RES = [[480, '854 × 480'], [540, '960 × 540'], [720, '1280 × 720'], [900, '1600 × 900'], [1080, '1920 × 1080']];
const UPS = ['', 'FSR 1', 'SGSR 1'], FPS = [0, 30, 45, 60, 90, 120], COUNT = [RES.length, 3, 21, 5, FPS.length, 3, 2, 3];
const NAMES = ['res', 'up', 'sharp', 'aspect', 'fps', 'turbo', 'heat', 'hud'];
const resAt = () => Math.max(0, RES.findIndex((r) => r[0] === S.gfx.res));
const index = (i) => { const v = S.gfx[NAMES[i]]; return i === 0 ? resAt() : i === 2 ? v / 5 : i === 4 ? Math.max(0, FPS.indexOf(v)) : v; };
const shown = (i) => [() => RES[resAt()][1], () => UPS[S.gfx.up] || T.off, () => S.gfx.up ? pct(S.gfx.sharp) : T.nosharp, () => ['16:9', T.screen, '21:9', '16:10', '4:3'][S.gfx.aspect],
  () => S.gfx.fps || T.nolimit, () => [T.off, T.max, T.awake][S.gfx.turbo], () => T.heat[S.gfx.heat], () => [T.off, T.compact, T.full][S.gfx.hud]][i]();
function turn(i, d) {
  focus.gfx = 'g' + i;
  if (i !== 2 || S.gfx.up) {
    const n = COUNT[i], v = i === 2 ? Math.max(0, Math.min(n - 1, index(i) + d)) : (index(i) + d + n) % n;
    S.gfx[NAMES[i]] = i === 0 ? RES[v][0] : i === 2 ? v * 5 : i === 4 ? FPS[v] : v;
    act('gfx', { name: NAMES[i], value: S.gfx[NAMES[i]] });
  }
  draw();
}

// ---------------------------------------------------------------- drawing
let shownBg = '', shownAt = '', shownHtml = '';
function draw() {
  if (!S || !at) return;
  const typing = document.activeElement && document.activeElement.dataset.in;
  acts = {};
  keyActs = {};
  const [bg, html] = SCREENS[at]();
  if (bg !== shownBg) { $('bg').innerHTML = bg; shownBg = bg; }
  if (html !== shownHtml || at !== shownAt) {
    const tops = at === shownAt ? ['.names', '.text', '.list'].map((q) => [q, (document.querySelector(q) || {}).scrollTop]) : [];
    $('screen').innerHTML = html;
    for (const [q, top] of tops) if (top) document.querySelector(q).scrollTop = top;
    const e = typing && at === shownAt && document.querySelector(`[data-in="${typing}"]`);
    if (e) { e.focus(); e.setSelectionRange(e.value.length, e.value.length); }
  }
  shownHtml = html;
  shownAt = at;
  $('modal').hidden = !modal;
  if (modal) {
    const m = modal, close = (then) => () => { modal = null; draw(); if (then) then(); };
    acts = {};
    keyActs = { B: close(m.onNo) };
    $('modal').innerHTML = `<div role="dialog" aria-modal="true"><h2>${m.title}</h2><p class="pale">${m.text || ''}</p><div class="btns">${btn('yes', 'hot', m.yes, close(m.onYes))}${btn('no', '', m.no, close(m.onNo))}</div></div>`;
  }
  light();
}
const where = () => modal ? 'modal' : at;
const START = { modal: 'no', main: 'survival', drv: () => 'd' + S.drv, gfx: 'g1', pick: 'get', pw: 'iname', code: 'icode', more: 'exp', mods: 'safe', files: 'folder', lic: 'l0' };
/** Shows which element is chosen; a choice that is gone falls back to the screen's first one. */
function light() {
  const w = where();
  if (!acts[focus[w]]) {
    const s = START[w], k = typeof s === 'function' ? s() : s;
    focus[w] = acts[k] ? k : Object.keys(acts)[0];
  }
  document.querySelectorAll('.on').forEach((e) => e.classList.remove('on'));
  document.body.classList.toggle('pad', padMode);
  const el = $(modal ? 'modal' : 'screen').querySelector(`[data-k="${focus[w]}"]`);
  if (el && (padMode || w === 'main' || w === 'gfx')) { el.classList.add('on'); if (padMode) el.scrollIntoView({ block: 'nearest' }); }
}
const LIVE = ['main', 'gfx', 'drv'];  // screens whose words follow the choice
function choose(k) {
  focus[where()] = k;
  if (!modal && LIVE.includes(at)) draw(); else light();
}

// ---------------------------------------------------------------- the controller
function pad(b) {
  if (!S) return;
  const typing = document.activeElement && document.activeElement.dataset.in ? document.activeElement : null;
  if (typing) {
    typing.blur();
    act('keyboard', false);
    if (b === 'a' || b === 'b') return;
  }
  if (!padMode) {
    // The first press after a touch only shows where the choice is.
    padMode = true;
    light();
    if (!'abxy'.includes(b) && !['main', 'gfx'].includes(where())) return;
  }
  const a = acts[focus[where()]] || {};
  if (b === 'a') { if (a.a) a.a(); else if (a.r) a.r(); return; }
  if ('bxy'.includes(b)) { const f = keyActs[b.toUpperCase()]; if (f) f(); return; }
  const own = { left: a.l, right: a.r, up: a.u, down: a.d }[b];
  if (own) return own();
  const root = $(modal ? 'modal' : 'screen'), cur = root.querySelector(`[data-k="${focus[where()]}"]`);
  if (!cur) return;
  const c = cur.getBoundingClientRect(), v = b === 'up' || b === 'down', s = b === 'up' || b === 'left' ? -1 : 1;
  let best = null, score = 1e9;
  root.querySelectorAll('[data-k]').forEach((e) => {
    if (e === cur) return;
    const r = e.getBoundingClientRect();
    const gap = v ? (s > 0 ? r.top - c.bottom : c.top - r.bottom) : (s > 0 ? r.left - c.right : c.left - r.right);
    if (gap < -4) return;
    const side = v ? Math.max(0, r.left - c.right, c.left - r.right) : Math.max(0, r.top - c.bottom, c.top - r.bottom);
    const off = v ? Math.abs(r.left - c.left) : Math.abs(r.top + r.bottom - c.top - c.bottom) / 2;
    const n = gap + side * 3 + off * 0.2;
    if (n < score) { score = n; best = e; }
  });
  if (best) choose(best.dataset.k);
}

// ---------------------------------------------------------------- touch
function release() { setTimeout(() => { held = false; if (waiting) { waiting = false; ui(S); } }, 30); }
addEventListener('pointerup', release);
addEventListener('pointercancel', release);
addEventListener('pointerdown', (e) => {
  held = true;
  padMode = false;
  const k = e.target.closest('[data-k]');
  if (k) focus[where()] = k.dataset.k;
  light();
});
addEventListener('click', (e) => {
  const t = e.target.closest('[data-turn]'), q = e.target.closest('[data-key]'), k = e.target.closest('[data-k]');
  if (t) { const [i, d] = t.dataset.turn.split(',').map(Number); return turn(i, d); }
  if (q) { const f = keyActs[q.dataset.key]; if (f) f(); return; }
  if (!k || k.dataset.in) return;
  const a = acts[k.dataset.k];
  if (LIVE.includes(at) && !modal) choose(k.dataset.k);
  if (a && a.a) a.a();
});
addEventListener('input', (e) => { const k = e.target.dataset.in; if (k) form[k] = e.target.value; });
addEventListener('keydown', (e) => {
  if (e.target.dataset && e.target.dataset.in) {
    if (e.key !== 'Enter') return;
    e.preventDefault();
    if (e.target.dataset.in === 'name') return document.querySelector('[data-in="pass"]').focus();
    e.target.blur();
    act('keyboard', false);
    return enter();
  }
  const b = { ArrowUp: 'up', ArrowDown: 'down', ArrowLeft: 'left', ArrowRight: 'right', Enter: 'a', Escape: 'b', y: 'y', x: 'x' }[e.key];
  if (b) { e.preventDefault(); pad(b); }
});
function fit() { $('stage').style.transform = `scale(${Math.min(innerWidth / 1600, innerHeight / 900)}) translate(-50%, -50%)`; }
addEventListener('resize', fit);
fit();

if (window.App) act('ready');
else { const s = document.createElement('script'); s.src = 'mock.js'; document.body.append(s); }
