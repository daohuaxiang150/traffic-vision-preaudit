export interface AMapLngLatLike {
  getLng(): number
  getLat(): number
}

export interface AMapMapInstance {
  setCenter(position: [number, number]): void
  setZoomAndCenter(zoom: number, position: [number, number]): void
  add(overlay: unknown): void
  addControl(control: unknown): void
  on(event: string, handler: (ev: { lnglat?: AMapLngLatLike }) => void): void
  destroy(): void
}

export interface AMapMarkerInstance {
  setPosition(position: [number, number]): void
  on(event: string, handler: (ev: { lnglat?: AMapLngLatLike }) => void): void
}

export interface AMapNamespace {
  Map: new (container: HTMLElement, options: Record<string, unknown>) => AMapMapInstance
  Marker: new (options: Record<string, unknown>) => AMapMarkerInstance
  Scale?: new () => unknown
  ToolBar?: new () => unknown
}

declare global {
  interface Window {
    AMap?: AMapNamespace
    _AMapSecurityConfig?: {
      serviceHost?: string
      securityJsCode?: string
    }
    __zhengshenAmapInit?: () => void
  }
}

let pendingLoad: Promise<AMapNamespace> | null = null

export function hasAmapJsKey(): boolean {
  return Boolean((import.meta.env.VITE_AMAP_JS_KEY || '').trim())
}

export function loadAmapJsApi(timeoutMs = 15000): Promise<AMapNamespace> {
  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return Promise.reject(new Error('AMap JS API requires browser environment'))
  }
  const jsKey = (import.meta.env.VITE_AMAP_JS_KEY || '').trim()
  if (!jsKey) {
    return Promise.reject(new Error('VITE_AMAP_JS_KEY is not configured'))
  }
  if (window.AMap && typeof window.AMap.Map === 'function') {
    return Promise.resolve(window.AMap)
  }
  if (pendingLoad) {
    return pendingLoad
  }

  const proxyHost = (import.meta.env.VITE_AMAP_SECURITY_PROXY_HOST || '').trim()
  const securityCode = (import.meta.env.VITE_AMAP_JS_SECURITY_CODE || '').trim()
  if (proxyHost) {
    window._AMapSecurityConfig = { serviceHost: proxyHost }
  } else if (securityCode) {
    window._AMapSecurityConfig = { securityJsCode: securityCode }
  }

  pendingLoad = new Promise<AMapNamespace>((resolve, reject) => {
    const callbackName = '__zhengshenAmapInit'
    let settled = false
    const script = document.createElement('script')
    script.type = 'text/javascript'
    script.async = true
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${encodeURIComponent(jsKey)}&plugin=AMap.Scale,AMap.ToolBar&callback=${callbackName}`

    let graceTimer: number | null = null
    const cleanup = () => {
      window.clearTimeout(timer)
      if (graceTimer != null) {
        window.clearTimeout(graceTimer)
        graceTimer = null
      }
      Reflect.deleteProperty(window, callbackName)
    }

    const fail = (reason: string) => {
      if (settled) {
        return
      }
      settled = true
      cleanup()
      pendingLoad = null
      script.remove()
      reject(new Error(reason))
    }

    const succeed = () => {
      if (settled) {
        return
      }
      if (window.AMap && typeof window.AMap.Map === 'function') {
        settled = true
        cleanup()
        resolve(window.AMap)
      } else {
        fail('AMap global unavailable after script load')
      }
    }

    const timer = window.setTimeout(() => {
      fail('AMap JS API load timed out')
    }, timeoutMs)

    window[callbackName] = () => {
      succeed()
    }

    script.onload = () => {
      if (!settled && window.AMap && typeof window.AMap.Map === 'function') {
        succeed()
      } else if (!settled) {
        graceTimer = window.setTimeout(() => {
          if (!settled) {
            fail('AMap JS API rejected (check domain whitelist or key type)')
          }
        }, Math.min(timeoutMs, 5000))
      }
    }

    script.onerror = () => {
      fail('AMap JS API script load failed')
    }

    document.head.appendChild(script)
  })

  return pendingLoad
}
