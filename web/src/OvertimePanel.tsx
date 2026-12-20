import { useState } from 'react'
import { AlertTriangle, ArrowRight, CalendarDays, ChevronRight, ClipboardCheck, Clock3, FileCheck2,
  LockKeyhole, Timer } from 'lucide-react'
import type { Locale, PanelProps } from './shared'
import { dept, labels, translator } from './labels'
import { Modal } from './ui'
import './OvertimePanel.css'

type Mode = 'PLAN' | 'BATCH' | 'EMERGENCY'
type Stage = 'PENDING' | 'WAIT_VERIFY' | 'REVIEW' | 'READY' | 'COMP' | 'PAY' | 'VOID' | 'REJECTED' | 'WITHDRAWN'
type Source = {id:string; label:string; start:string; end:string}
export type OvertimeAlert = {name:string; deptName:string; flags:string[]}
export type OvertimeRecord = {
  id:string; name:string; deptName:string; reason:string; start:string; end:string
  mode:Mode; stage:Stage; progress:string; requestedMinutes:number; verifiedMinutes:number
  flags:string[]; period:string|null; sourceId:string|null; canVerify:boolean; canReview:boolean
  canSettle:boolean; canComp:boolean; canPay:boolean
  parts:{day:string; kind:'WORK'|'REST'|'HOLIDAY'; minutes:number; rateMilli:number}[]
}
export type OvertimeView = {
  zone:string; today:string; openPeriod:string; canClose:boolean; canApply:boolean
  members:{id:string;name:string}[]; sources:Source[]
  monthMinutes:number; monthCap:number; compMinutes:number; records:OvertimeRecord[]
}
type Props = PanelProps<OvertimeView> & {
  alerts?:OvertimeAlert[]; sourceId?:string; shared?:boolean; onComp?:()=>void
}
type Action = 'verify'|'ACCEPT'|'VOID'|'COMP'|'PAY'
type Open = {kind:Action; id:string} | {kind:'close'; period:string}
const DAY_MS = 86400000

export function duration(min:number, locale:Locale) {
  const t = translator(locale)
  return [min >= 60 ? Math.floor(min/60) + t(' 小时',' 小時',' h') : '',
    min % 60 || !min ? (min % 60) + t(' 分钟',' 分鐘',' min') : ''].filter(Boolean).join(' ')
}

function copy(locale:Locale) {
  const t = translator(locale), l = labels(locale)
  return {
    PLAN:t('个人预申请','個人預申請','Plan ahead'), BATCH:t('部门批量','部門批次','Team batch'),
    EMERGENCY:t('P0 应急补单','P0 緊急補單','P0 emergency'),
    WORK:t('工作日','工作日','Workday'), REST:t('休息日','休息日','Rest day'),
    HOLIDAY:t('节假日','假日','Holiday'),
    MANAGER:t('待经理审批','待經理審批','Manager review'),
    DIRECTOR:t('待总管终审','待總管終審','Director review'),
    PENDING:l.pending, WAIT_VERIFY:t('待核验','待核驗','Awaiting attendance'),
    REVIEW:t('待人事复核','待人事覆核','HR review'),
    READY:t('待结算','待結算','Ready to settle'),
    COMP:t('已转调休','已轉補休','Time off credited'),
    PAY:t('待计薪','待計薪','Payroll input'),
    VOID:t('已作废','已作廢','Voided'), REJECTED:l.rejected, WITHDRAWN:l.withdrawn,
    claimed:t('申请时长','申請時數','Requested'),
    verified:t('核验时长','核驗時數','Verified'),
    confirm:t('确认提交','確認提交','Confirm'),
    comp:t('可用调休',locale==='zh-HK'?'可用補假':'可用補休','Time off available'),
    actions:{
      verify:t('核验打卡','核驗打卡','Verify punches'),
      COMP:t('转调休',locale==='zh-HK'?'轉補假':'轉補休','Credit time off'),
      PAY:t('转计薪','轉計薪','Send to payroll'),
      ACCEPT:t('采纳有效工时','採納有效工時','Accept verified time'),
      VOID:t('作废','作廢','Void'),
      close:t('关闭账期','關閉帳期','Close period')
    }
  }
}

function flagText(flag:string, locale:Locale) {
  const t=translator(locale)
  return ({
    MEAL_DEDUCTED:t('已扣除重合休息时段','已扣除重疊休息時段','Overlapping breaks deducted'),
    BELOW_MINIMUM:t('实测低于最低时长','實測低於最低時數','Below minimum duration'),
    CROSS_DAY:t('跨日分段','跨日分段','Split at midnight'),
    HOLIDAY:t('含节假日，须计薪','含假日，須計薪','Holiday pay required'),
    MISSING_PUNCH:t('缺少打卡','缺少打卡','Missing punch'),
    INVALID_PUNCH:t('打卡异常','打卡異常','Invalid punches'),
    PARTIAL_PUNCH:t('打卡仅覆盖部分时段','打卡僅涵蓋部分時段','Partial attendance'),
    NO_OVERLAP:t('打卡未覆盖申请时段','打卡未涵蓋申請時段','No matching attendance'),
    EXCESS_PUNCH:t('打卡超出批准时段','打卡超出批准時段','Attendance beyond approved hours'),
    DAY_NEAR_LIMIT:t('当日已达上限的 80%','當日已達上限的 80%','80% of daily cap reached'),
    WEEK_NEAR_LIMIT:t('本周已达上限的 80%','本週已達上限的 80%','80% of weekly cap reached'),
    MONTH_NEAR_LIMIT:t('本月已达上限的 80%','本月已達上限的 80%','80% of monthly cap reached'),
  } as Record<string,string>)[flag] ?? t('请复核工时规则','請覆核工時規則','Check the applicable rule')
}

// The pilot only permits the Shanghai schedule. Do not use the browser's local zone for datetime-local.
function local(stamp:string) {
  return new Date(Date.parse(stamp)+8*3600000).toISOString().slice(0,16)
}
function range(start:string,end:string) {
  const a=local(start), b=local(end)
  return a.replace('T',' ')+' – '+(a.slice(0,10)===b.slice(0,10)?b.slice(11):b.replace('T',' '))
}
function stage(r:OvertimeRecord,locale:Locale) {
  const w=copy(locale)
  return r.stage==='PENDING' && (r.progress==='MANAGER'||r.progress==='DIRECTOR') ? w[r.progress] : w[r.stage]
}

export function OvertimeFacts({record:r,locale,zone}: {record:OvertimeRecord;locale:Locale;zone:string}) {
  const w=copy(locale),t=translator(locale)
  const measured=['REVIEW','READY','COMP','PAY','VOID'].includes(r.stage)
  return <div className="ot-facts">
    <div className="ot-line">
      <strong>{w[r.mode]}</strong><span className="ot-status" data-state={r.stage}>{stage(r,locale)}</span>
    </div>
    <div>{range(r.start,r.end)} <small>{zone}</small></div>
    <div className="ot-hours">
      <span>{w.claimed}<b>{duration(r.requestedMinutes,locale)}</b></span>
      <span>{w.verified}<b>{measured?duration(r.verifiedMinutes,locale):'—'}</b></span>
    </div>
    {!!r.flags?.length && <div className="ot-flags">{r.flags.map(f=><span key={f}>{flagText(f,locale)}</span>)}</div>}
    {r.parts.map(p=><div key={p.day+'-'+p.kind} className="ot-line ot-part">
      <span>{p.day} · {w[p.kind]}</span>
      <span>{duration(p.minutes,locale)} · ×{new Intl.NumberFormat(locale,{maximumFractionDigits:3}).format(p.rateMilli/1000)}</span>
    </div>)}
    {!!r.parts.length && <small>{t('倍率为试点示例，结算以核验结果为准。','倍率為試點範例，結算以核驗結果為準。','Illustrative rates. Settlement uses verified time.')}</small>}
    {r.sourceId && <small>{t('关联工单','關聯工單','Incident')} · {r.sourceId}</small>}
    {r.period && <small>{t('入账月份','入帳月份','Posting period')} · {r.period}</small>}
  </div>
}

function Application({data,locale,actor,busy,run,sourceId,shared}:Props) {
  const t=translator(locale), w=copy(locale), l=labels(locale)
  const modes:Mode[] = []
  if(data.canApply) modes.push('PLAN','EMERGENCY')
  if(data.members.length) modes.push('BATCH')
  const [mode,change]=useState<Mode>(sourceId && data.canApply?'EMERGENCY':modes[0])
  const [source,setSource]=useState(sourceId || data.sources[0]?.id || '')
  const incident=data.sources.find(s=>s.id===source)
  const [reason,setReason]=useState('')
  const [seats,assign]=useState<string[]>([])
  const tomorrow=new Date(Date.parse(data.today+'T00:00:00Z')+DAY_MS).toISOString().slice(0,10)
  const [from,setStart]=useState(tomorrow+'T19:00')
  const [to,setEnd]=useState(tomorrow+'T20:00')
  const [review,check]=useState(false)
  const emergency=mode==='EMERGENCY', batch=mode==='BATCH'
  const start=emergency?incident?.start:from && from+':00+08:00'
  const end=emergency?incident?.end:to && to+':00+08:00'
  const minutes=start && end?(Date.parse(end)-Date.parse(start))/60000:0
  const chosen=data.members.filter(m=>seats.includes(m.id))
  const eligible=modes.includes(mode) && minutes>0 && !!reason.trim() &&
    (!batch || (seats.length>0 && seats.length<=30 && chosen.length===seats.length))
  const route=batch||actor.role==='MANAGER'?w.DIRECTOR:
    emergency?t('经理审批 → 总管终审','經理審批 → 總管終審','Manager → Director'):
    t('直属经理审批，假日加签总管。','直屬經理審批，假日加簽總管。','Manager review. Holidays require director approval too.')

  async function submit(){
    if(!eligible||busy||!start||!end)return
    const payload={mode,start,end,reason:reason.trim(),...(emergency?{sourceId:source}:{}),...(batch?{seats}:{})}
    if(await run('overtime.apply',payload)){
      check(false);setReason('');assign([])
    }
  }

  return <><form className="panel stack ot-form" onSubmit={e=>{e.preventDefault();if(eligible&&!busy)check(true)}}>
    <div className="ot-line">
      <h2 className="section-title"><Timer size={19}/>{t('加班申请','加班申請','Request overtime')}</h2>
      <small>{dept(locale,actor.deptName)} · {actor.name}</small>
    </div>
    <div className="ot-modes" role="group" aria-label={t('申请类型','申請類型','Request type')}>
      {modes.map(m=><button type="button" key={m} data-mode={m} disabled={busy} aria-pressed={mode===m} onClick={()=>change(m)}>{w[m]}</button>)}
    </div>
    {emergency && <label className="field">{t('本人参与的 P0 工单','本人參與的 P0 工單','My P0 incidents')}
      <select name="sourceId" required value={incident?.id??''} onChange={e=>setSource(e.target.value)} disabled={busy||!data.sources.length}>
        {!incident&&<option value="">{data.sources.length?t('请选择工单','請選擇工單','Select incident'):
          t('当前任职暂无可补报工单','目前任職尚無可補報工單','No eligible incidents for this assignment')}</option>}
        {data.sources.map(s=><option key={s.id} value={s.id}>{range(s.start,s.end)} · {s.label}</option>)}
      </select>
      <small>{t('按工单参与记录带入时间，结束后 72 小时内补报。','依工單參與紀錄帶入時間，結束後 72 小時內補報。','Times come from your participation record. File within 72 hours of completion.')}</small>
    </label>}
    {batch&&<fieldset className="ot-members" disabled={busy}>
      <legend>{t('直属成员','直屬成員','Direct reports')} · {chosen.length}/30</legend>
      {data.members.map(m=><label key={m.id}><input type="checkbox" name="seats" value={m.id}
        disabled={!seats.includes(m.id)&&seats.length>=30} checked={seats.includes(m.id)}
        onChange={e=>assign(e.target.checked?[...seats,m.id]:seats.filter(id=>id!==m.id))}/>{m.name}</label>)}
    </fieldset>}
    <div className="ot-dates">
      <label className="field">{t('开始','開始','Start')} · UTC+8
        <input name="start" required type="datetime-local" step={60} disabled={busy} readOnly={emergency}
          value={emergency?(incident?local(incident.start):''):from} onChange={e=>setStart(e.target.value)}/></label>
      <label className="field">{t('结束','結束','End')} · UTC+8
        <input name="end" required type="datetime-local" step={60} disabled={busy} readOnly={emergency}
          value={emergency?(incident?local(incident.end):''):to} onChange={e=>setEnd(e.target.value)}/></label>
    </div>
    <label className="field"><span className="ot-line">{t('加班事由','加班事由','Reason')}<small>{reason.length} / 500</small></span>
      <textarea name="reason" rows={3} required disabled={busy} maxLength={500} value={reason}
        placeholder={emergency?t('说明应急处置工作','說明緊急處理工作','Describe your incident response'):t('说明任务和预期成果','說明任務和預期成果','Describe the work and expected result')}
        onChange={e=>setReason(e.target.value)}/>
    </label>
    <div className="ot-note">
      <div className="ot-line"><strong>{minutes>0?duration(minutes,locale):t('请选择有效时段','請選擇有效時段','Select a valid period')}</strong>
        <span>{route}</span></div>
      {batch&&<small>{t('整批校验，逐人审批。','整批驗證，逐人審批。','The batch is checked together. Each person has a separate approval.')}</small>}
      {shared && !batch&&<small>{t('成本归当前部门。跨岗合并核算工时，其他部门看不到事由。','成本歸目前部門。跨崗合併核算工時，其他部門無法查看事由。','Cost goes to this department. Limits span your assignments. The reason remains private to this one.')}</small>}
    </div>
    <button className="primary" disabled={busy||!eligible}>{t('提交加班申请','提交加班申請','Submit overtime')}<ArrowRight size={17}/></button>
    </form>
    {review&&<Modal title={t('确认加班申请','確認加班申請','Confirm request')} label={l.close} close={()=>{if(!busy)check(false)}}>
      <div className="ot-facts">
        <strong>{w[mode]} · {dept(locale,actor.deptName)}</strong>
        <span>{batch?chosen.map(c=>c.name).join('、'):actor.name}</span>
        {start&&end&&<span>{range(start,end)} · UTC+8</span>}
        {incident&&emergency&&<small>{incident.label} · {incident.id}</small>}
        <p className="ot-reason">{reason}</p>
        <div className="ot-note">{duration(minutes,locale)} · {route}</div>
      </div>
      <div className="actions">
        <button type="button" className="secondary" disabled={busy} onClick={()=>check(false)}>{l.cancel}</button>
        <button type="button" className="primary" disabled={busy||!eligible} onClick={submit}>{w.confirm}</button>
      </div>
    </Modal>}
  </>
}


function available(r:OvertimeRecord):Action[] {
  const list:Action[]=[]
  if(r.canVerify)list.push('verify')
  if(r.canReview){
    if(r.verifiedMinutes>0)list.push('ACCEPT')
    list.push('VOID')
  }
  if(r.canSettle){
    if(r.canComp)list.push('COMP')
    if(r.canPay)list.push('PAY')
  }
  return list
}

export default function OvertimePanel(props:Props){
  const {locale,actor,busy,run,tasks,openTask,data,alerts=[],onComp}=props
  const w=copy(locale), t=translator(locale), l=labels(locale)
  const hr=actor.role==='HR', showForm=data.canApply||data.members.length>0
  const [filter,changeFilter]=useState('ALL')
  const [selected,select]=useState('')
  const [prompt,ask]=useState<Open|null>(null)
  const [note,write]=useState('')
  const approvals=new Map(tasks.filter(a=>a.kind==='OVERTIME').map(a=>[a.id,a]))
  const actionable=(r:OvertimeRecord)=>!!available(r).length||!!approvals.get(r.id)?.canDecide
  const visible=data.records.filter(r=>filter==='ALL'||(filter==='TODO'?actionable(r):filter===r.stage))
  const active=visible.find(r=>r.id===selected)??visible[0]
  const task=active&&approvals.get(active.id)
  const current=prompt&&prompt.kind!=='close'?data.records.find(r=>r.id===prompt.id):undefined
  const valid=!!prompt&&(prompt.kind==='close'?data.canClose&&prompt.period===data.openPeriod:
    !!current&&available(current).includes(prompt.kind))
  const review=prompt?.kind==='ACCEPT'||prompt?.kind==='VOID'
  const explanation={
    verify:t('重新读取打卡记录，按与批准时段重合的部分计时。异常需人事复核。','重新讀取打卡紀錄，按與核准時段重疊的部分計時。異常須人事覆核。','Check attendance against approved hours. Exceptions go to HR.'),
    ACCEPT:t('仅认可已核验的有效工时，后续由员工结算。','僅認可已核驗的有效工時，後續由員工結算。','Only verified time will be eligible for settlement.'),
    VOID:t('本单停止结算，保留工时证据及复核意见。','本單停止結算，保留工時證據及覆核意見。','Stop settlement and retain attendance evidence and the review note.'),
    COMP:t('确认后有效工时入账至独立调休余额，不能再次计薪。','確認後有效工時入帳至獨立補休餘額，無法再次計薪。','Credit verified time to your time-off balance. It cannot also be paid.'),
    PAY:t('锁定工时用于后续薪资核算，不再转调休。试点不会实际发薪。','鎖定工時供後續薪資核算，不再轉補休。試點不會實際發薪。','Reserve time for payroll only. This pilot does not issue payments.'),
    close:t('关闭后不可回写。逾期结算记入开放账期，保留原工作日期。','關閉後無法回寫。逾期結算記入開放帳期，保留原工作日期。','The closed period cannot be changed. Late entries post to the open period with the original work date.')
  }
  async function confirm(){
    if(!prompt||!valid||busy||(review&&!note.trim()))return
    const p=prompt
    const ok=await (p.kind==='close'?run('overtime.close',{period:p.period}):
      p.kind==='verify'?run('overtime.verify',{id:p.id}):
      review?run('overtime.review',{id:p.id,decision:p.kind,reason:note.trim()}):
      run('overtime.settle',{id:p.id,destination:p.kind}))
    if(ok){ask(null);write('')}
  }

  return <div className="ot-root stack">
    {hr?<div className="ot-note row"><LockKeyhole size={18}/>{t('复核仅展示必要的工时和异常信息。','覆核僅顯示必要的工時和異常資訊。','HR sees only the time and exception details needed for review.')}</div>:
      <section className="panel ot-overview">
        <div><span><Clock3 size={16}/>{t('本月累计占用','本月累計占用','Reserved this month')}</span>
          {data.monthCap>0?<><strong>{duration(data.monthMinutes,locale)} <small>/ {duration(data.monthCap,locale)}</small></strong>
            <progress max={data.monthCap} value={Math.min(data.monthCap,data.monthMinutes)} aria-label={t('月上限','月上限','Monthly limit')}/></>:<strong>—</strong>}
        </div>
        <div><span><FileCheck2 size={16}/>{w.comp}</span><strong>{duration(data.compMinutes,locale)}</strong>
          {onComp&&<button className="text-button" onClick={onComp}>{l.comp}<ChevronRight size={16}/></button>}</div>
        <div><span><CalendarDays size={16}/>{t('开放账期','開放帳期','Open period')}</span><strong>{data.openPeriod}</strong>
          {data.canClose?<button data-ot-action="close" className="text-button" disabled={busy}
            onClick={()=>ask({kind:'close',period:data.openPeriod})}>{w.actions.close}<ChevronRight size={16}/></button>:
            <small>{data.zone}</small>}</div>
      </section>}
    {!!alerts.length&&<section className="ot-alerts">
      <strong><AlertTriangle size={16}/> {t('工时预警','工時預警','Time limit alerts')}</strong>
      {alerts.map((a,i)=><div key={i}>{a.name} · {dept(locale,a.deptName)} · {a.flags.map(f=>flagText(f,locale)).join(' / ')}</div>)}
    </section>}
    <div className={showForm?'ot-grid':'stack'}>
      {showForm&&<Application {...props}/>}
      <section className="panel stack ot-log">
        <div className="ot-line">
          <h2 className="section-title"><ClipboardCheck size={19}/>{hr?w.REVIEW:t('加班记录','加班紀錄','Overtime requests')} · {visible.length}</h2>
          {!hr&&<select name="otStage" aria-label={l.progress} value={filter} onChange={e=>changeFilter(e.target.value)}>
            <option value="ALL">{l.all}</option>
            <option value="TODO">{t('待我处理','待我處理','My actions')} · {data.records.filter(actionable).length}</option>
            {([...new Set(data.records.map(r=>r.stage))] as Stage[]).map(k=><option key={k} value={k}>{w[k]}</option>)}
          </select>}
        </div>
        {!active?<div className="empty">{l.empty}</div>:<>
          <div className="ot-rows">
            {visible.map(r=><button key={r.id} data-ot={r.id} aria-pressed={active.id===r.id}
              onClick={()=>select(r.id)} className="ot-line">
              <span><strong>{r.name}{r.reason&&' · '+r.reason}</strong>
                <small>{range(r.start,r.end)} · {duration(r.requestedMinutes,locale)}</small></span>
              <span className="ot-status" data-state={r.stage}>{stage(r,locale)}</span>
            </button>)}
          </div>
          <article className="ot-detail stack" data-ot-detail={active.id}>
            <div className="ot-line"><strong>{active.name} · {dept(locale,active.deptName)}</strong><small>{active.id}</small></div>
            {active.reason&&<p className="ot-reason">{active.reason}</p>}
            <OvertimeFacts record={active} locale={locale} zone={data.zone}/>
            {active.stage==='WAIT_VERIFY'&&!active.canVerify&&<small>{t('结束后系统按打卡记录核验。','結束後系統依打卡紀錄核驗。','Attendance will be verified after the shift.')}</small>}
            {active.stage==='PAY'&&<div className="ot-note">{t('已生成计薪输入，试点不发薪。','已產生計薪輸入，試點不發薪。','Payroll input recorded. No payment is made in this pilot.')}</div>}
            <div className="row">
              {task&&(task.canDecide||task.canWithdraw)&&<button className="secondary" disabled={busy} onClick={()=>openTask(task)}>
                {task.canDecide?l.todo:l.withdraw}<ChevronRight size={16}/></button>}
              {available(active).map(kind=><button key={kind} data-ot-action={kind} className={kind==='VOID'?'secondary danger':kind==='PAY'?'secondary':'primary'}
                disabled={busy} onClick={()=>{ask({kind,id:active.id});write('')}}>{w.actions[kind]}</button>)}
            </div>
          </article>
        </>}
      </section>
    </div>
    <small className="muted">{t('本地试点仅用模拟排班、打卡与额度。正式规则须由属地人事和法务确认。','本機試點僅用模擬排班、打卡及額度。正式規則須由當地人事與法務確認。','Local pilot with sample schedules, punches and limits. Local HR and legal review are required before rollout.')}</small>
    {prompt&&<Modal title={w.actions[prompt.kind]} label={l.close} close={()=>{if(!busy)ask(null)}}>
      {prompt.kind==='close'&&<strong>{prompt.period} · {data.zone}</strong>}
      {current&&<><strong>{current.name} · {dept(locale,current.deptName)}</strong><OvertimeFacts record={current} locale={locale} zone={data.zone}/></>}
      <div className="ot-note">{valid?explanation[prompt.kind]:t('状态已变化，请重新选择记录。','狀態已變更，請重新選擇紀錄。','Status changed. Select the record again.')}</div>
      {review&&valid&&<label className="field">{t('复核意见','覆核意見','Review note')}
        <textarea name="reason" maxLength={500} rows={3} disabled={busy} required value={note} onChange={e=>write(e.target.value)}/></label>}
      <div className="actions">
        <button className="secondary" disabled={busy} onClick={()=>ask(null)}>{l.cancel}</button>
        <button className="primary" disabled={busy||!valid||(review&&!note.trim())} onClick={confirm}>{w.confirm}</button>
      </div>
    </Modal>}
  </div>
}
