import { useEffect, useRef, useState } from "react";

// Resize only the two work panes. Monaco observes its container and keeps the same model.
export function PaneDivider() {
  const handle=useRef<HTMLDivElement>(null);
  const [share,setShare]=useState(37);
  useEffect(()=>{
    try {
      const saved=Number(localStorage.getItem("problemPanePercent"));
      if (Number.isInteger(saved) && saved>=24 && saved<=60) setShare(saved);
    } catch { /* Storage is optional. */ }
  },[]);
  useEffect(()=>{
    const grid=handle.current!.parentElement!;
    grid.style.setProperty("--problem-share",share+"fr");
    grid.style.setProperty("--code-share",(100-share)+"fr");
  },[share]);

  function change(value:number) {
    const next=Math.min(60,Math.max(24,Math.round(value)));
    setShare(next);
    try {localStorage.setItem("problemPanePercent",String(next));} catch { /* Non-persistent session. */ }
  }
  return <div ref={handle} className="pane-divider" role="separator" tabIndex={0}
    aria-label="Problem width" aria-orientation="vertical" aria-valuemin={24} aria-valuemax={60}
    aria-valuenow={share} aria-valuetext={share+" percent"}
    title="Drag or use arrow keys to resize. Double-click to reset."
    onDoubleClick={()=>change(37)}
    onKeyDown={e=>{
      const keys:Record<string,number>={ArrowLeft:share-2,ArrowRight:share+2,Home:24,End:60,Enter:37};
      if (!Object.hasOwn(keys,e.key)) return;
      e.preventDefault();
      change(keys[e.key]);
    }}
    onPointerDown={e=>{
      if (e.button!==0) return;
      e.currentTarget.setPointerCapture(e.pointerId);
    }}
    onPointerMove={e=>{
      const bar=e.currentTarget;
      if (!bar.hasPointerCapture(e.pointerId)) return;
      const left=bar.previousElementSibling!.getBoundingClientRect().left;
      const right=bar.nextElementSibling!.getBoundingClientRect().right;
      change(100*(e.clientX-left-bar.offsetWidth/2)/(right-left-bar.offsetWidth));
    }}
  />;
}
