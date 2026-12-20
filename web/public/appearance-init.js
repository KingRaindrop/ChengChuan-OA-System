// Run before the app and its styles. The pilot signs new tabs in to the default demo account.
(() => {
  const root = document.documentElement
  const media = window.matchMedia('(prefers-color-scheme: dark)')
  const modes = ['system', 'light', 'dark']
  const locales = ['zh-CN', 'zh-TW', 'zh-HK', 'en-US']
  const prefix = 'oas-pilot:v1:appearance:'
  const sessionKey = prefix + 'profile'
  const listeners = new Set()

  function read(key) {
    try { return localStorage.getItem(key) } catch { return null }
  }
  function write(key, value) {
    try { localStorage.setItem(key, value) } catch { /* The active page still works. */ }
  }
  function lastProfile() {
    try {
      const key = sessionStorage.getItem(sessionKey)
      if (key && /^[a-f0-9]{32}$/.test(key)) return key
    } catch { /* Storage may be disabled. */ }
    return 'default'
  }
  let profile = lastProfile()
  const key = field => prefix + profile + ':' + field
  function load() {
    const mode = read(key('theme'))
    const locale = read(key('language')) ?? read('oas-language')
    apply(modes.includes(mode) ? mode : 'system', locales.includes(locale) ? locale : 'zh-CN')
  }
  function apply(mode, locale) {
    const theme = mode === 'system' ? (media.matches ? 'dark' : 'light') : mode
    root.dataset.themeMode = mode
    root.dataset.theme = theme
    root.lang = locale
    listeners.forEach(listener => listener())
  }

  load()
  media.addEventListener('change', () => {
    if (root.dataset.themeMode === 'system') apply('system', root.lang)
  })
  window.addEventListener('storage', event => {
    if (event.key === null || event.key === key('theme') || event.key === key('language') ||
        event.key === 'oas-language') load()
  })
  window.oaAppearance = {
    subscribe(listener) {
      listeners.add(listener)
      return () => listeners.delete(listener)
    },
    mode: () => root.dataset.themeMode,
    locale: () => root.lang,
    setMode(mode) {
      if (!modes.includes(mode)) return
      apply(mode, root.lang)
      write(key('theme'), mode)
    },
    setLocale(locale) {
      if (!locales.includes(locale)) return
      apply(root.dataset.themeMode, locale)
      write(key('language'), locale)
    },
    useProfile(next) {
      if (next === profile) return
      profile = next
      try {
        if (profile === 'default') sessionStorage.removeItem(sessionKey)
        else sessionStorage.setItem(sessionKey, profile)
      } catch { /* Recompute from the next authenticated workspace. */ }
      load()
    }
  }
})()
