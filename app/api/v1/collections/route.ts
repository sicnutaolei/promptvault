import { NextResponse } from 'next/server';
import { getSession, isSameOrigin } from '@/lib/auth';
import { collectionSchema, firstError } from '@/lib/validators';
import { listAllCollections } from '@/lib/queries';
import { createCollection } from '@/lib/mutations';
import { badJson, forbidden, noStore, toV1Collection, unauthorized, validateCoverRefs } from '../_lib/v1';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/**
 * 收藏夹目前仅管理员可见/可管（Web 前台不展示收藏夹）。v1 同样要求登录，不按 is_public 对匿名放开。
 */
export async function GET() {
  const session = await getSession();
  if (!session) return unauthorized();
  const items = listAllCollections().map((collection) => toV1Collection(collection));
  return noStore({ items });
}

export async function POST(req: Request) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return badJson();
  }
  const parsed = collectionSchema.safeParse(body);
  if (!parsed.success) return NextResponse.json(
    { ok: false, code: 'VALIDATION_ERROR', error: firstError(parsed.error), fields: parsed.error.flatten().fieldErrors },
    { status: 400 },
  );
  const input = parsed.data;
  const coverError = validateCoverRefs(input.cover_path, input.cover_thumb_path, input.cover_path !== undefined || input.cover_thumb_path !== undefined);
  if (coverError) return NextResponse.json({ ok: false, code: 'VALIDATION_ERROR', error: coverError }, { status: 400 });

  const created = createCollection({
    name: input.name,
    slug: input.slug,
    description: input.description,
    is_public: input.is_public,
    sort_order: input.sort_order,
    cover_path: input.cover_path,
    cover_thumb_path: input.cover_thumb_path,
  });
  return noStore({ collection: toV1Collection({ ...created, prompt_count: 0 }) }, 201);
}
