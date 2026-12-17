const PI = Math.PI
const AXIS = 6378245.0
const EE = 0.00669342162296594323

export interface GeoPoint {
  lng: number
  lat: number
}

export function isOutOfChina(lng: number, lat: number): boolean {
  return lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271
}

function transformLat(x: number, y: number): number {
  let ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x))
  ret += ((20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0) / 3.0
  ret += ((20.0 * Math.sin(y * PI) + 40.0 * Math.sin((y / 3.0) * PI)) * 2.0) / 3.0
  ret += ((160.0 * Math.sin((y / 12.0) * PI) + 320.0 * Math.sin((y * PI) / 30.0)) * 2.0) / 3.0
  return ret
}

function transformLng(x: number, y: number): number {
  let ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x))
  ret += ((20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0) / 3.0
  ret += ((20.0 * Math.sin(x * PI) + 40.0 * Math.sin((x / 3.0) * PI)) * 2.0) / 3.0
  ret += ((150.0 * Math.sin((x / 12.0) * PI) + 300.0 * Math.sin((x / 30.0) * PI)) * 2.0) / 3.0
  return ret
}

export function wgs84ToGcj02(wgsLng: number, wgsLat: number): GeoPoint {
  if (isOutOfChina(wgsLng, wgsLat)) {
    return { lng: wgsLng, lat: wgsLat }
  }
  let dLat = transformLat(wgsLng - 105.0, wgsLat - 35.0)
  let dLng = transformLng(wgsLng - 105.0, wgsLat - 35.0)
  const radLat = (wgsLat / 180.0) * PI
  let magic = Math.sin(radLat)
  magic = 1.0 - EE * magic * magic
  const sqrtMagic = Math.sqrt(magic)
  dLat = (dLat * 180.0) / (((AXIS * (1.0 - EE)) / (magic * sqrtMagic)) * PI)
  dLng = (dLng * 180.0) / ((AXIS / sqrtMagic) * Math.cos(radLat) * PI)
  return { lng: wgsLng + dLng, lat: wgsLat + dLat }
}

export function gcj02ToWgs84(gcjLng: number, gcjLat: number): GeoPoint {
  if (isOutOfChina(gcjLng, gcjLat)) {
    return { lng: gcjLng, lat: gcjLat }
  }
  let wgsLng = gcjLng
  let wgsLat = gcjLat
  for (let i = 0; i < 10; i += 1) {
    const est = wgs84ToGcj02(wgsLng, wgsLat)
    const dLng = est.lng - gcjLng
    const dLat = est.lat - gcjLat
    wgsLng -= dLng
    wgsLat -= dLat
    if (Math.max(Math.abs(dLng), Math.abs(dLat)) < 1e-9) {
      break
    }
  }
  return { lng: wgsLng, lat: wgsLat }
}
