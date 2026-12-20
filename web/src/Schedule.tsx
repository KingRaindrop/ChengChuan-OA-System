import {useState} from 'react'
import { CalendarDays, ChevronLeft, ChevronRight, MapPin, Plus, Trash2 } from 'lucide-react'
import type { PlanItem } from './api'
import type { Locale,PanelProps } from './shared'
import {formatDate,labels,translator} from './labels'
import {Modal} from './ui'

const shift=(iso:string,n:number)=>new Date(Date.parse(iso+'T00:00:00Z')+n*86400000).toISOString().slice(0,10)
export function Schedule({date,items,locale,run,busy,expanded,onExpand}:{
  date:string;items:PlanItem[];locale:Locale;run:PanelProps['run'];busy:boolean;expanded:boolean;onExpand:()=>void
}){
  const [day,setDay]=useState(date)
  const [selected,setSelected]=useState<PlanItem|'new'|null>(null)
  const first=(new Date(day+'T00:00:00Z').getUTCDay()+6)%7
  const l=labels(locale),t=translator(locale)
  const plans=items.filter(e=>e.date===day)
  const title=(e:PlanItem)=>e.source==='LEAVE'?t('已批准休假','已批准休假','Approved leave'):e.title
  const month=formatDate(day,locale,{month:'long',year:'numeric'})
  async function add(form:HTMLFormElement){
    const data=Object.fromEntries(new FormData(form))
    if(await run('calendar.add',data)){
      setDay(String(data.date)); setSelected(null)
    }
  }
  return <section className="panel schedule" data-widget={expanded?undefined:'schedule'}>
    <div className="between">
      <button className="clean section-title" onClick={onExpand}>{expanded?month:l.calendar}</button>
      <div className="controls">
        {day!==date&&<button className="text-button" onClick={()=>setDay(date)}>{l.today}</button>}
        <button className="icon-button add" title={l.add} aria-label={l.add} onClick={()=>setSelected('new')}><Plus size={20}/></button>
      </div>
    </div>
    <div className="between month">
      <label className="date-picker"><CalendarDays size={16}/>{expanded?day:month}<input type="date" aria-label={l.date} value={day} onChange={e=>{if(e.target.value)setDay(e.target.value)}}/></label>
      <div className="controls">
        <button className="icon-button" aria-label={t('上一周','上一週','Previous week')} onClick={()=>setDay(shift(day,-7))}><ChevronLeft size={17}/></button>
        <button className="icon-button" aria-label={t('下一周','下一週','Next week')} onClick={()=>setDay(shift(day,7))}><ChevronRight size={17}/></button>
      </div>
    </div>
    <div className="week">{Array.from({length:7},(_,i)=>{
      const d=shift(day,i-first)
      return <button className="day" key={d} onClick={()=>setDay(d)} aria-pressed={d===day} aria-label={d}>
        <span>{locale==='en-US'?['Mo','Tu','We','Th','Fr','Sa','Su'][i]:'一二三四五六日'[i]}</span>
        <b className={date===d?'today':''}>{Number(d.slice(-2))}</b>
        <i className={items.some(item=>item.date===d)?'event':''}/>
      </button>
    })}</div>
    <div className="events">{plans.map((item,i)=><button key={item.id} className={'event-line tone'+(item.source==='LEAVE'?2:i%3)} onClick={()=>setSelected(item)}>
      <span className="event-times">{item.start}<small>{item.end}</small></span>
      <span className="event-name"><strong>{title(item)}</strong>{item.place&&<small><MapPin size={13}/>{item.place}</small>}</span>
    </button>)}
    {!plans.length&&<button className="empty clean" onClick={()=>setSelected('new')}>{t('当天暂无日程，点击添加','當天暫無行程，點擊新增','No events. Add one')}</button>}</div>
    {selected&&<Modal title={selected==='new'?l.add:title(selected)} close={()=>setSelected(null)} label={l.close}>
      {selected==='new'?<form className="stack" onSubmit={e=>{e.preventDefault();void add(e.currentTarget)}}>
        <label className="field">{t('日程主题','行程主題','Title')}<input autoFocus required maxLength={80} name="title"/></label>
        <label className="field">{l.date}<input required type="date" name="date" defaultValue={day}/></label>
        <div className="row"><label className="field">{t('开始时间','開始時間','Start')}<input required name="start" type="time" defaultValue="10:00"/></label>
        <label className="field">{t('结束时间','結束時間','End')}<input required name="end" type="time" defaultValue="11:00"/></label></div>
        <label className="field">{t('地点（选填）','地點（選填）','Location (optional)')}<input name="place" maxLength={80}/></label>
        <div className="actions"><button type="button" className="secondary" onClick={()=>setSelected(null)}>{l.cancel}</button>
        <button type="submit" disabled={busy} className="primary">{t('保存','儲存','Save')}</button></div>
      </form>:<div className="stack"><div>{selected.date}　{selected.start} – {selected.end}</div>
        {selected.place&&<div className="row"><MapPin size={17}/>{selected.place}</div>}
        {selected.source==='PERSONAL'?<button disabled={busy} className="secondary danger" onClick={async()=>{
          if(await run('calendar.delete',{id:selected.id}))setSelected(null)
        }}><Trash2 size={16}/>{t('删除日程','刪除行程','Delete event')}</button>:<span className="muted">{t('来自审批记录，休假日程只读。','來自審批紀錄，休假行程唯讀。','Read-only event from leave approvals.')}</span>}</div>}
    </Modal>}
  </section>
}
