import test, { before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import sharp from 'sharp';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const PORT = Number(process.env.TEST_PORT || 4317);
const BASE = `http://127.0.0.1:${PORT}`;
const ADMIN_USER = 'admin';
const ADMIN_PASS = 'TestPass12345!';
const DATA_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'promptvault-api-test-'));

let server;
let serverLog = '';
let token = '';

const authHeaders = (extra = {}) => ({ Authorization: `Bearer ${token}`, ...extra });

async function waitForHealth() {
  for (let i = 0; i < 150; i++) {
    try {
      const res = await fetch(`${BASE}/api/health`);
      if (res.ok) return;
    } catch {
      /* not ready */
    }
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  throw new Error(`server not ready. log:\n${serverLog.slice(-4000)}`);
}

async function jsonRequest(pathname, { method = 'GET', token: useToken, body, headers = {}, rawBody } = {}) {
  const init = { method, headers: { ...headers } };
  if (useToken) init.headers.Authorization = `Bearer ${useToken}`;
  if (rawBody !== undefined) {
    init.body = rawBody;
  } else if (body !== undefined) {
    init.headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(body);
  }
  const res = await fetch(`${BASE}${pathname}`, init);
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { /* non-json */ }
  return { status: res.status, headers: res.headers, json, text };
}

async function uploadImage({ role = 'example', name = 'sample.png', buffer, type = 'image/png', token: useToken = token } = {}) {
  const pixel = await sharp({ create: { width: 24, height: 24, channels: 3, background: { r: 200, g: 80, b: 40 } } })
    .png()
    .toBuffer();
  const form = new FormData();
  form.append('file', new File([buffer ?? pixel], name, { type }));
  if (role !== undefined) form.append('role', role);
  return jsonRequest('/api/v1/uploads', { method: 'POST', token: useToken, rawBody: form });
}

before(async () => {
  const nextBin = path.join(ROOT, 'node_modules', 'next', 'dist', 'bin', 'next');
  server = spawn(process.execPath, [nextBin, 'start', '-p', String(PORT), '-H', '127.0.0.1'], {
    cwd: ROOT,
    env: {
      ...process.env,
      DATA_DIR,
      ADMIN_USERNAME: ADMIN_USER,
      ADMIN_PASSWORD: ADMIN_PASS,
      NODE_ENV: 'production',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
    windowsHide: true,
  });
  server.stdout.on('data', (chunk) => { serverLog += chunk.toString(); });
  server.stderr.on('data', (chunk) => { serverLog += chunk.toString(); });
  await waitForHealth();
  const login = await jsonRequest('/api/v1/auth/token', {
    method: 'POST',
    body: { username: ADMIN_USER, password: ADMIN_PASS },
  });
  assert.equal(login.status, 200, login.text);
  token = login.json.token;
});

after(async () => {
  if (server && !server.killed) {
    server.kill();
    await new Promise((resolve) => setTimeout(resolve, 400));
  }
  fs.rmSync(DATA_DIR, { recursive: true, force: true });
});

test('meta exposes capabilities without touching auth', async () => {
  const res = await jsonRequest('/api/v1/meta');
  assert.equal(res.status, 200);
  assert.equal(res.json.api.version, 1);
  for (const key of ['upload', 'collections', 'promptPatch', 'imagePaths', 'v1Uploads', 'v1Collections']) {
    assert.equal(res.json.features[key], true, key);
  }
  assert.ok(res.json.limits.uploadMaxMb > 0);
});

test('anonymous public feed and private prompt 404 semantics', async () => {
  const pub = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    token,
    body: { title: 'Public prompt', positive_prompt: 'sunrise over sea', tags: ['公开'] },
  });
  assert.equal(pub.status, 201, pub.text);
  const priv = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    token,
    body: { title: 'Private prompt', positive_prompt: 'secret sauce', visibility: 'private' },
  });
  assert.equal(priv.status, 201, priv.text);

  const feed = await jsonRequest('/api/v1/prompts');
  assert.equal(feed.status, 200);
  const ids = feed.json.items.map((i) => i.id);
  assert.ok(ids.includes(pub.json.prompt.id));
  assert.ok(!ids.includes(priv.json.prompt.id));

  assert.equal((await jsonRequest(`/api/v1/prompts/${priv.json.prompt.id}`)).status, 404);
  assert.equal((await jsonRequest(`/api/v1/prompts/${priv.json.prompt.id}`, { token })).status, 200);
});

test('v1 writes require auth and reject cross-origin', async () => {
  const anon = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    body: { title: 'x', positive_prompt: 'y' },
  });
  assert.equal(anon.status, 401);
  assert.equal(anon.json.code, 'UNAUTHORIZED');

  const badToken = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    token: 'not-a-real-token',
    body: { title: 'x', positive_prompt: 'y' },
  });
  assert.equal(badToken.status, 401);

  const crossOrigin = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    token,
    headers: { Origin: 'https://evil.example' },
    body: { title: 'x', positive_prompt: 'y' },
  });
  assert.equal(crossOrigin.status, 403);
});

test('upload, validation, media access, and referenced delete protection', async () => {
  const anon = await uploadImage({ token: null });
  assert.equal(anon.status, 401);

  const up = await uploadImage({ role: 'reference' });
  assert.equal(up.status, 201, up.text);
  const stored = up.json.upload;
  assert.equal(stored.role, 'reference');
  assert.match(stored.filePath, /^original\/[a-f0-9-]+\.webp$/);
  assert.match(stored.thumbPath, /^thumb\/[a-f0-9-]+\.webp$/);
  assert.ok(stored.url.startsWith('/media/original/'));
  assert.ok(stored.thumbUrl.startsWith('/media/thumb/'));

  const media = await fetch(`${BASE}${stored.thumbUrl}`);
  assert.equal(media.status, 200);
  assert.equal(media.headers.get('content-type'), 'image/webp');

  const fake = await uploadImage({ buffer: Buffer.from('not-an-image'), type: 'image/png' });
  assert.equal(fake.status, 400);
  assert.equal(fake.json.ok, false);

  const svg = await uploadImage({ name: 'x.svg', buffer: Buffer.from('<svg/>'), type: 'image/svg+xml' });
  assert.equal(svg.status, 400);

  // 引用不存在文件 / 目录错配都应被 v1 写接口拒绝
  const missing = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    token,
    body: {
      title: 'missing ref', positive_prompt: 'p',
      images: [{ role: 'example', filePath: 'original/does-not-exist.webp', thumbPath: 'thumb/does-not-exist.webp' }],
    },
  });
  assert.equal(missing.status, 400);

  const swapped = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    token,
    body: {
      title: 'swapped dirs', positive_prompt: 'p',
      images: [{ role: 'example', filePath: stored.thumbPath, thumbPath: stored.filePath }],
    },
  });
  assert.equal(swapped.status, 400);

  // 合法引用后不可删除
  const created = await jsonRequest('/api/v1/prompts', {
    method: 'POST',
    token,
    body: {
      title: 'With image', positive_prompt: 'detailed ocean', model: 'sdxl', notes: 'keep me',
      images: [{ role: 'reference', filePath: stored.filePath, thumbPath: stored.thumbPath }],
    },
  });
  assert.equal(created.status, 201, created.text);
  assert.equal(created.json.prompt.images[0].filePath, stored.filePath);
  assert.equal(created.json.prompt.images[0].thumbPath, stored.thumbPath);

  const blocked = await jsonRequest('/api/v1/uploads', {
    method: 'DELETE', token, body: { filePath: stored.filePath, thumbPath: stored.thumbPath },
  });
  assert.equal(blocked.status, 409);
  assert.equal(blocked.json.code, 'CONFLICT');
  assert.equal((await fetch(`${BASE}${stored.url}`)).status, 200);
});

test('PATCH is partial and preserves untouched fields, images, and role changes', async () => {
  const up = await uploadImage({ role: 'example' });
  assert.equal(up.status, 201);
  const image = up.json.upload;
  const created = await jsonRequest('/api/v1/prompts', {
    method: 'POST', token,
    body: {
      title: 'Patch me', positive_prompt: 'alpha', negative_prompt: 'bad', model: 'sdxl', sampler: 'euler',
      steps: 28, cfg_scale: 6.5, seed: '42', width: 1024, height: 1024, lora: 'detail', notes: 'note',
      source_url: 'https://example.com/src', tags: ['a', 'b'], visibility: 'public',
      images: [{ role: 'example', filePath: image.filePath, thumbPath: image.thumbPath }],
    },
  });
  assert.equal(created.status, 201, created.text);
  const id = created.json.prompt.id;

  const patched = await jsonRequest(`/api/v1/prompts/${id}`, {
    method: 'PATCH', token, body: { title: 'Patched title', tags: ['b', 'c'] },
  });
  assert.equal(patched.status, 200, patched.text);
  const p = patched.json.prompt;
  assert.equal(p.title, 'Patched title');
  assert.equal(p.positivePrompt, 'alpha');
  assert.equal(p.negativePrompt, 'bad');
  assert.equal(p.model, 'sdxl');
  assert.equal(p.sampler, 'euler');
  assert.equal(p.steps, 28);
  assert.equal(p.cfgScale, 6.5);
  assert.equal(p.seed, '42');
  assert.equal(p.width, 1024);
  assert.equal(p.height, 1024);
  assert.equal(p.lora, 'detail');
  assert.equal(p.notes, 'note');
  assert.equal(p.sourceUrl, 'https://example.com/src');
  assert.deepEqual(p.tags, ['b', 'c']);
  assert.equal(p.images.length, 1);
  assert.equal(p.images[0].role, 'example');

  const roleChanged = await jsonRequest(`/api/v1/prompts/${id}`, {
    method: 'PATCH', token,
    body: { images: [{ role: 'generated', filePath: image.filePath, thumbPath: image.thumbPath }] },
  });
  assert.equal(roleChanged.status, 200);
  assert.equal(roleChanged.json.prompt.images[0].role, 'generated');
  assert.equal(roleChanged.json.prompt.notes, 'note');

  // 清空 images 后旧文件解除引用，可以删除
  const cleared = await jsonRequest(`/api/v1/prompts/${id}`, { method: 'PATCH', token, body: { images: [] } });
  assert.equal(cleared.status, 200);
  assert.equal(cleared.json.prompt.images.length, 0);
  const deletedUpload = await jsonRequest('/api/v1/uploads', {
    method: 'DELETE', token, body: { filePath: image.filePath, thumbPath: image.thumbPath },
  });
  assert.equal(deletedUpload.status, 200, deletedUpload.text);
  assert.equal((await fetch(`${BASE}${image.url}`)).status, 404);

  // 旧 PUT 仍兼容
  const put = await jsonRequest(`/api/v1/prompts/${id}`, {
    method: 'PUT', token, body: { title: 'Put title', positive_prompt: 'beta' },
  });
  assert.equal(put.status, 200, put.text);
  assert.equal(put.json.prompt.title, 'Put title');
  assert.equal(put.json.prompt.notes, null);
});

test('collections CRUD, associations, permissions, and non-destructive delete', async () => {
  const promptA = await jsonRequest('/api/v1/prompts', { method: 'POST', token, body: { title: 'A', positive_prompt: 'pa' } });
  const promptB = await jsonRequest('/api/v1/prompts', { method: 'POST', token, body: { title: 'B', positive_prompt: 'pb', visibility: 'private' } });
  const a = promptA.json.prompt.id;
  const b = promptB.json.prompt.id;

  assert.equal((await jsonRequest('/api/v1/collections')).status, 401);
  assert.equal((await jsonRequest('/api/v1/collections', { method: 'POST', body: { name: 'x' } })).status, 401);

  const created = await jsonRequest('/api/v1/collections', {
    method: 'POST', token, body: { name: '海报灵感', description: 'desc', is_public: false },
  });
  assert.equal(created.status, 201, created.text);
  const cid = created.json.collection.id;
  assert.equal(created.json.collection.name, '海报灵感');
  assert.equal(created.json.collection.isPublic, false);
  assert.equal(created.json.collection.promptCount, 0);

  const addA = await jsonRequest(`/api/v1/collections/${cid}/prompts`, { method: 'POST', token, body: { promptId: a } });
  assert.equal(addA.status, 200, addA.text);
  assert.deepEqual(addA.json.promptIds, [a]);
  const addAAgain = await jsonRequest(`/api/v1/collections/${cid}/prompts`, { method: 'POST', token, body: { promptId: a } });
  assert.deepEqual(addAAgain.json.promptIds, [a]);
  const addB = await jsonRequest(`/api/v1/collections/${cid}/prompts`, { method: 'POST', token, body: { promptId: b } });
  assert.deepEqual(addB.json.promptIds, [a, b]);
  const addMissing = await jsonRequest(`/api/v1/collections/${cid}/prompts`, { method: 'POST', token, body: { promptId: 999999 } });
  assert.equal(addMissing.status, 400);

  const putIds = await jsonRequest(`/api/v1/collections/${cid}/prompts`, { method: 'PUT', token, body: { promptIds: [b] } });
  assert.deepEqual(putIds.json.promptIds, [b]);
  const putBad = await jsonRequest(`/api/v1/collections/${cid}/prompts`, { method: 'PUT', token, body: { promptIds: [b, 999999] } });
  assert.equal(putBad.status, 400);

  const detail = await jsonRequest(`/api/v1/collections/${cid}`, { token });
  assert.equal(detail.status, 200);
  assert.deepEqual(detail.json.promptIds, [b]);
  assert.equal(detail.json.collection.promptCount, 1);

  const patched = await jsonRequest(`/api/v1/collections/${cid}`, {
    method: 'PATCH', token, body: { description: 'new desc', is_public: true },
  });
  assert.equal(patched.status, 200);
  assert.equal(patched.json.collection.description, 'new desc');
  assert.equal(patched.json.collection.isPublic, true);
  assert.equal(patched.json.collection.name, '海报灵感');

  const removed = await jsonRequest(`/api/v1/collections/${cid}/prompts/${b}`, { method: 'DELETE', token });
  assert.equal(removed.status, 200);
  assert.deepEqual(removed.json.promptIds, []);
  // 幂等
  assert.deepEqual((await jsonRequest(`/api/v1/collections/${cid}/prompts/${b}`, { method: 'DELETE', token })).json.promptIds, []);

  const list = await jsonRequest('/api/v1/collections', { token });
  assert.equal(list.status, 200);
  assert.equal(list.json.items.find((c) => c.id === cid).promptCount, 0);

  const deleted = await jsonRequest(`/api/v1/collections/${cid}`, { method: 'DELETE', token });
  assert.equal(deleted.status, 200);
  assert.equal((await jsonRequest(`/api/v1/collections/${cid}`, { token })).status, 404);
  // 删除收藏夹不影响其中提示词
  assert.equal((await jsonRequest(`/api/v1/prompts/${b}`, { token })).status, 200);
});

test('collection covers validate references and get cleaned up when unreferenced', async () => {
  const up = await uploadImage({ role: 'example' });
  assert.equal(up.status, 201);
  const cover = up.json.upload;
  const created = await jsonRequest('/api/v1/collections', {
    method: 'POST', token,
    body: { name: '带封面', cover_path: cover.filePath, cover_thumb_path: cover.thumbPath },
  });
  assert.equal(created.status, 201, created.text);
  const cid = created.json.collection.id;
  assert.ok(created.json.collection.coverUrl.includes('/media/original/'));

  // 已被封面引用，传 incomplete cover 应报错；删除被引用上传应 409
  const badPatch = await jsonRequest(`/api/v1/collections/${cid}`, {
    method: 'PATCH', token, body: { cover_path: null },
  });
  assert.equal(badPatch.status, 400);
  assert.equal((await jsonRequest('/api/v1/uploads', {
    method: 'DELETE', token, body: { filePath: cover.filePath, thumbPath: cover.thumbPath },
  })).status, 409);

  const del = await jsonRequest(`/api/v1/collections/${cid}`, { method: 'DELETE', token });
  assert.equal(del.status, 200);
  assert.equal((await fetch(`${BASE}${cover.url}`)).status, 404);
});

test('admin upload route regression keeps station response shape', async () => {
  const pixel = await sharp({ create: { width: 20, height: 20, channels: 3, background: { r: 10, g: 20, b: 30 } } }).jpeg().toBuffer();
  const form = new FormData();
  form.append('file', new File([pixel], 'a.jpg', { type: 'image/jpeg' }));
  form.append('role', 'example');
  const res = await jsonRequest('/api/admin/upload', { method: 'POST', token, rawBody: form });
  assert.equal(res.status, 200, res.text);
  assert.equal(res.json.ok, true);
  assert.match(res.json.thumbPath, /^thumb\//);
  assert.ok(!('upload' in res.json));
  const del = await jsonRequest('/api/admin/upload', {
    method: 'DELETE', token, body: { filePath: res.json.filePath, thumbPath: res.json.thumbPath },
  });
  assert.equal(del.status, 200);
});
