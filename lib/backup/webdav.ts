import fs from 'node:fs';
import { Readable } from 'node:stream';

/**
 * 极简 WebDAV 客户端：只实现备份需要的 MKCOL / PUT / PROPFIND / DELETE。
 * 兼容坚果云（Basic Auth，账号邮箱 + 应用密码）以及大多数标准 WebDAV 服务。
 */

export interface WebDavConfig {
  url: string;
  username: string;
  password: string;
  /** 远程目录，允许空字符串或 "a/b" 形式 */
  remoteDir: string;
}

export class WebDavError extends Error {
  status: number;

  constructor(message: string, status = 0) {
    super(message);
    this.name = 'WebDavError';
    this.status = status;
  }
}

export interface RemoteFile {
  name: string;
  size: number;
  modified: string;
}

const PROPFIND_BODY =
  '<?xml version="1.0" encoding="utf-8"?>' +
  '<d:propfind xmlns:d="DAV:"><d:prop>' +
  '<d:displayname/><d:getcontentlength/><d:getlastmodified/><d:resourcetype/>' +
  '</d:prop></d:propfind>';

function normalizeBase(url: string): string {
  const trimmed = url.trim();
  const parsed = new URL(trimmed);
  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
    throw new WebDavError('WebDAV 地址必须以 http:// 或 https:// 开头');
  }
  return trimmed.endsWith('/') ? trimmed : `${trimmed}/`;
}

function dirSegments(remoteDir: string): string[] {
  return remoteDir.split('/').map((s) => s.trim()).filter(Boolean);
}

function encodeSegments(value: string): string {
  return value
    .split('/')
    .filter(Boolean)
    .map((seg) => encodeURIComponent(seg))
    .join('/');
}

function buildUrl(config: WebDavConfig, ...parts: (string | undefined)[]): string {
  const base = normalizeBase(config.url);
  const tail = parts
    .filter((p): p is string => Boolean(p && p.trim()))
    .map(encodeSegments)
    .filter(Boolean)
    .join('/');
  return tail ? `${base}${tail}` : base;
}

function authHeader(config: WebDavConfig): string {
  const raw = `${config.username}:${config.password}`;
  return `Basic ${Buffer.from(raw, 'utf8').toString('base64')}`;
}

function decodeXml(text: string): string {
  return text
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&');
}

async function readBody(res: Response, limit = 400): Promise<string> {
  try {
    const text = await res.text();
    return text.slice(0, limit);
  } catch {
    return '';
  }
}

async function davRequest(
  config: WebDavConfig,
  method: string,
  url: string,
  init: RequestInit = {},
  timeoutMs = 20_000,
): Promise<Response> {
  let res: Response;
  try {
    res = await fetch(url, {
      method,
      ...init,
      headers: { Authorization: authHeader(config), ...(init.headers as Record<string, string> | undefined) },
      signal: AbortSignal.timeout(timeoutMs),
    });
  } catch (err) {
    const message = err instanceof Error ? err.message : '网络错误';
    throw new WebDavError(`连接 WebDAV 失败：${message}`);
  }
  if (res.status === 401 || res.status === 403) {
    throw new WebDavError('WebDAV 鉴权失败，请检查账号与应用密码', res.status);
  }
  return res;
}

/** 逐级创建远程目录，已存在视为成功。 */
export async function ensureRemoteDir(config: WebDavConfig): Promise<void> {
  const segments = dirSegments(config.remoteDir);
  let current: string[] = [];
  for (const seg of segments) {
    current = [...current, seg];
    const url = buildUrl(config, current.join('/'));
    const res = await davRequest(config, 'MKCOL', url);
    if (res.status === 201 || res.status === 200 || res.status === 204) continue;
    if (res.status === 405 || res.status === 301 || res.status === 302) continue;
    const detail = await readBody(res);
    throw new WebDavError(`创建远程目录失败（${res.status}）${detail ? `：${detail}` : ''}`, res.status);
  }
}

/** 流式上传单个文件，避免把整个备份读进内存。 */
export async function putFile(
  config: WebDavConfig,
  name: string,
  filePath: string,
  size: number,
): Promise<void> {
  const url = buildUrl(config, config.remoteDir, name);
  const stream = Readable.toWeb(fs.createReadStream(filePath)) as unknown as ReadableStream<Uint8Array>;
  const init = {
    headers: {
      'Content-Type': 'application/gzip',
      'Content-Length': String(size),
    },
    body: stream,
    duplex: 'half',
  } as unknown as RequestInit;
  const res = await davRequest(config, 'PUT', url, init, 120_000);
  if (res.status < 200 || res.status >= 300) {
    const detail = await readBody(res);
    throw new WebDavError(`上传失败（${res.status}）${detail ? `：${detail}` : ''}`, res.status);
  }
}

/** 列出远程目录下的文件（不递归，忽略子目录）。 */
export async function listFiles(config: WebDavConfig): Promise<RemoteFile[]> {
  const url = buildUrl(config, config.remoteDir);
  const res = await davRequest(config, 'PROPFIND', url, {
    headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' },
    body: PROPFIND_BODY,
  });
  if (res.status === 404) return [];
  if (res.status !== 207 && res.status !== 200) {
    const detail = await readBody(res);
    throw new WebDavError(`读取远程目录失败（${res.status}）${detail ? `：${detail}` : ''}`, res.status);
  }
  const xml = await res.text();
  const files: RemoteFile[] = [];
  const blocks = xml.match(/<[a-z0-9]+:response[\s>][\s\S]*?<\/[a-z0-9]+:response>/gi) || [];
  for (const block of blocks) {
    const hrefMatch = block.match(/<[a-z0-9]+:href>([\s\S]*?)<\/[a-z0-9]+:href>/i);
    if (!hrefMatch) continue;
    const href = decodeXml(hrefMatch[1].trim());
    if (href.endsWith('/')) continue;
    if (/<[a-z0-9]+:collection\s*\/?>/i.test(block)) continue;

    let pathname = href;
    try {
      pathname = new URL(href, url).pathname;
    } catch {
      /* 保持原样 */
    }
    const segments = pathname.split('/').filter(Boolean);
    const rawName = segments[segments.length - 1];
    if (!rawName) continue;
    let name = rawName;
    try {
      name = decodeURIComponent(rawName);
    } catch {
      /* 保留编码后的名字 */
    }
    if (!name) continue;

    const sizeMatch = block.match(/<[a-z0-9]+:getcontentlength>(\d+)<\/[a-z0-9]+:getcontentlength>/i);
    const modifiedMatch = block.match(/<[a-z0-9]+:getlastmodified>([\s\S]*?)<\/[a-z0-9]+:getlastmodified>/i);
    files.push({
      name,
      size: sizeMatch ? Number(sizeMatch[1]) : 0,
      modified: modifiedMatch ? modifiedMatch[1].trim() : '',
    });
  }
  return files;
}

export async function deleteFile(config: WebDavConfig, name: string): Promise<void> {
  const url = buildUrl(config, config.remoteDir, name);
  const res = await davRequest(config, 'DELETE', url);
  if (res.status === 404) return;
  if (res.status < 200 || res.status >= 300) {
    const detail = await readBody(res);
    throw new WebDavError(`删除远程文件失败（${res.status}）${detail ? `：${detail}` : ''}`, res.status);
  }
}

/** 连接测试：读根目录、建目标目录、写入并删除探针文件。 */
export async function testConnection(config: WebDavConfig): Promise<{ root: boolean; dir: boolean; write: boolean }> {
  const base = normalizeBase(config.url);
  const rootRes = await davRequest(config, 'PROPFIND', base, {
    headers: { Depth: '0', 'Content-Type': 'application/xml; charset=utf-8' },
    body: PROPFIND_BODY,
  });
  const root = rootRes.status === 207 || rootRes.status === 200;
  if (!root) {
    const detail = await readBody(rootRes);
    throw new WebDavError(`无法访问 WebDAV 根目录（${rootRes.status}）${detail ? `：${detail}` : ''}`, rootRes.status);
  }

  await ensureRemoteDir(config);

  const probe = `.promptvault-probe-${Date.now()}.tmp`;
  const url = buildUrl(config, config.remoteDir, probe);
  const putRes = await davRequest(config, 'PUT', url, {
    headers: { 'Content-Type': 'application/octet-stream', 'Content-Length': '1' },
    body: 'o',
  });
  if (putRes.status < 200 || putRes.status >= 300) {
    const detail = await readBody(putRes);
    throw new WebDavError(`目录不可写（${putRes.status}）${detail ? `：${detail}` : ''}`, putRes.status);
  }
  await deleteFile(config, probe);
  return { root: true, dir: true, write: true };
}

export function describeConfig(config: WebDavConfig): string {
  try {
    const base = normalizeBase(config.url);
    return dirSegments(config.remoteDir).length
      ? `${base}${encodeSegments(config.remoteDir)}/`
      : base;
  } catch {
    return config.url;
  }
}
