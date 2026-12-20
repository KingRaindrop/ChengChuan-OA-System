import {useState,useEffect} from 'react'
import { CalendarCheck2, CalendarDays, ChevronRight, Clock3, Fingerprint, FolderClosed, Headset, Mail, ReceiptText, ShoppingBag, Sun, Moon, Sunset, LogOut, CheckCheck, type LucideIcon } from 'lucide-react'
import type { Snapshot } from './api'
import type { Locale,PanelProps,Task } from './shared'
import {formatDate,hhmm,labels,translator,type Page} from './labels'
import { Inbox } from './Tasks'
import { Schedule } from './Schedule'
import {Face} from './ui'

type Props={data:Snapshot;locale:Locale;run:PanelProps['run'];busy:boolean;go:(page:Page,source?:string)=>void;openTask:(task:Task)=>void}
const shortcuts:[Page,LucideIcon,string][]=[
  ['leave',CalendarDays,'blue'],['expense',ReceiptText,'green'],['purchase',ShoppingBag,'orange'],
  ['mail',Mail,'purple'],['docs',FolderClosed,'cyan'],['ticket',Headset,'rose']
]
function Attendance({data,locale,run,busy,go}:Props){
  const [now,setNow]=useState(new Date(data.serverTime))
  useEffect(()=>{
    const diff=Date.parse(data.serverTime)-Date.now()
    const timer=setInterval(()=>setNow(new Date(Date.now()+diff)),1000)
    return ()=>clearInterval(timer)
  },[data.serverTime])
  const t=translator(locale)
  const {status,inAt,outAt}=data.time.today
  const text={OFF:t('未签到','未簽到','Not checked in'),ON:t('已签到','已簽到','On duty'),LEAVE:t('休假中','休假中','On leave'),DONE:t('已签退','已簽退','Checked out')}
  const canPunch=status==='OFF'||status==='ON'
  const time=formatDate(now,locale,{hour:'2-digit',minute:'2-digit',second:'2-digit',hourCycle:'h23'})
  return <section className="panel attendance">
    <div className="between">
      <button className="section-title clean" onClick={()=>go('attendance')}>{t('今日考勤','今日考勤','Attendance')} <ChevronRight size={17}/></button>
      <span className={'presence '+status}><i/>{text[status]}</span>
    </div>
    <div className="clock-row">
      <span className="digit-time">{time.slice(0,5)}<small>{time.slice(5)}</small></span>
      <span className="shift"><Clock3 size={14}/>{inAt?hhmm(inAt,locale)+' – '+(outAt?hhmm(outAt,locale):'--:--'):'09:00 – 18:00'}</span>
    </div>
    {canPunch?<button className="punch" disabled={busy} onClick={()=>run('time.punch',{direction:status==='OFF'?'IN':'OUT'})}>
      {status==='OFF'?<Fingerprint size={21}/>:<LogOut size={20}/>}{status==='OFF'?t('上班打卡','上班打卡','Check in'):t('下班打卡','下班打卡','Check out')}
    </button>:<button className="secondary" onClick={()=>go('attendance')}><CheckCheck size={20}/>{t('查看考勤记录','查看考勤紀錄','View attendance')}</button>}
  </section>
}

export function Dashboard(props:Props){
  const {locale,data,run,busy,go,openTask}=props
  const l=labels(locale),t=translator(locale)
  const h=Number(hhmm(data.serverTime,'en-US').slice(0,2))
  const period=h<6||h>=18?2:h<12?0:1
  const greeting=[t('上午好','上午好','Good morning'),t('下午好','下午好','Good afternoon'),t('晚上好','晚上好','Good evening')][period]
  const DayIcon=[Sun,Sunset,Moon][period]
  const pending=data.tasks.filter(q=>q.canDecide).length
  const unread=data.collab.unread
  const layout=data.governance?.layout??['team','schedule']
  const serviceTodos=data.governance?.entries.filter(e=>e.todo).length??0
  const names:Record<string,string>={...l,ticket:l.newTicket}
  const stats:[number,string,Page][]=[
    [pending,l.pending,'tasks'],[unread,t('未读消息','未讀訊息','Unread'),'mail'],
    [data.time.availableMinutes/480,t('年假余额（天）','年假餘額（天）','Leave days'),'leave']]
  return <div className="home-grid">
    <section className="hello">
      <h1><span>{greeting}{locale==='en-US'?', ':'，'}<span style={{whiteSpace:'nowrap'}}>{data.actor.name}</span></span><DayIcon size={27} strokeWidth={2}/></h1>
      <div className="greet-date">{formatDate(data.serverTime,locale,{dateStyle:'full'})} <span>·</span> {t('上海分部','上海分部','Shanghai')}</div>
      <div className="stats">{stats.map(([value,title,page])=><button key={page} onClick={()=>go(page==='mail'&&data.collab.messages.find(m=>m.message.unread)?.message.channel==='IM'?'im':page)}>
        <strong>{new Intl.NumberFormat(locale,{maximumFractionDigits:3}).format(value)}</strong><span>{title}</span>
      </button>)}</div>
    </section>
    <Attendance {...props}/>
    <div className="left-column stack">
      <section className="panel shortcuts">
        <div className="between"><h2 className="section-title">{t('常用应用','常用應用','Quick actions')}</h2>
          {!!data.governance?.entries.length&&<button className="more" data-open="services" onClick={()=>go('governance',serviceTodos?'TODO':'ALL')}>
            {serviceTodos?t('集团待办','集團待辦','Service tasks')+' · '+serviceTodos:l.governance}<ChevronRight size={16}/></button>}
        </div>
        <div className="shortcut-grid">{shortcuts.map(([page,Icon,color])=><button className={color} key={page} onClick={()=>go(page)}>
          <span><Icon size={25} strokeWidth={2}/></span>{names[page]}
        </button>)}</div>
      </section>
      <Inbox locale={locale} data={data} openTask={openTask} expand={()=>go('tasks')} full={false}/>
    </div>
    <div className="right-column stack">
      {layout.includes('schedule')&&<Schedule date={data.time.businessDate} items={data.calendar.items} locale={locale} run={run} busy={busy} expanded={false} onExpand={()=>go('calendar')}/>}
      {layout.includes('team')&&<section className="panel team" data-widget="team">
        <div className="between"><h2 className="section-title">{t('团队动态','團隊動態','Team')}</h2>
          <button className="more" onClick={()=>go('attendance')}>{l.all}<ChevronRight size={16}/></button>
        </div>
        {data.time.team.length?data.time.team.map(a=><div key={a.assignmentId} className="team-item"><Face name={a.name}/><span>{a.name}</span>
          <span className={'presence '+a.presence}><i/>{({
            OFF:t('待签到','待簽到','Due'),ON:t('在岗','在崗','On duty'),LEAVE:t('休假中','休假中','On leave'),
            DONE:t('已签退','已簽退','Off duty'),AFTER:t('班次结束','班次結束','Shift ended'),BREAK:t('午休','午休','Break'),BEFORE:t('班前','班前','Before shift')
          } as Record<string,string>)[a.presence]||'—'}</span></div>):
          <button className="clean team-link" onClick={()=>go('attendance')}><CalendarCheck2 size={17}/>{t('查看个人出勤与休假','查看個人出勤與休假','View my attendance')}</button>}
      </section>}
    </div>
  </div>
}
