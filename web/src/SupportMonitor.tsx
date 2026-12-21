import { useEffect, useId, useRef, useState } from 'react'
import { Activity, BellRing, Check, CircleCheck, Copy, Inbox, RefreshCw, Search } from 'lucide-react'
import { translator } from './labels'
import { Fault, request, token } from './api'
import type { Locale } from './shared'
import './SupportMonitor.css'

export type MonitorData = {
  windowMinutes: number
  generatedAt: string
  total: number
  alerts: number
  groups: {
    area: string; code: string; status: number; count: number; lastSeen: string; alert: boolean
  }[]
  reports: {
    requestId: string; code: string; area: string; status: number; incidentId: string
    state: string; source: 'SERVER' | 'CLIENT'; createdAt: string
  }[]
}

type Props = {
  data: MonitorData | null
  locale: Locale
  loading: boolean
  unavailable: boolean
  paused?: boolean
  refresh: () => void
}

// Incomplete monitoring responses must not take down the service desk itself.
function validSnapshot(value: MonitorData): boolean {
  const event = (row: {area:string; code:string; status:number}) =>
    typeof row?.area === 'string' && typeof row.code === 'string' && Number.isInteger(row.status)
  return Number.isInteger(value.windowMinutes) && Number.isInteger(value.total) && Number.isInteger(value.alerts)
    && typeof value.generatedAt === 'string'
    && Array.isArray(value.groups) && value.groups.every(g => event(g) && Number.isInteger(g.count)
      && typeof g.alert === 'boolean' && typeof g.lastSeen === 'string')
    && Array.isArray(value.reports) && value.reports.every(r => event(r) && typeof r.requestId === 'string'
      && typeof r.incidentId === 'string' && typeof r.state === 'string' && typeof r.createdAt === 'string'
      && (r.source === 'CLIENT' || r.source === 'SERVER'))
}

export function LiveSupportMonitor({locale, onSessionExpired}: {
  locale: Locale
  onSessionExpired?: (fault: Fault) => void
}) {
  const [data, setData] = useState<MonitorData | null>(null)
  const [loading, setLoading] = useState(true)
  const [failure, setFailure] = useState<'offline' | 'paused' | null>(null)
  const [retry, setRetry] = useState(0)
  const expired = useRef(onSessionExpired)
  useEffect(() => { expired.current = onSessionExpired }, [onSessionExpired])

  useEffect(() => {
    const session = token()
    let active = true
    let pending = false
    const current = () => active && token() === session
    async function load() {
      if (!current() || pending || document.hidden) return
      pending = true
      setLoading(true)
      try {
        const snapshot = await request<MonitorData>('support/monitor')
        if (!current()) return
        if (!validSnapshot(snapshot)) throw new Error('INCOMPLETE_RESPONSE')
        setData(snapshot)
        setFailure(null)
      } catch (fault) {
        if (!current()) return
        setData(null)
        if (fault instanceof Fault && (fault.status === 401 || fault.status === 403)) {
          setFailure('paused')
          stop()
          if (fault.status === 401) expired.current?.(fault)
        } else setFailure('offline')
      } finally {
        pending = false
        if (current()) setLoading(false)
      }
    }
    const timer = window.setInterval(load, 10_000)
    document.addEventListener('visibilitychange', load)
    function stop() {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', load)
    }
    void load()
    return () => { active = false; stop() }
  }, [retry])

  return <SupportMonitor data={data} locale={locale} loading={loading} unavailable={failure !== null}
    paused={failure === 'paused'} refresh={() => setRetry(n => n + 1)}/>
}

function Reference({label, value, locale}: {label:string; value:string; locale:Locale}) {
  const t = translator(locale)
  const text = useRef<HTMLElement>(null)
  const [result, setResult] = useState<'copied'|'manual'|null>(null)
  useEffect(() => {
    if (!result) return
    const timer = window.setTimeout(() => setResult(null), result === 'copied' ? 2500 : 7000)
    return () => window.clearTimeout(timer)
  }, [result])
  async function copy() {
    try {
      await navigator.clipboard.writeText(value)
      setResult('copied')
    } catch {
      // Clipboard access can be disabled in a managed browser. The ID remains selectable.
      if (text.current) window.getSelection()?.selectAllChildren(text.current)
      setResult('manual')
    }
  }
  const copyLabel = t('复制', '複製', 'Copy ') + label
  return <div className="sm-reference">
    <span>{label}</span>
    <code ref={text} dir="ltr">{value}</code>
    <button type="button" className="icon-button" aria-label={copyLabel} title={copyLabel} onClick={copy}>
      {result === 'copied' ? <Check size={16}/> : <Copy size={16}/>}
    </button>
    <span className="sm-copy-status" role="status">{result === 'copied'
      ? t('已复制','已複製','Copied')
      : result === 'manual' && t('请手动复制编号','請手動複製編號','Copy the selected ID manually')}</span>
  </div>
}

export function SupportMonitor({data, locale, loading, unavailable, paused, refresh}: Props) {
  const title = useId()
  const t = translator(locale)
  const [query, setQuery] = useState('')
  const time = new Intl.DateTimeFormat(locale, {
    timeZone:'Asia/Shanghai', hourCycle:'h23', hour:'2-digit', minute:'2-digit', second:'2-digit'
  })
  const reportTime = new Intl.DateTimeFormat(locale, {
    timeZone:'Asia/Shanghai', dateStyle:'short', timeStyle:'medium', hourCycle:'h23'
  })
  const stamp = (date:string, format = time) => Number.isFinite(Date.parse(date))
    ? <time dateTime={date}>{format.format(new Date(date))}</time> : '—'
  const number = new Intl.NumberFormat(locale)
  const areas: Record<string,string> = {
    WORKSPACE: t('工作台','工作臺','Workspace'), TIME: t('考勤休假','考勤休假','Attendance'),
    FINANCE: t('费用采购','費用採購','Finance'), COLLAB: t('沟通协作','溝通協作','Collaboration'),
    SEAL: t('印控','印控','Seals'), GOVERNANCE: t('集团服务','集團服務','Group services'),
    SESSION: t('会话','工作階段','Session'), SYSTEM: t('系统','系統','System'),
    CLIENT: t('客户端','用戶端','Client')
  }
  const states: Record<string,string> = {
    OPEN: t('已受理','已受理','Received'), PROCESSING: t('处理中','處理中','In progress'),
    RESOLVED: t('已恢复','已恢復','Restored')
  }
  const key = query.trim().toLowerCase()
  const reports = data?.reports.filter(r =>
    [r.requestId, r.incidentId, r.code].some(s => s.toLowerCase().includes(key))) ?? []
  const groups = data ? [...data.groups].sort((a,b) => Number(b.alert)-Number(a.alert) || b.count-a.count) : []
  const search = t('搜索错误编号、主工单号或错误码','搜尋錯誤編號、主工單號或錯誤碼','Find error ID, incident ID or code')
  const refreshLabel = t('刷新监控','重新整理監控','Refresh monitor')
  const http = (code:number) => code > 0 ? 'HTTP ' + code : t('无响应','無回應','No response')
  return <section className="support-monitor panel stack" aria-labelledby={title}>
    <div className="sm-head">
      <span className="sm-symbol"><Activity aria-hidden="true" size={22}/></span>
      <div>
        <h2 className="section-title" id={title}>{t('IT 值班监控','IT 值班監控','IT service monitor')}</h2>
        {data && !unavailable && <p className="muted">
          {t('页面可见时每 10 秒刷新','頁面可見時每 10 秒重新整理','Refreshes every 10 s while visible')}
          {' · '}{t('更新于 ','更新於 ','Updated ')}{stamp(data.generatedAt)} UTC+8
        </p>}
      </div>
      <button type="button" className="icon-button" title={refreshLabel} aria-label={refreshLabel}
        disabled={loading} onClick={refresh}><RefreshCw size={18}/></button>
    </div>
    {unavailable ? <p className="sm-offline" role="status">
      {paused ? t('监控权限验证失败，已暂停自动刷新。请确认当前任职权限后手动刷新。',
        '監控權限驗證失敗，已暫停自動重新整理。請確認目前任職權限後手動重新整理。',
        'Monitoring access denied. Automatic updates paused. Check your assignment, then refresh manually.')
        : t('暂时无法获取监控数据，请稍后刷新。','暫時無法取得監控資料，請稍後重新整理。','Monitoring data is unavailable. Refresh in a moment.')}
    </p> : !data ? <p className="muted" role="status">
      {t('正在读取监控数据…','正在讀取監控資料…','Loading monitoring data…')}
    </p> : <>
      <dl className="sm-stats">
        <div><dt>{t('异常次数','異常次數','Events')}</dt><dd>{number.format(data.total)}</dd></div>
        <div className={data.alerts ? 'sm-danger' : ''} aria-live="polite" aria-atomic="true">
          <dt><BellRing size={14} aria-hidden="true"/>{t('告警组','告警組','Alert groups')}</dt>
          <dd>{number.format(data.alerts)}</dd>
        </div>
        <div><dt>{t('诊断报告','診斷報告','Reports')}</dt><dd>{number.format(data.reports.length)}</dd></div>
      </dl>
      <div className="sm-columns">
        <div>
          <h3>{t('异常分组 · 最近 ','異常分組 · 最近 ','Grouped events · last ')}{data.windowMinutes}{t(' 分钟',' 分鐘',' min')}</h3>
          <p className="sm-rules">{t(
            '5xx 或 SEAL_AUDIT 单次告警。同组 403 达 5 次、客户端自报达 3 次告警。其他异常仅统计。',
            '5xx 或 SEAL_AUDIT 單次告警。同組 403 達 5 次、用戶端自行回報達 3 次告警。其他異常僅統計。',
            'Alerts per group require one 5xx or SEAL_AUDIT event, five 403s or three client reports. Other events are counted only.'
          )}</p>
          {groups.length ? <ul className="sm-list">
            {groups.map(g => <li className="sm-group" key={[g.area,g.code,g.status].join('/')}>
              <div className="sm-line">
                <strong>{areas[g.area] ?? areas.SYSTEM}</strong>
                {g.alert && <span className="pill sm-danger">{t('告警','告警','Alert')}</span>}
                <span className="sm-count">{number.format(g.count)}{t(' 次',' 次','×')}</span>
              </div>
              <div className="sm-line"><code>{g.code}</code><span>{http(g.status)}</span>
                <span className="sm-when">{t('最近 ','最近 ','Last ')}{stamp(g.lastSeen)}</span>
              </div>
            </li>)}
          </ul> : <p className="sm-empty"><CircleCheck size={18}/>
            {t('此时段暂无异常记录','此時段暫無異常記錄','No events in this window')}</p>}
        </div>
        <div>
          <div className="sm-tools">
            <h3>{t('诊断与主工单 · 最近 50 条上报','診斷與主工單 · 最近 50 則回報','Reports and incidents · latest 50')}</h3>
            <label className="sm-search"><Search size={16}/>
              <input type="search" autoComplete="off" spellCheck={false} aria-label={search} placeholder={search}
                maxLength={96} value={query} onChange={e => setQuery(e.target.value)}/>
            </label>
          </div>
          {reports.length ? <ul className="sm-list">
            {reports.map(r => <li className="sm-report" key={r.requestId}>
              <div className="sm-line">
                <strong>{areas[r.area] ?? areas.SYSTEM}</strong>
                {r.source === 'SERVER' ? <span>{t('服务端记录','伺服器記錄','Server record')}</span>
                  : <span className="sm-client pill">{t('客户端自报','用戶端自行回報','Client-reported')}</span>}
                <code>{r.code}</code><span>{http(r.status)}</span>
                {stamp(r.createdAt, reportTime)}
                <span className="pill">{states[r.state] ?? '—'}</span>
              </div>
              <Reference label={t('错误编号','錯誤編號','error ID')} value={r.requestId} locale={locale}/>
              <Reference label={t('主工单号','主工單號','incident ID')} value={r.incidentId} locale={locale}/>
            </li>)}
          </ul> : <p className="sm-empty" role="status"><Inbox size={18}/>{key
            ? t('未找到匹配的报告','找不到符合的報告','No matching reports')
            : t('暂无诊断报告','暫無診斷報告','No reports yet')}</p>}
        </div>
      </div>
    </>}
  </section>
}
