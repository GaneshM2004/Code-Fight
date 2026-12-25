import { useEffect, useMemo, useRef, useState } from "react";
import { BadgeCheck, History, Pause, Play, X } from "lucide-react";
import { languages, type Language } from "./editor";
import type { Recorded } from "./recorder";
import "./replay.css";

type Film = {events:Recorded[]; badge:string; policy:number; acceptedSeq?:number};
type Summary = {id:string; title:string; ended:number; outcome:string};
type Snapshot = {lang:Language; text:string};
const labels:Record<string,string> = {
  CLEAN_SOLVE:"Clean Solve", OUTSIDE_POLICY:"Outside badge policy",
  UNVERIFIED:"Unverified solve", NO_ACCEPTED_SOLVE:"Practice replay",
};

function apply(model:Snapshot,e:Recorded):Snapshot {
  if (e.kind==="OPEN") return {lang:e.lang!,text:e.text};
  if (!e.remove && !e.text) return model;
  return {lang:model.lang,text:model.text.slice(0,e.at)+e.text+model.text.slice(e.at+e.remove)};
}

function timeline(events:Recorded[]) {
  const checkpoints=new Map<number,Snapshot>();
  let model:Snapshot={lang:"cpp20",text:""};
  let last=-15000, edits=0, pastes=0, longest=0, hidden=0, away=-1;
  const intervals:number[]=[];
  let previous=-1;
  events.forEach((e,i)=>{
    model=apply(model,e);
    if (e.ms-last>=15000 || i%100===0) {checkpoints.set(i,model); last=e.ms;}
    if (e.kind==="PASTE") {pastes++; longest=Math.max(longest,e.text.length);}
    if (e.kind==="HIDDEN" && away<0) away=e.ms;
    if (e.kind==="VISIBLE" && away>=0) {hidden+=e.ms-away; away=-1;}
    if (e.kind==="EDIT" || e.kind==="COMPOSE") {
      edits++;
      if (previous>=0 && e.ms>previous) intervals.push(e.ms-previous);
      previous=e.ms;
    }
  });
  if (away>=0) hidden+=events.at(-1)!.ms-away;
  intervals.sort((a,b)=>a-b);
  function seek(index:number) {
    let first=index;
    while (!checkpoints.has(first)) first--;
    let snapshot=checkpoints.get(first)!;
    for (let i=first+1;i<=index;i++) snapshot=apply(snapshot,events[i]);
    return snapshot;
  }
  return {seek,edits,pastes,longest,hidden,median:intervals[Math.floor(intervals.length/2)]};
}

function time(ms:number) {
  return Math.floor(ms/60000)+":"+String(Math.floor(ms/1000)%60).padStart(2,"0")+"."+Math.floor(ms%1000/100);
}

function Player({film}:{film:Film}) {
  const {events,acceptedSeq}=film;
  const stats=useMemo(()=>timeline(events),[events]);
  const last=events.length-1;
  const [index,setIndex]=useState(acceptedSeq && acceptedSeq>0 && acceptedSeq<=events.length ? acceptedSeq-1 : last);
  const [playing,setPlaying]=useState(false);
  const [speed,setSpeed]=useState(2);
  const event=events[index], snapshot=stats.seek(index);
  const code=useRef<HTMLPreElement>(null);
  useEffect(()=>{
    if (!playing) return;
    const delay=Math.max(12,Math.min(1200,((events[index+1]?.ms ?? event.ms)-event.ms)/speed));
    const timer=window.setTimeout(()=>{
      if (index===last) setPlaying(false);
      else setIndex(index+1);
    },delay);
    return ()=>clearTimeout(timer);
  },[index,playing,speed,last,events,event.ms]);
  function jump(i:number) {setPlaying(false); setIndex(i);}
  useEffect(()=>{
    const pre=code.current;
    if (!pre || event.kind==="OPEN") {if (pre) pre.scrollTop=0; return;}
    if (event.text || event.remove) {
      const row=snapshot.text.slice(0,event.at+event.text.length).split("\n").length;
      pre.scrollTop=Math.max(0,row*21-pre.clientHeight*0.65);
    }
  },[event,snapshot.text]);

  return <>
    <div className="film-bar"><strong>{languages[snapshot.lang][0]}</strong>
      <span className={film.badge==="CLEAN_SOLVE" ? "clean":""}>
        {film.badge==="CLEAN_SOLVE" && <BadgeCheck size={17}/>} {labels[film.badge]}
      </span>
    </div>
    <pre ref={code} aria-label="Replayed code">{snapshot.text}</pre>
    <div className="film-bar"><span>{time(event.ms)} / {time(events[last].ms)}</span>
      <span>{index+1} of {events.length} · {event.kind.toLowerCase()}</span></div>
    <input type="range" aria-label="Replay position" min={0} max={last} value={index}
      onChange={e=>jump(Number(e.target.value))}/>
    <div className="film-actions">
      <button type="button" aria-label={playing ? "Pause replay":"Play replay"} onClick={()=>{
        if (!playing && index===last) setIndex(0);
        setPlaying(!playing);
      }}>{playing ? <Pause size={16}/> : <Play size={16}/>}</button>
      <button type="button" onClick={()=>jump(0)}>Start</button>
      <button type="button" onClick={()=>jump(last)}>End</button>
      {acceptedSeq && acceptedSeq>0 && acceptedSeq<=events.length ?
        <button type="button" onClick={()=>jump(acceptedSeq-1)}>Accepted</button>:null}
      <button type="button" aria-label="Playback speed" onClick={()=>setSpeed(speed===4 ? 1:speed*2)}>{speed}×</button>
    </div>
    <div className="film-stats">
      <div><b>{stats.edits}</b> Edits</div>
      <div><b>{stats.median ? stats.median+" ms":"—"}</b> Median gap</div>
      <div title={"Largest paste: "+stats.longest+" UTF-16 units"}><b>{stats.pastes}</b> Pastes</div>
      <div><b>{(stats.hidden/1000).toFixed(1)} s</b> Hidden</div>
    </div>
    <p>Policy v{film.policy} checks the recorded edits up to acceptance. The badge is a session signal only. It never affects the result.</p>
  </>;
}

export function ReplayButton({id}:{id?:string}) {
  const dialog=useRef<HTMLDialogElement>(null);
  const [film,setFilm]=useState<Film>();
  const [list,setList]=useState<Summary[]>([]);
  const [message,setMessage]=useState("");
  const current=useRef<AbortController|null>(null);
  useEffect(()=>()=>current.current?.abort(),[]);
  async function load(match?:string) {
    current.current?.abort();
    const abort=current.current=new AbortController();
    setFilm(undefined);
    setList([]);
    setMessage("Loading…");
    try {
      const response=await fetch(match ? "/api/matches/"+match+"/replay":"/api/replays",
        {cache:"no-store",signal:AbortSignal.any([abort.signal,AbortSignal.timeout(8000)])});
      if (!response.ok) throw Error();
      const data=await response.json();
      if (abort.signal.aborted) return;
      if (match) setFilm(data); else setList(data);
      setMessage(!match && !data.length ? "No saved replays in this guest session.":"");
    } catch {
      if (!abort.signal.aborted) setMessage("Replay unavailable. Try again during this guest session.");
    }
  }
  return <>
    <button className="open-film" type="button" onClick={()=>{
      dialog.current?.showModal();
      void load(id);
    }}><History size={16}/>{id ? "My replay":"My replays"}</button>
    <dialog ref={dialog} className="film" aria-label="Private replay"
      onClose={()=>{current.current?.abort(); setFilm(undefined);}}>
      <button type="button" className="close" aria-label="Close replay" onClick={()=>dialog.current?.close()}><X/></button>
      <h2>Private replay</h2>
      {message && <p>{message}</p>}
      {list.map(item=><button className="film-item" type="button" key={item.id} onClick={()=>void load(item.id)}>
        <strong>{item.title}</strong><span>{item.outcome} · {new Date(item.ended).toLocaleTimeString()}</span>
      </button>)}
      {film && <Player film={film}/>}
    </dialog>
  </>;
}
