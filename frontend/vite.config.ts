import { readdirSync, readFileSync } from 'node:fs'
import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'
import type { ComponentResolver } from 'unplugin-vue-components/types'

function buildElementPlusExportMap(): Map<string, string> {
  const map = new Map<string, string>()
  const baseDir = fileURLToPath(new URL('./node_modules/element-plus/es/components', import.meta.url))
  for (const entry of readdirSync(baseDir, { withFileTypes: true })) {
    if (!entry.isDirectory()) {
      continue
    }
    let content = ''
    try {
      content = readFileSync(`${baseDir}/${entry.name}/index.mjs`, 'utf8')
    } catch {
      continue
    }
    const subpath = `element-plus/es/components/${entry.name}/index`
    for (const match of content.matchAll(/export\s*\{([^}]+)\}/g)) {
      for (const part of match[1].split(',')) {
        const tokens = part.trim().split(/\s+as\s+/)
        const exported = (tokens[1] ?? tokens[0]).trim()
        if (exported.startsWith('El') && !map.has(exported)) {
          map.set(exported, subpath)
        }
      }
    }
  }
  return map
}

function wrapDirectElementPlusResolvers(
  resolvers: ComponentResolver | ComponentResolver[],
  exportMap: Map<string, string>
): ComponentResolver[] {
  const list = Array.isArray(resolvers) ? resolvers : [resolvers]
  return list.map((resolver) => {
    if (typeof resolver === 'function') {
      return async (name: string) => {
        const resolved = await resolver(name)
        if (resolved && typeof resolved === 'object' && resolved.from === 'element-plus/es' && resolved.name) {
          const direct = exportMap.get(resolved.name)
          if (direct) {
            return { ...resolved, from: direct }
          }
        }
        return resolved
      }
    }
    return {
      ...resolver,
      async resolve(name: string) {
        const resolved = await resolver.resolve(name)
        if (resolved && typeof resolved === 'object' && resolved.from === 'element-plus/es' && resolved.name) {
          const direct = exportMap.get(resolved.name)
          if (direct) {
            return { ...resolved, from: direct }
          }
        }
        return resolved
      }
    }
  })
}

const elementPlusExportMap = buildElementPlusExportMap()

export default defineConfig({
  plugins: [
    vue(),
    tailwindcss(),
    AutoImport({
      resolvers: wrapDirectElementPlusResolvers(
        ElementPlusResolver({ importStyle: false }),
        elementPlusExportMap
      ),
      dts: false
    }),
    Components({
      resolvers: wrapDirectElementPlusResolvers(
        ElementPlusResolver({ importStyle: false, directives: true }),
        elementPlusExportMap
      ),
      dts: false
    })
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          const normalized = id.replace(/\\/g, '/')
          if (!normalized.includes('/node_modules/')) {
            return undefined
          }
          if (normalized.includes('/node_modules/echarts/') || normalized.includes('/node_modules/zrender/')) {
            return 'vendor-echarts'
          }
          if (
            normalized.includes('/node_modules/element-plus/') ||
            normalized.includes('/node_modules/@element-plus/') ||
            normalized.includes('/node_modules/@floating-ui/') ||
            normalized.includes('/node_modules/dayjs/') ||
            normalized.includes('/node_modules/lodash-unified/') ||
            normalized.includes('/node_modules/async-validator/')
          ) {
            return 'vendor-element'
          }
          if (
            normalized.includes('/node_modules/vue/') ||
            normalized.includes('/node_modules/@vue/') ||
            normalized.includes('/node_modules/vue-router/') ||
            normalized.includes('/node_modules/pinia/')
          ) {
            return 'vendor-vue'
          }
          return undefined
        }
      }
    }
  },
  server: {
    host: '0.0.0.0',
    port: 5173
  }
})
