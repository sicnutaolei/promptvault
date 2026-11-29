type CacheEntry = { expires: number; value: unknown };

const globalForCache = globalThis as unknown as { __pvPublicCache?: Map<string, CacheEntry> };
const store = globalForCache.__pvPublicCache || new Map<string, CacheEntry>();
globalForCache.__pvPublicCache = store;

const DEFAULT_TTL_MS = 15_000;
const MAX_ENTRIES = 200;

/** 进程内短缓存；单容器部署足够，写操作后由 invalidatePublicCache 主动失效。 */
export function cached<T>(key: string, load: () => T, ttlMs = DEFAULT_TTL_MS): T {
  const now = Date.now();
  const hit = store.get(key);
  if (hit && hit.expires > now) return hit.value as T;

  const value = load();
  if (store.size >= MAX_ENTRIES) store.clear();
  store.set(key, { expires: now + ttlMs, value });
  return value;
}

export function invalidatePublicCache(): void {
  store.clear();
}