import { getSession, isSameOrigin } from '@/lib/auth';
import { apiError, parseId } from '@/lib/http';
import { firstError, promptIdsSchema } from '@/lib/validators';
import { collectionPromptIds, existingPromptIds, getCollectionById } from '@/lib/queries';
import { setCollectionPrompts } from '@/lib/mutations';
import { badJson, forbidden, noStore, notFound, unauthorized } from '../../../_lib/v1';
import { z } from 'zod';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

const singlePromptSchema = z.object({ promptId: z.number().int().positive() });

/**
 * 整体重设收藏夹内的提示词与顺序。会校验所有 id 真实存在，事务内先删后插。
 * 请求：`{ promptIds: number[] }`。
 */
export async function PUT(req: Request, { params }: { params: Promise<{ id: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();
  const id = parseId((await params).id);
  if (!id) return notFound('收藏夹不存在');
  if (!getCollectionById(id)) return notFound('收藏夹不存在');

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }
  const parsed = promptIdsSchema.safeParse(body);
  if (!parsed.success) return apiError('VALIDATION_ERROR', firstError(parsed.error));
  const unique = Array.from(new Set(parsed.data.promptIds));
  const existing = new Set(existingPromptIds(unique));
  const missing = unique.filter((pid) => !existing.has(pid));
  if (missing.length) return apiError('VALIDATION_ERROR', `包含不存在的提示词：${missing.slice(0, 5).join(', ')}`);

  setCollectionPrompts(id, unique);
  return noStore({ promptIds: collectionPromptIds(id) });
}

/** 将单个提示词加入收藏夹末尾；已存在时幂等返回当前列表。提示词必须真实存在。 */
export async function POST(req: Request, { params }: { params: Promise<{ id: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();
  const id = parseId((await params).id);
  if (!id) return notFound('收藏夹不存在');
  if (!getCollectionById(id)) return notFound('收藏夹不存在');

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }
  const parsed = singlePromptSchema.safeParse(body);
  if (!parsed.success) return apiError('VALIDATION_ERROR', firstError(parsed.error));
  if (!existingPromptIds([parsed.data.promptId]).length) return apiError('VALIDATION_ERROR', '提示词不存在');

  const current = collectionPromptIds(id);
  if (!current.includes(parsed.data.promptId)) {
    setCollectionPrompts(id, [...current, parsed.data.promptId]);
  }
  return noStore({ promptIds: collectionPromptIds(id) });
}
