'use strict';

const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));

const S = {
  status: null,
  projects: [],
  builds: [],
  tab: 'home',
  logBuild: null,
  logTimer: null,
  search: '',
  config: '',
};

function api(method, args = {}) {
  if (!window.Native || !window.Native.api) return Promise.reject(new Error('Native bridge 不可用'));
  let raw;
  try { raw = window.Native.api(method, JSON.stringify(args || {})); }
  catch (e) { return Promise.reject(e); }
  let res;
  try { res = JSON.parse(raw); } catch (e) { return Promise.reject(new Error('返回数据解析失败')); }
  if (!res.ok) return Promise.reject(new Error(res.error || '操作失败'));
  return Promise.resolve(res.data);
}

function esc(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
}

function fmtBytes(n) {
  n = Number(n || 0);
  if (n < 1024) return n + ' B';
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB';
  return (n / 1024 / 1024).toFixed(1) + ' MB';
}

function fmtTime(ms) {
  if (!ms) return '—';
  return new Date(ms).toLocaleString('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' });
}

function fmtDuration(a, b) {
  if (!a) return '';
  const end = b || Date.now();
  const s = Math.max(0, Math.round((end - a) / 1000));
  if (s < 60) return s + ' 秒';
  return Math.floor(s / 60) + ' 分 ' + (s % 60) + ' 秒';
}

function statusChip(st) {
  const map = {
    success: ['ok', '成功'], failed: ['bad', '失败'], running: ['run', '构建中'],
    queued: ['run', '排队'], cancelled: ['bad', '已取消'], none: ['', '未构建'],
  };
  const m = map[st] || ['', st || '未知'];
  return `<span class="chip ${m[0]}">${esc(m[1])}</span>`;
}

function toast(s) {
  const t = $('#toast');
  t.textContent = s;
  t.classList.add('show');
  clearTimeout(t._timer);
  t._timer = setTimeout(() => t.classList.remove('show'), 2600);
}

async function copyText(text, okMsg = '已复制') {
  try {
    if (navigator.clipboard && window.isSecureContext) await navigator.clipboard.writeText(text);
    else {
      const ta = document.createElement('textarea');
      ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0';
      document.body.appendChild(ta); ta.select(); document.execCommand('copy'); ta.remove();
    }
    toast(okMsg);
  } catch (e) { toast('复制失败'); }
}

function switchTab(tab) {
  S.tab = tab;
  $$('.view').forEach(v => v.classList.add('hidden'));
  const v = $('#view-' + tab);
  if (v) v.classList.remove('hidden');
  $$('.tab').forEach(t => t.classList.toggle('active', t.dataset.tab === tab));
  if (tab === 'mcp') loadConfig();
  window.scrollTo({ top: 0, behavior: 'smooth' });
}

function renderStatus() {
  const st = S.status || {};
  const mcp = st.mcp || {};
  const tc = st.toolchain || {};
  const counts = st.counts || {};
  const running = !!mcp.running;
  const dot = $('#engineDot');
  dot.className = 'dot ' + (running ? 'on' : 'warn');
  $('#engineText').textContent = running ? '引擎在线' : '引擎离线';
  $('#statToolchain').textContent = tc.ready ? '就绪' : '缺失';
  $('#statToolchain').style.color = tc.ready ? 'var(--green)' : 'var(--red)';
  $('#statToolchainSub').textContent = tc.ready ? 'Gradle 8.11.1 · SDK 34/35' : '请导入 ZIP';
  $('#statMcp').textContent = running ? '在线' : '离线';
  $('#statMcp').style.color = running ? 'var(--green)' : 'var(--red)';
  $('#statMcpSub').textContent = '127.0.0.1:' + (mcp.port || '—');
  $('#statProjects').textContent = (st.projects || []).length;
  $('#statBuilds').textContent = counts.success || 0;
  $('#statBuildsSub').textContent = `共 ${counts.total || 0} 次 · 失败 ${counts.failed || 0}`;
  const inst = st.installer || {};
  const showBanner = !tc.ready || inst.importing;
  $('#setupBanner').classList.toggle('hidden', !showBanner);
  if (inst.importing) {
    $('#setupBanner').innerHTML = `<div><strong>工具链导入中 ${inst.progress || 0}%</strong><p>${esc(inst.message || '请稍候')}</p></div><button class="btn small" data-action="go-settings">查看</button>`;
  } else if (!tc.ready) {
    $('#setupBanner').innerHTML = `<div><strong>工具链尚未导入</strong><p>导入一次 JDK + aapt2 + Kotlin，之后完全离线编译。</p></div><button class="btn small" data-action="import-toolchain">导入工具链</button>`;
  }
}

function projectCard(p, compact = false) {
  const st = p.lastStatus || 'none';
  return `<div class="project-card" data-project="${esc(p.id)}">
    <div class="p-icon">⚒</div>
    <div class="p-main">
      <div class="p-title"><span>${esc(p.name || '未命名')}</span>${statusChip(st)}</div>
      <div class="p-sub">${esc(p.appId || '未解析包名')} · ${p.lastBuildAt ? '上次 ' + fmtTime(p.lastBuildAt) : '尚未构建'}</div>
      <div class="p-path">${esc(p.path || '')}</div>
    </div>
    <div class="p-actions">
      <button class="btn primary" data-build="${esc(p.id)}">构建</button>
      <button class="more" data-menu-project="${esc(p.id)}">⋯</button>
    </div>
  </div>`;
}

function buildCard(b, compact = false) {
  const pct = Math.max(0, Math.min(100, Number(b.progress || 0)));
  const cls = b.status === 'success' ? 'ok' : (b.status === 'failed' || b.status === 'cancelled') ? 'bad' : '';
  let actions = `<button class="btn" data-log="${esc(b.id)}">日志</button>`;
  if (b.status === 'success' && b.apkPath) {
    actions += `<button class="btn primary" data-install="${esc(b.id)}">安装</button>`;
  }
  if (b.status === 'running' || b.status === 'queued') {
    actions += `<button class="btn danger" data-cancel="${esc(b.id)}">取消</button>`;
  }
  return `<div class="build-card" data-log="${esc(b.id)}">
    <div class="build-top">
      <div class="build-name">${esc(b.projectName || '未命名项目')}</div>
      ${statusChip(b.status)}
    </div>
    <div class="progress ${cls}"><i style="width:${pct}%"></i></div>
    <div class="build-step">${esc(b.step || '')} · ${pct}%</div>
    <div class="build-meta">
      <span>${fmtTime(b.startedAt)}</span>
      <span>${fmtDuration(b.startedAt, b.finishedAt)}</span>
      ${b.apkSize ? `<span>${fmtBytes(b.apkSize)}</span>` : ''}
      ${b.engine ? `<span>${b.engine === 'gradle' ? 'Gradle' : 'Lite'}</span>` : ''}
      ${b.appId ? `<span>${esc(b.appId)}</span>` : ''}
    </div>
    ${b.error ? `<div class="err">${esc(b.error)}</div>` : ''}
    <div class="build-foot"><span class="muted">${esc(b.id || '')}</span><div class="row gap" style="margin:0">${actions}</div></div>
  </div>`;
}

function emptyBox(title, sub) {
  return `<div class="empty"><b>${esc(title)}</b>${esc(sub || '')}</div>`;
}

function renderHome() {
  const builds = S.builds.slice(0, 3);
  $('#homeBuilds').innerHTML = builds.length ? builds.map(b => buildCard(b, true)).join('') : emptyBox('还没有构建', '添加项目后点“构建”，全在本机完成。');
  const ps = S.projects.slice(0, 3);
  $('#homeProjects').innerHTML = ps.length ? ps.map(p => projectCard(p, true)).join('') : emptyBox('还没有项目', '支持 /sdcard 本地目录或远程 ZIP。');
}

function renderProjects() {
  const q = S.search.trim().toLowerCase();
  const list = S.projects.filter(p => !q || [p.name, p.appId, p.path].join(' ').toLowerCase().includes(q));
  $('#projectList').innerHTML = list.length ? list.map(p => projectCard(p)).join('') : emptyBox(S.projects.length ? '没有匹配项目' : '还没有项目', '点右上角“添加”，选择本地目录或远程 ZIP。');
}

function renderBuilds() {
  $('#buildList').innerHTML = S.builds.length ? S.builds.map(b => buildCard(b)).join('') : emptyBox('还没有构建记录', '构建会在这里显示进度、日志和 APK。');
}

function renderMcp() {
  const mcp = (S.status && S.status.mcp) || {};
  const running = !!mcp.running;
  const port = mcp.port || 8765;
  $('#mcpDot').className = 'dot ' + (running ? 'on' : 'warn');
  $('#mcpState').textContent = running ? '运行中' : '未运行';
  $('#mcpState').className = 'chip ' + (running ? 'ok' : 'bad');
  $('#mcpUrl').textContent = `http://127.0.0.1:${port}/mcp`;
  $('#mcpToken').textContent = mcp.token || '—';
  renderToolList();
  if ($('#mcpConfig')) $('#mcpConfig').textContent = S.config || '加载中…';
}

function renderToolList() {
  const el = $('#toolList');
  if (!el || el.dataset.done === '1') return;
  el.dataset.done = '1';
  const tools = [
    ['buildbox_info', '查看引擎、MCP、工具链和项目统计'],
    ['list_projects', '列出已登记项目'],
    ['add_project', '添加本地路径或远程 ZIP / GitHub'],
    ['remove_project', '移除项目登记'],
    ['build_project', '编译打包（默认等待完成）'],
    ['start_build', '异步启动构建，立即返回 build_id'],
    ['get_build', '查询构建状态与 APK 路径'],
    ['wait_build', '等待构建结束'],
    ['list_builds', '最近构建记录'],
    ['get_build_log', '读取构建日志'],
    ['install_build', '拉起系统安装器'],
    ['cancel_build', '取消构建'],
    ['toolchain_status', 'JDK / aapt2 / Gradle / SDK 状态'],
    ['import_toolchain', '导入 toolchain.zip'],
    ['list_project_files', '列出项目文件'],
    ['read_project_file', '读取项目文件'],
    ['write_project_file', '改代码后重新构建'],
    ['mcp_config', '生成客户端配置'],
  ];
  el.innerHTML = tools.map(function(x){ return '<div class="tool"><b>'+x[0]+'</b><p>'+x[1]+'</p></div>'; }).join('');
}

function renderSettings() {
  const st = S.status || {};
  const tc = st.toolchain || {};
  const inst = st.installer || {};
  $('#tcChip').textContent = tc.ready ? '就绪' : (inst.importing ? '导入中' : '未就绪');
  $('#tcChip').className = 'chip ' + (tc.ready ? 'ok' : (inst.importing ? 'run' : 'bad'));
  const missing = (tc.missing || []).map(x => `<div class="bad">${esc(x)}</div>`).join('');
  $('#tcDetails').innerHTML = `
    <dt>路径</dt><dd>${esc(tc.root || '—')}</dd>
    <dt>大小</dt><dd>${fmtBytes(tc.bytes || 0)}</dd>
    <dt>aapt2</dt><dd>${esc(tc.aapt2 || '—')}</dd>
    <dt>JDK</dt><dd class="${tc.jdk ? 'good' : 'bad'}">${tc.jdk ? '已内置' : '缺少'}</dd>
    <dt>Kotlin</dt><dd class="${tc.kotlin ? 'good' : 'bad'}">${tc.kotlin ? '已内置' : '缺少'}</dd>
    <dt>Gradle</dt><dd class="${tc.gradle ? 'good' : 'bad'}">${tc.gradle ? '8.11.1 + AGP' : '缺少'}</dd>
    <dt>SDK</dt><dd class="${tc.sdk ? 'good' : 'bad'}">${tc.sdk ? '34 / 35' : '缺少'}</dd>
    ${missing ? `<dt>缺失</dt><dd>${missing}</dd>` : ''}`;
  const mcp = st.mcp || {};
  if (document.activeElement !== $('#setPort')) $('#setPort').value = mcp.port || 8765;
  if (document.activeElement !== $('#setToken')) $('#setToken').value = mcp.token || '';
  $('#setLan').checked = !!mcp.lan;
  $('#deviceInfo').innerHTML = `<dt>设备</dt><dd>${esc(st.device || '—')}</dd><dt>版本</dt><dd>APKForge 1.0.0</dd><dt>构建数</dt><dd>${(st.counts || {}).total || 0}</dd>`;
}

function renderAll() {
  renderStatus();
  renderHome();
  renderProjects();
  renderBuilds();
  renderMcp();
  renderSettings();
}

async function refreshAll() {
  try {
    const st = await api('status');
    S.status = st;
    S.projects = st.projects || [];
    S.builds = st.builds || [];
    renderAll();
  } catch (e) {
    $('#engineText').textContent = '连接失败';
    $('#engineDot').className = 'dot warn';
  }
}

async function poll() {
  if (document.hidden || !S.status) return;
  try {
    const st = await api('status');
    S.status = st;
    S.projects = st.projects || [];
    S.builds = st.builds || [];
    renderStatus();
    renderHome();
    renderProjects();
    renderBuilds();
    renderMcp();
    renderSettings();
    if (S.logBuild) refreshLog(S.logBuild, true);
  } catch (e) { /* keep old UI */ }
}

function openModal(html) {
  $('#modalCard').innerHTML = html;
  $('#modalRoot').classList.remove('hidden');
}

function closeModal() {
  $('#modalRoot').classList.add('hidden');
  $('#modalCard').innerHTML = '';
  if (S.logTimer) { clearInterval(S.logTimer); S.logTimer = null; }
  S.logBuild = null;
}

function addProjectModal() {
  openModal(`<h2>添加项目</h2><div class="sub">本地目录或远程 ZIP（支持 GitHub 仓库链接）</div>
    <div class="seg"><button class="active" data-seg="local">本地路径</button><button data-seg="remote">远程 ZIP</button></div>
    <div id="addLocal">
      <label class="field"><span>项目目录</span><div class="path-row"><input id="addPath" placeholder="/sdcard/Download/MyApp"><button class="btn small" data-action="pick-project">选择</button></div></label>
      <p class="form-note">支持标准 Gradle 结构（app/src/main/...）或带 buildbox.json 的项目。</p>
    </div>
    <div id="addRemote" class="hidden">
      <label class="field"><span>ZIP / GitHub 地址</span><input id="addUrl" placeholder="https://github.com/user/repo"></label>
      <p class="form-note">会下载并解压到应用私有目录，之后可离线重复构建。</p>
    </div>
    <label class="field"><span>显示名称（可选）</span><input id="addName" placeholder="自动识别"></label>
    <div class="modal-actions"><button class="btn" data-action="close-modal">取消</button><button class="btn primary" data-action="add-submit">添加</button></div>`);
  $$('#modalCard [data-seg]').forEach(b => b.onclick = () => {
    $$('#modalCard [data-seg]').forEach(x => x.classList.toggle('active', x === b));
    $('#addLocal').classList.toggle('hidden', b.dataset.seg !== 'local');
    $('#addRemote').classList.toggle('hidden', b.dataset.seg !== 'remote');
  });
}

async function addProjectSubmit() {
  const local = !$('#addLocal').classList.contains('hidden');
  const name = ($('#addName') || {}).value || '';
  try {
    let res;
    if (local) {
      const path = ($('#addPath') || {}).value || '';
      if (!path.trim()) return toast('请填写项目目录');
      res = await api('addProject', { path: path.trim(), name: name.trim() });
      toast('项目已添加');
      closeModal();
    } else {
      const url = ($('#addUrl') || {}).value || '';
      if (!url.trim()) return toast('请填写 ZIP / GitHub 地址');
      res = await api('addProject', { url: url.trim(), name: name.trim() });
      toast('正在下载项目…');
      closeModal();
    }
    await refreshAll();
  } catch (e) { toast(e.message); }
}

function buildModal(projectId) {
  const p = S.projects.find(x => x.id === projectId);
  if (!p) return toast('项目不存在');
  openModal(`<h2>构建 ${esc(p.name)}</h2><div class="sub">${esc(p.appId || '')} · 本机编译，不联网</div>
    <label class="check"><input id="optClean" type="checkbox"><span>清理构建目录（clean）</span></label>
    <label class="check"><input id="optInstall" type="checkbox"><span>构建成功后拉起系统安装器</span></label>
    <p class="form-note">Gradle 工程自动使用 Gradle + AGP（支持 Compose）；普通工程使用 Lite 引擎。首次 Gradle 构建会下载依赖。</p>
    <div class="modal-actions"><button class="btn" data-action="close-modal">取消</button><button class="btn primary" data-action="build-submit" data-project="${esc(p.id)}">开始构建</button></div>`);
}

async function buildSubmit(projectId) {
  const clean = !!($('#optClean') || {}).checked;
  const install = !!($('#optInstall') || {}).checked;
  try {
    const b = await api('build', { project: projectId, clean, install });
    closeModal();
    toast('已开始构建');
    switchTab('builds');
    setTimeout(() => openLog(b.id), 450);
    await refreshAll();
  } catch (e) { toast(e.message); }
}

async function openLog(id) {
  S.logBuild = id;
  openModal(`<div class="log-head"><div><h2 style="font-size:17px">构建日志</h2><div class="sub" id="logSub">${esc(id)}</div></div><div class="row gap" style="margin:0"><button class="btn small" data-action="copy-log">复制</button><button class="btn small" data-action="close-modal">关闭</button></div></div><pre id="logPre" class="log-pre">加载中…</pre>`);
  await refreshLog(id);
  if (S.logTimer) clearInterval(S.logTimer);
  S.logTimer = setInterval(() => refreshLog(id, true), 1200);
}

async function refreshLog(id, quiet) {
  try {
    const d = await api('getLog', { build_id: id, tail: 800 });
    const pre = $('#logPre');
    if (!pre) return;
    const stick = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 30;
    pre.textContent = d.log || '(暂无日志)';
    if (stick) pre.scrollTop = pre.scrollHeight;
    const b = d.build || {};
    $('#logSub').textContent = `${b.projectName || ''} · ${b.status || ''} · ${b.step || ''}`;
  } catch (e) { if (!quiet) toast(e.message); }
}

async function installBuild(id) {
  try {
    const b = await api('installBuild', { build_id: id });
    if (b.installStatus && b.installStatus.indexOf('needs_install_permission') >= 0) toast('请先允许安装未知应用');
    else toast('已拉起安装器，请在系统弹窗确认');
    await refreshAll();
  } catch (e) { toast(e.message); }
}

async function importToolchain(path) {
  try {
    await api('importToolchain', path ? { path } : {});
    toast('开始导入工具链…');
    switchTab('settings');
    setTimeout(refreshAll, 800);
  } catch (e) { toast(e.message); }
}

async function loadConfig() {
  try {
    S.config = await api('mcpConfig');
    $('#mcpConfig').textContent = S.config;
  } catch (e) { $('#mcpConfig').textContent = '加载失败: ' + e.message; }
}

function projectMenu(id) {
  const p = S.projects.find(x => x.id === id);
  if (!p) return;
  openModal(`<h2>${esc(p.name)}</h2><div class="sub">${esc(p.appId || '')}</div>
    <div class="kv"><dt>路径</dt><dd>${esc(p.path)}</dd><dt>来源</dt><dd>${esc(p.source || 'local')}</dd><dt>上次构建</dt><dd>${fmtTime(p.lastBuildAt)}</dd></div>
    <div class="modal-actions"><button class="btn" data-action="copy-project-path" data-path="${esc(p.path)}">复制路径</button><button class="btn danger" data-action="remove-project" data-project="${esc(p.id)}">移除</button><button class="btn primary" data-action="build-modal" data-project="${esc(p.id)}">构建</button></div>`);
}

async function removeProject(id) {
  try {
    await api('removeProject', { project: id });
    closeModal();
    toast('已移除项目（磁盘文件未删除）');
    await refreshAll();
  } catch (e) { toast(e.message); }
}

async function saveSettings() {
  try {
    const port = parseInt($('#setPort').value || '8765', 10);
    const token = $('#setToken').value.trim();
    const lan = $('#setLan').checked;
    const mcp = await api('saveSettings', { port, token, lan });
    toast('已保存，MCP 已重启');
    await refreshAll();
    renderMcp();
  } catch (e) { toast(e.message); }
}

function randomToken() {
  const a = new Uint8Array(16);
  crypto.getRandomValues(a);
  return Array.from(a).map(x => x.toString(16).padStart(2, '0')).join('');
}

function bind() {
  document.addEventListener('click', async (e) => {
    const t = e.target.closest('[data-action],[data-tab],[data-build],[data-log],[data-install],[data-cancel],[data-menu-project],[data-project]');
    if (!t) return;
    const d = t.dataset;
    if (d.tab) { switchTab(d.tab); return; }
    if (d.build) { buildModal(d.build); return; }
    if (d.log) { e.stopPropagation(); openLog(d.log); return; }
    if (d.install) { e.stopPropagation(); installBuild(d.install); return; }
    if (d.cancel) { e.stopPropagation(); try { await api('cancelBuild', { build_id: d.cancel }); toast('已请求取消'); await refreshAll(); } catch (err) { toast(err.message); } return; }
    if (d.menuProject) { e.stopPropagation(); projectMenu(d.menuProject); return; }
    if (d.project && !d.action) { e.stopPropagation(); projectMenu(d.project); return; }
    const a = d.action;
    if (a === 'add-project') addProjectModal();
    else if (a === 'go-builds') switchTab('builds');
    else if (a === 'go-projects') switchTab('projects');
    else if (a === 'go-settings' || a === 'settings') switchTab('settings');
    else if (a === 'close-modal') closeModal();
    else if (a === 'pick-project') { try { await api('pickProject'); } catch (err) { toast(err.message); } }
    else if (a === 'import-toolchain') importToolchain();
    else if (a === 'pick-toolchain') { try { await api('pickZip'); } catch (err) { toast(err.message); } }
    else if (a === 'add-submit') addProjectSubmit();
    else if (a === 'build-submit') buildSubmit(d.project);
    else if (a === 'build-modal') buildModal(d.project);
    else if (a === 'refresh') refreshAll();
    else if (a === 'save-settings') saveSettings();
    else if (a === 'regen-token') { $('#setToken').value = randomToken(); toast('已生成新 Token，保存后生效'); }
    else if (a === 'restart-mcp') { try { await api('restartServer'); toast('MCP 已重启'); await refreshAll(); } catch (err) { toast(err.message); } }
    else if (a === 'copy-mcp-url') copyText((S.status && S.status.mcp && `http://127.0.0.1:${S.status.mcp.port}/mcp`) || '');
    else if (a === 'copy-token') copyText((S.status && S.status.mcp && S.status.mcp.token) || '');
    else if (a === 'copy-config') copyText(S.config || '');
    else if (a === 'copy-log') copyText(($('#logPre') || {}).textContent || '');
    else if (a === 'copy-project-path') copyText(d.path || '');
    else if (a === 'remove-project') removeProject(d.project);
    else if (a === 'install-perm') { try { await api('openInstallSettings'); } catch (err) { toast(err.message); } }
    else if (a === 'battery-perm') { try { await api('openBatterySettings'); } catch (err) { toast(err.message); } }
    else if (a === 'overlay-perm') { try { await api('openOverlaySettings'); } catch (err) { toast(err.message); } }
  });

  const search = $('#projectSearch');
  if (search) search.addEventListener('input', () => { S.search = search.value; renderProjects(); });

  document.addEventListener('visibilitychange', () => { if (!document.hidden) poll(); });
}

window.onPickedPath = function (path) {
  const el = $('#addPath');
  if (el) { el.value = path; toast('已选择目录'); }
  else toast('已选择: ' + path);
};
window.onPickedZip = function (path) { importToolchain(path); };
window.onAsync = function (msg, tab) { toast(msg); refreshAll().then(() => { if (tab) switchTab(tab); }); };
window.onAsyncError = function (msg) { toast('失败: ' + msg); };

document.addEventListener('DOMContentLoaded', async () => {
  bind();
  await refreshAll();
  loadConfig();
  setInterval(poll, 2500);
});
