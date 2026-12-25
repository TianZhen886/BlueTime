'use strict';
const $ = id => document.getElementById(id);
const pages = document.querySelectorAll('[data-page]');
const periods = document.querySelectorAll('[data-period]');
const hour = 3600000;
let state, page = 'home', period = 'today', selectedDay = 6;
let editingId, pickerVersion, previousFocus;

function element(tag, cls, text) {
  const el = document.createElement(tag);
  if (cls) el.className = cls;
  if (text != null) el.textContent = text;
  return el;
}
function text(id, value) {
  if ($(id).textContent !== value) $(id).textContent = value;
}
function duration(ms) {
  if (ms == null || !Number.isFinite(ms)) return '—';
  const h = Math.floor(ms / hour), m = Math.floor(ms / 60000) % 60;
  if (h) return h + ' 小时 ' + m + ' 分';
  if (m) return m + ' 分 ' + Math.floor(ms / 1000) % 60 + ' 秒';
  return Math.floor(ms / 1000) + ' 秒';
}
function metric(id, ms) {
  const h = Math.floor(ms / hour), m = Math.floor(ms / 60000) % 60;
  const values = h || !ms ? [h, '小时', m, '分钟'] : [m, '分', Math.floor(ms / 1000) % 60, '秒'];
  const root = $(id);
  if (root.textContent !== values.join('')) {
    root.classList.toggle('long', h > 999);
    root.replaceChildren(element('b', '', values[0]), values[1], element('b', '', values[2]), values[3]);
  }
}
const pad = n => String(n).padStart(2, '0');
const dateISO = d => d.getFullYear() + '-' + pad(d.getMonth()+1) + '-' + pad(d.getDate());
const clock = d => pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds());
const calendar = d => (d.getFullYear() === new Date().getFullYear() ? '' : d.getFullYear() + '年')
                    + (d.getMonth() + 1) + '月' + d.getDate() + '日';

function action(name, data = {}) {
  try {
    window.BlueTime.action(name, JSON.stringify(data));
    setTimeout(refresh, 240);
  } catch (_) { $('error').hidden = false; }
}
function refresh() {
  if (document.hidden) return;
  try {
    const next = JSON.parse(window.BlueTime.getState());
    if (!next || !next.stats || !next.stats.today || !Array.isArray(next.devices)) {
      throw new Error('Incomplete state');
    }
    state = {...next, auto:next.auto !== false};
  } catch (_) {
    text('error', window.BlueTime ? '暂时无法更新，正在重试。请检查蓝牙及应用权限。' :
      '无法获取记录。请在 BlueTime 应用中打开此页面。');
    $('error').hidden = false;
    $('toggle').disabled = true;
    return;
  }
  $('error').hidden = true;
  $('toggle').disabled = false;
  render();
}
function setTheme(dark) {
  document.body.classList.toggle('dark', dark);
  $('theme').setAttribute('aria-pressed', dark);
  if (window.BlueTime) window.BlueTime.action('theme', JSON.stringify({dark}));
}
let savedTheme;
try { savedTheme = localStorage.getItem('dark'); } catch (_) {}
setTheme(savedTheme == null ? matchMedia('(prefers-color-scheme: dark)').matches : savedTheme === 'true');
$('theme').onclick = () => {
  const dark = !document.body.classList.contains('dark');
  setTheme(dark);
  try { localStorage.setItem('dark', dark); } catch (_) {}
};

function navigate(next) {
  page = next;
  pages.forEach(b => b.setAttribute('aria-current', b.dataset.page === next ? 'page' : 'false'));
  if (state) render();
  window.scrollTo(0,0);
}
pages.forEach(b => b.onclick = () => navigate(b.dataset.page));
$('go-home').onclick = () => navigate('home');
periods.forEach(b => b.onclick = () => {period = b.dataset.period; renderStats();});
$('toggle').onclick = () => {
  if (!state) return;
  if (!state.auto) action('start');
  else if (state.running && state.devices.some(d => d.connected)) showSheet('stop-guide', '关闭自动记录？');
  else action('stop');
};
$('resume').onclick = () => action('refresh');
$('grant').onclick = () => action('start');
$('grant-settings').onclick = () => action('settings');
$('confirm-stop').onclick = () => {hideSheet(); action('stop');};
$('cancel-stop').onclick = () => hideSheet();
$('choose').onclick = () => {
  if (state) {
    showSheet('picker', '切换设备');
    renderPicker();
    if (state.permission && state.bluetooth && state.running) action('refresh');
  }
};
$('help').onclick = () => showSheet('guide', '记录说明与权限');
$('settings').onclick = () => {hideSheet(); action('settings');};
$('import').onclick = () => showSheet('import-guide','导入连接记录');
$('pick-file').onclick = () => {hideSheet(); action('import');};
$('refresh').onclick = () => {
  if (!state.permission) { hideSheet(); action('start'); }
  else action('refresh');
};

function showSheet(content, title) {
  previousFocus = document.activeElement;
  text('sheet-title', title);
  for (const id of ['picker','guide','import-guide','stop-guide']) $(id).hidden = content !== id;
  $('overlay').hidden = false;
  document.querySelector('.sheet').scrollTop = 0;
  document.body.style.overflow = 'hidden';
  document.querySelector('main').inert = true;
  document.querySelector('nav').inert = true;
  $('close').focus();
}
function hideSheet() {
  $('overlay').hidden = true;
  document.body.style.overflow = '';
  document.querySelector('main').inert = false;
  document.querySelector('nav').inert = false;
  if (previousFocus) previousFocus.focus({preventScroll:true});
}
$('close').onclick = hideSheet;
$('overlay').onclick = e => {if (e.target === $('overlay')) hideSheet();};
window.blueTimeBack = () => {
  if (!$('overlay').hidden) hideSheet();
  else if (page !== 'home') navigate('home');
  else return false;
  return true;
};
document.addEventListener('keydown', e => {if (e.key === 'Escape') window.blueTimeBack();});

function connection(device) {
  if (!state.permission) return '未授权';
  if (!state.auto) return '已暂停';
  if (!state.bluetooth) return '蓝牙关闭';
  if (!state.running) return '服务未运行';
  if (!device.connected) return '等待连接';
  return device.playing ? '播放中' : '已连接';
}
function recording(device) {
  return state.auto && state.permission && state.bluetooth && state.running && device.connected;
}
function renderAutomation(s) {
  $('toggle').setAttribute('aria-checked', s.auto);
  $('grant').hidden = $('grant-settings').hidden = s.permission;
  $('resume').hidden = !s.permission || !s.auto || (s.bluetooth && s.running);
  text('resume', s.bluetooth ? '刷新服务' : '开启蓝牙');
  let hint;
  if (!s.auto) hint = s.permission ? '已暂停所有设备的计时' : '已暂停，授权将开启自动记录';
  else if (!s.permission) hint = '等待授权，连接后自动计时';
  else if (!s.bluetooth) hint = '蓝牙已关闭';
  else if (!s.running) hint = '记录服务未运行';
  else if (s.connected) hint = s.playing ? '正在计时 · 音频播放中' : '正在计时 · 音频空闲';
  else if (s.devices.some(d => d.connected)) hint = '等待此设备连接 · 其他设备计时中';
  else hint = '待机中 · 等待耳机连接';
  text('hint', hint);
}
function renderPicker() {
  const version = JSON.stringify([state.id,state.devices,state.permission,state.bluetooth,state.auto,state.running]);
  if (version === pickerVersion) return;
  pickerVersion = version;
  const list = $('devices');
  list.replaceChildren();
  if (!state.devices.length) {
    list.append(element('p','sub',state.permission ? '暂无音频设备，请先在系统设置中配对蓝牙耳机。' : '请允许访问附近的设备，以便识别蓝牙耳机。'));
  }
  for (const d of state.devices) {
    const btn = element('button');
    btn.setAttribute('aria-pressed', d.id === state.id);
    const duplicate = state.devices.some(other => other.id !== d.id && other.name === d.name);
    const label = (d.name || '蓝牙设备') + (duplicate ? ' · ' + d.id.slice(-5) : '');
    btn.append(element('span','', (d.id === state.id ? '✓ ' : '') + label), element('span','pill' + (recording(d)?' on':''),connection(d)));
    btn.onclick = () => {
      hideSheet();
      if (d.id !== state.id) {
        selectedDay = 6;
        action('select', {id:d.id});
      }
    };
    list.append(btn);
  }
  text('refresh', state.permission ? (state.bluetooth ? '刷新设备' : '开启蓝牙') : '允许附近设备');
}
function render() {
  const s = state, selected = Boolean(s.id), home = page === 'home';
  text('permission', s.permission ? '已允许' : '未允许');
  text('notifications', s.notifications ? '已允许' : '未允许');
  text('bluetooth', s.permission ? (s.bluetooth ? '已开启' : '已关闭') : '未知');
  if (!$('overlay').hidden && !$('picker').hidden) renderPicker();
  $('hero').classList.toggle('compact', !home);
  $('summary').hidden = !home;
  $('no-device').hidden = home || selected;
  for (const btn of pages) $(btn.dataset.page).hidden = btn.dataset.page !== page || !selected;
  text('device', s.name || '选择蓝牙设备');
  text('status', connection(s));
  $('status').classList.toggle('on', recording(s));
  if (home) {
    $('brand').style.display = /EAH[ -]?AZ80/i.test(s.name || '') ? '' : 'none';
    $('welcome').hidden = selected;
    text('welcome-hint', s.permission ? '请在系统设置中配对蓝牙耳机。开启自动记录后，连接耳机就能看到连接和播放时间。' :
      '允许访问附近设备后，BlueTime 会自动记录蓝牙耳机的连接和播放时间。数据只保存在本机。');
    $('live').hidden = !selected;
    renderAutomation(s);
    if (selected) {
      metric('today', s.stats.today.connected);
      text('played', s.stats.today.imported && s.stats.today.imported === s.stats.today.connected ? '未知' :
        duration(s.stats.today.playing) + (s.stats.today.imported ? ' *' : ''));
      text('current', recording(s) ? duration(s.current) : '—');
      $('play-note').hidden = !s.stats.today.imported;
      renderDays();
    }
  } else if (selected) {
    if (page === 'stats') renderStats();
    if (page === 'profile') renderProfile();
    if (page === 'log') renderLog();
  }
}
const bars = [];
for (let i=0; i<7; i++) {
  const b = element('button');
  b.append(element('i'), element('span'));
  b.onclick = () => {selectedDay = i; renderDays();};
  document.querySelector('.plot').append(b);
  bars.push(b);
}
function renderDays() {
  const days = state.days;
  const max = Math.max(...days, 1);
  bars.forEach((b, i) => {
    const date = new Date();
    date.setDate(date.getDate() - 6 + i);
    const label = i === 6 ? '今天' : '周' + '日一二三四五六'[date.getDay()];
    b.lastChild.textContent = label;
    b.firstChild.style.height = (days[i] ? Math.max(6,days[i] / max * 78) : 3) + 'px';
    b.firstChild.classList.toggle('zero', !days[i]);
    b.setAttribute('aria-label', calendar(date) + '连接 ' + duration(days[i]));
    b.setAttribute('aria-pressed', i === selectedDay);
    if (i === selectedDay) text('readout', label + ' · ' + duration(days[i]));
  });
}
function renderStats() {
  const {connected, playing, imported} = state.stats[period];
  const idle = Math.max(0, connected - playing - imported);
  const onlyImported = connected && imported === connected;
  periods.forEach(btn => btn.setAttribute('aria-pressed', btn.dataset.period === period));
  metric('period-duration', connected);
  text('period-play', onlyImported ? '未知' : duration(playing));
  text('period-idle', onlyImported ? '未知' : duration(idle));
  text('period-import', duration(imported));
  $('imported-row').hidden = !imported;
  for (const [id, ms] of [['audible',playing], ['silent',idle], ['other',imported]]) {
    $(id).style.width = ms / Math.max(1,connected) * 100 + '%';
  }
  $('estimate').hidden = period !== 'total' || !state.initialHours;
  text('estimate-base', duration(state.initialHours * hour));
  text('estimate-total', duration(connected + state.initialHours * hour));
}
function renderLog() {
  const sessions = state.sessions;
  const list = $('entries');
  const entries = document.createDocumentFragment();
  for (const s of sessions) {
    const start = new Date(s.start), end = new Date(s.open ? Date.now() : s.end);
    const sameDate = dateISO(start) === dateISO(end);
    const entry = element('div','line entry');
    const head = element('div','row');
    head.append(element('b', '',calendar(start)), element('b',s.open?'open':'',duration(Math.max(0, end - start))));
    const range = clock(start) + ' – ' + (s.open ? '记录中' : (sameDate ? '' : calendar(end) + ' ') + clock(end));
    const details = element('div','row sub');
    details.append(element('span','',range), element('span','', s.imported ? '导入 · 播放未知' : '播放 ' + duration(s.playing)));
    entry.append(head, details);
    entries.append(entry);
  }
  list.replaceChildren(entries);
  text('log-note', sessions.length ? '按开始时间排列，最多显示最近 100 条。' : '还没有连接记录。保持自动记录开启，连接耳机后会自动计时。');
}
function renderProfile() {
  $('date').max = dateISO(new Date());
  if (editingId !== state.id) {
    editingId = state.id;
    $('date').value = state.date || '';
    $('price').value = state.price || '';
    $('initial').value = state.initialHours || '';
  }
  updateCost();
}
function updateCost() {
  const price = Number($('price').value), estimate = Number($('initial').value);
  const hours = state.stats.total.connected / hour + estimate;
  text('cost-label', estimate > 0 ? '每小时连接成本（估算）' : '每小时连接成本');
  text('cost', price > 0 && hours > 0 && estimate >= 0 ? '¥' + (price / hours).toFixed(2) : '—');
}
$('profile-form').oninput = updateCost;
$('profile-form').onsubmit = e => {
  e.preventDefault();
  if (!editingId || editingId !== state.id) return;
  action('save', {id:editingId, price:Number($('price').value), date:$('date').value, initialHours:Number($('initial').value)});
};
document.addEventListener('visibilitychange', refresh);
refresh();
setInterval(refresh, 2000);
