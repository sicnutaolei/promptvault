import { getSession, isSameOrigin } from '@/lib/auth';
import { parseId } from '@/lib/http';
import { collectionPromptIds, getCollectionById } from '@/lib/queries';
import { setCollectionPrompts } from '@/lib/mutations';
import { forbidden, noStore, notFound, unauthorized } from '../../../../_lib/v1';

export const dynamic = 'force-dynamic';
export const runtime = 'nodejs';

/** 从收藏夹移出单个提示词（幂等）；只解除关联，不删除提示词本身。 */
export async function DELETE(req: Request, { params }: { params: Promise<{ id: string; promptId: string }> }) {
  if (!isSameOrigin(req)) return forbidden();
  const session = await getSession();
  if (!session) return unauthorized();
  const resolved = await params;
  const id = parseId(resolved.id);
  const promptId = parseId(resolved.promptId);
  if (!id) return notFound('收藏夹不存在');
  if (!promptId) return notFound('提示词不存在');
  if (!getCollectionById(id)) return notFound('收藏夹不存在');

  const current = collectionPromptIds(id);
  if (current.includes(promptId)) {
    setCollectionPrompts(id, current.filter((pid) => pid !== promptId));
  }
  return noStore({ promptIds: collectionPromptIds(id) });
}
