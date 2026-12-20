import { useState, type FormEvent } from 'react'
import { Archive, BadgeCheck, Building2, CalendarCheck2, CarFront, ChartNoAxesCombined, CheckCheck, CircleCheckBig,
  ClipboardList, FileSignature, KeyRound, LayoutGrid, Megaphone, RefreshCw, Search, ShieldCheck, Timer, X } from 'lucide-react'
import type { Locale, PanelProps } from './shared'
import type { HrSnapshot, SpecialistSnapshot } from './api'
import { dept, labels, languages, role, translator } from './labels'
import { Modal } from './ui'
import { ThemeSwitch } from './theme'
import OvertimePanel from './OvertimePanel'
import './GovernancePanel.css'

const icons={ASSET:Archive,CONTRACT:FileSignature,DISPATCH:Megaphone,PERFORMANCE:ChartNoAxesCombined,
  PORTAL:LayoutGrid,COMPLIANCE:BadgeCheck,ADMIN:CarFront,ACCESS:KeyRound}
type Module=keyof typeof icons
type Group=Module|'TODO'|'ALL'
type Copy={cn:string;tw:string;en:string}
type Field=Copy & {key:string;type:'number'|'date'|'datetime-local'|'text'}
type Action=Copy & {code:string;fields:Field[]}
type Entry={
  id:string;module:Module;title:string;detail:string;todo:boolean;actions:Action[]
  state:'OPEN'|'ACTIVE'|'PENDING'|'BLOCKED'|'DONE'|'CLOSED'
}
export type GovernanceView={entries:Entry[];layout:string[]}
type Props=Pick<PanelProps<GovernanceView>,'actor'|'data'|'locale'|'run'|'busy'|'initial'> & {clear:()=>void}
type Prompt={id:string;module:Module;code:string;signature:string}
export function serviceNames(locale:Locale):Record<Group,string>{
  const t=translator(locale)
  return {
    ALL:t('全部服务','全部服務','All services'),TODO:t('统一待办','統一待辦','To do'),
    ASSET:t('资产物资','資產物資','Assets & supplies'),
    CONTRACT:t('合同管理','合約管理','Contracts'),
    DISPATCH:t('公文督办','公文督辦','Dispatches'),
    PERFORMANCE:t('绩效考核','績效考核','Performance'),
    PORTAL:t('门户分析','入口與分析','Portal & analytics'),
    COMPLIANCE:t('合规培训','合規培訓','Compliance'),
    ADMIN:t('行政服务','行政服務','Administration'),
    ACCESS:t('身份与平台','身分與平台','Identity & platform')
  }
}

function stateNames(locale:Locale):Record<Entry['state'],string>{
  const t=translator(locale)
  return {OPEN:t('开放','開放','Open'),ACTIVE:t('生效中','生效中','Active'),PENDING:t('待处理','待處理','Pending'),
    BLOCKED:t('受限','受限','Blocked'),DONE:t('已完成','已完成','Done'),CLOSED:t('已关闭','已關閉','Closed')}
}

const signature=(entry:Entry,action:Action)=>JSON.stringify([entry.title,entry.detail,entry.state,entry.todo,action])
const supports=(action:Action)=>/^[a-zA-Z][\w-]*(?:\.[a-zA-Z][\w-]*)+$/.test(action.code)
  &&action.fields.every(f=>!['id','constructor','prototype','__proto__'].includes(f.key)
    &&['text','date','datetime-local','number'].includes(f.type))
  &&new Set(action.fields.map(f=>f.key)).size===action.fields.length

export default function GovernancePanel({actor,data,locale,run,busy,initial,clear}:Props){
  const entries=data?.entries??[]
  const t=translator(locale),l=labels(locale),names=serviceNames(locale),states=stateNames(locale)
  const translated=(a:Copy)=>t(a.cn,a.tw,a.en)
  const groups:Group[]=['ALL','TODO',...(Object.keys(icons) as Module[]).filter(m=>entries.some(e=>e.module===m))]
  const [choice,change]=useState<Group>(groups.find(m=>m===initial)??'ALL')
  const group=groups.includes(choice)?choice:'ALL'
  const [query,search]=useState('')
  const [prompt,ask]=useState<Prompt|null>(null)
  const [values,setValues]=useState<Record<string,string>>({})
  const current=prompt&&entries.find(e=>e.id===prompt.id&&e.module===prompt.module)
  const active=current&&current.actions.find(a=>a.code===prompt.code&&signature(current,a)===prompt.signature&&supports(a))
  const valid=!!active&&active.fields.every(f=>{
    const s=values[f.key]?.trim()
    return !!s&&(f.type!=='number'||(/^-?\d+$/.test(s)&&Number.isSafeInteger(Number(s))))
  })
  const includes=(e:Entry,k:Group)=>k==='TODO'?e.todo:k==='ALL'||e.module===k
  const visible=entries.filter(e=>includes(e,group)&&[e.title,e.detail,names[e.module],e.id,...e.actions.map(translated)]
    .join(' ').toLocaleLowerCase(locale).includes(query.trim().toLocaleLowerCase(locale)))
  const note=t('仅用于本机模拟。不会付款、签署、开门或向外部系统发送数据。','僅供本機模擬。不會付款、簽署、開門或向外部系統傳送資料。','Simulation only. No payments, signatures, physical access or external delivery.')
  function open(entry:Entry,action:Action){
    clear();setValues({})
    ask({id:entry.id,module:entry.module,code:action.code,signature:signature(entry,action)})
  }
  function close(){
    if(!busy){ask(null);setValues({});clear()}
  }
  async function submit(e:FormEvent<HTMLFormElement>){
    e.preventDefault()
    if(!current||!active||busy||!valid)return
    const fields=Object.fromEntries(active.fields.map(f=>[f.key,f.type==='number'?Number(values[f.key]):values[f.key].trim()]))
    if(await run(active.code,{...fields,id:current.id})){
      ask(null);setValues({})
    }
  }
  return <div className="gov-root stack">
    <section className="panel gov-filter">
      <div className="gov-toolbar">
        <div className="row"><Building2 size={19}/><strong>{dept(locale,actor.deptName)} · {actor.name}</strong></div>
        <label className="gov-search"><Search size={17}/><input type="search" value={query} onChange={e=>search(e.target.value)}
          aria-label={l.governance} placeholder={t('搜索事项和操作','搜尋事項及操作','Find items or actions')}/></label>
      </div>
      <div className="gov-tabs" role="group" aria-label={l.governance}>
        {groups.map(m=>{
          const Icon=m==='ALL'?LayoutGrid:m==='TODO'?ClipboardList:icons[m]
          return <button key={m} data-module={m} aria-pressed={m===group} onClick={()=>{change(m);search('');clear()}}>
            <Icon size={16}/>{names[m]}<small>{entries.filter(e=>includes(e,m)).length}</small></button>
        })}
      </div>
      <div className="gov-disclaimer"><ShieldCheck size={16}/>{note}</div>
    </section>
    <div className="gov-list">
      {visible.map(entry=>{
        const Icon=icons[entry.module]
        return <article className="panel gov-item" key={entry.module+'-'+entry.id} data-entry={entry.id} data-state={entry.state}>
          <div className="gov-line">
            <span className="gov-category"><Icon size={17}/>{names[entry.module]}</span>
            <span className="gov-state">{entry.todo&&<CheckCheck size={15}/>}{states[entry.state]}</span>
          </div>
          <h2 className="section-title">{entry.title}</h2>
          <p>{entry.detail}</p>
          <div className="gov-controls">
            {entry.actions.map(a=><button className={a.code==='people.freeze'?'secondary danger':'secondary'}
                key={a.code} disabled={busy||!supports(a)} data-action={a.code} onClick={()=>open(entry,a)}>
              {translated(a)}</button>)}
          </div>
        </article>
      })}
      {!visible.length&&<div className="panel empty"><CalendarCheck2 size={24}/> {l.empty}</div>}
    </div>
    {prompt&&<Modal label={l.close} close={close} title={active?translated(active):l.governance}>
      {current&&active?<form className="stack gov-dialog" onSubmit={submit}>
        <div className="gov-line"><span>{names[current.module]} · {states[current.state]}</span>
          <span>{actor.name} · {dept(locale,actor.deptName)}</span></div>
        <strong>{current.title}</strong>
        <p>{current.detail}</p>
        {active.fields.map(f=><label key={f.key} className="field">{translated(f)}
          <input required type={f.type} step={f.type==='number'?1:undefined} autoComplete="off" name={f.key}
            value={values[f.key]??''} disabled={busy} onChange={e=>setValues({...values,[f.key]:e.target.value})}/>
          {f.type==='datetime-local'&&<small>Asia/Shanghai · UTC+8</small>}
        </label>)}
        <div className="gov-disclaimer"><ShieldCheck size={17}/>{note}</div>
        <div className="actions">
          <button type="button" className="secondary" disabled={busy} onClick={close}>{l.cancel}</button>
          <button type="submit" className="primary" disabled={busy||!valid}>{t('确认提交','確認提交','Confirm')}</button>
        </div>
      </form>:<div role="alert">{t('事项已变更，请关闭窗口并重新选择。','事項已變更，請關閉視窗後重新選擇。','This item changed. Close the dialog and select it again.')}</div>}
    </Modal>}
  </div>
}

type DeskProps=Pick<Props,'locale'|'busy'|'run'|'clear'> & {
  data:SpecialistSnapshot|HrSnapshot;error:string;message:string
  changeLocale:(locale:Locale)=>void;swap:(seat:string)=>void;refresh:()=>void
}

// Special seats receive a separate snapshot without employee communications, calendars or leave data.
export function SpecialistDesk({data,locale,busy,run,changeLocale,clear,swap,refresh,error,message}:DeskProps){
  const {actor,demoActors}=data
  const t=translator(locale),l=labels(locale)
  const hr='overtime' in data?data:null
  const [services,toggle]=useState(!hr)
  const hasServices=!!data.governance?.entries.length
  const mode=hasServices&&services
  return <main className={'special-desk stack '+(hr?'ot-hr':'gov-special')}>
    <header className="panel special-header">
      <div className="row"><img src="/brand.svg" width={38} height={38} alt=""/>
        <div><h1 className="section-title">{role(locale,actor)} · {actor.name}</h1>
          <small className="muted">{l.local} · {t('模拟身份','模擬身分','Demo account')}</small></div></div>
      <div className="row">
        <select name={hr?'hrDemo':'govDemo'} value={actor.assignmentId} aria-label={l.demo} disabled={busy} onChange={e=>swap(e.target.value)}>
          {demoActors.map(a=><option key={a.assignmentId} value={a.assignmentId}>{a.name} · {dept(locale,a.deptName)}</option>)}
        </select>
        <select aria-label="Language" value={locale} onChange={e=>changeLocale(e.target.value as Locale)}>
          {(Object.keys(languages) as Locale[]).map(k=><option key={k} value={k}>{languages[k]}</option>)}
        </select>
        <ThemeSwitch locale={locale}/>
        <button className="icon-button" aria-label={l.refresh} title={l.refresh} onClick={refresh}><RefreshCw size={18}/></button>
      </div>
    </header>
    {error&&<div className="alert" role="alert">{error}<button className="icon-button" aria-label={l.close} onClick={clear}><X size={17}/></button></div>}
    {hr&&hasServices?<div className="row">
      <button data-workspace="overtime" aria-pressed={!mode} className={!mode?'primary':'secondary'} onClick={()=>{clear();toggle(false)}}>
        <Timer size={17}/>{l.overtime} · {hr.overtime.records.length}</button>
      <button data-workspace="governance" aria-pressed={mode} className={mode?'primary':'secondary'} onClick={()=>{clear();toggle(true)}}>
        <Building2 size={17}/>{l.governance}</button>
    </div>:<h2 className="section-title">{hr?l.overtime:l.governance}</h2>}
    {hr&&!mode?<OvertimePanel data={hr.overtime} actor={actor} tasks={hr.tasks} locale={locale} busy={busy} run={run}
      alerts={hr.overtimeAlerts} openTask={()=>{}}/>:
      <GovernancePanel data={data.governance} actor={actor} locale={locale} run={run} busy={busy} clear={clear}/>}
    {message&&<div className="snack" role="status"><CircleCheckBig size={19}/>{message}</div>}
  </main>
}
