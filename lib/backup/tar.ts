import fs from 'node:fs';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { createGzip } from 'node:zlib';

/**
 * 最小 ustar 打包器。
 * 只覆盖本项目备份需要的场景：普通文件、无软链、单文件 < 8GB、路径 < 256 字节。
 * 不引第三方依赖，避免为了一次备份给镜像增加构建风险。
 */

const BLOCK = 512;

export type TarEntry =
  | { name: string; size: number; mtime: Date; file: string }
  | { name: string; size: number; mtime: Date; content: Buffer };

function octal(value: number, width: number): string {
  const text = Math.floor(value).toString(8);
  if (text.length > width - 1) throw new Error(`tar: 数值超出字段宽度 ${value}`);
  return text.padStart(width - 1, '0') + '\0';
}

function splitName(name: string): { name: string; prefix: string } {
  if (Buffer.byteLength(name) <= 100) return { name, prefix: '' };
  for (let i = name.length - 1; i > 0; i -= 1) {
    if (name[i] !== '/') continue;
    const prefix = name.slice(0, i);
    const rest = name.slice(i + 1);
    if (!rest) continue;
    if (Buffer.byteLength(rest) <= 100 && Buffer.byteLength(prefix) <= 155) {
      return { name: rest, prefix };
    }
  }
  throw new Error(`tar: 路径过长，无法写入 ustar 头：${name}`);
}

function header(entry: TarEntry): Buffer {
  const buf = Buffer.alloc(BLOCK, 0);
  const { name, prefix } = splitName(entry.name);
  buf.write(name, 0, 100, 'utf8');
  buf.write('0000644\0', 100, 8, 'ascii');
  buf.write('0000000\0', 108, 8, 'ascii');
  buf.write('0000000\0', 116, 8, 'ascii');
  buf.write(octal(entry.size, 12), 124, 12, 'ascii');
  buf.write(octal(Math.floor(entry.mtime.getTime() / 1000), 12), 136, 12, 'ascii');
  buf.write('        ', 148, 8, 'ascii');
  buf.write('0', 156, 1, 'ascii');
  buf.write('ustar\0', 257, 6, 'ascii');
  buf.write('00', 263, 2, 'ascii');
  buf.write('root', 265, 32, 'ascii');
  buf.write('root', 297, 32, 'ascii');
  buf.write('0000000\0', 329, 8, 'ascii');
  buf.write('0000000\0', 337, 8, 'ascii');
  if (prefix) buf.write(prefix, 345, 155, 'utf8');

  let sum = 0;
  for (const byte of buf) sum += byte;
  buf.write(sum.toString(8).padStart(6, '0') + '\0 ', 148, 8, 'ascii');
  return buf;
}

async function* tarChunks(entries: TarEntry[]): AsyncGenerator<Buffer> {
  for (const entry of entries) {
    yield header(entry);
    let written = 0;
    if ('content' in entry) {
      written = entry.content.length;
      if (written) yield entry.content;
    } else {
      const stream = fs.createReadStream(entry.file);
      for await (const chunk of stream) {
        const buf = chunk as Buffer;
        written += buf.length;
        yield buf;
      }
    }
    if (written !== entry.size) throw new Error(`tar: ${entry.name} 大小不一致（${written} != ${entry.size}）`);
    const padding = (BLOCK - (entry.size % BLOCK)) % BLOCK;
    if (padding) yield Buffer.alloc(padding, 0);
  }
  yield Buffer.alloc(BLOCK * 2, 0);
}

/** 写入 tar.gz，返回文件字节数。 */
export async function writeTarGz(outPath: string, entries: TarEntry[]): Promise<number> {
  await pipeline(
    Readable.from(tarChunks(entries), { objectMode: false }),
    createGzip({ level: 6 }),
    fs.createWriteStream(outPath),
  );
  const stat = await fs.promises.stat(outPath);
  return stat.size;
}

/** 归档内路径统一使用正斜杠，避免 Windows 开发环境写出反斜杠。 */
export function archivePath(...parts: string[]): string {
  return parts.join('/').replace(/\\/g, '/').replace(/\/+/g, '/');
}
