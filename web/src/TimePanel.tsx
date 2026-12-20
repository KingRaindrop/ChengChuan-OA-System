import { useState } from 'react'
import { CalendarDays, ChevronRight, Clock3, LogIn, LogOut, Users } from 'lucide-react'
import type { PanelProps, Task } from './shared'
import { tr } from './shared'
import './TimePanel.css'

type PunchState = 'OFF' | 'ON' | 'DONE' | 'LEAVE'
type Presence = PunchState | 'BEFORE' | 'BREAK' | 'AFTER'
type Period = 'FULL' | 'AM' | 'PM'
type Lot = {
  id: string
  validFrom: string
  expiresOn: string | null
  grantedMinutes: number
  heldMinutes: number
  usedMinutes: number
}
export type TimeData = {
  businessDate: string
  maxDate: string
  asOf: string
  today: { status: PunchState; inAt: string | null; outAt: string | null }
  presence: Presence
  team: { assignmentId: string; name: string; presence: Presence }[]
  approverCount: number
  availableMinutes: number
  heldMinutes: number
  usedMinutes: number
  lots: Lot[]
  compMinutes: number
  compHeldMinutes: number
  compUsedMinutes: number
}

const minutes = { FULL: 480, AM: 180, PM: 300 }

export default function TimePanel(props: PanelProps<TimeData>) {
  if (!props.data) return null
  return <TimeBody key={props.actor.assignmentId + props.data.businessDate + props.initial} {...props} />
}

function TimeBody({ locale, data, run, busy, tasks, openTask, initial }: PanelProps<TimeData>) {
  const view: TimeData = data
  const { today, businessDate } = view
  const t = (cn: string, tw: string, en: string) => tr(locale, cn, tw, en)
  const [date, setDate] = useState(businessDate)
  const [comp, setComp] = useState(initial === 'comp')
  const [period, setPeriod] = useState<Period>(initial === 'comp' ? 'AM' : 'FULL')
  const annualLabel = t('年假','年假','Annual leave')
  const compLabel = t('调休', locale === 'zh-HK' ? '補假' : '補休','Time off in lieu')
  const [expanded, setExpanded] = useState(false)
  const localTime = new Intl.DateTimeFormat(locale, {
    hour: '2-digit', minute: '2-digit', hourCycle: 'h23', timeZone: 'Asia/Shanghai',
  })
  const time = (value: string | null) => value ? localTime.format(new Date(value)) : '—'
  const duration = (value: number) => {
    const hours = Math.floor(value / 60)
    const remainder = value % 60
    return (hours || !remainder ? hours + t(' 小时', ' 小時', ' h') : '') +
      (remainder ? ' ' + remainder + t(' 分', ' 分', ' min') : '')
  }
  const presence: Record<Presence, string> = {
    OFF: t('待签到', '待簽到', 'Awaiting check-in'),
    ON: t('在岗', '在崗', 'On duty'),
    DONE: t('已签退', '已簽退', 'Checked out'),
    LEAVE: t('请假中', '請假中', 'On leave'),
    BEFORE: t('未到班次', '未到班次', 'Before shift'),
    BREAK: t('午休中', '午休中', 'Lunch break'),
    AFTER: t('班次已结束', '班次已結束', 'Shift ended'),
  }
  const status: Record<Task['status'], string> = {
    PENDING: t('审批中', '審批中', 'Pending'),
    APPROVED: t('已通过', '已通過', 'Approved'),
    REJECTED: t('已驳回', '已駁回', 'Rejected'),
    WITHDRAWN: t('已撤回', '已撤回', 'Withdrawn'),
  }
  const periods: { key: Period; title: string; range: string }[] = [
    { key: 'FULL', title: t('全天', '全天', 'Full day'), range: '09:00–18:00' },
    { key: 'AM', title: t('上午', '上午', 'Morning'), range: '09:00–12:00' },
    { key: 'PM', title: t('下午', '下午', 'Afternoon'), range: '13:00–18:00' },
  ]
  const validDate = date >= businessDate && date <= view.maxDate
  const available = (lot: Lot) => lot.grantedMinutes - lot.heldMinutes - lot.usedMinutes
  const eligible = view.lots.filter(l => date >= l.validFrom && (!l.expiresOn || date <= l.expiresOn))
  const eligibleMinutes = comp ? view.compMinutes : eligible.reduce((sum, lot) => sum + available(lot), 0)
  const canApply = validDate && eligibleMinutes >= minutes[period] && view.approverCount > 0
  const leaveTasks = tasks.filter(task => task.kind === 'LEAVE')
  const canPunch = today.status === 'OFF' || today.status === 'ON'
  const isCheckIn = today.status === 'OFF'
  const attendance = (
    <section className="panel time-card" aria-labelledby="time-attendance">
      <div className="time-head">
        <h2 id="time-attendance" className="section-title"><Clock3 size={19} aria-hidden />{t('今日考勤', '今日考勤', 'Attendance')}</h2>
        <span className="pill">{presence[view.presence]}</span>
      </div>
      <p className="time-note">{businessDate} · 09:00–18:00 · {t('上海时间', '上海時間', 'Shanghai time')}</p>
      <div className="time-metrics">
        <div><span>{t('签到', '簽到', 'Check-in')}</span><strong>{time(today.inAt)}</strong></div>
        <div><span>{t('签退', '簽退', 'Check-out')}</span><strong>{time(today.outAt)}</strong></div>
      </div>
      {canPunch && <button type="button" className="primary time-action" disabled={busy}
        onClick={() => run('time.punch', { direction: isCheckIn ? 'IN' : 'OUT' })}>
        {isCheckIn ? <LogIn size={17} aria-hidden /> : <LogOut size={17} aria-hidden />}
        {isCheckIn ? t('上班签到', '上班簽到', 'Check in') : t('下班签退', '下班簽退', 'Check out')}
      </button>}
      <p className="time-note" role="status">
        {today.status === 'LEAVE'
          ? t('该时段已准假，无需打卡。', '該時段已准假，無需打卡。', 'No punch needed during approved leave.')
          : today.status === 'DONE'
            ? t('本班次打卡已完成。', '本班次打卡已完成。', 'Both punches are recorded for this shift.')
            : t('每班签到和签退各一次，兼岗无需重复。', '每班簽到和簽退各一次，兼崗無需重複。', 'One check-in and one check-out per shift across all roles.')}
      </p>
      {view.team.length > 0 && <div className="time-team">
        <h3><Users size={17} aria-hidden />{t('直属成员', '直屬成員', 'Direct reports')}</h3>
        {view.team.map(member => <div key={member.assignmentId} className="time-head">
          <span>{member.name}</span>
          <span className="time-state" data-state={member.presence}>{presence[member.presence]}</span>
        </div>)}
      </div>}
      <small className="time-stamp">{t('数据截至', '資料截至', 'As of')} {time(view.asOf)} UTC+8</small>
    </section>
  )
  const leave = (
    <section className="panel time-card" aria-labelledby="time-leave">
      <div className="time-head">
        <h2 id="time-leave" className="section-title"><CalendarDays size={19} aria-hidden />{t('请假申请', '請假申請', 'Request leave')}</h2>
      </div>
      <table className="time-ledgers">
        <thead><tr><th>{t('假别','假別','Type')}</th><th>{t('今日可用','今日可用','Available')}</th>
          <th>{t('已冻结','已凍結','On hold')}</th><th>{t('已核销','已核銷','Used')}</th></tr></thead>
        <tbody>
          <tr data-balance="ANNUAL"><th scope="row">{annualLabel}</th>
            <td>{duration(view.availableMinutes)}</td><td>{duration(view.heldMinutes)}</td><td>{duration(view.usedMinutes)}</td></tr>
          <tr data-balance="COMP"><th scope="row">{compLabel}</th>
            <td>{duration(view.compMinutes)}</td><td>{duration(view.compHeldMinutes)}</td><td>{duration(view.compUsedMinutes)}</td></tr>
        </tbody>
      </table>
      {view.approverCount === 0
        ? <p className="time-note">{t('尚未配置独立审批人，请联系管理员。', '尚未配置獨立審批人，請聯絡管理員。', 'Ask an administrator to assign an independent reviewer.')}</p>
        : <form className="time-form" onSubmit={async e => {
          e.preventDefault()
          if (!busy && canApply && await run('time.apply', { date, period, ...(comp ? { kind:'COMP' } : {}) })) setExpanded(false)
        }}>
          <label className="field">{t('使用额度','使用額度','Leave balance')}
            <select name="leaveKind" value={comp ? 'COMP' : 'ANNUAL'} disabled={busy} onChange={e => {
              const next = e.target.value === 'COMP'
              setComp(next)
              setPeriod(next ? 'AM' : 'FULL')
            }}>
              <option value="ANNUAL">{annualLabel}</option><option value="COMP">{compLabel}</option>
            </select>
          </label>
          <label className="field">{t('休假日期', '休假日期', 'Leave date')}
            <input type="date" required min={businessDate} max={view.maxDate} value={date}
              onChange={e => setDate(e.target.value)} disabled={busy} />
          </label>
          <fieldset className="time-periods" disabled={busy}>
            <legend>{t('时段', '時段', 'Period')}</legend>
            {periods.map(option => <label key={option.key}>
              <input type="radio" name="time-segment" value={option.key} checked={period === option.key}
                onChange={() => setPeriod(option.key)} />
              <span>{option.title}<small>{option.range}</small></span>
            </label>)}
          </fieldset>
          <div className="time-note" aria-live="polite">
            {validDate && <div>{comp ? t('今日可用','今日可用','Available today') : t('当日可用', '當日可用', 'Available on this date')} {duration(eligibleMinutes)}
              {' · '}{t('申请', '申請', 'Requested')} {duration(minutes[period])}</div>}
            {validDate && eligibleMinutes < minutes[period] &&
              <strong className="time-warning">{t('所选日期额度不足。', '所選日期額度不足。', 'Insufficient balance for this date.')}</strong>}
            {comp && <div>{t('按休假日复核调休批次，不足时不会自动扣年假。','依休假日覆核補休批次，不足時不會自動扣年假。','Eligibility is rechecked for the leave date. Annual leave will not be used to cover a shortfall.')}</div>}
            <div>{view.approverCount > 1
              ? t('两位经理会签，额度只冻结一次。', '兩位經理會簽，額度只凍結一次。', 'Both managers must approve. Your balance is held once.')
              : t('提交即冻结，直属上级批准后核销。', '提交即凍結，直屬上級批准後核銷。', 'Leave is held on submission and charged upon approval.')}</div>
          </div>
          <button type="submit" className="primary time-action" disabled={busy || !canApply}>
            {comp ? t('提交调休申请','提交補休申請','Submit time off in lieu') : t('提交请假申请', '提交請假申請', 'Submit request')}
          </button>
        </form>}
      <details className="time-lots">
        <summary>{t('查看年假批次与到期日', '查看年假批次與到期日', 'Annual leave by expiry date')}</summary>
        {view.lots.map(lot => <div key={lot.id} className="time-head">
          <span>{lot.expiresOn ?? t('长期有效', '長期有效', 'No expiry')}</span>
          <span>{lot.expiresOn && lot.expiresOn < businessDate
            ? t('已到期', '已到期', 'Expired') : duration(available(lot))}</span>
        </div>)}
        <p className="time-note">{t('按使用日选取有效批次，先到期先扣。', '按使用日選取有效批次，先到期先扣。', 'The earliest expiring balance valid on the leave date is used first.')}</p>
      </details>
    </section>
  )
  return <div className="time-panel">
    <div className="time-grid">
      {initial === 'leave' || initial === 'comp' ? leave : attendance}
      {initial === 'leave' || initial === 'comp' ? attendance : leave}
    </div>
    <section className="panel time-card" aria-labelledby="time-requests">
      <h2 id="time-requests" className="section-title">{t('请假记录与审批', '請假紀錄與審批', 'Leave requests and approvals')}</h2>
      {leaveTasks.length === 0 && <div className="empty">{t('暂无请假记录', '暫無請假紀錄', 'No leave requests yet')}</div>}
      <div>
        {leaveTasks.slice(0, expanded ? undefined : 5).map(task =>
          <button type="button" className="time-task" key={task.id} onClick={() => openTask(task)}>
            <span><strong>{task.applicant} · {task.title === '调休申请' ? compLabel : annualLabel}</strong><small>{task.summary}</small></span>
            <span className="time-state" data-state={task.status}>
              {task.canDecide ? t('待我审批', '待我審批', 'Review') : status[task.status]} · {task.progress}
            </span>
            <ChevronRight size={17} aria-hidden />
          </button>)}
      </div>
      {leaveTasks.length > 5 && <button type="button" className="secondary" aria-expanded={expanded}
        onClick={() => setExpanded(!expanded)}>
        {expanded ? t('收起', '收起', 'Show less') : t('查看全部', '查看全部', 'Show all')}
      </button>}
    </section>
  </div>
}
