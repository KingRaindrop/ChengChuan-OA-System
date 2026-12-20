import {createContext,useContext,useEffect,useRef,type ReactNode} from 'react'
import {X} from 'lucide-react'
export const Warning=createContext('')
export function Modal({title,close,children,label}:{title:string;close:()=>void;children:ReactNode;label:string}){
  const ref=useRef<HTMLDialogElement>(null)
  const error=useContext(Warning)
  useEffect(()=>{
    const el=ref.current!
    el.showModal()
    return ()=>el.close()
  },[])
  return <dialog ref={ref} aria-label={title} onCancel={close} onClick={e=>{if(e.target===e.currentTarget)close()}}
    onKeyDown={e=>{if(e.key==='Escape'){e.preventDefault(); close()}}}>
    <div className="modal-body stack">
      <div className="between"><h2 className="section-title">{title}</h2><button className="icon-button" aria-label={label} onClick={close}><X size={21}/></button></div>
      {children}
      {error&&<div role="alert" className="modal-error">{error}</div>}
    </div>
  </dialog>
}
export function Face({name}:{name:string}){
  const n=Math.abs(name.charCodeAt(0)||0)%4
  return <span className={'face face-'+n} aria-hidden="true">{name.slice(-2)}</span>
}
