import { useSyncExternalStore } from 'react'
import { Monitor, Moon, Sun } from 'lucide-react'
import type { Workspace } from './api'
import { translator } from './labels'
import type { Locale } from './shared'
import './theme-switch.css'

const options = {light:Sun, dark:Moon, system:Monitor}
type ThemeMode = keyof typeof options

// The synchronous head script owns preferences so the first frame and React agree.
declare global {
  interface Window {
    oaAppearance: {
      subscribe: (notify:()=>void)=>()=>void
      mode: ()=>ThemeMode
      locale: ()=>Locale
      setMode: (mode:ThemeMode)=>void
      setLocale: (locale:Locale)=>void
      useProfile: (profile:string)=>void
    }
  }
}
export const appearance = window.oaAppearance

// The two assignments of a person share preferences. Never persist a name, employee
// number, assignment or session token in preference keys.
export async function appearanceProfile({actor,demoActors}:Workspace) {
  if (demoActors.find(a=>a.assignmentId==='ma')?.personId===actor.personId) return 'default'
  const input = new TextEncoder().encode('oas-pilot:v1:' + actor.personId)
  const bytes = new Uint8Array(await crypto.subtle.digest('SHA-256',input))
  return Array.from(bytes.subarray(0,16), b=>b.toString(16).padStart(2,'0')).join('')
}

export function useLocale() {
  const locale = useSyncExternalStore(appearance.subscribe,appearance.locale)
  return [locale,appearance.setLocale] as const
}

export function ThemeSwitch({locale}:{locale:Locale}) {
  const mode = useSyncExternalStore(appearance.subscribe,appearance.mode)
  const t = translator(locale)
  const titles = {
    light:t('浅色','淺色','Light'),
    dark:t('暗色','暗色','Dark'),
    system:t('跟随系统','跟隨系統','Follow system')
  }
  return <div className="theme-switch" role="group" aria-label={t('主题','主題','Theme')}>
    {(Object.keys(options) as ThemeMode[]).map(value=>{
      const Icon = options[value]
      return <button type="button" key={value} data-theme-choice={value}
        aria-label={titles[value]} title={titles[value]} aria-pressed={mode===value}
        onMouseDown={event=>event.preventDefault()} onClick={()=>appearance.setMode(value)}>
        <Icon size={17} aria-hidden="true"/>
      </button>
    })}
  </div>
}
