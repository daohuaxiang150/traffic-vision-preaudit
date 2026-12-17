import { ref } from 'vue'

export type AppTheme = 'dark' | 'light'

const THEME_STORAGE_KEY = 'zhengshen_theme'

const currentTheme = ref<AppTheme>('dark')

function applyThemeToDom(theme: AppTheme) {
  if (typeof document === 'undefined') {
    return
  }
  const root = document.documentElement
  root.classList.toggle('dark', theme === 'dark')
  root.classList.toggle('theme-light', theme === 'light')
  root.style.colorScheme = theme
  const meta = document.querySelector('meta[name="theme-color"]')
  if (meta) {
    meta.setAttribute('content', theme === 'dark' ? '#09090b' : '#f4f4f5')
  }
}

export function initTheme(): AppTheme {
  let saved: AppTheme = 'dark'
  if (typeof localStorage !== 'undefined') {
    const raw = localStorage.getItem(THEME_STORAGE_KEY)
    if (raw === 'light' || raw === 'dark') {
      saved = raw
    }
  }
  currentTheme.value = saved
  applyThemeToDom(saved)
  return saved
}

export function setTheme(theme: AppTheme) {
  currentTheme.value = theme
  if (typeof localStorage !== 'undefined') {
    localStorage.setItem(THEME_STORAGE_KEY, theme)
  }
  applyThemeToDom(theme)
}

export function toggleTheme() {
  setTheme(currentTheme.value === 'dark' ? 'light' : 'dark')
}

export function useTheme() {
  return {
    theme: currentTheme,
    setTheme,
    toggleTheme
  }
}
