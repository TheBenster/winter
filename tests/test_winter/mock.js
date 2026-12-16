// A stand-in for WinterActivity in a desktop browser: the state comes from the address (?at=files&lang=en&focus=...).
const Q = new URLSearchParams(location.search);
const QR_ROWS = ['111111100101101111111', '100000101101001000001', '101110100011101011101', '101110101100101011101', '101110100101001011101', '100000101010101000001', '111111101010101111111', '000000001101100000000', '110100110010111010010', '011011001101000110101', '101100101011101001011', '010010010110010110010', '110101101001101011101', '000000001011010010110', '111111101100101101001', '100000100110110010110', '101110101011001101011', '101110100100110100100', '101110101101011011010', '100000100010100101101', '111111101101101010011'];
const MOCK = {
  ver: '0.3.90', lang: Q.get('lang') || 'ru', running: false, seek: false, away: '',
  game: { path: 'Games/The Long Dark', ver: '2.61', store: 'Steam', arch: true, okVer: true, okStore: true, ok: true, parts: { survival: '2.61', wm14: '2.25', wm5: '2.56' } },
  gfx: { res: 720, up: 1, sharp: 80, aspect: 0, fps: 60, turbo: 0, heat: 1, hud: 0 }, screen: { w: 1920, h: 1080, ratio: '16:9' },
  drivers: [{ id: 'turnip', name: 'Turnip Gen8 V39-patched', info: 'Mesa 27.0.0-devel' }], drv: 'turnip', gpu: 'Qualcomm Adreno 830',
  sh: { total: 517, ready: 517 }, ctl: { pad: false, gyro: false, buzz: true }, saves: 12, log: true,
  licences: ['LICENSE.txt', 'THIRD_PARTY_NOTICES.md', 'AMD-FidelityFX-MIT.txt', 'Kotlin-Apache-2.0.txt', 'Steam-LIBRARIES.txt'],
  steam: { auth: 'SIGNED_OUT', busy: '', error: null, qr: null, mailed: '', wrong: false, loading: false, parent: 'Games', free: 312e9, sets: [] }, prep: null, job: null,
};
const SETS = [{ id: 305620, name: 'The Long Dark', bytes: 4354152707, on: true }, { id: 2091330, name: 'Tales', bytes: 580e6, on: true }, { id: 2095000, name: 'Wintermute', bytes: 15850e6, on: true }, { id: 4922630, name: 'Iron Road', bytes: 385e6, on: true }];
const CALLS = [];
function mock(name, v) {
  CALLS.push([name, v]);
  if (name === 'lang') MOCK.lang = v;
  if (name === 'qr') Object.assign(MOCK.steam, { auth: 'QR', qr: QR_ROWS, error: null });
  if (name === 'signstop') Object.assign(MOCK.steam, { auth: 'SIGNED_OUT', qr: null });
  if (name === 'password') MOCK.steam.auth = 'NEED_CODE';
  if (name === 'code') Object.assign(MOCK.steam, { auth: 'SIGNED_IN', sets: SETS });
  if (name === 'download') MOCK.job = { state: 'RUNNING', total: 21.17e9, done: 9.2e9, speed: 38e6, note: '', error: null, stopping: false, wait: '' };
  if (name === 'pause' && MOCK.job) Object.assign(MOCK.job, { state: 'PAUSED', speed: 0 });
  if (name === 'resume' && MOCK.job) Object.assign(MOCK.job, { state: 'RUNNING', speed: 38e6 });
  if (name === 'stop') MOCK.job = MOCK.prep = null;
  if (name === 'toggle') MOCK.ctl[v] = !MOCK.ctl[v];
  if (name === 'driver') MOCK.drv = v;
  if (name === 'deldriver') { MOCK.drivers = MOCK.drivers.filter((d) => d.id !== v); MOCK.drv = ''; }
  if (name === 'clear') MOCK.sh.ready = 0;
  if (name === 'licence') return ev('licence', `${v}\n\n` + 'Permission is hereby granted, free of charge, to any person obtaining a copy of this software.\n'.repeat(60));
  ui(MOCK);
}
const to = Q.get('at') || 'main';
if (to === 'first') MOCK.game = null;
if (to === 'wrong') Object.assign(MOCK.game, { ver: '2.55', okVer: false, ok: false });
if (to === 'part') Object.assign(MOCK.game, { parts: { survival: '2.61', wm14: null, wm5: null } });
if (to === 'sign') Object.assign(MOCK.steam, { auth: 'QR', qr: QR_ROWS });
if (to === 'signbad') MOCK.steam.error = MOCK.lang === 'ru' ? 'Нет связи со Steam' : 'No connection to Steam';
if (to === 'code') MOCK.steam.auth = 'NEED_CODE';
if (['pick', 'noown', 'load', 'fail', 'prep'].includes(to)) MOCK.steam.auth = 'SIGNED_IN';
if (to === 'pick') MOCK.steam.sets = SETS;
if (to === 'load' || to === 'fail') mock('download');
if (to === 'fail') Object.assign(MOCK.job, { state: 'FAILED', speed: 0, error: MOCK.lang === 'ru' ? 'Не хватает свободного места в памяти.' : 'Not enough free space on the storage.' });
if (to === 'prep') MOCK.prep = { text: MOCK.lang === 'ru' ? 'Читаем списки файлов' : 'Reading the file lists' };
if (to === 'drv0') MOCK.sh = { total: 517, ready: 312 };
if (to === 'fresh') MOCK.sh = { total: 0, ready: 0 };
const REAL = { part: 'files', signbad: 'sign', noown: 'pick', fail: 'load', prep: 'load', drv0: 'drv', fresh: 'drv', ask: 'load' };
if (to === 'ask') { MOCK.steam.auth = 'SIGNED_IN'; mock('download'); }
if (Q.get('focus')) focus[REAL[to] || to] = Q.get('focus');
if (Q.has('pad')) padMode = true;
ui(MOCK);
go(REAL[to] || to);
if (to === 'lic') { lic.names = MOCK.licences; mock('licence', 'LICENSE.txt'); }
if (to === 'ask') ask(T.stop_q, T.stop_t, T.stop, () => {}, T.back);
if (Q.get('toast')) ev('toast', Q.get('toast'));
for (const b of (Q.get('keys') || '').split(',').filter(Boolean)) pad(b);
