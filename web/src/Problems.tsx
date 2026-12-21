import {Component, useRef, useState, type ReactNode} from 'react'
import {Fault, forget, request, token} from './api'
import {Feedback, type FeedbackProps} from './Feedback'
import {errorText, translator} from './labels'
import type {Locale, PanelProps} from './shared'
import {appearance, useLocale} from './theme'

type Issue = {fault:Fault; key:string; sending?:boolean; ticket?:string; reportError?:string; connection:boolean}
function issue(fault:Fault,connection=false):Issue {
  return {fault,connection,key:crypto.randomUUID()}
}

// The dialog and the page share the same receipt and retry key. Never send a thrown
// value, URL, DOM snapshot or business command as part of an IT support request.
export function useProblems(locale:Locale, expire:()=>void, submitted:()=>void, initial?:Fault) {
  const [current,setCurrent]=useState<Issue|null>(()=>initial?issue(initial):null)
  const live=useRef(current)
  function replace(next:Issue|null) {
    live.current=next
    setCurrent(next)
  }
  function show(error:unknown,connection=false) {
    const fault=error instanceof Fault?error:new Fault('CLIENT_ERROR',0)
    if (fault.status===401) expire()
    replace(issue(fault,connection))
  }
  function clear() { replace(null) }
  function recover() {
    const value=live.current
    if (!value?.connection) return false
    if (value.sending || value.ticket || value.reportError) replace({...value,connection:false})
    else clear()
    return true
  }
  async function send(item:Issue) {
    const session=token()
    if (!session || live.current!==item || item.sending || item.ticket) return
    const pending={...item,sending:true,reportError:undefined}
    replace(pending)
    try {
      const receipt=await request<{result:{id:string}}>('actions/collab.report',item.fault.reportBody(),item.key)
      if (session!==token() || live.current?.key!==pending.key) return
      replace({...live.current,sending:false,reportError:undefined,ticket:receipt.result.id})
      submitted()
    } catch(error) {
      if (session!==token() || live.current?.key!==pending.key) return
      if (error instanceof Fault && error.status===401) { show(error);return }
      replace({...live.current,sending:false,reportError:error instanceof Fault?error.code:'SUPPORT_UNAVAILABLE'})
    }
  }
  function render(variant:FeedbackProps['variant'],retry?:()=>void,retryLabel?:string) {
    if (!current) return null
    const {fault,sending,ticket,reportError}=current
    const {code,reference,status}=fault
    const warning=[400,409,413,429].includes(status) && code!=='SEAL_AUDIT'
    const t=translator(locale)
    const paused=current.connection && variant!=='page'
    return <Feedback key={reference} variant={variant} level={warning?'warning':'error'} locale={locale}
      text={errorText(locale,code)+(paused?t(' 已暂停提交。',' 已暫停提交。',' Submissions paused.'):'')}
      code={code} reference={reference} status={status} retry={retry} retryLabel={retryLabel}
      dismiss={variant==='page'||paused||sending?undefined:clear} ticket={ticket} reporting={sending}
      reportError={reportError && (['INCOMPLETE_RESPONSE','NETWORK_ERROR','REQUEST_TIMEOUT'].includes(reportError)
        ? t('尚未确认工单结果。连接恢复后可再次点击“报给 IT”，同一错误不会重复建单。',
            '尚未確認工單結果。連線恢復後可再次點擊「回報 IT」，相同錯誤不會重複建單。',
            'Ticket status unknown. When connected, click Report to IT again to retrieve the same ticket.')
        : errorText(locale,reportError))}
      onReport={token() && status!==401 ? ()=>void send(current) : undefined}/>
  }
  return {current,show,clear,recover,render}
}

function BrokenView({fault}:{fault:Fault}) {
  const [locale]=useLocale()
  const problems=useProblems(locale,()=>{forget();appearance.useProfile('default')},()=>{},fault)
  return problems.render('page',()=>location.reload(),translator(locale)('重新进入','重新進入','Reopen'))
}

export class AppBoundary extends Component<{children:ReactNode},{fault?:Fault}> {
  state:{fault?:Fault}={}
  static getDerivedStateFromError() { return {fault:new Fault('RENDER_ERROR',0)} }
  render() { return this.state.fault?<BrokenView fault={this.state.fault}/>:this.props.children }
}

// Restricted desks get only their own support receipts, never a general collaboration snapshot.
type Ticket={id:string;state:'OPEN'|'PROCESSING'|'RESOLVED'|'CLOSED';createdAt:string}
export function MyReports({locale,busy,run,problem}:{
  locale:Locale;busy:boolean;run:PanelProps['run'];problem:(e:unknown)=>void
}) {
  const t=translator(locale)
  const [rows,setRows]=useState<Ticket[]>([])
  const [loading,setLoading]=useState(false)
  const root=useRef<HTMLDetailsElement>(null)
  const states={OPEN:t('已受理','已受理','Received'),PROCESSING:t('处理中','處理中','In progress'),
    RESOLVED:t('待验收','待驗收','Awaiting confirmation'),CLOSED:t('已确认','已確認','Confirmed')}
  async function load() {
    if (loading || !root.current) return
    const session=token()
    setLoading(true)
    try {
      const result=await request<{tickets:Ticket[]}>('support/mine')
      if (root.current && token()===session) setRows(result.tickets)
    } catch(e) {
      if (root.current && token()===session) {setRows([]);problem(e)}
    } finally { setLoading(false) }
  }
  return <details ref={root} className="panel support-mine" onToggle={e=>{if(e.currentTarget.open)void load()}}>
    <summary>{t('我的 IT 报障','我的 IT 報障','My IT reports')}</summary>
    <div className="stack">
      <button type="button" className="text-button" disabled={busy||loading} onClick={load}>
        {t('刷新工单','重新整理工單','Refresh tickets')}</button>
      {!loading&&!rows.length&&<p className="muted">{t('暂无工单','暫無工單','No tickets')}</p>}
      {rows.map(row=><div key={row.id} className="between">
        <code>{row.id}</code><span className="pill">{states[row.state]}</span>
        {row.state==='RESOLVED'&&<button className="secondary" disabled={busy||loading}
          onClick={async()=>{if(await run('support.confirm',{id:row.id}))void load()}}>
          {t('验收通过','驗收通過','Confirm fix')}</button>}
      </div>)}
    </div>
  </details>
}
