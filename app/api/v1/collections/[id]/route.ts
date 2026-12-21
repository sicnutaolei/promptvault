import { NextResponse } from 'next/server';
import { getSession, isSameOrigin } from '@/lib/auth';
import { apiError, parseId } from '@/lib/http';
import { collectionSchema, firstError } from '@/lib/validators';
import { collectionPromptCount, collectionPromptIds, getCollectionById } from '@/lib/queries';
import { deleteCollection, updateCollection } from '@/lib/mutations';
import {
  badJson,
  forbidden,
  noStore,
  notFound,
  toV1Collection,
  unauthorized,
  validateCoverRefs,
} from '../../_lib/v1';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/** 详情：收藏夹资源 + 关联提示词 id（按收藏夹内顺序）。提示词本身由客户端按 id 读取。 */
export async function GET(_req: Request, { params }: { params: Promise<{ id: string }> }) {
  const session = await getSession();
  if (!session) return unauthorized();
  const id = parseId((await params).id);
  if (!id) return notFound('收藏夹不存在');
  const collection = getCollectionById(id);
  if (!collection) return notFound('收藏夹不存在');
  return noStore({
    collection: toV1Collection({ ...collection, prompt_count: collectionPromptCount(id) }),
    promptIds: collectionPromptIds(id),
  });
}

/** 局部更新，只覆盖出现的字段；cover_path/cover_thumb_path 必须成对提供（同为 null 表示移除封面）。 */
export async function PATCH(req: Request, { params }: { params: Promise<{ id: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();
  const id = parseId((await params).id);
  if (!id) return notFound('收藏夹不存在');
  const current = getCollectionById(id);
  if (!current) return notFound('收藏夹不存在');

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }
  const parsed = collectionSchema.partial().safeParse(body);
  if (!parsed.success) {
    return NextResponse.json(
      { ok: false, code: 'VALIDATION_ERROR', error: firstError(parsed.error), fields: parsed.error.flatten().fieldErrors },
      { status: 400 },
    );
  }
  const d = parsed.data;
  const coverProvided = d.cover_path !== undefined || d.cover_thumb_path !== undefined;
  const coverError = validateCoverRefs(d.cover_path, d.cover_thumb_path, coverProvided);
  if (coverError) return apiError('VALIDATION_ERROR', coverError, 400);

  const updated = updateCollection(id, {
    name: d.name ?? current.name,
    slug: d.slug !== undefined ? d.slug : current.slug,
    description: d.description !== undefined ? d.description : current.description,
    is_public: d.is_public !== undefined ? d.is_public : current.is_public,
    sort_order: d.sort_order !== undefined ? d.sort_order : current.sort_order,
    cover_path: coverProvided ? (d.cover_path ?? null) : undefined,
    cover_thumb_path: coverProvided ? (d.cover_thumb_path ?? null) : undefined,
  });
  if (!updated) return notFound('收藏夹不存在');
  return noStore({ collection: toV1Collection({ ...updated, prompt_count: collectionPromptCount(id) }) });
}

/** 删除收藏夹：只删除收藏夹和关联关系，其中提示词本身不受影响；封面文件按无引用规则清理。 */
export async function DELETE(req: Request, { params }: { params: Promise<{ id: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();
  const id = parseId((await params).id);
  if (!id) return notFound('收藏夹不存在');
  if (!deleteCollection(id)) return notFound('收藏夹不存在');
  return noStore({ deletedId: id });
}
