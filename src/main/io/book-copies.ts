/**
 * @file src/main/io/book-copies.ts
 * @description 桌面端 `.meridian` 分支副本持久化存储。
 * 在切换路书或处理并行修订分支时保存完整 `.meridian` 包及索引元数据，按内容 SHA-256 去重并限制保留上限。
 */
import fs from 'node:fs'
import path from 'node:path'
import {
  MERIDIAN_LIMITS,
  type MeridianBookCopyMeta,
  type MeridianBookOpenResult
} from '../../shared/meridian-book'
import { readMeridianBook, sha256Hex } from './meridian-book'

const COPY_ID_PATTERN = /^[0-9a-f]{64}$/
const DEFAULT_MAX_COPIES = 30

function writeAtomic(targetPath: string, data: string | Uint8Array): void {
  const dir = path.dirname(targetPath)
  fs.mkdirSync(dir, { recursive: true })
  const tempPath = path.join(dir, `.copy-${process.pid}-${Date.now()}-${Math.random().toString(16).slice(2)}.tmp`)
  try {
    fs.writeFileSync(tempPath, data)
    fs.renameSync(tempPath, targetPath)
  } catch (err) {
    try { fs.unlinkSync(tempPath) } catch { /* ignore */ }
    throw err
  }
}

export class BookCopiesStore {
  constructor(
    private readonly baseDir: string,
    private readonly maxCopies = DEFAULT_MAX_COPIES
  ) {}

  private assertId(id: string): void {
    if (!COPY_ID_PATTERN.test(id)) throw new Error('副本标识无效')
  }

  private bookPath(id: string): string {
    return path.join(this.baseDir, `${id}.meridian`)
  }

  private metaPath(id: string): string {
    return path.join(this.baseDir, `${id}.meta.json`)
  }

  save(bytes: Uint8Array, parsed: MeridianBookOpenResult): MeridianBookCopyMeta {
    if (bytes.byteLength > MERIDIAN_LIMITS.zipBytes) {
      throw new Error('路书副本超过 16 MiB 上限')
    }
    fs.mkdirSync(this.baseDir, { recursive: true })
    const id = sha256Hex(bytes)
    const metaFile = this.metaPath(id)
    const bookFile = this.bookPath(id)

    const meta: MeridianBookCopyMeta = {
      id,
      name: parsed.name,
      documentId: parsed.origin.documentId,
      revision: parsed.origin.revision,
      manifestHash: parsed.origin.manifestHash,
      parentManifestSha256: parsed.origin.parentManifestSha256,
      sourceDevice: parsed.origin.sourceDevice ?? 'unknown',
      distanceM: parsed.summary.distanceM,
      waypointCount: parsed.summary.waypointCount,
      legCount: parsed.summary.legCount,
      savedAt: new Date().toISOString(),
      bytes: bytes.byteLength
    }

    if (!fs.existsSync(bookFile)) {
      writeAtomic(bookFile, bytes)
    }
    writeAtomic(metaFile, JSON.stringify(meta))
    this.trim()
    return meta
  }

  list(): MeridianBookCopyMeta[] {
    if (!fs.existsSync(this.baseDir)) return []
    const out: MeridianBookCopyMeta[] = []
    for (const file of fs.readdirSync(this.baseDir)) {
      if (!file.endsWith('.meta.json')) continue
      const id = file.slice(0, -'.meta.json'.length)
      if (!COPY_ID_PATTERN.test(id)) continue
      if (!fs.existsSync(this.bookPath(id))) continue
      try {
        const raw = fs.readFileSync(this.metaPath(id), 'utf8')
        const parsed = JSON.parse(raw) as MeridianBookCopyMeta
        if (parsed && parsed.id === id && typeof parsed.name === 'string' && typeof parsed.savedAt === 'string') {
          out.push(parsed)
        }
      } catch {
        // Ignore corrupt sidecar metadata
      }
    }
    out.sort((a, b) => b.savedAt.localeCompare(a.savedAt))
    return out
  }

  async open(id: string): Promise<MeridianBookOpenResult> {
    this.assertId(id)
    const file = this.bookPath(id)
    if (!fs.existsSync(file)) throw new Error('未找到指定路书副本')
    const stat = fs.statSync(file)
    if (!stat.isFile() || stat.size > MERIDIAN_LIMITS.zipBytes) {
      throw new Error('路书副本文件异常')
    }
    const buf = fs.readFileSync(file)
    return readMeridianBook(new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength))
  }

  getRawBytes(id: string): Uint8Array | null {
    this.assertId(id)
    const file = this.bookPath(id)
    if (!fs.existsSync(file)) return null
    const buf = fs.readFileSync(file)
    return new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength)
  }

  delete(id: string): boolean {
    this.assertId(id)
    let removed = false
    for (const target of [this.bookPath(id), this.metaPath(id)]) {
      if (fs.existsSync(target)) {
        fs.unlinkSync(target)
        removed = true
      }
    }
    return removed
  }

  private trim(): void {
    const items = this.list()
    if (items.length <= this.maxCopies) return
    for (const old of items.slice(this.maxCopies)) {
      try { this.delete(old.id) } catch { /* ignore */ }
    }
  }
}
