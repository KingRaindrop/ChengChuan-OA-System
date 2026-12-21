import {useState, type ReactNode, type FormEvent} from 'react'
import { Download, FileCheck2, RefreshCw, ShieldCheck } from 'lucide-react'
import type { AuditSnapshot } from './api'
import { request } from './api'
import type { Locale } from './shared'
import { dept, labels, languages, translator } from './labels'
import { ThemeSwitch } from './theme'
import './SealAudit.css'

type Result={format:string;requestId:string;chainLength:number;headHash:string;events:unknown[]}
type Props={data:AuditSnapshot;locale:Locale;changeLocale:(l:Locale)=>void;disabled:boolean;
  swap:(id:string)=>void;refresh:()=>void;error:ReactNode;support:ReactNode;message:ReactNode;
  clear:()=>void;report:(fault:unknown)=>void}

export function SealAudit({data,locale,changeLocale,disabled,swap,refresh,error,clear,report,support,message}:Props){
  const t=translator(locale),l=labels(locale)
  const {seals,scope}=data.auditSeals
  const [busy,setBusy]=useState(false)
  const [receipt,setReceipt]=useState<{size:number;length:number;head:string}|null>(null)
  const [selected,setSelected]=useState(seals[0]?.id||'')
  const [emp,setEmp]=useState('')
  const [start,setStart]=useState('')
  const [end,setEnd]=useState('')
  const locked=busy||disabled
  async function exportFile(e:FormEvent<HTMLFormElement>){
    e.preventDefault()
    if(locked||!selected)return
    const form=e.currentTarget
    setBusy(true);clear();setReceipt(null)
    try{
      // The pilot shows local dates in Shanghai and sends a half-open UTC interval.
      const instant=(day:string)=>new Date(day+'T00:00:00+08:00')
      const bundle=await request<Result>('seal/evidence',{
        sealId:selected,...(emp.trim()?{empNo:emp.trim()}:{}),
        ...(start?{from:instant(start).toISOString()}:{}),
        ...(end?{until:new Date(instant(end).getTime()+86400000).toISOString()}:{}),
      })
      // A background refresh can close this session while the export is in flight.
      if(!form.isConnected)return
      const link=document.createElement('a')
      const url=URL.createObjectURL(new Blob([JSON.stringify(bundle,null,2)],{type:'application/json'}))
      link.href=url
      link.download='PILOT-'+selected+'-'+bundle.requestId+'.json'
      link.click()
      setTimeout(()=>URL.revokeObjectURL(url),2500)
      setReceipt({size:bundle.events.length,length:bundle.chainLength,head:bundle.headHash})
    }catch(err){
      if(!form.isConnected)return
      report(err)
    }finally{setBusy(false)}
  }
  return <div className="seal-audit stack">
    <div className="between">
      <div className="row"><img src="/brand.svg" width="36" height="36" alt=""/><strong>{dept(locale,data.actor.deptName)}</strong></div>
      <div className="row"><button className="icon-button" aria-label={l.refresh} disabled={busy} onClick={refresh}><RefreshCw size={19}/></button>
        <ThemeSwitch locale={locale}/>
        <select aria-label="Language" value={locale} onChange={e=>changeLocale(e.target.value as Locale)}>
          {Object.entries(languages).map(([k,v])=><option key={k} value={k}>{v}</option>)}
        </select>
      </div>
    </div>
    <section className="panel stack">
      <div className="row"><ShieldCheck size={27}/><h1>{t('印控审计流水','印控稽核流水','Seal audit events')}</h1></div>
      <p className="muted">{data.actor.name} · {data.actor.empNo}　/　{t('法人','法人','Entity')} {scope.entityId}　/　{t('分部','分部','Branch')} {scope.branchId}</p>
      <p>{t('仅供本机演示。先核对整条日志链，再导出符合条件的事件摘要。文件不含正文、令牌或签名，不具备法律证明效力。','僅供本機示範。先核對整條日誌鏈，再匯出符合條件的事件摘要。檔案不含正文、權杖或簽章，不具備法律證明效力。','Local demo. The full chain is checked before filtering. The extract contains no document text, permits or signatures and has no legal standing.')}</p>
      <form className="stack" onSubmit={exportFile} onChange={()=>{setReceipt(null);clear()}}>
        <div className="sa-fields">
          <label className="field">{t('印章','印章','Seal')}
            <select required disabled={locked} value={selected} onChange={e=>setSelected(e.target.value)}>
              {seals.map(s=><option key={s.id} value={s.id}>{s.name||t('登记提案','登記提案','Proposal')} · {s.id}</option>)}
            </select></label>
          <label className="field">{t('操作人工号','操作人工號','Operator ID')}
            <input value={emp} disabled={locked} onChange={e=>setEmp(e.target.value)} maxLength={96} placeholder={t('全部工号','全部工號','All employees')}/></label>
          <label className="field">{t('开始日期','開始日期','Start date')} · UTC+8
            <input type="date" value={start} disabled={locked} max={end||undefined} onChange={e=>setStart(e.target.value)}/></label>
          <label className="field">{t('结束日期','結束日期','End date')} · UTC+8
            <input type="date" value={end} disabled={locked} min={start||undefined} onChange={e=>setEnd(e.target.value)}/></label>
        </div>
        {error}
        {receipt&&<div role="status" className="sa-checked">
          <FileCheck2 size={18}/> {t('链校验通过','鏈校驗通過','Chain checked')} · {receipt.size} / {receipt.length}
          <code>{receipt.head}</code>
        </div>}
        <div className="actions"><button className="primary" disabled={locked||!selected}><Download size={17}/>{t('核验并导出 JSON','核驗並匯出 JSON','Verify and export JSON')}</button></div>
      </form>
    </section>
    {support}
    {message}
    <label className="field">{l.demo}
      <select disabled={busy} value={data.actor.assignmentId} onChange={e=>swap(e.target.value)}>
        {data.demoActors.map(a=><option key={a.assignmentId} value={a.assignmentId}>{a.name} · {dept(locale,a.deptName)}</option>)}
      </select>
    </label>
  </div>
}
