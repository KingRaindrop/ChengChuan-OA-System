import {useRef, useState} from 'react'
import {
  CircleAlert, CircleCheckBig, Copy, CopyCheck, FileQuestion, Headset, Info, LoaderCircle,
  LockKeyhole, RotateCw, ServerCrash, ShieldAlert, TriangleAlert, WifiOff, X,
} from 'lucide-react'
import {tr, type Locale} from './shared'
import './Feedback.css'

export type FeedbackLevel = 'error' | 'warning' | 'info' | 'success'
export type FeedbackProps = {
  locale: Locale
  level: FeedbackLevel
  text: string
  reference?: string
  status?: number
  code?: string
  dismiss?: () => void
  retry?: () => void
  retryLabel?: string
  onReport?: () => void
  reporting?: boolean
  ticket?: string
  reportError?: string
  variant?: 'banner' | 'modal' | 'page' | 'snack'
}

const wrappers = {banner:'alert', modal:'modal-error', page:'loading', snack:'snack'}
const symbols = {error:CircleAlert, warning:TriangleAlert, info:Info, success:CircleCheckBig}
const titles: Record<number, [string, string, string]> = {
  400: ['请求内容有误','請求內容有誤','Check your request'],
  401: ['请重新登录','請重新登入','Sign in again'],
  403: ['访问受限','存取受限','Access restricted'],
  404: ['找不到此页面','找不到此頁面','Page not found'],
  413: ['提交内容过大','提交內容過大','Request too large'],
  429: ['请求过于频繁','請求過於頻繁','Too many requests'],
  500: ['服务出现异常','服務發生異常','Server error'],
  502: ['网关连接异常','閘道連線異常','Gateway error'],
  503: ['服务暂不可用','服務暫時無法使用','Service unavailable'],
  504: ['网关响应超时','閘道回應逾時','Gateway timeout'],
}

function Reference({value, locale}:{value:string; locale:Locale}) {
  const ref = useRef<HTMLElement>(null)
  const [state, setState] = useState<'idle'|'copied'|'manual'>('idle')
  const t = (a:string,b:string,c:string)=>tr(locale,a,b,c)
  const label = t('复制编号','複製編號','Copy ID')
  async function copy() {
    try {
      await navigator.clipboard.writeText(value)
      setState('copied')
    } catch {
      // Restricted WebViews may disallow clipboard APIs. Keep a selectable ID in the page.
      if (!ref.current) return
      const range = document.createRange()
      range.selectNodeContents(ref.current)
      const selection = window.getSelection()
      selection?.removeAllRanges()
      selection?.addRange(range)
      setState('manual')
    }
  }
  return <div className="fb-reference">
    <span>{value.startsWith('LOCAL-') ? t('本机编号','本機編號','Local ID') : t('请求编号','請求編號','Request ID')}</span>
    <code dir="ltr" ref={ref}>{value}</code>
    <button type="button" className="fb-copy" onClick={copy} aria-label={label} title={label}>
      {state==='copied' ? <CopyCheck size={16} aria-hidden/> : <Copy size={16} aria-hidden/>}
      {state==='copied' ? t('已复制','已複製','Copied') : label}
    </button>
    {state==='manual' && <span className="fb-manual">{t('无法自动复制，请手动复制编号。','無法自動複製，請手動複製編號。','Copy the ID manually. Clipboard access is unavailable.')}</span>}
  </div>
}

export function Feedback({
  locale, level, text, code, status, reference, dismiss, retry, retryLabel, variant='banner',
  onReport, reporting=false, ticket, reportError,
}:FeedbackProps) {
  const t = (a:string,b:string,c:string)=>tr(locale,a,b,c)
  const page = variant==='page'
  const brokenView = code==='RENDER_ERROR' || code==='CLIENT_ERROR'
  const offline = !brokenView && code==='NETWORK_ERROR'
  const heading = brokenView ? t('页面显示异常','頁面顯示異常','Page could not be displayed')
    : offline ? t('连接中断','連線中斷','Connection interrupted')
    : code==='REQUEST_TIMEOUT' ? t('请求超时','請求逾時','Request timed out')
    : code==='INCOMPLETE_RESPONSE' ? t('未收到完整响应','未收到完整回應','Incomplete response')
    : status && titles[status] ? t(...titles[status]) : t('暂时无法继续','暫時無法繼續','Unable to continue')
  const Icon = !page ? symbols[level] : offline ? WifiOff : status===401 ? LockKeyhole
    : status===403 ? ShieldAlert : status===404 ? FileQuestion : status && status>=500 ? ServerCrash : symbols[level]
  const severity = {
    error:t('错误','錯誤','Error'), warning:t('注意','注意','Warning'),
    info:t('提示','提示','Information'), success:t('成功','成功','Success'),
  }[level]
  const statusLabel = status && status>=400 && status<=599 ? String(status) : ''
  const canReport = !!onReport && !ticket
  const close = t('关闭提示','關閉提示','Dismiss')
  const contents = <>
    <div className="fb-head">
      <span className="fb-symbol"><Icon aria-hidden size={page?30:20}/></span>
      <div className="fb-message">
        <span className="fb-sr-only">{severity} </span>
        {page && <h1>{heading}</h1>}
        {(!page || heading!==text) && <span>{text}</span>}
      </div>
      {dismiss && <button type="button" className="fb-dismiss" onClick={dismiss} aria-label={close} title={close}><X size={18} aria-hidden/></button>}
    </div>
    {reference && <Reference key={reference} value={reference} locale={locale}/>}
    {ticket && <div className="fb-ticket">
      <CircleCheckBig size={18} aria-hidden/>
      <span>{t('IT 已受理，工单号','IT 已受理，工單號','Reported to IT. Ticket ID')} <code dir="ltr">{ticket}</code></span>
    </div>}
    {!ticket && reportError && <div className="fb-report-error">{reportError}</div>}
    {(retry || canReport) && <div className="fb-actions">
      {canReport && <span className="fb-privacy">{t('仅附编号、类别和状态，不含业务正文。','僅附編號、類別和狀態，不含業務正文。','Only the ID, category and status are shared. Business content stays private.')}</span>}
      {canReport && <button type="button" className="fb-report" disabled={reporting} onClick={onReport} aria-busy={reporting}>
        {reporting ? <LoaderCircle aria-hidden className="fb-progress" size={17}/> : <Headset size={17} aria-hidden/>}
        {reporting ? t('正在上报…','正在回報…','Reporting…') : t('报给 IT','回報 IT','Report to IT')}
      </button>}
      {retry && <button type="button" className={page?'fb-retry primary':'fb-retry'} onClick={retry} disabled={reporting}>
        <RotateCw aria-hidden size={16}/>{retryLabel || t('重试','重試','Retry')}
      </button>}
    </div>}
  </>
  return <div className={'oa-feedback '+wrappers[variant]} data-level={level} data-variant={variant}
    role={level==='error'||level==='warning'?'alert':'status'}>
    {page ? <section className="fb-card">
      <div className="fb-brand">
        <img src="/brand.svg" width="30" height="30" alt=""/>
        {t('澄川办公','澄川辦公','Clear OA')}
        {statusLabel && <span>HTTP {statusLabel}</span>}
      </div>
      {contents}
    </section> : contents}
  </div>
}
