// 数据库初始化：SQLite（单文件，2核2G 足够，无需装 MySQL）
const Database = require('better-sqlite3');
const path = require('path');

const db = new Database(path.join(__dirname, 'elderly.db'));
db.pragma('journal_mode = WAL');

db.exec(`
CREATE TABLE IF NOT EXISTS users (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  username      TEXT UNIQUE NOT NULL,
  password_hash TEXT NOT NULL,
  token         TEXT,
  role          TEXT NOT NULL DEFAULT 'user',  -- 'user' / 'admin'
  created_at    INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS elders (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  user_id    INTEGER NOT NULL,          -- 创建者（第一个建这位老人的子女）
  name       TEXT NOT NULL,             -- 老人称呼，如「爸爸」
  bind_code  TEXT UNIQUE NOT NULL,      -- 绑定码（老人账号唯一凭证，永久有效）
  token      TEXT UNIQUE,               -- 老人设备 token（绑定后生成，换机重绑会刷新）
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS elder_members (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id   INTEGER NOT NULL,          -- 老人
  user_id    INTEGER NOT NULL,          -- 子女账号（成员，一老多子女）
  created_at INTEGER NOT NULL,
  UNIQUE(elder_id, user_id)
);

CREATE TABLE IF NOT EXISTS relations (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id    INTEGER NOT NULL,
  alias       TEXT NOT NULL,            -- 称谓，如「儿子」
  wechat_name TEXT NOT NULL,            -- 对应微信名
  UNIQUE(elder_id, alias)
);

CREATE TABLE IF NOT EXISTS messages (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id   INTEGER NOT NULL,
  role       TEXT NOT NULL,             -- 'user' / 'assistant'
  text       TEXT NOT NULL,
  source     TEXT NOT NULL DEFAULT 'guide',  -- 'guide' 助手操作 / 'chat' 陪聊
  created_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS learned_paths (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id   INTEGER NOT NULL,
  phrase     TEXT NOT NULL,             -- 老人原话（归一化后）
  steps      TEXT NOT NULL,             -- 步骤 JSON 数组
  created_at INTEGER NOT NULL,
  UNIQUE(elder_id, phrase)
);

CREATE TABLE IF NOT EXISTS logs (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id   INTEGER NOT NULL,
  level      TEXT NOT NULL,             -- info / warn / error / crash
  tag        TEXT NOT NULL,             -- 来源模块，如 Accessibility / Crash
  message    TEXT NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_logs_elder ON logs(elder_id, id);

CREATE TABLE IF NOT EXISTS feedback (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id   INTEGER,                   -- 关联老人（App 端必填，网站端可选）
  user_id    INTEGER,                   -- 提交的子女（网站端；App 端为空）
  source     TEXT NOT NULL,             -- 'app' / 'web'
  content    TEXT NOT NULL,
  created_at INTEGER NOT NULL
);

-- 前后测问卷（实验数据）：操作信心 5 题 + GSES 自我效能感 10 题
CREATE TABLE IF NOT EXISTS surveys (
  id               INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id         INTEGER NOT NULL,
  stage            TEXT NOT NULL,              -- 'pre' 使用前(前测) / 'post' 使用后(后测)
  confidence_total INTEGER NOT NULL DEFAULT 0, -- 操作信心总分（5 题，满分 25）
  confidence_max   INTEGER NOT NULL DEFAULT 25,
  gses_total       INTEGER NOT NULL DEFAULT 0, -- GSES 总分（10 题，满分 40）
  gses_max         INTEGER NOT NULL DEFAULT 40,
  answers          TEXT NOT NULL DEFAULT '{}',
  created_at       INTEGER NOT NULL
);

-- 学习进度（渐进式脚手架）：每个任务当前级别、成功/失败次数
CREATE TABLE IF NOT EXISTS learning_progress (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  elder_id   INTEGER NOT NULL,
  task_key   TEXT NOT NULL,
  task_name  TEXT NOT NULL DEFAULT '',
  level      INTEGER NOT NULL DEFAULT 1,    -- 1 全引导 / 2 半引导 / 3 独立完成
  streak     INTEGER NOT NULL DEFAULT 0,    -- 当前等级连续成功次数（3 次升一级）
  success    INTEGER NOT NULL DEFAULT 0,
  fail       INTEGER NOT NULL DEFAULT 0,
  resets     INTEGER NOT NULL DEFAULT 0,    -- 老人说「我还是不会」退回最初始的次数
  updated_at INTEGER NOT NULL,
  UNIQUE(elder_id, task_key)
);
`);

// 老库迁移：已有 users 表但缺 role 列时补上（新库在 CREATE 里已带）
const userCols = db.prepare('PRAGMA table_info(users)').all();
if (!userCols.some(c => c.name === 'role')) {
  db.exec("ALTER TABLE users ADD COLUMN role TEXT NOT NULL DEFAULT 'user'");
}

// 老库迁移：已有老人按创建者补进成员表（一老多子女；INSERT OR IGNORE 幂等）
db.prepare('INSERT OR IGNORE INTO elder_members (elder_id, user_id, created_at) SELECT id, user_id, created_at FROM elders').run();

// 老库迁移：messages 表补 source 列（区分「助手操作」和「陪聊」）
const msgCols = db.prepare('PRAGMA table_info(messages)').all();
if (!msgCols.some(c => c.name === 'source')) {
  db.exec("ALTER TABLE messages ADD COLUMN source TEXT NOT NULL DEFAULT 'guide'");
}

// 老库迁移：learning_progress 补 streak / resets 列
const lpCols = db.prepare('PRAGMA table_info(learning_progress)').all();
if (!lpCols.some(c => c.name === 'streak')) {
  db.exec("ALTER TABLE learning_progress ADD COLUMN streak INTEGER NOT NULL DEFAULT 0");
}
if (!lpCols.some(c => c.name === 'resets')) {
  db.exec("ALTER TABLE learning_progress ADD COLUMN resets INTEGER NOT NULL DEFAULT 0");
}

module.exports = db;
