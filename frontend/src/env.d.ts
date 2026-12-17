/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_API_BASE_URL: string
  readonly VITE_USE_MOCK: string
  readonly VITE_AMAP_JS_KEY?: string
  readonly VITE_AMAP_SECURITY_PROXY_HOST?: string
  readonly VITE_AMAP_JS_SECURITY_CODE?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}

declare const ElMessage: typeof import('element-plus/es/components/message/index')['ElMessage']
declare const ElMessageBox: typeof import('element-plus/es/components/message-box/index')['ElMessageBox']
