import type { ImageRole, PromptType, Visibility } from './types';

/**
 * v1 写接口的请求体，字段与 `API设计.md` 第 5 节、`lib/validators.ts` 的 promptSchema、SQL 列名三者一致。
 * PUT 是全量语义：未提供的可选字段会被写成 NULL，调用方必须先读再合并。
 */
export interface V1PromptWriteInput {
  title: string;
  type?: PromptType;
  positive_prompt: string;
  negative_prompt?: string | null;
  model?: string | null;
  sampler?: string | null;
  steps?: number | null;
  cfg_scale?: number | null;
  seed?: string | null;
  width?: number | null;
  height?: number | null;
  lora?: string | null;
  source_url?: string | null;
  notes?: string | null;
  visibility?: Visibility;
  tags?: string[];
  images?: { role: ImageRole; filePath: string; thumbPath: string }[];
}

/** v1 失败响应：`{ ok:false, code, error }`，校验失败额外带 zod 的 `fields`。 */
export interface V1ErrorBody {
  ok: false;
  code: string;
  error: string;
  fields?: Record<string, string[]>;
}

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function readFields(value: unknown): Record<string, string[]> | undefined {
  if (!isRecord(value)) return undefined;
  const out: Record<string, string[]> = {};
  for (const [key, messages] of Object.entries(value)) {
    if (!Array.isArray(messages)) continue;
    const list = messages.filter((m): m is string => typeof m === 'string');
    if (list.length) out[key] = list;
  }
  return Object.keys(out).length ? out : undefined;
}

/** 把 v1 的失败响应收敛成固定结构，响应不是 JSON 时也给出可展示的文案。 */
export function readV1Error(data: unknown): V1ErrorBody {
  if (!isRecord(data)) return { ok: false, code: 'UNKNOWN', error: '操作失败' };
  const error = typeof data.error === 'string' && data.error ? data.error : '操作失败';
  const code = typeof data.code === 'string' ? data.code : 'UNKNOWN';
  const fields = readFields(data.fields);
  return fields ? { ok: false, code, error, fields } : { ok: false, code, error };
}

/** 站内接口（/api/admin/*、/api/auth/*）的失败响应只有 `error` 字符串。 */
export function readErrorMessage(data: unknown, fallback: string): string {
  if (isRecord(data) && typeof data.error === 'string' && data.error) return data.error;
  return fallback;
}
