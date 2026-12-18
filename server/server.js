// 老人微信AI助手后端
// 定位：大创「账号 + 云服务器 + 子女端网站」系统的主体。
// 子女网站注册 → 创建老人 → 生成绑定码 → 老人 App 输入绑定码一次 → 获取设备 token，
// 之后老人 App 用 token 自动同步关系映射和聊天记录，老人不记账号密码。
const express = require('express');
const crypto = require('crypto');
const db = require('./db');

const app = express();
// 日志是批量上报的（一次最多几百条），默认 100kb 会撑爆 → 413，日志永远传不上去
app.use(express.json({ limit: '2mb' }));

// CORS：允许未来的子女端网站跨域调用（现在先全放开，上线再收紧）
app.use((req, res, next) => {
  res.set('Access-Control-Allow-Origin', '*');
  res.set('Access-Control-Allow-Headers', 'Content-Type, Authorization');
  res.set('Access-Control-Allow-Methods', 'GET, POST, PUT, DELETE, OPTIONS');
  if (req.method === 'OPTIONS') return res.sendStatus(200);
  next();
});

const PORT = process.env.PORT || 3000;

// ===== 工具函数 =====
function hashPassword(password) {
  const salt = crypto.randomBytes(16).toString('hex');
  const hash = crypto.scryptSync(password, salt, 64).toString('hex');
  return `${salt}:${hash}`;
}

function verifyPassword(password, stored) {
  const [salt, hash] = String(stored).split(':');
  const test = crypto.scryptSync(password, salt, 64).toString('hex');
  return crypto.timingSafeEqual(Buffer.from(hash, 'hex'), Buffer.from(test, 'hex'));
}

function randomToken() {
  return crypto.randomBytes(32).toString('hex');
}

// 6 位数字绑定码（老人账号的唯一凭证，永久有效；换设备重输同一码即重登，历史数据都在）
function randomBindCode() {
  return String(crypto.randomInt(100000, 1000000));
}

// ===== 鉴权中间件 =====
function authUser(req, res, next) {
  const token = (req.headers.authorization || '').replace(/^Bearer\s+/i, '');
  const user = token ? db.prepare('SELECT * FROM users WHERE token = ?').get(token) : null;
  if (!user) return res.status(401).json({ error: '未登录或登录已过期' });
  req.user = user;
  next();
}

function authElder(req, res, next) {
  const token = (req.headers.authorization || '').replace(/^Bearer\s+/i, '');
  const elder = token ? db.prepare('SELECT * FROM elders WHERE token = ?').get(token) : null;
  if (!elder) return res.status(401).json({ error: '未绑定或绑定已失效' });
  req.elder = elder;
  next();
}

// 管理员鉴权
function authAdmin(req, res, next) {
  const token = (req.headers.authorization || '').replace(/^Bearer\s+/i, '');
  const user = token ? db.prepare('SELECT * FROM users WHERE token = ?').get(token) : null;
  if (!user) return res.status(401).json({ error: '未登录或登录已过期' });
  if (user.role !== 'admin') return res.status(403).json({ error: '需要管理员权限' });
  req.user = user;
  next();
}

// 老人 token 或子女 token 都接受（反馈接口两端共用）
function authEither(req, res, next) {
  const token = (req.headers.authorization || '').replace(/^Bearer\s+/i, '');
  if (!token) return res.status(401).json({ error: '未登录' });
  const elder = db.prepare('SELECT * FROM elders WHERE token = ?').get(token);
  if (elder) { req.elder = elder; return next(); }
  const user = db.prepare('SELECT * FROM users WHERE token = ?').get(token);
  if (user) { req.user = user; return next(); }
  return res.status(401).json({ error: '未登录或登录已过期' });
}

// 校验某个老人是否属于当前子女账号（一老多子女：只要该子女是老人的成员之一即可）
function memberElder(userId, elderId) {
  return db.prepare(`
    SELECT e.* FROM elders e
    JOIN elder_members m ON m.elder_id = e.id
    WHERE e.id = ? AND m.user_id = ?
  `).get(elderId, userId);
}

// ===== 子女端（未来网站） =====
app.post('/api/register', (req, res) => {
  const username = (req.body?.username || '').trim();
  const password = req.body?.password || '';
  if (!username || !password) return res.status(400).json({ error: '用户名和密码不能为空' });
  if (db.prepare('SELECT id FROM users WHERE username = ?').get(username)) {
    return res.status(409).json({ error: '用户名已存在' });
  }
  const info = db.prepare('INSERT INTO users (username, password_hash, created_at) VALUES (?, ?, ?)')
    .run(username, hashPassword(password), Date.now());
  res.json({ id: info.lastInsertRowid, username });
});

app.post('/api/login', (req, res) => {
  const username = (req.body?.username || '').trim();
  const password = req.body?.password || '';
  const user = db.prepare('SELECT * FROM users WHERE username = ?').get(username);
  if (!user || !verifyPassword(password, user.password_hash)) {
    return res.status(401).json({ error: '用户名或密码错误' });
  }
  const token = randomToken();
  db.prepare('UPDATE users SET token = ? WHERE id = ?').run(token, user.id);
  res.json({ token, username: user.username, role: user.role || 'user' });
});

// 修改密码（登录后可用；管理员默认密码 admin123 必须能改掉）
app.post('/api/password', authUser, (req, res) => {
  const oldPassword = req.body?.old_password || '';
  const newPassword = req.body?.new_password || '';
  if (!newPassword || newPassword.length < 6) {
    return res.status(400).json({ error: '新密码至少 6 位' });
  }
  if (!verifyPassword(oldPassword, req.user.password_hash)) {
    return res.status(401).json({ error: '原密码不正确' });
  }
  db.prepare('UPDATE users SET password_hash = ? WHERE id = ?')
    .run(hashPassword(newPassword), req.user.id);
  res.json({ ok: true });
});

// 子女创建老人 → 返回绑定码（创建者自动成为成员）
app.post('/api/elders', authUser, (req, res) => {
  const name = (req.body?.name || '').trim();
  if (!name) return res.status(400).json({ error: '老人称呼不能为空' });
  let bindCode;
  do { bindCode = randomBindCode(); } while (db.prepare('SELECT id FROM elders WHERE bind_code = ?').get(bindCode));
  const info = db.transaction(() => {
    const r = db.prepare('INSERT INTO elders (user_id, name, bind_code, created_at) VALUES (?, ?, ?, ?)')
      .run(req.user.id, name, bindCode, Date.now());
    db.prepare('INSERT INTO elder_members (elder_id, user_id, created_at) VALUES (?, ?, ?)')
      .run(r.lastInsertRowid, req.user.id, Date.now());
    return r;
  })();
  res.json({ id: info.lastInsertRowid, name, bind_code: bindCode });
});

// 子女凭绑定码加入已有老人（一老多子女，共享关系映射与聊天记录）
app.post('/api/elders/join', authUser, (req, res) => {
  const bindCode = (req.body?.bind_code || '').trim();
  if (!bindCode) return res.status(400).json({ error: '请输入绑定码' });
  const elder = db.prepare('SELECT * FROM elders WHERE bind_code = ?').get(bindCode);
  if (!elder) return res.status(404).json({ error: '绑定码不正确' });
  const existing = db.prepare('SELECT id FROM elder_members WHERE elder_id = ? AND user_id = ?')
    .get(elder.id, req.user.id);
  if (existing) return res.status(409).json({ error: '你已经加入过这位老人了' });
  db.prepare('INSERT INTO elder_members (elder_id, user_id, created_at) VALUES (?, ?, ?)')
    .run(elder.id, req.user.id, Date.now());
  res.json({ id: elder.id, name: elder.name, bind_code: elder.bind_code });
});

app.get('/api/elders', authUser, (req, res) => {
  const weekAgo = Date.now() - 7 * 86400000;
  const rows = db.prepare(`
    SELECT e.id, e.name, e.bind_code, e.created_at,
           (e.user_id = ?) AS creator,
           (SELECT COUNT(*) FROM elder_members WHERE elder_id = e.id) AS member_count,
           (SELECT COUNT(*) FROM logs WHERE elder_id = e.id AND level = 'crash' AND created_at >= ?) AS crash_count_7d,
           (SELECT COUNT(*) FROM logs WHERE elder_id = e.id AND level IN ('error','crash') AND created_at >= ?) AS error_count_7d
    FROM elders e
    JOIN elder_members m ON m.elder_id = e.id
    WHERE m.user_id = ?
    ORDER BY e.id DESC
  `).all(req.user.id, weekAgo, weekAgo, req.user.id);
  res.json(rows);
});

// 删除老人（仅创建者可删；级联清理关系映射/聊天/日志/反馈/成员）
app.delete('/api/elders/:id', authUser, (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = db.prepare('SELECT * FROM elders WHERE id = ?').get(elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  if (elder.user_id !== req.user.id) return res.status(403).json({ error: '只有创建该老人的子女可以删除' });
  const tx = db.transaction(() => {
    db.prepare('DELETE FROM relations WHERE elder_id = ?').run(elderId);
    db.prepare('DELETE FROM messages WHERE elder_id = ?').run(elderId);
    db.prepare('DELETE FROM learned_paths WHERE elder_id = ?').run(elderId);
    db.prepare('DELETE FROM logs WHERE elder_id = ?').run(elderId);
    db.prepare('DELETE FROM feedback WHERE elder_id = ?').run(elderId);
    db.prepare('DELETE FROM elder_members WHERE elder_id = ?').run(elderId);
    db.prepare('DELETE FROM elders WHERE id = ?').run(elderId);
  });
  tx();
  res.json({ ok: true });
});

// 子女设置关系映射（全量覆盖：先清空再写入）
app.put('/api/elders/:id/relations', authUser, (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  const relations = req.body?.relations;
  if (!Array.isArray(relations)) return res.status(400).json({ error: 'relations 必须是数组' });
  const tx = db.transaction(() => {
    db.prepare('DELETE FROM relations WHERE elder_id = ?').run(elder.id);
    const ins = db.prepare('INSERT INTO relations (elder_id, alias, wechat_name) VALUES (?, ?, ?)');
    for (const r of relations) {
      const alias = (r?.alias || '').trim();
      const wechatName = (r?.wechat_name || '').trim();
      if (alias && wechatName) ins.run(elder.id, alias, wechatName);
    }
  });
  tx();
  res.json({ ok: true });
});

app.get('/api/elders/:id/relations', authUser, (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  res.json(db.prepare('SELECT alias, wechat_name FROM relations WHERE elder_id = ?').all(elder.id));
});

app.get('/api/elders/:id/messages', authUser, (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  res.json(db.prepare('SELECT role, text, source, created_at FROM messages WHERE elder_id = ? ORDER BY id ASC').all(elder.id));
});

// ===== 本周总结的 AI 摘要 =====
const weeklyCache = new Map();

function deepseekKey() {
  if (process.env.DEEPSEEK_API_KEY) return process.env.DEEPSEEK_API_KEY;
  try { return require('./config.json').deepseek_api_key || ''; } catch (e) { return ''; }
}

async function aiWeeklySummary(elderName, data) {
  const key = deepseekKey();
  if (!key) return null;
  const payload = {
    elder: elderName,
    days: data.days,
    guide_count: data.guide_count,
    chat_count: data.chat_count,
    active_days: data.active_days,
    top_requests: data.top_requests.slice(0, 5),
    top_topics: data.top_topics,
    chat_samples: data.chat_samples,
    learning_progress: (data.progress || []).map(p => ({ task: p.name, level: p.level, success: p.success, prompts_needed: p.fail, resets: p.resets })),
    surveys: data.surveys ? {
      pre: data.surveys.pre ? { confidence: data.surveys.pre.confidence_total + '/' + data.surveys.pre.confidence_max, gses: data.surveys.pre.gses_total + '/' + data.surveys.pre.gses_max } : null,
      post: data.surveys.post ? { confidence: data.surveys.post.confidence_total + '/' + data.surveys.post.confidence_max, gses: data.surveys.post.gses_total + '/' + data.surveys.post.gses_max } : null
    } : null
  };
  try {
    const resp = await fetch('https://api.deepseek.com/chat/completions', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': 'Bearer ' + key },
      body: JSON.stringify({
        model: 'deepseek-chat',
        temperature: 0.6,
        max_tokens: 240,
        messages: [
          { role: 'system', content: '你是「老人微信助手」给子女看的周报助手。根据提供的数据，用温暖、简洁、口语化的中文写 2~3 句话：老人这一周用了哪些功能最多、陪聊聊了什么、活跃几天；如有 learning_progress，也要提一下学习进步（比如哪些任务已经能独立完成、哪些还需要提示、有几次说不会退回全引导）；最后可以给子女一句贴心的小建议。只依据数据，不编造，不要列表、标题或 emoji，总字数不超过 120 字。' },
          { role: 'user', content: JSON.stringify(payload) }
        ]
      }),
      signal: AbortSignal.timeout(8000)
    });
    if (!resp.ok) return null;
    const j = await resp.json();
    const t = j?.choices?.[0]?.message?.content?.trim();
    return t || null;
  } catch (e) {
    console.warn('AI 周报摘要失败：', e.message);
    return null;
  }
}

// 没有大模型 Key / 调用失败时的兜底摘要
function ruleWeeklySummary(elderName, data) {
  const parts = [];
  const sv = data.surveys;
  if (data.total) {
    parts.push('这一周' + elderName + '一共用了 ' + data.guide_count + ' 次助手、和 AI 聊了 ' + data.chat_count + ' 条，有 ' + data.active_days + ' 天在用它。');
    if (data.top_requests.length) {
      parts.push('最常让助手做的是「' + data.top_requests[0].text + '」（' + data.top_requests[0].count + ' 次）。');
    }
    if (data.top_topics.length) {
      parts.push('陪聊里聊得最多的是「' + data.top_topics[0].name + '」。');
    } else if (!data.chat_count) {
      parts.push('这一周还没有陪聊，有空可以提醒老人跟 AI 说说话。');
    }
  }
  if (sv && sv.pre && sv.post) {
    const dc = sv.post.confidence_total - sv.pre.confidence_total;
    parts.push('前后测操作信心从 ' + sv.pre.confidence_total + ' 分到 ' + sv.post.confidence_total + ' 分' + (dc >= 0 ? '（提升 ' + dc + ' 分）' : '（下降 ' + Math.abs(dc) + ' 分）') + '。');
  } else if (sv && (sv.pre || sv.post)) {
    parts.push('已完成' + (sv.pre ? '前测' : '后测') + '问卷，另一份还没填。');
  }
  const prog = data.progress || [];
  if (prog.length) {
    const done = prog.filter(p => p.level >= 3).length;
    const resets = prog.reduce((n, p) => n + (p.resets || 0), 0);
    if (done) parts.push('已经有 ' + done + ' 个任务能独立完成了。');
    if (resets) parts.push('有 ' + resets + ' 次说「不会」退回了全引导，可以多鼓励一下。');
  }
  if (!parts.length) return elderName + '这一周还没有使用记录。';
  return parts.join('');
}

// 本周总结：不用翻长聊天记录，一眼看到老人这一周在用哪些功能、陪聊聊了什么
app.get('/api/elders/:id/weekly', authUser, async (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });

  const days = Math.max(1, Math.min(Number(req.query.days) || 7, 30));
  const to = Date.now();
  const from = to - days * 86400000;
  const rows = db.prepare(
    'SELECT role, text, source, created_at FROM messages WHERE elder_id = ? AND created_at >= ? ORDER BY id ASC'
  ).all(elder.id, from);

  const guideUser = rows.filter(r => r.source !== 'chat' && r.role === 'user');
  const chatUser = rows.filter(r => r.source === 'chat' && r.role === 'user');

  // 归一化：「给儿子打视频」和「给儿子打视频啊」算同一条请求
  const norm = t => String(t)
    .replace(/[\s，。！？、,.!?~～…：；""'']/g, '')
    .replace(/[啊吧吗呢哦呀哈啦]+$/g, '');
  const reqMap = new Map();
  for (const r of guideUser) {
    const k = norm(r.text);
    if (!k) continue;
    // 「我还是不会 / 教教我」这类求助不是功能请求，不计入高频请求
    if (/^(我还是|我)?(不会|不懂|看不懂|不知道|教教我|学不会|弄不好|怎么弄)/.test(k)) continue;
    const cur = reqMap.get(k) || { text: String(r.text).slice(0, 40), count: 0 };
    cur.count++;
    reqMap.set(k, cur);
  }
  const topRequests = [...reqMap.values()].sort((a, b) => b.count - a.count).slice(0, 5);

  // 陪聊话题：关键词归类（只回传归类结果和少量摘录，子女本来即可看完整聊天记录）
  const TOPICS = {
    '家人与思念': ['儿子', '女儿', '孙子', '孙女', '老伴', '老婆', '老公', '孩子', '家人', '妈妈', '爸爸', '媳妇', '想你', '回来'],
    '身体与健康': ['身体', '血压', '吃药', '医院', '睡觉', '头疼', '腿', '腰', '不舒服', '健康', '疼'],
    '吃饭与日常': ['吃饭', '做饭', '菜', '饺子', '面条', '早饭', '午饭', '晚饭', '饿', '买菜'],
    '天气冷暖': ['天气', '下雨', '冷', '热', '风', '太阳', '雪'],
    '心情与孤独': ['孤单', '一个人', '没意思', '开心', '难过', '烦', '闷', '无聊', '寂寞'],
    '节日与生日': ['过年', '春节', '中秋', '端午', '重阳', '生日', '节日'],
    '娱乐与活动': ['散步', '电视', '听戏', '广场舞', '下棋', '赶集', '遛弯', '唱戏']
  };
  const topicMap = new Map();
  for (const c of chatUser) {
    const t = String(c.text);
    const hit = Object.entries(TOPICS).find(([, words]) => words.some(w => t.includes(w)));
    if (hit) topicMap.set(hit[0], (topicMap.get(hit[0]) || 0) + 1);
  }
  const topTopics = [...topicMap.entries()]
    .map(([name, count]) => ({ name, count }))
    .sort((a, b) => b.count - a.count)
    .slice(0, 4);

  const activeDays = new Set(rows.map(r => new Date(r.created_at).toISOString().slice(0, 10))).size;
  const chatSamples = chatUser.slice(-3).map(r => String(r.text).slice(0, 60));

  // 学习进度（渐进式脚手架）：哪些任务已经独立完成、哪些还需要提示、退回全引导几次
  const progressRows = db.prepare(
    'SELECT task_name, level, streak, success, fail, resets FROM learning_progress WHERE elder_id = ? ORDER BY level DESC, success DESC'
  ).all(elder.id);
  const progress = progressRows.map(p => ({
    name: p.task_name || '任务', level: p.level, streak: p.streak,
    success: p.success, fail: p.fail, resets: p.resets
  }));

  // 前后测问卷（最新一次 pre / post）
  const surveyRow = st => db.prepare(
    'SELECT stage, confidence_total, confidence_max, gses_total, gses_max, created_at FROM surveys WHERE elder_id = ? AND stage = ? ORDER BY id DESC LIMIT 1'
  ).get(elder.id, st);
  const surveys = { pre: surveyRow('pre') || null, post: surveyRow('post') || null };

  const data = {
    days, from, to,
    total: rows.length,
    guide_count: guideUser.length,
    chat_count: chatUser.length,
    active_days: activeDays,
    top_requests: topRequests,
    top_topics: topTopics,
    chat_samples: chatSamples,
    progress,
    surveys
  };

  // AI 摘要：同一老人同一天、数据没变时缓存 10 分钟，避免每次刷新都调模型
  const dayKey = new Date().toISOString().slice(0, 10);
  const progSig = progress.map(p => p.level + '-' + p.success + '-' + p.resets).join(',');
  const surveySig = (surveys.pre ? surveys.pre.confidence_total + '/' + surveys.pre.gses_total : '-') + '_' +
    (surveys.post ? surveys.post.confidence_total + '/' + surveys.post.gses_total : '-');
  const cacheKey = elder.id + ':' + dayKey + ':' + data.total + ':' + data.guide_count + ':' + data.chat_count + ':' + progSig + ':' + surveySig;
  let summary = '';
  let summaryAi = false;
  const cached = weeklyCache.get(cacheKey);
  if (cached && Date.now() - cached.at < 10 * 60 * 1000) {
    summary = cached.summary;
    summaryAi = cached.ai;
  } else {
    const s = await aiWeeklySummary(elder.name, data);
    if (s) { summary = s; summaryAi = true; }
    else { summary = ruleWeeklySummary(elder.name, data); }
    weeklyCache.set(cacheKey, { summary, ai: summaryAi, at: Date.now() });
    if (weeklyCache.size > 200) weeklyCache.clear();
  }

  res.json({ ...data, summary, summary_ai: summaryAi });
});

// 学习进度：子女端看「老人是不是越来越独立了」
app.get('/api/elders/:id/progress', authUser, (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  const rows = db.prepare(
    'SELECT task_key, task_name, level, streak, success, fail, resets, updated_at FROM learning_progress WHERE elder_id = ? ORDER BY level DESC, success DESC, updated_at DESC'
  ).all(elder.id);
  res.json(rows);
});

// 老人端上传前后测问卷（实验数据）
app.post('/api/survey', authElder, (req, res) => {
  const stage = req.body?.stage === 'post' ? 'post' : (req.body?.stage === 'pre' ? 'pre' : '');
  if (!stage) return res.status(400).json({ error: 'stage 必须是 pre 或 post' });
  const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, Number(v) || 0));
  const cMax = clamp(req.body?.confidence_max, 1, 50) || 25;
  const gMax = clamp(req.body?.gses_max, 1, 80) || 40;
  const cTotal = clamp(req.body?.confidence_total, 0, cMax);
  const gTotal = clamp(req.body?.gses_total, 0, gMax);
  let answers = {};
  try { answers = req.body?.answers && typeof req.body.answers === 'object' ? req.body.answers : {}; } catch (e) {}
  const info = db.prepare(
    'INSERT INTO surveys (elder_id, stage, confidence_total, confidence_max, gses_total, gses_max, answers, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)'
  ).run(req.elder.id, stage, cTotal, cMax, gTotal, gMax, JSON.stringify(answers), Date.now());
  res.json({ id: info.lastInsertRowid });
});

// 子女端查看老人的前后测问卷
app.get('/api/elders/:id/surveys', authUser, (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  const rows = db.prepare(
    'SELECT id, stage, confidence_total, confidence_max, gses_total, gses_max, answers, created_at FROM surveys WHERE elder_id = ? ORDER BY id DESC'
  ).all(elder.id);
  res.json(rows.map(r => {
    let answers = {};
    try { answers = JSON.parse(r.answers || '{}'); } catch (e) {}
    return { ...r, answers };
  }));
});

// 导出最近 N 天的聊天/操作记录为 CSV（Excel 可直接打开）
app.get('/api/elders/:id/messages.csv', authUser, (req, res) => {
  const elderId = Number(req.params.id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '参数错误' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  const days = Math.max(1, Math.min(Number(req.query.days) || 7, 30));
  const from = Date.now() - days * 86400000;
  const rows = db.prepare(
    'SELECT role, text, source, created_at FROM messages WHERE elder_id = ? AND created_at >= ? ORDER BY id ASC'
  ).all(elder.id, from);
  const q = v => '"' + String(v).replace(/"/g, '""') + '"';
  const fmt = ts => {
    try {
      return new Date(ts).toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
    } catch (e) { return new Date(ts).toISOString(); }
  };
  let csv = '\uFEFF时间,类型,角色,内容\n';
  for (const r of rows) {
    csv += [q(fmt(r.created_at)), q(r.source === 'chat' ? '陪聊' : '助手'), q(r.role === 'user' ? '老人' : '助手'), q(r.text)].join(',') + '\n';
  }
  res.setHeader('Content-Type', 'text/csv; charset=utf-8');
  res.setHeader('Content-Disposition', 'attachment; filename="elder-' + elder.id + '-messages.csv"');
  res.send(csv);
});

// ===== 老人端（App） =====
// 绑定码只有 6 位，防暴力枚举：同一 IP 10 分钟内失败 10 次就暂时拒绝
const bindFails = new Map();
const BIND_WINDOW_MS = 10 * 60 * 1000;
const BIND_MAX_FAILS = 10;

app.post('/api/bind', (req, res) => {
  const ip = req.ip || 'unknown';
  const rec = bindFails.get(ip);
  if (rec && Date.now() < rec.until && rec.count >= BIND_MAX_FAILS) {
    return res.status(429).json({ error: '尝试次数太多，请过 10 分钟再试' });
  }
  const bindCode = (req.body?.bind_code || '').trim();
  const elder = bindCode ? db.prepare('SELECT * FROM elders WHERE bind_code = ?').get(bindCode) : null;
  if (!elder) {
    if (rec && Date.now() < rec.until) rec.count++;
    else bindFails.set(ip, { count: 1, until: Date.now() + BIND_WINDOW_MS });
    return res.status(404).json({ error: '绑定码不正确' });
  }
  bindFails.delete(ip);
  const token = randomToken();
  db.prepare('UPDATE elders SET token = ? WHERE id = ?').run(token, elder.id);
  res.json({ elder_id: elder.id, name: elder.name, token });
});

app.get('/api/relations', authElder, (req, res) => {
  res.json(db.prepare('SELECT alias, wechat_name FROM relations WHERE elder_id = ?').all(req.elder.id));
});

// 老人端将追问记录的关系映射反向同步（单条 upsert，子女端与重启后均可获取）
app.post('/api/relations', authElder, (req, res) => {
  const alias = (req.body?.alias || '').trim();
  const wechatName = (req.body?.wechat_name || '').trim();
  if (!alias || !wechatName) return res.status(400).json({ error: 'alias 和 wechat_name 不能为空' });
  const existing = db.prepare('SELECT id FROM relations WHERE elder_id = ? AND alias = ?').get(req.elder.id, alias);
  if (existing) {
    db.prepare('UPDATE relations SET wechat_name = ? WHERE id = ?').run(wechatName, existing.id);
  } else {
    db.prepare('INSERT INTO relations (elder_id, alias, wechat_name) VALUES (?, ?, ?)').run(req.elder.id, alias, wechatName);
  }
  res.json({ ok: true });
});

app.post('/api/chat', authElder, (req, res) => {
  const role = req.body?.role === 'user' ? 'user' : 'assistant';
  const text = (req.body?.text || '').trim();
  const source = req.body?.source === 'chat' ? 'chat' : 'guide';
  if (!text) return res.status(400).json({ error: '消息内容不能为空' });
  const info = db.prepare('INSERT INTO messages (elder_id, role, text, source, created_at) VALUES (?, ?, ?, ?, ?)')
    .run(req.elder.id, role, text, source, Date.now());
  res.json({ id: info.lastInsertRowid });
});

app.get('/api/chat', authElder, (req, res) => {
  res.json(db.prepare('SELECT role, text, source, created_at FROM messages WHERE elder_id = ? ORDER BY id ASC').all(req.elder.id));
});

// 老人端将成功执行的自学习路径上传（单条 upsert）
app.post('/api/learned', authElder, (req, res) => {
  const phrase = (req.body?.phrase || '').trim();
  const steps = req.body?.steps;
  if (!phrase || !Array.isArray(steps)) return res.status(400).json({ error: 'phrase 和 steps 不能为空' });
  const stepsJson = JSON.stringify(steps);
  const existing = db.prepare('SELECT id FROM learned_paths WHERE elder_id = ? AND phrase = ?').get(req.elder.id, phrase);
  if (existing) {
    db.prepare('UPDATE learned_paths SET steps = ? WHERE id = ?').run(stepsJson, existing.id);
  } else {
    db.prepare('INSERT INTO learned_paths (elder_id, phrase, steps, created_at) VALUES (?, ?, ?, ?)')
      .run(req.elder.id, phrase, stepsJson, Date.now());
  }
  res.json({ ok: true });
});

app.get('/api/learned', authElder, (req, res) => {
  const rows = db.prepare('SELECT phrase, steps FROM learned_paths WHERE elder_id = ? ORDER BY id ASC').all(req.elder.id);
  // 单条数据损坏不应该让整个同步 500（App 侧会一直无法拉取学习库）
  res.json(rows.map(r => {
    let steps = [];
    try { steps = JSON.parse(r.steps); } catch (e) {}
    return { phrase: r.phrase, steps };
  }));
});

// 老人端上传学习进度（渐进式脚手架）
app.post('/api/progress', authElder, (req, res) => {
  const items = req.body?.items;
  if (!Array.isArray(items)) return res.status(400).json({ error: 'items 必须是数组' });
  const up = db.prepare(`
    INSERT INTO learning_progress (elder_id, task_key, task_name, level, streak, success, fail, resets, updated_at)
    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(elder_id, task_key) DO UPDATE SET
      task_name = excluded.task_name, level = excluded.level, streak = excluded.streak,
      success = excluded.success, fail = excluded.fail, resets = excluded.resets, updated_at = excluded.updated_at
  `);
  const tx = db.transaction(() => {
    for (const it of items) {
      const key = String(it?.task_key || '').trim();
      if (!key) continue;
      up.run(
        req.elder.id, key, String(it?.task_name || '').slice(0, 60),
        Math.max(1, Math.min(3, Number(it?.level) || 1)),
        Math.max(0, Number(it?.streak) || 0),
        Math.max(0, Number(it?.success) || 0),
        Math.max(0, Number(it?.fail) || 0),
        Math.max(0, Number(it?.resets) || 0),
        Number(it?.updated_at) || Date.now()
      );
    }
  });
  tx();
  res.json({ ok: true });
});

// ===== 运行/崩溃日志 =====
// 老人端批量上报日志（AppLog 攒一批传一次，含崩溃日志）
app.post('/api/logs', authElder, (req, res) => {
  const logs = req.body?.logs;
  if (!Array.isArray(logs)) return res.status(400).json({ error: 'logs 必须是数组' });
  const ins = db.prepare('INSERT INTO logs (elder_id, level, tag, message, created_at) VALUES (?, ?, ?, ?, ?)');
  const tx = db.transaction(() => {
    for (const l of logs) {
      const level = ['info', 'warn', 'error', 'crash'].includes(l?.level) ? l.level : 'info';
      const tag = String(l?.tag || '').slice(0, 64);
      const message = String(l?.message || '').slice(0, 4000);
      if (!message) continue;
      ins.run(req.elder.id, level, tag, message, Number(l?.time) || Date.now());
    }
  });
  tx();
  res.json({ ok: true });
});

// 子女端查看某位老人的运行/崩溃日志（倒序，可按 level 筛选）
app.get('/api/logs', authUser, (req, res) => {
  const elderId = Number(req.query.elder_id);
  if (!Number.isInteger(elderId)) return res.status(400).json({ error: '缺少 elder_id' });
  const elder = memberElder(req.user.id, elderId);
  if (!elder) return res.status(404).json({ error: '未找到该老人' });
  const limit = Math.max(1, Math.min(Number(req.query.limit) || 200, 1000));
  const level = req.query.level;
  let rows;
  if (level && ['info', 'warn', 'error', 'crash'].includes(level)) {
    rows = db.prepare('SELECT level, tag, message, created_at FROM logs WHERE elder_id = ? AND level = ? ORDER BY id DESC LIMIT ?')
      .all(elder.id, level, limit);
  } else {
    rows = db.prepare('SELECT level, tag, message, created_at FROM logs WHERE elder_id = ? ORDER BY id DESC LIMIT ?')
      .all(elder.id, limit);
  }
  res.json(rows);
});

// ===== 反馈（老人 App 端 + 子女网站端都提交，管理员后台统一看） =====
app.post('/api/feedback', authEither, (req, res) => {
  const content = (req.body?.content || '').trim();
  if (!content) return res.status(400).json({ error: '反馈内容不能为空' });
  if (req.elder) {
    db.prepare('INSERT INTO feedback (elder_id, user_id, source, content, created_at) VALUES (?, NULL, ?, ?, ?)')
      .run(req.elder.id, 'app', content, Date.now());
  } else {
    // 网站端反馈：elder_id 可选，但传了必须是自己能看的老人，防止乱塞
    let elderId = req.body?.elder_id ? Number(req.body.elder_id) : null;
    if (elderId != null && !memberElder(req.user.id, elderId)) elderId = null;
    db.prepare('INSERT INTO feedback (elder_id, user_id, source, content, created_at) VALUES (?, ?, ?, ?, ?)')
      .run(elderId, req.user.id, 'web', content, Date.now());
  }
  res.json({ ok: true });
});

// ===== 管理员后台（只看全局，不碰聊天内容） =====
app.get('/api/admin/users', authAdmin, (req, res) => {
  const rows = db.prepare('SELECT id, username, role, created_at FROM users ORDER BY id ASC').all();
  const elders = db.prepare('SELECT user_id, COUNT(*) AS c FROM elder_members GROUP BY user_id').all();
  const byUser = {};
  for (const e of elders) byUser[e.user_id] = e.c;
  res.json(rows.map(u => ({ ...u, elder_count: byUser[u.id] || 0 })));
});

app.get('/api/admin/elders', authAdmin, (req, res) => {
  res.json(db.prepare(`
    SELECT e.id, e.user_id, e.name, e.bind_code, e.created_at,
           e.token IS NOT NULL AS bound, u.username AS owner,
           (SELECT COUNT(*) FROM elder_members m WHERE m.elder_id = e.id) AS member_count,
           (SELECT GROUP_CONCAT(uu.username, ', ') FROM elder_members m
              JOIN users uu ON uu.id = m.user_id WHERE m.elder_id = e.id) AS members
    FROM elders e LEFT JOIN users u ON e.user_id = u.id
    ORDER BY e.id DESC
  `).all());
});

app.get('/api/admin/logs', authAdmin, (req, res) => {
  const limit = Math.max(1, Math.min(Number(req.query.limit) || 200, 1000));
  const level = req.query.level;
  const elderId = req.query.elder_id ? Number(req.query.elder_id) : null;
  let sql = `SELECT l.id, l.level, l.tag, l.message, l.created_at, l.elder_id,
                    e.name AS elder_name
             FROM logs l LEFT JOIN elders e ON l.elder_id = e.id`;
  const conds = [];
  const params = [];
  if (level && ['info', 'warn', 'error', 'crash'].includes(level)) { conds.push('l.level = ?'); params.push(level); }
  if (Number.isInteger(elderId)) { conds.push('l.elder_id = ?'); params.push(elderId); }
  if (conds.length) sql += ' WHERE ' + conds.join(' AND ');
  sql += ' ORDER BY l.id DESC LIMIT ?';
  params.push(limit);
  res.json(db.prepare(sql).all(...params));
});

app.get('/api/admin/feedback', authAdmin, (req, res) => {
  res.json(db.prepare(`
    SELECT f.id, f.source, f.content, f.created_at, f.elder_id, f.user_id,
           e.name AS elder_name, u.username AS user_name
    FROM feedback f
    LEFT JOIN elders e ON f.elder_id = e.id
    LEFT JOIN users u ON f.user_id = u.id
    ORDER BY f.id DESC
  `).all());
});

// 健康检查
app.get('/health', (req, res) => res.json({ ok: true }));

// 子女端网站（静态文件，放在 public 目录；与 API 同端口，无跨域问题）
app.use(express.static(__dirname + '/public'));

// 预设默认管理员账号（首次部署自动创建，登录后请尽快改密码）
function ensureAdmin() {
  if (!db.prepare('SELECT id FROM users WHERE username = ?').get('admin')) {
    db.prepare('INSERT INTO users (username, password_hash, role, created_at) VALUES (?, ?, ?, ?)')
      .run('admin', hashPassword('admin123'), 'admin', Date.now());
    console.log('已创建默认管理员账号 admin / admin123，请尽快登录修改密码');
  }
}
ensureAdmin();

app.listen(PORT, () => {
  console.log(`老人微信AI助手后端已启动，端口 ${PORT}`);
});
