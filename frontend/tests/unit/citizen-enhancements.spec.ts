import { beforeEach, describe, expect, it } from 'vitest'
import { gcj02ToWgs84, isOutOfChina, wgs84ToGcj02 } from '@/utils/coord'
import { parseJpegExifMetadataFromBuffer } from '@/utils/exif'
import { resetRegionCache, setRegionTreeData, useAdminRegions } from '@/utils/regions'

function buildJpegWithExifGps(
  littleEndian: boolean,
  dateTime: string,
  latRef: 'N' | 'S',
  latDms: [number, number, number],
  lngRef: 'E' | 'W',
  lngDms: [number, number, number]
): ArrayBuffer {
  const tiffLen = 256
  const segLen = 2 + 6 + tiffLen
  const buf = new ArrayBuffer(2 + 2 + segLen + 2)
  const view = new DataView(buf)
  const bytes = new Uint8Array(buf)

  view.setUint16(0, 0xffd8, false)
  view.setUint16(2, 0xffe1, false)
  view.setUint16(4, segLen, false)
  bytes.set([0x45, 0x78, 0x69, 0x66, 0x00, 0x00], 6)

  const base = 12
  view.setUint16(base, littleEndian ? 0x4949 : 0x4d4d, false)
  view.setUint16(base + 2, 0x002a, littleEndian)
  view.setUint32(base + 4, 8, littleEndian)

  const ifd0 = 8
  view.setUint16(base + ifd0, 2, littleEndian)
  const exifIfdOffset = 40
  const gpsIfdOffset = 80
  view.setUint16(base + ifd0 + 2, 0x8769, littleEndian)
  view.setUint16(base + ifd0 + 4, 4, littleEndian)
  view.setUint32(base + ifd0 + 6, 1, littleEndian)
  view.setUint32(base + ifd0 + 10, exifIfdOffset, littleEndian)

  view.setUint16(base + ifd0 + 14, 0x8825, littleEndian)
  view.setUint16(base + ifd0 + 16, 4, littleEndian)
  view.setUint32(base + ifd0 + 18, 1, littleEndian)
  view.setUint32(base + ifd0 + 22, gpsIfdOffset, littleEndian)

  const dtOffset = 140
  view.setUint16(base + exifIfdOffset, 1, littleEndian)
  view.setUint16(base + exifIfdOffset + 2, 0x9003, littleEndian)
  view.setUint16(base + exifIfdOffset + 4, 2, littleEndian)
  view.setUint32(base + exifIfdOffset + 6, 20, littleEndian)
  view.setUint32(base + exifIfdOffset + 10, dtOffset, littleEndian)
  for (let i = 0; i < dateTime.length; i += 1) {
    view.setUint8(base + dtOffset + i, dateTime.charCodeAt(i))
  }
  view.setUint8(base + dtOffset + dateTime.length, 0)

  const latOffset = 170
  const lngOffset = 200
  view.setUint16(base + gpsIfdOffset, 4, littleEndian)

  view.setUint16(base + gpsIfdOffset + 2, 0x0001, littleEndian)
  view.setUint16(base + gpsIfdOffset + 4, 2, littleEndian)
  view.setUint32(base + gpsIfdOffset + 6, 2, littleEndian)
  view.setUint8(base + gpsIfdOffset + 10, latRef.charCodeAt(0))
  view.setUint8(base + gpsIfdOffset + 11, 0)

  view.setUint16(base + gpsIfdOffset + 14, 0x0002, littleEndian)
  view.setUint16(base + gpsIfdOffset + 16, 5, littleEndian)
  view.setUint32(base + gpsIfdOffset + 18, 3, littleEndian)
  view.setUint32(base + gpsIfdOffset + 22, latOffset, littleEndian)

  view.setUint16(base + gpsIfdOffset + 26, 0x0003, littleEndian)
  view.setUint16(base + gpsIfdOffset + 28, 2, littleEndian)
  view.setUint32(base + gpsIfdOffset + 30, 2, littleEndian)
  view.setUint8(base + gpsIfdOffset + 34, lngRef.charCodeAt(0))
  view.setUint8(base + gpsIfdOffset + 35, 0)

  view.setUint16(base + gpsIfdOffset + 38, 0x0004, littleEndian)
  view.setUint16(base + gpsIfdOffset + 40, 5, littleEndian)
  view.setUint32(base + gpsIfdOffset + 42, 3, littleEndian)
  view.setUint32(base + gpsIfdOffset + 46, lngOffset, littleEndian)

  for (let i = 0; i < 3; i += 1) {
    view.setUint32(base + latOffset + i * 8, Math.round(latDms[i] * 100), littleEndian)
    view.setUint32(base + latOffset + i * 8 + 4, 100, littleEndian)
    view.setUint32(base + lngOffset + i * 8, Math.round(lngDms[i] * 100), littleEndian)
    view.setUint32(base + lngOffset + i * 8 + 4, 100, littleEndian)
  }

  view.setUint16(buf.byteLength - 2, 0xffd9, false)
  return buf
}

describe('Coordinate conversion, EXIF GPS extraction and region catalog helpers', () => {
  beforeEach(() => {
    resetRegionCache()
  })

  it('round-trips WGS-84 and GCJ-02 accurately inside China and passes through outside China', () => {
    const samples = [
      { lng: 116.304228, lat: 39.954805 },
      { lng: 121.485836, lat: 31.22475 },
      { lng: 113.924569, lat: 22.534263 }
    ]
    for (const s of samples) {
      expect(isOutOfChina(s.lng, s.lat)).toBe(false)
      const gcj = wgs84ToGcj02(s.lng, s.lat)
      expect(gcj.lng).not.toBeCloseTo(s.lng, 4)
      const back = gcj02ToWgs84(gcj.lng, gcj.lat)
      expect(Math.abs(back.lng - s.lng)).toBeLessThan(1e-6)
      expect(Math.abs(back.lat - s.lat)).toBeLessThan(1e-6)
    }

    expect(isOutOfChina(-74.006, 40.7128)).toBe(true)
    expect(gcj02ToWgs84(-74.006, 40.7128)).toEqual({ lng: -74.006, lat: 40.7128 })
  })

  it('parses JPEG EXIF capture time and GPS in both endiannesses and rejects (0,0)', () => {
    const le = buildJpegWithExifGps(true, '2026:12:06 10:20:30', 'N', [39, 57, 17.3], 'E', [116, 18, 15.22])
    const metaLe = parseJpegExifMetadataFromBuffer(le)
    expect(metaLe.captureTime).toBe('2026-12-06T10:20:30+08:00')
    expect(metaLe.gps?.lat).toBeCloseTo(39.954806, 4)
    expect(metaLe.gps?.lng).toBeCloseTo(116.304228, 4)

    const be = buildJpegWithExifGps(false, '2026:12:06 11:00:00', 'S', [33, 52, 0], 'W', [151, 12, 0])
    const metaBe = parseJpegExifMetadataFromBuffer(be)
    expect(metaBe.gps?.lat).toBeCloseTo(-33.866667, 4)
    expect(metaBe.gps?.lng).toBeCloseTo(-151.2, 4)

    const zero = buildJpegWithExifGps(true, '2026:12:06 11:00:00', 'N', [0, 0, 0], 'E', [0, 0, 0])
    expect(parseJpegExifMetadataFromBuffer(zero).gps).toBeUndefined()
  })

  it('indexes special China region paths and formats labels cleanly', () => {
    setRegionTreeData([
      {
        code: '110000',
        name: '北京市',
        level: 1,
        centerLng: 116.399042,
        centerLat: 39.903585,
        children: [
          { code: '110108', name: '海淀区', level: 3, centerLng: 116.304228, centerLat: 39.954805, children: [] }
        ]
      },
      {
        code: '440000',
        name: '广东省',
        level: 1,
        centerLng: 113.27536,
        centerLat: 23.127762,
        children: [
          {
            code: '440300',
            name: '深圳市',
            level: 2,
            centerLng: 114.080876,
            centerLat: 22.549944,
            children: [
              { code: '440305', name: '南山区', level: 3, centerLng: 113.924569, centerLat: 22.534263, children: [] }
            ]
          },
          { code: '441900', name: '东莞市', level: 2, centerLng: 113.741062, centerLat: 23.048949, children: [] }
        ]
      }
    ])
    const { getPathCodes, formatDistrictLabel, formatDistrictShort } = useAdminRegions()
    expect(getPathCodes('110108')).toEqual(['110000', '110108'])
    expect(getPathCodes('440305')).toEqual(['440000', '440300', '440305'])
    expect(getPathCodes('441900')).toEqual(['440000', '441900'])
    expect(formatDistrictLabel('110108')).toBe('北京市 海淀区 (110108)')
    expect(formatDistrictShort('440305')).toBe('南山区(440305)')
    expect(formatDistrictLabel('999999')).toBe('999999')
    expect(formatDistrictLabel(null)).toBe('-')
  })
})
