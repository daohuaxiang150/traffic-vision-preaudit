import { ref } from 'vue'
import { getAdminRegionTreeApi } from '@/api/location'
import type { AdminRegionNode } from '@/types/api'

const treeRef = ref<AdminRegionNode[]>([])
const loadedRef = ref(false)
const loadingRef = ref(false)
const nodeByCode = new Map<string, AdminRegionNode>()
const pathCodesByCode = new Map<string, string[]>()
const pathNamesByCode = new Map<string, string[]>()
let inflight: Promise<AdminRegionNode[]> | null = null

function indexNodes(nodes: AdminRegionNode[], parentCodes: string[], parentNames: string[]) {
  for (const node of nodes) {
    const codes = [...parentCodes, node.code]
    const names = [...parentNames, node.name]
    nodeByCode.set(node.code, node)
    pathCodesByCode.set(node.code, codes)
    pathNamesByCode.set(node.code, names)
    if (node.children && node.children.length > 0) {
      indexNodes(node.children, codes, names)
    }
  }
}

export function setRegionTreeData(nodes: AdminRegionNode[]) {
  nodeByCode.clear()
  pathCodesByCode.clear()
  pathNamesByCode.clear()
  indexNodes(nodes, [], [])
  treeRef.value = nodes
  loadedRef.value = true
}

export function resetRegionCache() {
  nodeByCode.clear()
  pathCodesByCode.clear()
  pathNamesByCode.clear()
  treeRef.value = []
  loadedRef.value = false
  loadingRef.value = false
  inflight = null
}

export function useAdminRegions() {
  async function ensureLoaded(): Promise<AdminRegionNode[]> {
    if (loadedRef.value) {
      return treeRef.value
    }
    if (inflight) {
      return inflight
    }
    loadingRef.value = true
    inflight = getAdminRegionTreeApi()
      .then((nodes) => {
        setRegionTreeData(Array.isArray(nodes) ? nodes : [])
        return treeRef.value
      })
      .catch(() => treeRef.value)
      .finally(() => {
        loadingRef.value = false
        inflight = null
      })
    return inflight
  }

  function getNode(code: string | null | undefined): AdminRegionNode | undefined {
    const trimmed = (code || '').trim()
    if (!trimmed) {
      return undefined
    }
    return nodeByCode.get(trimmed)
  }

  function getPathCodes(code: string | null | undefined): string[] {
    const trimmed = (code || '').trim()
    if (!trimmed) {
      return []
    }
    return pathCodesByCode.get(trimmed) ?? []
  }

  function getPathNames(code: string | null | undefined): string[] {
    const trimmed = (code || '').trim()
    if (!trimmed) {
      return []
    }
    return pathNamesByCode.get(trimmed) ?? []
  }

  function formatDistrictLabel(code: string | null | undefined): string {
    const trimmed = (code || '').trim()
    if (!trimmed) {
      return '-'
    }
    void treeRef.value
    const names = pathNamesByCode.get(trimmed)
    if (!names || names.length === 0) {
      return trimmed
    }
    return `${names.join(' ')} (${trimmed})`
  }

  function formatDistrictShort(code: string | null | undefined): string {
    const trimmed = (code || '').trim()
    if (!trimmed) {
      return '-'
    }
    void treeRef.value
    const node = nodeByCode.get(trimmed)
    if (!node) {
      return trimmed
    }
    return `${node.name}(${trimmed})`
  }

  return {
    regionTree: treeRef,
    regionLoaded: loadedRef,
    regionLoading: loadingRef,
    ensureLoaded,
    getNode,
    getPathCodes,
    getPathNames,
    formatDistrictLabel,
    formatDistrictShort
  }
}
