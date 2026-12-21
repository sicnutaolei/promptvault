import { z } from 'zod';

export const loginSchema = z.object({
  username: z.string().trim().min(1).max(64),
  password: z.string().min(1).max(200),
});

export const changePasswordSchema = z.object({
  oldPassword: z.string().min(1).max(200),
  newPassword: z.string().min(8, '新密码至少 8 位').max(200),
});

const relPath = z.string().trim().min(1).max(300).regex(/^(original|thumb)\/[A-Za-z0-9._-]+$/, '非法路径');

export const collectionSchema = z.object({
  name: z.string().trim().min(1, '名称必填').max(120),
  slug: z.string().trim().max(80).optional().nullable(),
  description: z.string().max(4000).optional().nullable(),
  is_public: z.union([z.boolean(), z.number().int()]).optional(),
  sort_order: z.number().int().min(-9999).max(9999).optional(),
  cover_path: relPath.optional().nullable(),
  cover_thumb_path: relPath.optional().nullable(),
});

export const imageSchema = z.object({
  role: z.enum(['example', 'reference', 'generated']),
  filePath: relPath,
  thumbPath: relPath,
});

export const promptSchema = z.object({
  title: z.string().trim().min(1, '标题必填').max(200),
  type: z.enum(['text2img', 'img2img']).optional(),
  positive_prompt: z.string().min(1, '正向提示词必填').max(20000),
  negative_prompt: z.string().max(20000).optional().nullable(),
  model: z.string().max(200).optional().nullable(),
  sampler: z.string().max(200).optional().nullable(),
  steps: z.number().int().min(1).max(1000).optional().nullable(),
  cfg_scale: z.number().min(0).max(100).optional().nullable(),
  seed: z.string().max(100).optional().nullable(),
  width: z.number().int().min(1).max(20000).optional().nullable(),
  height: z.number().int().min(1).max(20000).optional().nullable(),
  lora: z.string().max(1000).optional().nullable(),
  source_url: z.string().max(1000).optional().nullable(),
  notes: z.string().max(8000).optional().nullable(),
  visibility: z.enum(['public', 'private']).optional(),
  tags: z.array(z.string().trim().min(1).max(60)).max(50).optional(),
  images: z.array(imageSchema).max(20).optional(),
});

export const roleSchema = z.enum(['example', 'reference', 'generated']);

/** v1 图片引用比后台更严格：原图必须在 original/，缩略图必须在 thumb/。 */
export const v1ImageSchema = imageSchema.superRefine((value, ctx) => {
  if (!value.filePath.startsWith('original/')) {
    ctx.addIssue({ code: z.ZodIssueCode.custom, path: ['filePath'], message: '原图路径必须以 original/ 开头' });
  }
  if (!value.thumbPath.startsWith('thumb/')) {
    ctx.addIssue({ code: z.ZodIssueCode.custom, path: ['thumbPath'], message: '缩略图路径必须以 thumb/ 开头' });
  }
});

export const v1PromptSchema = promptSchema.extend({
  images: z.array(v1ImageSchema).max(20).optional(),
});

export const v1PromptPatchSchema = v1PromptSchema.partial();

export const promptIdsSchema = z.object({ promptIds: z.array(z.number().int().positive()).max(500) });
export const collectionIdsSchema = z.object({ ids: z.array(z.number().int().positive()).max(500) });
export const deleteUploadSchema = z.object({ filePath: relPath, thumbPath: relPath });
export const siteSettingsSchema = z.object({
  slogan: z.string().trim().min(1, 'Slogan 不能为空').max(200, 'Slogan 最多 200 字'),
});

export const backupSettingsSchema = z.object({
  enabled: z.boolean().optional(),
  url: z.string().trim().min(1, 'WebDAV 地址必填').max(500).url('WebDAV 地址格式不正确').optional(),
  username: z.string().trim().max(200).optional(),
  password: z.string().max(500).optional(),
  remoteDir: z.string().trim().max(300).optional(),
  hour: z.number().int().min(0).max(23).optional(),
  minute: z.number().int().min(0).max(59).optional(),
  timezone: z.string().trim().max(64).optional(),
  keep: z.number().int().min(1, '至少保留 1 份').max(30, '最多保留 30 份').optional(),
});

export const backupTestSchema = z.object({
  url: z.string().trim().min(1).max(500).url('WebDAV 地址格式不正确').optional(),
  username: z.string().trim().max(200).optional(),
  password: z.string().max(500).optional(),
  remoteDir: z.string().trim().max(300).optional(),
});

export const tokenRequestSchema = z.object({
  username: z.string().trim().min(1).max(64),
  password: z.string().min(1).max(200),
  deviceName: z.string().trim().max(80).optional(),
});

export function firstError(error: z.ZodError): string {
  return error.issues[0]?.message || '参数不合法';
}
