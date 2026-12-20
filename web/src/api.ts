import type { TimeData } from './TimePanel'
import type { FinanceView } from './FinancePanel'
import type { CollabData } from './CollabPanel'
import type { SealView } from './SealPanel'
import type { OvertimeView, OvertimeAlert } from './OvertimePanel'
import type { GovernanceView } from './GovernancePanel'
import type { Actor, Task } from './shared'

export type PlanItem = {id:string; date:string; start:string; end:string; title:string; place:string; source:'PERSONAL'|'LEAVE'}
export type Snapshot = {
  actor: Actor; seats: Actor[]; demoActors: Actor[]; tasks: Task[]; serverTime: string
  time: TimeData
  finance: FinanceView
  collab: CollabData
  seal: SealView
  overtime: OvertimeView
  overtimeAlerts: OvertimeAlert[]
  governance: GovernanceView
  calendar:{items:PlanItem[]}
}

export type AuditSnapshot = {
  actor: Actor; demoActors: Actor[]; serverTime: string
  auditSeals:{scope:{entityId:string;branchId:string};seals:{id:string;name:string}[]}
}
export type SpecialistSnapshot = Pick<Snapshot,'actor'|'demoActors'|'serverTime'|'governance'>
export type HrSnapshot = SpecialistSnapshot & Pick<Snapshot,'tasks'|'overtime'|'overtimeAlerts'>
export type Workspace = Snapshot | AuditSnapshot | HrSnapshot | SpecialistSnapshot
const sessionKey='oa-pilot-token'
export class Fault extends Error {
  constructor(public code:string, public status:number) { super(code) }
}
// Managed WebViews can deny storage. Never put a bearer in the appearance cache.
let memorySession: string | undefined
export function token() {
  if (memorySession !== undefined) return memorySession
  try {return sessionStorage.getItem(sessionKey) || ''} catch {return ''}
}
export function forget() {
  memorySession=''
  try {sessionStorage.removeItem(sessionKey)} catch { /* memory only */ }
}
export async function request<T>(path:string,body?:object,key?:string):Promise<T> {
  const auth=token()
  const res=await fetch('/api/v1/'+path, {
    method:body?'POST':'GET',
    headers:{...(body?{'Content-Type':'application/json'}:{}), ...(auth?{Authorization:'Bearer '+auth}:{}),
      ...(key?{'Idempotency-Key':key}:{})},
    cache:'no-store', signal:AbortSignal.timeout(12000),
    body:body?JSON.stringify(body):undefined,
  })
  const json=await res.json().catch(()=>null)
  if (!res.ok || !json) throw new Fault(json?.code || 'UNAVAILABLE',res.status)
  return json
}
export async function signIn(assignmentId:string,demo:boolean) {
  const next=await request<{token:string}>(demo?'demo/session':'session/switch',{assignmentId})
  try {
    sessionStorage.setItem(sessionKey,next.token)
    memorySession=undefined
  } catch {
    memorySession=next.token
  }
}
export const snapshot=()=>request<Workspace>('workspace')
