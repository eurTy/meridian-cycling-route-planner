/**
 * @file src/main/io/meridian-exchange.ts
 * @description 主进程 `.meridian` 路书文件选择、原子写入与路径校验。
 */
import fs from 'node:fs'
import path from 'node:path'
import { dialog } from 'electron'
import {
  MERIDIAN_BOOK_EXT,
  MERIDIAN_LIMITS,
  type MeridianBookExportResult,
  type MeridianBookInput,
  type MeridianBookOpenResult,
  type MeridianProvenance
} from '../../shared/meridian-book'
import { readMeridianBook, writeMeridianBook } from './meridian-book'

export async function readMeridianBookFile(filePath: string): Promise<MeridianBookOpenResult> {
  const stat = fs.statSync(filePath)
  if (!stat.isFile()) throw new Error('所选路书不是普通文件')
  if (stat.size > MERIDIAN_LIMITS.zipBytes) throw new Error('路书文件超过 16 MiB 上限')
  const buf = fs.readFileSync(filePath)
  return readMeridianBook(new Uint8Array(buf.buffer, buf.byteOffset, buf.byteLength))
}

export async function openMeridianBookDialog(): Promise<{ book: MeridianBookOpenResult; filePath: string } | null> {
  const res = await dialog.showOpenDialog({
    title: '打开 Meridian 路书 (.meridian)',
    properties: ['openFile'],
    filters: [{ name: 'Meridian 路书', extensions: [MERIDIAN_BOOK_EXT] }]
  })
  if (res.canceled || res.filePaths.length === 0) return null
  const filePath = res.filePaths[0]
  const book = await readMeridianBookFile(filePath)
  return { book, filePath }
}

function writeAtomic(targetPath: string, bytes: Uint8Array): void {
  const dir = path.dirname(targetPath)
  fs.mkdirSync(dir, { recursive: true })
  const tempPath = path.join(dir, `.meridian-${process.pid}-${Date.now()}.tmp`)
  try {
    fs.writeFileSync(tempPath, bytes)
    fs.renameSync(tempPath, targetPath)
  } catch (err) {
    try { fs.unlinkSync(tempPath) } catch { /* ignore */ }
    throw err
  }
}

export async function exportMeridianBookDialog(
  input: MeridianBookInput,
  origin?: MeridianProvenance | null
): Promise<MeridianBookExportResult | null> {
  const built = await writeMeridianBook(input, origin)
  const safeName = (input.name || 'meridian-route').replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').slice(0, 60)
  const res = await dialog.showSaveDialog({
    title: '导出 Meridian 路书 (.meridian)',
    defaultPath: `${safeName}.${MERIDIAN_BOOK_EXT}`,
    filters: [{ name: 'Meridian 路书', extensions: [MERIDIAN_BOOK_EXT] }]
  })
  if (res.canceled || !res.filePath) return null
  const finalPath = res.filePath.toLowerCase().endsWith(`.${MERIDIAN_BOOK_EXT}`)
    ? res.filePath
    : `${res.filePath}.${MERIDIAN_BOOK_EXT}`
  writeAtomic(finalPath, built.bytes)
  return {
    savedPath: finalPath,
    origin: built.origin,
    bytesWritten: built.bytes.byteLength
  }
}
