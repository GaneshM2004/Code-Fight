import { useEffect, useRef, useState } from "react";
import { Check, Copy, Crown, Flag, LogOut, Swords, Users } from "lucide-react";
import { ApiError, request, duration, tiers, type Tier } from "./api";
import { Arena, RaceBoard } from "./arena";
import type { Player } from "./use-room";
import { Scenery } from "./scenery";
import { ReplayButton } from "./replay";

type Member = { slot:number; handle:string; host:boolean; me:boolean; ready:boolean; online:boolean };
type Snapshot = {
  id:string; round:number; difficulty:Tier; capacity:number; members:Member[];
  linkExpiry?:number; playing:boolean; match?:string; seat?:number; results:Player[];
  reason?:string; fragment?:string;
};
type Props = { id:string; handle:string; record:boolean; exit:()=>void };

export function saveRaceLink(id:string,fragment?:string) {
  if (fragment) sessionStorage.setItem("race:"+id,fragment);
  else sessionStorage.removeItem("race:"+id);
}

export function RaceRoom({id,handle,record,exit}:Props) {
  const [room,setRoom]=useState<Snapshot>();
  const [active,setActive]=useState<{id:string;seat:number}>();
  const [error,setError]=useState("");
  const [offline,setOffline]=useState(false);
  const [busy,setBusy]=useState(false);
  const [copied,setCopied]=useState(false);
  const [gone,setGone]=useState(false);
  const version=useRef(0);
  const dismissed=useRef("");
  const me=room?.members.find(m=>m.me);
  const ready=room?.members.filter(m=>m.ready && m.online).length ?? 0;
  const fragment=me?.host && room?.linkExpiry && sessionStorage.getItem("race:"+id);
  const link=fragment ? location.origin+"/"+fragment : "";

  function apply(next:Snapshot) {
    if (next.fragment || !next.linkExpiry || !next.members.some(m=>m.me && m.host)) {
      saveRaceLink(id,next.fragment);
      setCopied(false);
    }
    setRoom(next);
    if (next.playing && next.match && next.seat && next.match!==dismissed.current) {
      const match=next.match, seat=next.seat;
      setActive(previous=>previous?.id===match ? previous : {id:match,seat});
    }
    setOffline(false);
  }

  useEffect(()=>{
    if (busy || gone) return;
    let timer:ReturnType<typeof setTimeout>;
    const current=++version.current;
    async function sync() {
      try {
        const next=await request<Snapshot>("races/"+id+"/sync",{});
        if (current!==version.current) return;
        apply(next);
      } catch(e) {
        if (current!==version.current) return;
        if (e instanceof ApiError && [401,410].includes(e.status)) {
          setGone(true);
          saveRaceLink(id);
          return;
        }
        setOffline(true);
      }
      timer=setTimeout(sync,active ? 5000 : 1400);
    }
    void sync();
    return ()=>{version.current++; clearTimeout(timer);};
  },[id,active,busy,gone]);

  async function act(action:string,difficulty=room?.difficulty) {
    if (busy || !room) return;
    version.current++;
    setBusy(true);
    setError("");
    try {
      const next=await request<Snapshot>("races/"+id+"/"+action,{round:room.round,difficulty});
      if (action==="leave") {saveRaceLink(id);exit();return;}
      apply(next);
    } catch(e) {
      setError(e instanceof ApiError ? e.message : "Could not update the room. Checking again…");
    } finally {setBusy(false);}
  }

  if (active && !gone) return <Arena key={active.id} handle={handle} record={record}
    room={{...active,mode:"RACE",opponent:""}} post={path=>request(path,{})}
    submit={(path,body)=>request(path,body)}
    exit={()=>{dismissed.current=active.id; setActive(undefined);}}/>;

  return <div className="shell race-shell">
    <header>
      <div className="brand"><Swords size={31}/><span>CODE<b>FIGHT</b></span></div>
      <button className="leave" disabled={busy} onClick={()=>gone || !room ? exit() : act("leave")}>
        <LogOut size={16}/>{gone || !room ? "Lobby" : "Leave group"}
      </button>
    </header>
    <main>
      <Scenery/>
      <section className="panel race-panel" aria-label="Race room">
        <div className="kicker"><i/> Private group <i/></div>
        <h1>Race room</h1>
        {gone ? <p>This room or session has expired. Return to the lobby to play again.</p> :
          !room ? <p>{offline ? "Reconnecting…" : "Loading players…"}</p> : <>
          <div className="race-info">
            <strong><Users size={17}/>{room.members.length}/{room.capacity} players</strong>
            {me?.host && !room.playing ? <select aria-label="Race difficulty" value={room.difficulty}
              disabled={busy} onChange={e=>act("difficulty",e.target.value as Tier)}>
              {(Object.keys(tiers) as Tier[]).map(t=><option key={t} value={t}>{tiers[t]} · {duration[t]}</option>)}
            </select> : <span>{tiers[room.difficulty]} · {duration[room.difficulty]}</span>}
          </div>
          <ol className="race-roster">
            {room.members.map(m=><li key={m.slot}>
              <span className="slot">#{m.slot}</span>
              <strong>{m.handle}</strong>{m.me && <em>You</em>}
              {m.host && <span className="host"><Crown size={14}/> Host</span>}
              <span className="presence" data-ready={m.online && m.ready}>
                {!m.online ? "Offline" : room.playing ? "Online" : m.ready ? "Ready" : "Waiting"}
              </span>
            </li>)}
          </ol>
          {room.playing ? <>
            <p>Round {room.round} is underway. You can join the next race here.</p>
            {room.seat && room.match && <button className="action" onClick={()=>{
              dismissed.current="";
              setActive({id:room.match!,seat:room.seat!});
            }}>Watch standings</button>}
          </> : <>
            <div className="room-actions">
              <button disabled={busy} className={"action"+(me?.ready ? "" : " primary")}
                onClick={()=>act(me?.ready ? "unready" : "ready")}>
                <Check size={17}/>{me?.ready ? "Cancel ready" : "Ready up"}
              </button>
              {me?.host && <button className="action primary" disabled={busy || !me.ready || ready<2}
                onClick={()=>act("start")}><Flag size={16}/>{room.round ? "Start rematch" : "Start race"}</button>}
            </div>
            <p>{ready} ready · {me?.host ? "Start with at least two, including you. Only ready players race." :
              "Mark yourself ready and wait for the host."}</p>
          </>}
          {me?.host && <div className="race-invite">
            {link && <div>
              <input className="share" aria-label="Race link" readOnly value={link} onFocus={e=>e.target.select()}/>
              <button className="action" onClick={async()=>{
                try {await navigator.clipboard.writeText(link);setCopied(true);}
                catch {setError("Select the link to copy it manually.");}
              }}><Copy size={15}/>{copied ? "Copied" : "Copy"}</button>
            </div>}
            <p>{room.linkExpiry ? "Link valid until "+new Date(room.linkExpiry).toLocaleTimeString() : "No active link"}</p>
            <div>
              <button disabled={busy} onClick={()=>act("rotate")}>{room.linkExpiry ? "Replace link" : "Create link"}</button>
              {room.linkExpiry && <button disabled={busy} onClick={()=>act("revoke")}>Revoke link</button>}
            </div>
          </div>}
          {room.results.length>0 && <>
            <h3>Round {room.round} · {room.reason==="SOLVED" ? "Results" : room.reason==="NO_SOLVES" ? "No winner" : "Canceled"}</h3>
            <RaceBoard players={room.results} ended/>
            {record && <ReplayButton/>}
          </>}
          {offline && <p role="status">Reconnecting…</p>}
          {error && <p role="alert">{error}</p>}
        </>}
      </section>
    </main>
  </div>;
}
