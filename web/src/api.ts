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
const serverId=/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/
const statusCodes:Record<number,string>={
  400:'INVALID_INPUT',401:'SESSION_EXPIRED',403:'FORBIDDEN',404:'NOT_FOUND',405:'METHOD_NOT_ALLOWED',
  406:'NOT_ACCEPTABLE',408:'REQUEST_TIMEOUT',409:'CONFLICT',413:'PAYLOAD_TOO_LARGE',
  415:'UNSUPPORTED_MEDIA_TYPE',429:'RATE_LIMITED',500:'INTERNAL_ERROR',502:'BAD_GATEWAY',
  503:'UNAVAILABLE',504:'GATEWAY_TIMEOUT',
}
export class Fault extends Error {
  constructor(public code:string, public status:number, public reference='LOCAL-'+crypto.randomUUID()) { super(code) }

  reportBody() {
    if (!this.reference.startsWith('LOCAL-')) return {requestId:this.reference}
    const code=['NETWORK_ERROR','REQUEST_TIMEOUT','CLIENT_ERROR','RENDER_ERROR','INCOMPLETE_RESPONSE'].includes(this.code)
      ? this.code : 'GATEWAY_ERROR'
    return {requestId:this.reference,code}
  }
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
  const signal=AbortSignal.timeout(12000)
  let res:Response
  try {
    res=await fetch('/api/v1/'+path, {
      method:body?'POST':'GET',
      headers:{...(body?{'Content-Type':'application/json'}:{}), ...(auth?{Authorization:'Bearer '+auth}:{}),
        ...(key?{'Idempotency-Key':key}:{})},
      cache:'no-store',signal,redirect:'error',
      body:body?JSON.stringify(body):undefined,
    })
  } catch {
    throw new Fault(signal.aborted?'REQUEST_TIMEOUT':'NETWORK_ERROR',0)
  }
  const json=await res.json().catch(()=>null)
  if (!res.ok) {
    const id=res.headers.get('X-Request-Id')
    const ref=id && serverId.test(id) && id===json?.requestId ? id : undefined
    const code=ref && res.status!==401 && typeof json?.code==='string' && /^[A-Z][A-Z0-9_]{1,63}$/.test(json.code)
      ? json.code : statusCodes[res.status] ?? 'UNAVAILABLE'
    throw new Fault(code,res.status,ref)
  }
  // A write can commit before the response body arrives. Only a complete command
  // receipt can release its retry key, even when the HTTP status indicates success.
  if (signal.aborted) throw new Fault('REQUEST_TIMEOUT',0)
  if (!json || typeof json!=='object' ||
      (key && (json.ok!==true || typeof json.replayed!=='boolean' || !json.result?.id)) ||
      (path==='actions/collab.report' && (typeof json.result?.id!=='string' ||
        !json.result.id.startsWith('SR-') || !serverId.test(json.result.id.slice(3)))) ||
      (path==='workspace' && (!json.actor?.assignmentId || !Array.isArray(json.demoActors))))
    throw new Fault('INCOMPLETE_RESPONSE',res.status)
  return json
}
export async function signIn(assignmentId:string,demo:boolean) {
  const next=await request<{token:string}>(demo?'demo/session':'session/switch',{assignmentId})
  if(typeof next.token!=='string'||!next.token)throw new Fault('INCOMPLETE_RESPONSE',502)
  try {
    sessionStorage.setItem(sessionKey,next.token)
    memorySession=undefined
  } catch {
    memorySession=next.token
  }
}
export const snapshot=()=>request<Workspace>('workspace')
