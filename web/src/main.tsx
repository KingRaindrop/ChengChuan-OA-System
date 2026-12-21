import './tokens.css'
import {useState,useEffect,useRef} from 'react'
import {createRoot} from 'react-dom/client'
import {
  Bell, Building2, CalendarDays, Check, ChevronDown, ChevronRight, ChevronsUpDown,
  ClipboardCheck, Clock4, FileText, FolderClosed, Globe2, Headset, LayoutGrid, Mail, Menu, MessagesSquare,
  PanelLeftClose, Stamp, RefreshCw, Search, ShieldCheck, Timer, UserRoundCog, Wallet, type LucideIcon
} from 'lucide-react'
import { Fault, forget, request, signIn, snapshot, token, type Workspace } from './api'
import type { Locale, PanelProps,Task } from './shared'
import { translator, labels, languages, dept, role, type Page } from './labels'
import { Feedback, type FeedbackLevel } from './Feedback'
import { AppBoundary, MyReports, useProblems } from './Problems'
import { appearance, appearanceProfile, ThemeSwitch, useLocale } from './theme'
import { Face, Modal, Warning } from './ui'
import { Dashboard } from './Dashboard'
import { Inbox, TaskDetail, taskTitle } from './Tasks'
import { Schedule } from './Schedule'
import TimePanel from './TimePanel'
import FinancePanel from './FinancePanel'
import CollabPanel from './CollabPanel'
import SealPanel from './SealPanel'
import { SealAudit } from './SealAudit'
import OvertimePanel from './OvertimePanel'
import GovernancePanel, { SpecialistDesk, serviceNames } from './GovernancePanel'
import './style.css'

type Overlay='search'|'demo'|'seat'|'notice'|'language'|null
const sections:[Page,LucideIcon][][]=[
  [['home',LayoutGrid],['tasks',ClipboardCheck],['calendar',CalendarDays]],
  [['mail',Mail],['im',MessagesSquare],['docs',FolderClosed]],
  [['attendance',Clock4],['overtime',Timer],['finance',Wallet],['seal',Stamp],['ticket',Headset],['governance',Building2]]
]
const allPages=sections.flat().map(e=>e[0]).concat(['leave','comp','purchase','expense'])
function App() {
  const [locale,changeLocale]=useLocale()
  const [data,setData]=useState<Workspace|null>(null)
  const [page,setPage]=useState<Page>('home')
  const [source,setSource]=useState('')
  const [busy,setBusy]=useState(false)
  const [panelId,setPanelId]=useState(0)
  const [menu,setMenu]=useState(false)
  const [collapse,setCollapse]=useState(false)
  const [query,setQuery]=useState('')
  const [overlay,setOverlay]=useState<Overlay>(null)
  const [taskId,setTaskId]=useState('')
  const [message,setMessage]=useState('')
  const [level,setLevel]=useState<FeedbackLevel>('success')
  function notify(text:string,kind:FeedbackLevel='success'){setLevel(kind);setMessage(text)}
  const [disconnected,setDisconnected]=useState(false)
  const t=translator(locale),l=labels(locale)
  const seq=useRef(0)
  const locked=useRef(false)
  const retryKeys=useRef(new Map<string,string>())
  const problems=useProblems(locale,endSession,()=>{
    if(data&&!locked.current&&!disconnected)void sync()
  })
  function clear(){if(!disconnected)problems.clear()}
  function resetWorkspace(){
    seq.current++
    problems.clear();setDisconnected(false)
    setData(null);go('home');notify('');retryKeys.current.clear()
  }
  function endSession(){
    forget();appearance.useProfile('default');resetWorkspace()
  }
  function report(e:unknown,connection=false){
    notify('')
    problems.show(e,connection)
  }
  async function sync(){
    const n=++seq.current
    try {
      const state=await snapshot()
      const profile=await appearanceProfile(state)
      if(n!==seq.current)return false
      appearance.useProfile(profile)
      setData(state);setDisconnected(false)
      if(problems.recover())notify(translator(appearance.locale())('工作台已重新连接，请核对操作结果。','工作臺已重新連線，請核對操作結果。','Reconnected. Check the result of your last action.'),'info')
      return state
    } catch(e){
      if(n===seq.current){
        if(e instanceof Fault && e.status===403)endSession()
        report(e,true);setDisconnected(true)
      }
      return false
    }
  }
  function refresh(){
    if(locked.current)return
    clear();void sync()
  }
  async function init(){
    problems.clear()
    try {
      if(!token()) await signIn('ma',true)
      await sync()
    }catch(e){report(e)}
  }
  function open(next:Overlay){
    setMenu(false);setTaskId('');clear();setQuery('');setOverlay(next)
  }
  function go(next:Page, sourceId=''){
    setSource(sourceId)
    open(null);setPage(next);setPanelId(i=>i+1);window.scrollTo(0,0)
  }
  function openTask(task:Task){open(null);setTaskId(task.id)}
  useEffect(()=>{void init()
    const update=()=>{if(!document.hidden&&!locked.current&&token())void sync()}
    const timer=setInterval(update,30000)
    const hotkey=(e:KeyboardEvent)=>{
      if(token()&&!locked.current&&(e.ctrlKey||e.metaKey)&&e.key.toLowerCase()==='k'&&!document.querySelector('dialog[open]')){
        e.preventDefault();open('search')
      }
      if(e.key==='Escape')setMenu(false)
    }
    document.addEventListener('visibilitychange',update)
    window.addEventListener('keydown',hotkey)
    // Do not retain exception text, rejected values or source URLs.
    const unexpected=()=>report(new Fault('CLIENT_ERROR',0))
    window.addEventListener('error',unexpected)
    window.addEventListener('unhandledrejection',unexpected)
    return ()=>{
      clearInterval(timer);document.removeEventListener('visibilitychange',update);window.removeEventListener('keydown',hotkey)
      window.removeEventListener('error',unexpected);window.removeEventListener('unhandledrejection',unexpected)
    }
  },[])
  useEffect(()=>{if(!message)return;const timer=setTimeout(()=>notify(''),3000);return ()=>clearTimeout(timer)},[message])
  async function swap(id:string,demo:boolean){
    if(locked.current)return
    locked.current=true;setBusy(true)
    resetWorkspace()
    try{await signIn(id,demo);await sync()}catch(e){report(e)}
    finally{locked.current=false;setBusy(false)}
  }
  const run:PanelProps['run']=async(action,payload)=>{
    if(locked.current || !data || disconnected)return false
    locked.current=true;setBusy(true);problems.clear();notify('')
    seq.current++
    const tag=JSON.stringify([data.actor.assignmentId,action,payload])
    const key=retryKeys.current.get(tag)??crypto.randomUUID()
    retryKeys.current.set(tag,key)
    try{
      await request('actions/'+action,payload,key)
      retryKeys.current.delete(tag)
      const ok=await sync()
      // A completed write may be followed by session expiry. Its former dialog
      // must not close over the re-entry prompt and dismiss the expiry message.
      if(!ok&&!token())return false
      if(ok&&action==='gov.exam'&&'governance' in ok){
        const quiz=ok.governance.entries.find(e=>e.module==='COMPLIANCE'&&e.id===payload.id)
        if(quiz?.state==='DONE')notify(t('考核已通过，资料仍按岗位授权查看。','考核已通過，資料仍依職位授權查看。','Quiz passed. Access still depends on your role.'))
        else if(quiz?.state==='PENDING')notify(t('考核未通过，请重读制度后再试。每小时最多 3 次。','考核未通過，請重讀制度後再試。每小時最多 3 次。','Quiz not passed. Review the policy and retry. Up to 3 attempts per hour.'),'warning')
      }else if(ok&&!['collab.read','collab.preview'].includes(action))
        notify(action==='time.punch'?t('打卡已记录','打卡已記錄','Punch recorded'):t('操作已完成','操作已完成','Saved'))
      return true
    }catch(e){
      if(e instanceof Fault && [400,403,409].includes(e.status))retryKeys.current.delete(tag)
      if(e instanceof Fault && e.status===409 && !(await sync()))return false
      report(e);return false
    }finally{locked.current=false;setBusy(false)}
  }
  if(!data)return problems.render('page',init,t('重新进入','重新進入','Reopen')) ??
    <div className="loading" role="status"><img src="/brand.svg" alt="" width="44"/><strong>{t('正在载入工作台','載入工作臺中','Loading workspace')}</strong></div>
  const retry=disconnected || (problems.current && (problems.current.fault.status===0 || problems.current.fault.status>=500 ||
    problems.current.fault.code==='INCOMPLETE_RESPONSE')) ? refresh : undefined
  const banner=problems.render('banner',retry,l.refresh)
  const warning=problems.render('modal',retry,l.refresh)
  const snack=message&&<Feedback variant="snack" level={level} locale={locale} text={message} dismiss={()=>notify('')}/>
  const mine=<MyReports key={data.actor.assignmentId} locale={locale} run={run} busy={busy||disconnected} problem={report}/>
  if('auditSeals' in data)return <SealAudit key={data.actor.assignmentId} data={data} locale={locale} changeLocale={changeLocale}
    disabled={busy||disconnected} swap={id=>void swap(id,true)} refresh={refresh} report={report} clear={clear}
    error={banner} support={mine} message={snack}/>
  if(!('time' in data))return <Warning.Provider value={warning}>
    <SpecialistDesk key={data.actor.assignmentId} data={data} locale={locale} changeLocale={changeLocale}
      busy={busy||disconnected} run={run} error={banner} clear={clear} message={snack} support={mine} swap={id=>void swap(id,true)}
      refresh={refresh}/>
  </Warning.Provider>
  const {actor,seats,collab}=data
  const activeTask=data.tasks.find(q=>q.id===taskId)
  const activePage=['leave','comp'].includes(page)?'attendance':['expense','purchase'].includes(page)?'finance':page
  const counts:Partial<Record<Page,number>>={tasks:data.tasks.filter(q=>q.canDecide).length,
    governance:data.governance?.entries.filter(e=>e.todo).length,
    overtime:data.overtime.records.filter(r=>r.canVerify||r.canSettle||r.canReview).length,
    seal:data.seal.registry.changes.filter(c=>c.canDecide).length+data.seal.requests.filter(r=>r.canExecute||r.canReturn).length,
    mail:collab.messages.filter(m=>m.message.unread&&m.message.channel==='MAIL').length,
    im:collab.messages.filter(m=>m.message.unread&&m.message.channel==='IM').length}
  const titles=[t('工作空间','工作空間','Workspace'),t('沟通协作','溝通協作','Collaboration'),t('业务服务','業務服務','Services')]
  const props={data,locale,run,openTask,go,busy:busy||disconnected}
  const panel={actor,locale,run,openTask,busy:props.busy,tasks:data.tasks,initial:page}
  const close=()=>open(null)
  const match=(s:string)=>s.toLowerCase().includes(query.trim().toLowerCase())
  const authorized=(key:Page)=>key!=='governance'||!!data.governance?.entries.length
  const searchPages=allPages.filter(key=>authorized(key)&&(match(l[key]) || (key==='overtime' && match('P0 加班 補單 补单 工时 工時 Overtime'))))
  const services=serviceNames(locale)
  const searchModules=[...new Set((data.governance?.entries??[]).filter(e=>query.trim()&&match(services[e.module]+e.title)).map(e=>e.module))]
  const searchTasks=data.tasks.filter(q=>match(q.title+q.applicant+taskTitle(q,locale)))
  const searchDocs=collab.documents.filter(d=>match(d.title))
  return <Warning.Provider value={warning}>
    <div className={'app '+(menu?'drawer-open ':'')+(collapse?'collapsed':'')} key={actor.assignmentId}>
      {menu&&<button aria-label={l.close} className="shade" onClick={()=>setMenu(false)}/>}
      <aside className="sidebar">
        <button className="brand" onClick={()=>go('home')}><img width="35" src="/brand.svg" alt=""/><strong>{t('澄川办公','澄川辦公','Clear OA')}</strong></button>
        <nav>{sections.map((group,i)=><div key={i} className="nav-block">
          <small>{titles[i]}</small>
          {group.filter(([key])=>authorized(key)).map(([key,Icon])=><button key={key} onClick={()=>go(key)} title={l[key]} aria-current={key===activePage?'page':undefined}>
            <Icon size={20}/><span>{l[key]}</span>{!!counts[key]&&<b>{counts[key]}</b>}
          </button>)}
        </div>)}</nav>
        <div className="nav-foot"><button onClick={()=>open('demo')} title={l.demo}><UserRoundCog size={20}/><span>{l.demo}</span><ChevronsUpDown size={16}/></button>
          <div className="local"><ShieldCheck size={16}/><span>{l.local} · {t('模拟数据','模擬資料','Synthetic data')}</span></div></div>
      </aside>
      <div className="workspace">
        <header className="top">
          <button className="icon-button menu-button" aria-label={l.home} onClick={()=>setMenu(!menu)}><Menu size={22}/></button>
          <button className="icon-button collapse-button" aria-label={t('折叠菜单','摺疊選單','Toggle sidebar')} onClick={()=>setCollapse(!collapse)}><PanelLeftClose size={20}/></button>
          <button className="seat-button" aria-label={l.switchSeat} title={l.switchSeat} onClick={()=>open('seat')}>
            <Building2 className="seat-icon" size={18}/><span>{dept(locale,actor.deptName)}</span><ChevronDown size={16}/>
          </button>
          <button className="search-button" aria-label={l.search} onClick={()=>open('search')}><Search size={18}/><span>{l.search}</span><kbd>Ctrl K</kbd></button>
          <div className="tools">
            <button className="icon-button" aria-label={l.refresh} title={l.refresh} disabled={busy} onClick={refresh}><RefreshCw size={18}/></button>
            <ThemeSwitch locale={locale}/>
            <button className="icon-button" aria-label="Language" title={languages[locale]} onClick={()=>open('language')}><Globe2 size={20}/></button>
          <button className="icon-button bell" aria-label={l.notice} title={l.notice} onClick={()=>open('notice')}><Bell size={20}/>{!!(collab.unread||counts.overtime||counts.seal||counts.governance)&&<i/>}</button>
          </div>
          <button className="account" title={l.demo} aria-label={l.demo} onClick={()=>open('demo')}><Face name={actor.name}/><span>{actor.name}</span><ChevronDown size={15}/></button>
        </header>
        <main>
          {banner}
          {page!=='home'&&<div className="page-heading"><button onClick={()=>go('home')}>{l.home}</button><ChevronRight size={16}/><h1>{l[activePage]}</h1></div>}
          {page==='home'?<Dashboard {...props}/>:page==='tasks'?<Inbox data={data} locale={locale} openTask={openTask} expand={()=>{}} full/>:
           page==='calendar'?<Schedule date={data.time.businessDate} items={data.calendar.items} locale={locale} run={run} busy={props.busy} expanded onExpand={()=>go('home')}/>:
           activePage==='overtime'?<OvertimePanel key={panelId} {...panel} data={data.overtime} alerts={data.overtimeAlerts}
             sourceId={source} onComp={()=>go('comp')} shared={seats.length>1}/>:
           activePage==='governance'?<GovernancePanel key={panelId} {...panel} initial={source} data={data.governance} clear={clear}/>:
           activePage==='seal'?<SealPanel key={panelId} {...panel} data={data.seal}/>:activePage==='attendance'?<TimePanel {...panel} data={data.time}/>:activePage==='finance'?<FinancePanel {...panel} data={data.finance}/>:
             <CollabPanel key={panelId} {...panel} data={collab} onTab={setPage} onSessionExpired={report}
               onCompliance={['MANAGER','DIRECTOR'].includes(actor.role)&&data.governance?.entries.some(e=>e.module==='COMPLIANCE'&&e.todo)
                 ?()=>go('governance','COMPLIANCE'):undefined}
               sources={data.overtime.sources.map(s=>s.id)} onOvertime={id=>go('overtime',id)}/>}
        </main>
      </div>
      <nav className="mobile-bar">{(['home','tasks','attendance','mail'] as const).map(key=>{
        const Icon=sections.flat().find(([k])=>k===key)![1]
        return <button key={key} onClick={()=>go(key)} aria-current={activePage===key?'page':undefined}><Icon size={20}/>{l[key]}</button>
      })}</nav>
      {activeTask&&<TaskDetail key={activeTask.id} task={activeTask} data={data} locale={locale} run={run} busy={props.busy} close={close}/>}
      {overlay&&<Modal title={overlay==='search'?l.search:overlay==='seat'?l.switchSeat:overlay==='notice'?l.notice:overlay==='language'?'语言 / Language':l.demo} close={close} label={l.close}>
        {(overlay==='demo'||overlay==='seat')&&<>
          <div className="muted">{overlay==='demo'?t('本机演示使用虚构职员。切换身份将清除未提交的草稿。','本機示範使用虛構職員。切換身分將清除未提交的草稿。','Synthetic users only. Switching discards unsaved drafts.'):t('只列出本人的有效任职。切换后清除原空间草稿和预览。','僅列出本人的有效任職。切換後清除原空間草稿和預覽。','Only your active assignments. Switching clears drafts and previews.')}</div>
          <div className="choices">{(overlay==='demo'?data.demoActors:seats).map(a=>
            <button key={a.assignmentId} disabled={busy} data-seat={a.assignmentId} onClick={()=>a.assignmentId===actor.assignmentId?close():void swap(a.assignmentId,overlay==='demo'&&a.personId!==actor.personId)}>
              <Face name={a.name}/><span><strong>{a.name} · {dept(locale,a.deptName)}</strong><small>{role(locale,a)} · {a.empNo}</small></span>{actor.assignmentId===a.assignmentId&&<Check size={19}/>}
            </button>)}</div>{overlay==='seat'&&seats.length===1&&<button className="secondary" onClick={()=>open('demo')}>{l.demo}</button>}
        </>}
        {overlay==='language'&&<div className="choices">{(Object.keys(languages) as Locale[]).map(k=>
          <button key={k} onClick={()=>{changeLocale(k);close()}}><span>{languages[k]}</span>{k===locale&&<Check size={18}/>}</button>)}</div>}
        {overlay==='notice'&&<div className="choices">
          {collab.messages.filter(m=>m.message.unread).map(({message:m})=><button key={m.id} onClick={()=>go(m.channel==='IM'?'im':'mail')}><Mail size={19}/><span>{m.subject||l.im}</span><ChevronRight size={16}/></button>)}
          {!!counts.seal&&<button onClick={()=>go('seal')}><Stamp size={18}/><span>{l.seal} · {counts.seal}</span></button>}
          {!!counts.overtime&&<button onClick={()=>go('overtime')}><Timer size={18}/><span>{l.overtime} · {counts.overtime}</span></button>}
          {!!counts.governance&&<button onClick={()=>go('governance','TODO')}><Building2 size={18}/><span>{l.governance} · {counts.governance}</span></button>}
          {!!counts.tasks&&<button onClick={()=>go('tasks')}><ClipboardCheck size={19}/><span>{l.todo} · {counts.tasks}</span><ChevronRight size={16}/></button>}
          {!collab.unread&&!counts.tasks&&!counts.seal&&!counts.overtime&&!counts.governance&&<div className="empty">{l.empty}</div>}
        </div>}
        {overlay==='search'&&<>
          <input autoFocus type="search" placeholder={l.search} value={query} onChange={e=>setQuery(e.target.value)}/>
          <div className="choices">
            {searchPages.map(k=><button key={k} onClick={()=>go(k)}><LayoutGrid size={18}/><span>{l[k]}</span><ChevronRight size={16}/></button>)}
            {searchModules.map(k=><button key={k} onClick={()=>go('governance',k)}><Building2 size={18}/><span>{l.governance} · {services[k]}</span><ChevronRight size={16}/></button>)}
            {searchTasks.map(q=><button key={q.id} onClick={()=>openTask(q)}><ClipboardCheck size={18}/><span>{taskTitle(q,locale)} · {q.applicant}</span></button>)}
            {searchDocs.map(d=><button key={d.id} onClick={()=>go('docs')}><FileText size={18}/><span>{d.title}</span></button>)}
            {!searchDocs.length&&!searchPages.length&&!searchTasks.length&&!searchModules.length&&<div className="empty">{l.empty}</div>}
          </div></>}
      </Modal>}
      {snack}
    </div>
  </Warning.Provider>
}
createRoot(document.getElementById('root')!).render(<AppBoundary><App/></AppBoundary>)
