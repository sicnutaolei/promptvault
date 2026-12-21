import { getDb } from './db';
import { cached } from './cache';
import type {
  CollectionCard, CollectionRow, Paged, PromptCard, PromptDetail, PromptImage, PromptRow, PromptTile, PublicFeedItem,
} from './types';

const PAGE_SIZE = 20;
const PUBLIC_PAGE_SIZE = 24;

function chunk<T>(arr: T[], size = 400): T[][] {
  const out: T[][] = [];
  for (let i = 0; i < arr.length; i += size) out.push(arr.slice(i, i + size));
  return out;
}

export function tagsByPrompt(ids: number[]): Map<number, string[]> {
  const map = new Map<number, string[]>();
  if (!ids.length) return map;
  const db = getDb();
  for (const part of chunk(ids)) {
    const holes = part.map(() => '?').join(',');
    const rows = db
      .prepare(`SELECT pt.prompt_id, t.name FROM prompt_tags pt JOIN tags t ON t.id = pt.tag_id WHERE pt.prompt_id IN (${holes}) ORDER BY t.name`)
      .all(...part) as { prompt_id: number; name: string }[];
    for (const r of rows) {
      const list = map.get(r.prompt_id) || [];
      list.push(r.name);
      map.set(r.prompt_id, list);
    }
  }
  return map;
}

const THUMB_SELECT = `(
    SELECT pi.thumb_path FROM prompt_images pi WHERE pi.prompt_id = p.id
    ORDER BY CASE pi.role WHEN 'example' THEN 0 WHEN 'generated' THEN 1 ELSE 2 END, pi.sort_order, pi.id
    LIMIT 1
  ) AS thumb`;

const CARD_SELECT = `SELECT p.*, ${THUMB_SELECT} FROM prompts p`;

const TILE_FIELDS = `p.id, p.title, p.updated_at, ${THUMB_SELECT}`;

function ftsPhrase(query: string): string {
  return `"${query.replace(/"/g, '""')}"`;
}

const VISIBLE_SQL = `p.status = 'published' AND p.visibility = 'public'`;

export function listAllCollections(): CollectionCard[] {
  return getDb()
    .prepare(
      `SELECT c.*, (SELECT COUNT(*) FROM collection_prompts cp WHERE cp.collection_id = c.id) AS prompt_count
       FROM collections c ORDER BY c.sort_order ASC, c.id DESC`,
    )
    .all() as CollectionCard[];
}

export function getCollectionById(id: number): CollectionRow | null {
  return (getDb().prepare('SELECT * FROM collections WHERE id = ?').get(id) as CollectionRow) || null;
}

export function isPromptPubliclyVisible(id: number): boolean {
  const row = getDb()
    .prepare("SELECT 1 FROM prompts p WHERE p.id = ? AND p.status = 'published' AND p.visibility = 'public'")
    .get(id);
  return Boolean(row);
}

export function getPromptDetail(id: number): (PromptDetail & { publiclyVisible: boolean }) | null {
  const db = getDb();
  const prompt = db.prepare('SELECT * FROM prompts WHERE id = ?').get(id) as PromptRow | undefined;
  if (!prompt) return null;
  const images = db
    .prepare('SELECT * FROM prompt_images WHERE prompt_id = ? ORDER BY sort_order ASC, id ASC')
    .all(id) as PromptImage[];
  const tags = db
    .prepare('SELECT t.name FROM prompt_tags pt JOIN tags t ON t.id = pt.tag_id WHERE pt.prompt_id = ? ORDER BY t.name')
    .all(id) as { name: string }[];
  return {
    ...prompt,
    images,
    tags: tags.map((t) => t.name),
    publiclyVisible: isPromptPubliclyVisible(id),
  };
}

const MAX_FEED_LIMIT = 60;

interface PublicFilter {
  from: string;
  clause: string;
  args: (string | number)[];
}

/** 公开列表的 WHERE 构造，首页分页与 v1 游标共用。 */
function buildPublicFilter(params: { q?: string; tag?: string }): PublicFilter {
  const where: string[] = [VISIBLE_SQL];
  const args: (string | number)[] = [];
  const q = params.q?.trim();
  const useFts = Boolean(q && [...q].length >= 3);

  if (q) {
    if (useFts) {
      where.push('prompt_search MATCH ?');
      args.push(ftsPhrase(q));
    } else {
      where.push('(p.title LIKE ? OR p.positive_prompt LIKE ? OR p.negative_prompt LIKE ? OR EXISTS (SELECT 1 FROM prompt_tags ptq JOIN tags tq ON tq.id = ptq.tag_id WHERE ptq.prompt_id = p.id AND tq.name LIKE ?))');
      const like = `%${q}%`;
      args.push(like, like, like, like);
    }
  }
  if (params.tag) {
    where.push('EXISTS (SELECT 1 FROM prompt_tags ptf JOIN tags tf ON tf.id = ptf.tag_id WHERE ptf.prompt_id = p.id AND tf.name = ?)');
    args.push(params.tag);
  }
  const from = useFts ? 'prompt_search JOIN prompts p ON p.id = prompt_search.rowid' : 'prompts p';
  return { from, clause: where.join(' AND '), args };
}

export function listPublicPrompts(params: { q?: string; tag?: string; page?: number }): Paged<PromptTile> {
  const cacheKey = `public-prompts:${JSON.stringify([params.q || '', params.tag || '', params.page || 1])}`;
  return cached(cacheKey, () => {
    const db = getDb();
    const { from, clause, args } = buildPublicFilter(params);
    const total = (db.prepare(`SELECT COUNT(*) AS n FROM ${from} WHERE ${clause}`).get(...args) as { n: number }).n;
    const totalPages = Math.max(1, Math.ceil(total / PUBLIC_PAGE_SIZE));
    const page = Math.min(Math.max(1, params.page || 1), totalPages);
    const items = db
      .prepare(`SELECT ${TILE_FIELDS} FROM ${from} WHERE ${clause} ORDER BY p.updated_at DESC, p.id DESC LIMIT ? OFFSET ?`)
      .all(...args, PUBLIC_PAGE_SIZE, (page - 1) * PUBLIC_PAGE_SIZE) as PromptTile[];
    return { items, page, pageSize: PUBLIC_PAGE_SIZE, total, totalPages };
  });
}

export interface FeedCursor {
  updated_at: string;
  id: number;
}

export function encodeFeedCursor(item: { updated_at: string; id: number }): string {
  return Buffer.from(`${item.updated_at}|${item.id}`, 'utf8').toString('base64url');
}

export function decodeFeedCursor(cursor: string): FeedCursor | null {
  try {
    const raw = Buffer.from(cursor, 'base64url').toString('utf8');
    const idx = raw.lastIndexOf('|');
    if (idx <= 0) return null;
    const updated_at = raw.slice(0, idx);
    const id = Number(raw.slice(idx + 1));
    if (!updated_at || !Number.isInteger(id) || id <= 0) return null;
    return { updated_at, id };
  } catch {
    return null;
  }
}

/** 原生端用的游标分页：按 updated_at + id 稳定向前推进，不依赖 OFFSET。 */
export function listPublicPromptsFeed(params: {
  limit?: number;
  cursor?: FeedCursor | null;
  q?: string;
  tag?: string;
}): { items: PublicFeedItem[]; nextCursor: string | null } {
  const db = getDb();
  const limit = Math.min(Math.max(1, Math.trunc(params.limit ?? 24)), MAX_FEED_LIMIT);
  const { from, clause, args } = buildPublicFilter(params);
  const where = [clause];
  const bind = [...args];
  if (params.cursor) {
    where.push('(p.updated_at < ? OR (p.updated_at = ? AND p.id < ?))');
    bind.push(params.cursor.updated_at, params.cursor.updated_at, params.cursor.id);
  }
  const rows = db
    .prepare(`SELECT ${TILE_FIELDS} FROM ${from} WHERE ${where.join(' AND ')} ORDER BY p.updated_at DESC, p.id DESC LIMIT ?`)
    .all(...bind, limit + 1) as PromptTile[];
  const hasMore = rows.length > limit;
  const items = rows.slice(0, limit);
  const tagMap = tagsByPrompt(items.map((i) => i.id));
  const nextCursor = hasMore && items.length ? encodeFeedCursor(items[items.length - 1]) : null;
  return {
    items: items.map((item) => ({ ...item, tags: tagMap.get(item.id) || [] })),
    nextCursor,
  };
}

export function listPublicPromptEntries(limit = 5000): { id: number; updated_at: string }[] {
  const safeLimit = Math.max(1, Math.min(50000, Math.trunc(limit)));
  return getDb()
    .prepare("SELECT p.id, p.updated_at FROM prompts p WHERE p.status = 'published' AND p.visibility = 'public' ORDER BY p.updated_at DESC, p.id DESC LIMIT ?")
    .all(safeLimit) as { id: number; updated_at: string }[];
}

export function listPublicTags(): { name: string; count: number }[] {
  return cached('public-tags', () => getDb()
    .prepare(
      `SELECT t.name, COUNT(DISTINCT pt.prompt_id) AS count
       FROM tags t
       JOIN prompt_tags pt ON pt.tag_id = t.id
       JOIN prompts p ON p.id = pt.prompt_id
       WHERE p.status = 'published' AND p.visibility = 'public'
       GROUP BY t.id ORDER BY count DESC, t.name ASC`,
    )
    .all() as { name: string; count: number }[]);
}

export function listTags(): { name: string; count: number }[] {
  return getDb()
    .prepare('SELECT t.name, COUNT(pt.prompt_id) AS count FROM tags t LEFT JOIN prompt_tags pt ON pt.tag_id = t.id GROUP BY t.id ORDER BY count DESC, t.name ASC')
    .all() as { name: string; count: number }[];
}

export function listAdminPrompts(params: { q?: string; visibility?: string; page?: number }): Paged<PromptCard> {
  const db = getDb();
  const where: string[] = ['1=1'];
  const args: (string | number)[] = [];
  if (params.q) { where.push('(p.title LIKE ? OR p.positive_prompt LIKE ?)'); args.push(`%${params.q}%`, `%${params.q}%`); }
  if (params.visibility === 'public' || params.visibility === 'private') { where.push('p.visibility = ?'); args.push(params.visibility); }
  const clause = where.join(' AND ');
  const total = (db.prepare(`SELECT COUNT(*) AS n FROM prompts p WHERE ${clause}`).get(...args) as { n: number }).n;
  const totalPages = Math.max(1, Math.ceil(total / PAGE_SIZE));
  const page = Math.min(Math.max(1, params.page || 1), totalPages);
  const rows = db.prepare(`${CARD_SELECT} WHERE ${clause} ORDER BY p.updated_at DESC, p.id DESC LIMIT ? OFFSET ?`)
    .all(...args, PAGE_SIZE, (page - 1) * PAGE_SIZE) as (PromptRow & { thumb: string | null })[];
  const tagMap = tagsByPrompt(rows.map((r) => r.id));
  return { items: rows.map((r) => ({ ...r, tags: tagMap.get(r.id) || [] })), page, pageSize: PAGE_SIZE, total, totalPages };
}

export function listPromptPicker(): { id: number; title: string; visibility: string }[] {
  return getDb().prepare('SELECT id, title, visibility FROM prompts ORDER BY updated_at DESC').all() as { id: number; title: string; visibility: string }[];
}

export function collectionPromptIds(collectionId: number): number[] {
  return (getDb().prepare('SELECT prompt_id FROM collection_prompts WHERE collection_id = ? ORDER BY sort_order, created_at').all(collectionId) as { prompt_id: number }[]).map((r) => r.prompt_id);
}

export function collectionPromptCount(collectionId: number): number {
  return (getDb().prepare('SELECT COUNT(*) AS n FROM collection_prompts WHERE collection_id = ?').get(collectionId) as { n: number }).n;
}

/** 过滤出真实存在的提示词 id，用于收藏夹关联写入前的校验。 */
export function existingPromptIds(ids: number[]): number[] {
  const unique = Array.from(new Set(ids));
  if (!unique.length) return [];
  const db = getDb();
  const found: number[] = [];
  for (const part of chunk(unique)) {
    const holes = part.map(() => '?').join(',');
    const rows = db.prepare(`SELECT id FROM prompts WHERE id IN (${holes})`).all(...part) as { id: number }[];
    found.push(...rows.map((r) => r.id));
  }
  return found;
}

/** True when a stored upload is still referenced by a prompt or collection. */
export function isUploadReferenced(rel: string): boolean {
  if (!rel) return false;
  const row = getDb()
    .prepare(
      `SELECT 1 FROM prompt_images WHERE file_path = ? OR thumb_path = ?
       UNION ALL
       SELECT 1 FROM collections WHERE cover_path = ? OR cover_thumb_path = ?
       LIMIT 1`,
    )
    .get(rel, rel, rel, rel);
  return Boolean(row);
}

export function dashboardStats() {
  const db = getDb();
  const count = (table: string) => (db.prepare(`SELECT COUNT(*) AS n FROM ${table}`).get() as { n: number }).n;
  return {
    collections: count('collections'),
    prompts: count('prompts'),
    publicPrompts: (db.prepare("SELECT COUNT(*) AS n FROM prompts WHERE visibility = 'public' AND status = 'published'").get() as { n: number }).n,
    images: count('prompt_images'),
    tags: count('tags'),
    recent: db.prepare('SELECT id, title, visibility, updated_at FROM prompts ORDER BY updated_at DESC LIMIT 6').all() as { id: number; title: string; visibility: string; updated_at: string }[],
  };
}