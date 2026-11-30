// نظام شكاوي الجامعة — يعمل بفتح الملفات مباشرة. البيانات تُحفظ في متصفحك (localStorage).
const STATUS = { PENDING: 'قيد الانتظار', IN_PROGRESS: 'قيد العمل', DONE: 'تم التعديل بنجاح' };
const CATEGORIES = ['كهرباء', 'مياه وصرف صحي', 'تكييف وتدفئة', 'أثاث ومقاعد', 'نظافة', 'إنترنت وشبكات', 'مصاعد', 'أخرى'];
const ROLE = { STUDENT: 'طالب', HANDLER: 'قسم الصيانة', SUPERVISOR: 'مشرف' };
const HOME = { STUDENT: 'student.html', HANDLER: 'handler.html', SUPERVISOR: 'supervisor.html' };
const USERNAME_RE = /^[A-Za-z0-9_.-]{3,30}$/;

const $ = s => document.querySelector(s);
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const nl2br = s => esc(s).replace(/\n/g, '<br>');
const load = k => JSON.parse(localStorage.getItem(k) || '[]');
const save = (k, v) => localStorage.setItem(k, JSON.stringify(v));
const now = () => new Date().toLocaleString('sv').slice(0, 16);
const me = () => JSON.parse(sessionStorage.getItem('uc_me') || 'null');

async function hash(p) {
  try {
    const b = await crypto.subtle.digest('SHA-256', new TextEncoder().encode('uc:' + p));
    return [...new Uint8Array(b)].map(x => x.toString(16).padStart(2, '0')).join('');
  } catch (e) { return 'p:' + btoa(unescape(encodeURIComponent(p))); }
}

function flash(msg, type = 'ok') {
  $('#flash').innerHTML = `<div class="alert alert-${type}">${esc(msg)}</div>`;
  window.scrollTo(0, 0);
}

async function seed() {
  const users = load('uc_users');
  if (!users.some(u => u.role === 'SUPERVISOR')) {
    users.push({ username: 'supervisor', name: 'المشرف العام', role: 'SUPERVISOR', pass: await hash('admin123') });
    save('uc_users', users);
  }
}

function header(u) {
  $('#userbox').innerHTML = u
    ? `<span class="who">${esc(u.name)} <small class="role">${ROLE[u.role]}</small></span><button class="btn btn-ghost btn-sm" id="logout">تسجيل الخروج</button>`
    : '';
  if (u) $('#logout').onclick = () => { sessionStorage.removeItem('uc_me'); location.href = 'index.html'; };
}

function stats(list) {
  const c = s => list.filter(x => x.status === s).length;
  return `<div class="stats"><div class="stat"><b>${list.length}</b><span>الكل</span></div>
    <div class="stat st-p"><b>${c('PENDING')}</b><span>قيد الانتظار</span></div>
    <div class="stat st-i"><b>${c('IN_PROGRESS')}</b><span>قيد العمل</span></div>
    <div class="stat st-d"><b>${c('DONE')}</b><span>تم التعديل</span></div></div>`;
}

const badge = s => `<span class="badge s-${s}">${STATUS[s]}</span>`;

function card(c, showStudent, editable) {
  return `<article class="card">
    <div class="card-head"><h3>#${c.id} ${esc(c.title)}</h3>${badge(c.status)}</div>
    <div class="meta"><span>📂 ${esc(c.category)}</span><span>📍 ${esc(c.location)}</span><span>🕒 ${esc(c.created)}</span>
    ${showStudent ? `<span>👤 ${esc(c.studentName)} (${esc(c.student)})</span>` : ''}</div>
    <p class="desc">${nl2br(c.description)}</p>
    ${c.image ? `<a href="${c.image}" target="_blank"><img class="thumb" src="${c.image}" alt="صورة الشكوى"></a>` : ''}
    ${c.note ? `<div class="note"><strong>ملاحظة قسم الصيانة:</strong><br>${nl2br(c.note)}</div>` : ''}
    ${editable ? `<div class="edit" data-id="${c.id}">
      <select>${Object.entries(STATUS).map(([k, v]) => `<option value="${k}" ${k === c.status ? 'selected' : ''}>${v}</option>`).join('')}</select>
      <textarea maxlength="500" placeholder="ملاحظة للطالب (اختياري)">${esc(c.note)}</textarea>
      <button class="btn save">حفظ التعديل</button></div>` : ''}
  </article>`;
}

function filters(current, onPick) {
  const items = [['', 'الكل'], ...Object.entries(STATUS)];
  $('#filters').innerHTML = items.map(([k, v]) => `<a href="#" class="chip ${k === current ? 'active' : ''}" data-f="${k}">${v}</a>`).join('');
  $('#filters').onclick = e => { const f = e.target.dataset.f; if (f !== undefined) { e.preventDefault(); onPick(f); } };
}

// ---------- الصفحات ----------
function loginPage() {
  const u = me(); if (u) { location.href = HOME[u.role]; return; }
  const m = new URLSearchParams(location.search).get('m');
  if (m === 'registered') flash('تم إنشاء حسابك، سجّل الدخول الآن.');
  $('#loginForm').onsubmit = async e => {
    e.preventDefault();
    const f = new FormData(e.target), username = f.get('username').trim();
    const user = load('uc_users').find(x => x.username === username);
    if (!user || user.pass !== await hash(f.get('password'))) return flash('اسم المستخدم أو كلمة السر غير صحيحة.', 'err');
    sessionStorage.setItem('uc_me', JSON.stringify({ username: user.username, name: user.name, role: user.role }));
    location.href = HOME[user.role];
  };
}

function registerPage() {
  $('#regForm').onsubmit = async e => {
    e.preventDefault();
    const f = new FormData(e.target), name = f.get('name').trim(), username = f.get('username').trim();
    const p1 = f.get('password'), p2 = f.get('password2'), users = load('uc_users');
    if (name.length < 2) return flash('الاسم قصير.', 'err');
    if (!USERNAME_RE.test(username)) return flash('الرقم الجامعي: أحرف إنجليزية أو أرقام فقط (3 إلى 30).', 'err');
    if (p1.length < 6) return flash('كلمة السر يجب ألا تقل عن 6 أحرف.', 'err');
    if (p1 !== p2) return flash('كلمتا السر غير متطابقتين.', 'err');
    if (users.some(x => x.username === username)) return flash('هذا الرقم الجامعي مسجّل مسبقاً.', 'err');
    users.push({ username, name, role: 'STUDENT', pass: await hash(p1) });
    save('uc_users', users);
    location.href = 'index.html?m=registered';
  };
}

// تصغير الصورة حتى لا تمتلئ مساحة التخزين
function shrink(file) {
  return new Promise((resolve, reject) => {
    const img = new Image(), url = URL.createObjectURL(file);
    img.onload = () => {
      const k = Math.min(1, 800 / Math.max(img.width, img.height));
      const c = document.createElement('canvas');
      c.width = Math.round(img.width * k); c.height = Math.round(img.height * k);
      c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
      URL.revokeObjectURL(url);
      resolve(c.toDataURL('image/jpeg', 0.7));
    };
    img.onerror = () => reject(new Error('bad'));
    img.src = url;
  });
}

function studentPage(u) {
  $('#category').innerHTML = CATEGORIES.map(c => `<option>${c}</option>`).join('');
  const render = () => {
    const mine = load('uc_complaints').filter(c => c.student === u.username).reverse();
    $('#stats').innerHTML = stats(mine);
    $('#list').innerHTML = mine.map(c => card(c, false, false)).join('') || '<p class="empty">لم تقدّم أي شكوى بعد.</p>';
  };
  $('#complaintForm').onsubmit = async e => {
    e.preventDefault();
    const f = new FormData(e.target), file = f.get('image');
    let image = '';
    if (file && file.size) {
      if (!file.type.startsWith('image/')) return flash('الملف المرفق ليس صورة.', 'err');
      try { image = await shrink(file); } catch (x) { return flash('تعذرت قراءة الصورة.', 'err'); }
    }
    const all = load('uc_complaints');
    const t = now();
    all.push({
      id: all.reduce((m, c) => Math.max(m, c.id), 0) + 1, student: u.username, studentName: u.name,
      category: f.get('category'), location: f.get('location').trim(), title: f.get('title').trim(),
      description: f.get('description').trim(), image, status: 'PENDING', note: '', handler: '', created: t, updated: t
    });
    try { save('uc_complaints', all); } catch (x) { return flash('مساحة التخزين ممتلئة، جرّب بدون صورة.', 'err'); }
    e.target.reset(); render();
    flash('تم إرسال الشكوى بنجاح، وهي الآن قيد الانتظار.');
  };
  render();
}

function handlerPage(u) {
  let f = '';
  const render = () => {
    const all = load('uc_complaints'), shown = all.filter(c => !f || c.status === f).reverse();
    $('#stats').innerHTML = stats(all);
    filters(f, v => { f = v; render(); });
    $('#list').innerHTML = shown.map(c => card(c, true, true)).join('') || '<p class="empty">لا توجد شكاوي في هذه الحالة.</p>';
  };
  $('#list').onclick = e => {
    if (!e.target.classList.contains('save')) return;
    const box = e.target.closest('.edit'), id = +box.dataset.id, all = load('uc_complaints');
    const c = all.find(x => x.id === id); if (!c) return;
    c.status = box.querySelector('select').value;
    c.note = box.querySelector('textarea').value.trim().slice(0, 500);
    c.handler = u.name; c.updated = now();
    save('uc_complaints', all); render(); flash('تم حفظ التعديل.');
  };
  render();
}

function supervisorPage() {
  let f = '';
  const render = () => {
    const all = load('uc_complaints'), shown = all.filter(c => !f || c.status === f).reverse();
    $('#stats').innerHTML = stats(all);
    filters(f, v => { f = v; render(); });
    $('#rows').innerHTML = shown.map(c => `<tr><td>${c.id}</td><td>${esc(c.studentName)}<br><small>${esc(c.student)}</small></td>
      <td><details><summary>${esc(c.title)}</summary><p>${nl2br(c.description)}</p>${c.note ? `<p class="note">${nl2br(c.note)}</p>` : ''}</details>
      ${c.image ? `<a href="${c.image}" target="_blank">📷 الصورة</a>` : ''}</td>
      <td>${esc(c.category)}<br><small>${esc(c.location)}</small></td><td>${badge(c.status)}</td>
      <td>${esc(c.handler) || '—'}</td><td><small>${esc(c.created)}<br>${esc(c.updated)}</small></td></tr>`).join('')
      || '<tr><td colspan="7" class="empty">لا توجد شكاوي.</td></tr>';
    const staff = load('uc_users').filter(x => x.role === 'HANDLER');
    $('#staff').innerHTML = staff.map(x => `<li><span>${esc(x.name)} <small>(${esc(x.username)})</small></span>
      <button class="btn btn-danger btn-sm" data-del="${esc(x.username)}">حذف</button></li>`).join('') || '<li class="empty">لا توجد حسابات بعد.</li>';
  };
  $('#staff').onclick = e => {
    const n = e.target.dataset.del; if (!n) return;
    save('uc_users', load('uc_users').filter(x => !(x.username === n && x.role === 'HANDLER')));
    render(); flash('تم حذف الحساب.');
  };
  $('#staffForm').onsubmit = async e => {
    e.preventDefault();
    const d = new FormData(e.target), name = d.get('name').trim(), username = d.get('username').trim(), pass = d.get('password');
    const users = load('uc_users');
    if (name.length < 2 || !USERNAME_RE.test(username) || pass.length < 6) return flash('تأكد من البيانات.', 'err');
    if (users.some(x => x.username === username)) return flash('اسم المستخدم مستخدم مسبقاً.', 'err');
    users.push({ username, name, role: 'HANDLER', pass: await hash(pass) });
    save('uc_users', users); e.target.reset(); render(); flash('تم إنشاء حساب قسم الصيانة.');
  };
  render();
}

// ---------- البداية ----------
(async function () {
  await seed();
  const page = document.body.dataset.page, u = me();
  header(u);
  if (page === 'login') return loginPage();
  if (page === 'register') return registerPage();
  const need = { student: 'STUDENT', handler: 'HANDLER', supervisor: 'SUPERVISOR' }[page];
  if (!u) { location.href = 'index.html'; return; }
  if (u.role !== need) { location.href = HOME[u.role]; return; }
  ({ student: studentPage, handler: handlerPage, supervisor: supervisorPage })[page](u);
})();
