import {useState} from 'react'
import { ArrowUpRight, CalendarDays, ChevronRight, ClipboardCheck, ReceiptText, ShoppingBag, Stamp, Timer } from 'lucide-react'
import type {Task,PanelProps,Locale} from './shared'
import type {Snapshot} from './api'
import {dept,formatDate,hhmm,labels,progress,translator} from './labels'
import { Original, words as sealWords } from './SealPanel'
import { OvertimeFacts, duration } from './OvertimePanel'
import {Modal, Face} from './ui'

type Tab = 'todo' | 'mine' | 'done'
const icons={LEAVE:CalendarDays, PURCHASE:ShoppingBag, EXPENSE:ReceiptText, SEAL:Stamp, OVERTIME:Timer}
export function taskTitle(q:Task,locale:Locale) {
  const l=labels(locale)
  return q.kind==='LEAVE'?(q.title==='调休申请'?l.comp:l.leave):q.title
}
function state(q:Task,locale:Locale) {
  const l=labels(locale)
  return ({PENDING:l.pending,APPROVED:l.approved,REJECTED:l.rejected,WITHDRAWN:l.withdrawn})[q.status]
}
function summary(q:Task,locale:Locale){
  if(q.kind!=='LEAVE')return q.summary
  const [date,period,mins]=q.summary.split(' · ')
  return formatDate(date,locale,{month:'short',day:'numeric'})+' · '+period+' · '+(parseInt(mins)/60)+translator(locale)(' 小时',' 小時',' h')
}
function glyph(q:Task){
  const Icon=icons[q.kind]
  return <span className={'task-glyph '+q.kind}><Icon size={21} strokeWidth={1.9}/></span>
}
export function Inbox({data,locale,openTask,expand,full}:{data:Snapshot;locale:Locale;openTask:(task:Task)=>void;expand:()=>void;full:boolean}){
  const l=labels(locale), t=translator(locale)
  const [tab,setTab]=useState<Tab>('todo')
  const [filter,setFilter]=useState('ALL')
  const list={
    todo:data.tasks.filter(q=>q.canDecide),
    mine:data.tasks.filter(q=>q.own),
    done:data.tasks.filter(q=>!q.own&&!q.canDecide),
  }
  const shown=list[tab].filter(q=>filter==='ALL'||q.kind===filter)
  return <section className="panel inbox">
    <div className="between tabs-heading">
      <div className="task-tabs">
        {(['todo','mine','done'] as const).map(x=><button key={x} aria-pressed={tab===x} onClick={()=>setTab(x)}>{l[x]}{x==='todo'&&<span>{list.todo.length}</span>}</button>)}
      </div>
      {full?<select aria-label={l.tasks} className="kind-filter" value={filter} onChange={e=>setFilter(e.target.value)}><option value="ALL">{t('全部类型','全部類型','All types')}</option><option value="LEAVE">{l.leave}</option><option value="OVERTIME">{l.overtime}</option><option value="PURCHASE">{l.purchase}</option><option value="EXPENSE">{l.expense}</option><option value="SEAL">{l.seal}</option></select>:
      <button className="more" onClick={expand}>{l.all}<ChevronRight size={16}/></button>}
    </div>
    {shown.slice(0,full?undefined:5).map(q=><button className="task-line" key={q.id} onClick={()=>openTask(q)}>
      {glyph(q)}
      <span className="task-main"><strong>{taskTitle(q,locale)}</strong>
        <small>{q.applicant} · {dept(locale,q.deptName)}{q.kind==='LEAVE'&&' · '+q.progress}</small>
      </span>
      <span className="task-amount">{q.kind==='OVERTIME'?duration(data.overtime.records.find(r=>r.id===q.id)?.requestedMinutes??0,locale):
        q.kind==='LEAVE'?summary(q,locale).split(' · ').filter((_,i)=>i!==1).join(' · '):q.summary}</span>
      <span className="task-time">{tab==='todo'?q.createdAt&&formatDate(q.createdAt,'sv-SE',{year:'numeric',month:'2-digit',day:'2-digit'})===data.time.businessDate?hhmm(q.createdAt,locale):formatDate(q.createdAt,locale,{month:'short',day:'numeric'}):state(q,locale)}</span>
      {q.canDecide?<span className="review">{t('审批','審批','Review')}<ArrowUpRight size={13}/></span>:<ChevronRight size={16}/>}
    </button>)}
    {!shown.length&&<div className="empty stack"><ClipboardCheck size={32}/>{tab==='todo'?t('当前没有待审批事项','目前沒有待審批事項','You are all caught up'):l.empty}</div>}
  </section>
}

export function TaskDetail({task,data,locale,run,busy,close}:{task:Task;data:Snapshot;locale:Locale;run:PanelProps['run'];busy:boolean;close:()=>void}){
  const t=translator(locale),l=labels(locale)
  const d=data.finance.details[task.id]
  const isSeal=task.kind==='SEAL'
  const isOvertime=task.kind==='OVERTIME'
  const overtime=isOvertime?data.overtime.records.find(r=>r.id===task.id):undefined
  const seal=isSeal?data.seal.requests.find(r=>r.id===task.id):undefined
  const sw=sealWords(locale)
  const mayDecide=task.canDecide&&(!isSeal||seal?.stage==='PENDING')&&(!isOvertime||overtime?.stage==='PENDING')
  const sealPrompt=confirmSealText()
  function confirmSealText(){
    if(seal?.route==='MANAGER'&&(seal.mode==='LOAN'||data.seal.registry.seals.find(s=>s.id===seal.sealId)?.type==='OFFICIAL'))
      return t('同意后交分部总管终审。','同意後交分部總管終審。','Approval forwards the request to the director.')
    return t('通过后向指定保管人发放短时模拟许可，不会生成真实签名。','通過後向指定保管人發放短時模擬許可，不會產生真實簽章。','Issues a short-lived simulated permit to the custodian. No real signature is created.')
  }
  const [confirm,setConfirm]=useState<'APPROVE'|'WITHDRAW'|'REJECT'|null>(null)
  const accept=async()=>{
    if(confirm&&((confirm==='WITHDRAW'&&task.canWithdraw)||(confirm!=='WITHDRAW'&&mayDecide))&&await run(isOvertime?'overtime.decide':isSeal?'seal.decide':task.kind==='LEAVE'?'time.decide':'finance.decide',{id:task.id,decision:confirm}))close()
  }
  return <Modal title={t('审批详情','審批詳情','Request details')} label={l.close} close={close}>
    <div className="row">{glyph(task)}<strong className="subject">{taskTitle(task,locale)}</strong><span className="pill">{state(task,locale)}</span></div>
    <div className="row"><Face name={task.applicant}/>{task.applicant}<span className="muted">{dept(locale,task.deptName)}</span></div>
    <dl className="spec">
      <dt>{t('提交时间','提交時間','Submitted')}</dt><dd>{formatDate(task.createdAt,locale,{dateStyle:'medium',timeStyle:'short'})}</dd>
      {!isOvertime&&<><dt>{isSeal?sw.type:task.kind==='LEAVE'?t('请假时段','請假時段','Leave'):t('金额','金額','Amount')}</dt><dd>{summary(task,locale)}</dd></>}
      {seal&&<>
        <dt>{t('用印方式','用印方式','Mode')}</dt><dd>{sw[seal.mode]} · {sw[seal.stage]}</dd>
        {seal.dueAt&&<><dt>{sw.due}</dt><dd>{formatDate(seal.dueAt,locale,{dateStyle:'medium',timeStyle:'short'})}</dd></>}
        {seal.purchaseId&&<><dt>{sw.purchaseLink}</dt><dd>{seal.purchaseId}</dd></>}
      </>}
      {d?.project&&<><dt>{t('项目编号','專案編號','Project')}</dt><dd>{d.project}</dd></>}
      {d?.invoiceTail&&<><dt>{t('票据尾号','票據尾號','Invoice ending')}</dt><dd>{d.invoiceTail}</dd></>}
      <dt>{l.progress}</dt><dd>{progress(locale,task)}</dd>
      <dt>{t('当前身份','目前身分','Acting as')}</dt><dd>{data.actor.name} · {dept(locale,data.actor.deptName)}</dd>
    </dl>
    {seal&&<Original key={seal.id} body={seal.body} actor={data.actor} locale={locale} digest={seal.digest}/>}
    {overtime&&<OvertimeFacts record={overtime} locale={locale} zone={data.overtime.zone}/>}
    {confirm?<div className="stack"><div className="confirm-note">
      {t('确认操作','確認操作','Confirm action')} · <strong>{{APPROVE:l.approve,REJECT:l.reject,WITHDRAW:l.withdraw}[confirm]}</strong>
      <p>{isOvertime ? confirm!=='APPROVE'
        ? t('结束该员工的申请，释放占用时段和成本额度。','結束該員工的申請，釋放佔用時段及成本額度。','Close this request and release its hours and cost reservation.')
        : task.progress==='MANAGER' && (overtime?.mode==='EMERGENCY'||overtime?.flags.includes('HOLIDAY'))
          ? t('同意后交分部总管终审。','同意後交分部總管終審。','Forward to the director for final approval.')
          : t('审批结束后仍需核验打卡，核验前不结算。','審批結束後仍須核驗打卡，核驗前不結算。','Attendance must be verified before settlement.')
        :isSeal?(confirm==='APPROVE'?sealPrompt:t('结束申请，未执行的许可同时失效。','結束申請，未執行的許可同時失效。','Closes the request and invalidates any unused permit.')):confirm==='APPROVE'?(task.kind==='LEAVE'?t('所有经理同意后，假期将正式核销并同步到本人日程。','所有經理同意後，假期將正式核銷並同步到本人行程。','Final approval posts leave and updates the employee calendar.'):task.kind==='PURCHASE'?t('预算将保留为采购承诺，不会下单或付款。','預算將保留為採購承諾，不會下單或付款。','Keeps funds committed. No order or payment is sent.'):t('本次通过将扣减试点预算，不会付款。','本次通過將扣減試點預算，不會付款。','Charges the pilot budget only. No payment is sent.')):t('将结束本次申请并释放已冻结额度。','將結束本次申請並釋放已凍結額度。','Closes the request and releases its hold.')}</p>
    </div><div className="actions"><button className="secondary" disabled={busy} onClick={()=>setConfirm(null)}>{l.cancel}</button><button disabled={busy||(confirm==='WITHDRAW'?!task.canWithdraw:!mayDecide)} className="primary" onClick={accept}>{t('确认提交','確認提交','Confirm')}</button></div></div>:
    <div className="actions">{mayDecide&&<><button className="secondary danger" onClick={()=>setConfirm('REJECT')}>{l.reject}</button><button className="primary" onClick={()=>setConfirm('APPROVE')}>{l.approve}</button></>}
    {task.canWithdraw&&<button className="secondary danger" onClick={()=>setConfirm('WITHDRAW')}>{l.withdraw}</button>}</div>}
  </Modal>
}
