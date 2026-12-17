const EXIF_HEADER_BYTES = 131072
const EXIF_DATETIME_RE = /^(\d{4}):(\d{2}):(\d{2}) (\d{2}):(\d{2}):(\d{2})/

export interface ExifGpsCoord {
  lng: number
  lat: number
}

export interface ParsedJpegExifMetadata {
  captureTime?: string
  gps?: ExifGpsCoord
}

function readAscii(view: DataView, offset: number, length: number): string {
  if (offset < 0 || length <= 0 || offset + length > view.byteLength) {
    return ''
  }
  let out = ''
  for (let i = 0; i < length; i += 1) {
    const code = view.getUint8(offset + i)
    if (code === 0) {
      break
    }
    out += String.fromCharCode(code)
  }
  return out
}

function readIfdString(
  view: DataView,
  tiffBase: number,
  ifdOffset: number,
  littleEndian: boolean,
  targetTags: number[]
): string | undefined {
  const start = tiffBase + ifdOffset
  if (start < tiffBase || start + 2 > view.byteLength) {
    return undefined
  }
  const entryCount = view.getUint16(start, littleEndian)
  const found = new Map<number, string>()
  for (let i = 0; i < entryCount; i += 1) {
    const entryPos = start + 2 + i * 12
    if (entryPos + 12 > view.byteLength) {
      break
    }
    const tag = view.getUint16(entryPos, littleEndian)
    if (!targetTags.includes(tag)) {
      continue
    }
    const type = view.getUint16(entryPos + 2, littleEndian)
    const count = view.getUint32(entryPos + 4, littleEndian)
    if (type !== 2 || count < 19 || count > 64) {
      continue
    }
    const valOffset = view.getUint32(entryPos + 8, littleEndian)
    const text = readAscii(view, tiffBase + valOffset, count).trim()
    if (text) {
      found.set(tag, text)
    }
  }
  for (const tag of targetTags) {
    const value = found.get(tag)
    if (value) {
      return value
    }
  }
  return undefined
}

function readRationalTriple(
  view: DataView,
  tiffBase: number,
  offset: number,
  littleEndian: boolean
): number | undefined {
  const base = tiffBase + offset
  if (base < tiffBase || base + 24 > view.byteLength) {
    return undefined
  }
  const values: number[] = []
  for (let i = 0; i < 3; i += 1) {
    const num = view.getUint32(base + i * 8, littleEndian)
    const den = view.getUint32(base + i * 8 + 4, littleEndian)
    if (den === 0) {
      return undefined
    }
    values.push(num / den)
  }
  const deg = values[0] + values[1] / 60.0 + values[2] / 3600.0
  return Number.isFinite(deg) ? deg : undefined
}

function readGpsCoord(
  view: DataView,
  tiffBase: number,
  gpsIfdOffset: number,
  littleEndian: boolean
): ExifGpsCoord | undefined {
  const start = tiffBase + gpsIfdOffset
  if (start < tiffBase || start + 2 > view.byteLength) {
    return undefined
  }
  const entryCount = view.getUint16(start, littleEndian)
  let latRef = ''
  let lngRef = ''
  let latVal: number | undefined
  let lngVal: number | undefined

  for (let i = 0; i < entryCount; i += 1) {
    const entryPos = start + 2 + i * 12
    if (entryPos + 12 > view.byteLength) {
      break
    }
    const tag = view.getUint16(entryPos, littleEndian)
    const type = view.getUint16(entryPos + 2, littleEndian)
    const count = view.getUint32(entryPos + 4, littleEndian)
    if (tag === 0x0001 && type === 2 && count >= 1 && count <= 4) {
      latRef = readAscii(view, entryPos + 8, count).trim().toUpperCase()
    } else if (tag === 0x0003 && type === 2 && count >= 1 && count <= 4) {
      lngRef = readAscii(view, entryPos + 8, count).trim().toUpperCase()
    } else if (tag === 0x0002 && type === 5 && count === 3) {
      const valOffset = view.getUint32(entryPos + 8, littleEndian)
      latVal = readRationalTriple(view, tiffBase, valOffset, littleEndian)
    } else if (tag === 0x0004 && type === 5 && count === 3) {
      const valOffset = view.getUint32(entryPos + 8, littleEndian)
      lngVal = readRationalTriple(view, tiffBase, valOffset, littleEndian)
    }
  }

  if (latVal === undefined || lngVal === undefined) {
    return undefined
  }
  const signedLat = latRef === 'S' ? -latVal : latVal
  const signedLng = lngRef === 'W' ? -lngVal : lngVal
  if (
    !Number.isFinite(signedLat) ||
    !Number.isFinite(signedLng) ||
    signedLng < -180 ||
    signedLng > 180 ||
    signedLat < -90 ||
    signedLat > 90 ||
    (Math.abs(signedLng) < 1e-7 && Math.abs(signedLat) < 1e-7)
  ) {
    return undefined
  }
  return {
    lng: Number(signedLng.toFixed(6)),
    lat: Number(signedLat.toFixed(6))
  }
}

function formatExifDateTimeToShanghaiIso(raw: string): string | undefined {
  const match = EXIF_DATETIME_RE.exec(raw)
  if (!match) {
    return undefined
  }
  const [, yyyy, mm, dd, hh, mi, ss] = match
  const year = Number(yyyy)
  const month = Number(mm)
  const day = Number(dd)
  if (year < 1970 || month < 1 || month > 12 || day < 1 || day > 31) {
    return undefined
  }
  return `${yyyy}-${mm}-${dd}T${hh}:${mi}:${ss}+08:00`
}

export function parseJpegExifMetadataFromBuffer(buffer: ArrayBuffer): ParsedJpegExifMetadata {
  const view = new DataView(buffer)
  if (view.byteLength < 12 || view.getUint16(0, false) !== 0xffd8) {
    return {}
  }
  let offset = 2
  while (offset + 4 <= view.byteLength) {
    while (offset < view.byteLength && view.getUint8(offset) === 0xff) {
      offset += 1
    }
    if (offset >= view.byteLength) {
      return {}
    }
    const marker = view.getUint8(offset)
    offset += 1
    if (marker === 0xd9 || marker === 0xda) {
      return {}
    }
    if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) {
      continue
    }
    if (offset + 2 > view.byteLength) {
      return {}
    }
    const segLen = view.getUint16(offset, false)
    if (segLen < 2 || offset + segLen > view.byteLength) {
      return {}
    }
    if (marker === 0xe1 && segLen >= 16 && readAscii(view, offset + 2, 6) === 'Exif') {
      const tiffBase = offset + 8
      if (tiffBase + 8 > view.byteLength) {
        return {}
      }
      const endian = view.getUint16(tiffBase, false)
      if (endian !== 0x4949 && endian !== 0x4d4d) {
        return {}
      }
      const littleEndian = endian === 0x4949
      if (view.getUint16(tiffBase + 2, littleEndian) !== 0x002a) {
        return {}
      }
      const ifd0Offset = view.getUint32(tiffBase + 4, littleEndian)
      const ifd0Start = tiffBase + ifd0Offset
      if (ifd0Start + 2 > view.byteLength) {
        return {}
      }
      const ifd0Count = view.getUint16(ifd0Start, littleEndian)
      let exifIfdOffset: number | null = null
      let gpsIfdOffset: number | null = null
      for (let i = 0; i < ifd0Count; i += 1) {
        const entryPos = ifd0Start + 2 + i * 12
        if (entryPos + 12 > view.byteLength) {
          break
        }
        const tag = view.getUint16(entryPos, littleEndian)
        if (tag === 0x8769) {
          exifIfdOffset = view.getUint32(entryPos + 8, littleEndian)
        } else if (tag === 0x8825) {
          gpsIfdOffset = view.getUint32(entryPos + 8, littleEndian)
        }
      }
      let captureTime: string | undefined
      if (exifIfdOffset != null) {
        const exifRaw = readIfdString(view, tiffBase, exifIfdOffset, littleEndian, [0x9003, 0x9004])
        if (exifRaw) {
          captureTime = formatExifDateTimeToShanghaiIso(exifRaw)
        }
      }
      if (!captureTime) {
        const fallbackRaw = readIfdString(view, tiffBase, ifd0Offset, littleEndian, [0x0132])
        if (fallbackRaw) {
          captureTime = formatExifDateTimeToShanghaiIso(fallbackRaw)
        }
      }
      const gps =
        gpsIfdOffset != null ? readGpsCoord(view, tiffBase, gpsIfdOffset, littleEndian) : undefined
      return { captureTime, gps }
    }
    offset += segLen
  }
  return {}
}

export function parseJpegExifCaptureTimeFromBuffer(buffer: ArrayBuffer): string | undefined {
  return parseJpegExifMetadataFromBuffer(buffer).captureTime
}

export async function extractJpegExifMetadata(file: File): Promise<ParsedJpegExifMetadata> {
  const isJpeg = file.type.toLowerCase() === 'image/jpeg' || /\.jpe?g$/i.test(file.name)
  if (!isJpeg || typeof file.slice !== 'function') {
    return {}
  }
  try {
    const chunk = file.slice(0, EXIF_HEADER_BYTES)
    if (typeof chunk.arrayBuffer !== 'function') {
      return {}
    }
    const buffer = await chunk.arrayBuffer()
    return parseJpegExifMetadataFromBuffer(buffer)
  } catch {
    return {}
  }
}

export async function extractJpegExifCaptureTime(file: File): Promise<string | undefined> {
  const meta = await extractJpegExifMetadata(file)
  return meta.captureTime
}
