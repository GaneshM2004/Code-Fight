import { useCallback, useEffect, useRef, useState } from "react";
import { MessageSquare, Send, X } from "lucide-react";
import { request } from "./api";
import type { Language, InputKind } from "./editor";
import "./group.css";

type Person={id:string;slot:number;handle:string;host:boolean;shared:boolean;online:boolean;
  requested:boolean;voted:boolean;silenced:boolean};
type Line={id:string;sender:string;slot:number;handle:string;text:string;reported:boolean};
type Result={revision:number;language:Language;hidden:boolean;status:string;output:string;passed:number};
export type Draft={session:string;generation:number;revision:number;writer:string;leased:boolean;
  language:Language;source:string;result?:Result;problem:{title:string;statement:string;input:string;output:string;
  inputKind:InputKind;difficulty:string;explanation:string;constraints:string}};
type State={stamp:number;me:string;members:Person[];locked:boolean;messages:Line[];draft?:Draft};

export function useGroup(room:string,enabled:boolean) {
  const [state,setState]=useState<State>();
  const [muted,setMuted]=useState<string[]>([]);
  const [online,setOnline]=useState(false);
  const send=useCallback((action:string,body:object)=>request<number>("groups/"+room+"/"+action,body),[room]);

  useEffect(()=>{
    if (!enabled) { setState(undefined);setOnline(false);return; }
    let stopped=false, retry:ReturnType<typeof setTimeout>, seen=Date.now(), failures=0;
    let socket:WebSocket;
    function connect() {
      seen=Date.now();
      const ws=new WebSocket((location.protocol==="https:" ? "wss://" : "ws://")+location.host+"/api/group-ws/"+room);
      socket=ws;
      ws.onmessage=e=>{
        if (stopped || ws!==socket) return;
        const next=JSON.parse(e.data) as State;
        failures=0;
        seen=Date.now();
        setState(old=>old && old.stamp>next.stamp ? old : next);
        setOnline(true);
      };
      ws.onclose=e=>{
        if (stopped || ws!==socket) return;
        setOnline(false);
        // 1008 can mean SYNC throttling as well as revoked membership. The room
        // poll disables this hook on removal and each handshake checks access.
        const delay=Math.min(10000,(e.code===1008 ? 2000 : 1200)*2**failures++);
        retry=setTimeout(connect,delay);
      };
    }
    connect();
    // Successful edits and actions already publish a snapshot to all members.
    // Only the heartbeat requests a refresh, even during continuous typing.
    const heart=setInterval(()=>{
      if (Date.now()-seen>12500) socket.close();
      else if (socket.readyState===WebSocket.OPEN) socket.send("SYNC");
    },4000);
    return ()=>{stopped=true;clearInterval(heart);clearTimeout(retry);socket.close();};
  },[room,enabled]);
  const me=state?.members.find(m=>m.id===state.me);
  return {state,me,send,online,muted,setMuted};
}

export type Group=ReturnType<typeof useGroup>;

export function Chat({group,team=false}:{group:Group;team?:boolean}) {
  const {state,me,online,send,muted,setMuted}=group;
  const [text,setText]=useState("");
  const [error,setError]=useState("");
  const [busy,setBusy]=useState(false);
  const [open,setOpen]=useState(false);
  const [seen,setSeen]=useState("");
  const [reported,setReported]=useState<string[]>([]);
  const [notice,setNotice]=useState("");
  const previous=useRef<Person[]>([]);
  useEffect(()=>{
    if (!state) return;
    const current=state.members.filter(m=>m.online);
    const before=previous.current;
    previous.current=current;
    if (!before.length) return;
    const joined=current.find(m=>!before.some(p=>p.id===m.id));
    const left=before.find(m=>!current.some(p=>p.id===m.id));
    if (joined) setNotice("#"+joined.slot+" "+joined.handle+" joined");
    else if (left) setNotice("#"+left.slot+" "+left.handle+" left");
  },[state]);
  const retry=useRef("");
  const log=useRef<HTMLDivElement>(null);
  const lines=state?.messages.filter(m=>!muted.includes(m.sender)) ?? [];
  const last=lines.at(-1)?.id;
  const unread=lines.length-1-lines.findIndex(m=>m.id===seen);

  useEffect(()=>{
    if (log.current) log.current.scrollTop=log.current.scrollHeight;
    if (last && open) setSeen(last);
  },[last,open]);

  async function act(action:string,body:object) {
    setError("");
    setBusy(true);
    try {
      await send(action,body);
      if (action==="chat") {retry.current="";setText("");}
      if (action==="report") setReported(old=>[...old,(body as {line:string}).line]);
    } catch(e) {setError((e as Error).message);}
    finally {setBusy(false);}
  }
  if (!state || !me) return <div className="chat-status">Connecting to chat…</div>;
  if (state.locked) return <div className="chat-status">Chat resumes after the race.</div>;
  return <>
    {team && <button className="drawer-toggle" onClick={()=>setOpen(!open)} aria-expanded={open}>
      <MessageSquare size={16}/>Chat {unread>0 && !open && <b>{unread}</b>}</button>}
    <aside className={"group-chat"+(team ? " team-chat" : "")} data-open={open} aria-label="Group chat">
      <div className="chat-title"><MessageSquare size={16}/> Group chat
        <small>{online ? state.members.filter(m=>m.online).length+" online" : "Reconnecting…"}</small>
        {team && <button className="drawer-close" aria-label="Close chat" onClick={()=>setOpen(false)}><X size={18}/></button>}
      </div>
      <details className="chat-members">
        <summary>Members &amp; moderation</summary>
        {state.members.filter(m=>m.id!==me.id).map(m=><div key={m.id}>
          <span>#{m.slot} {m.handle}</span>
          <button onClick={()=>setMuted(prev=>prev.includes(m.id) ? prev.filter(id=>id!==m.id) : [...prev,m.id])}>
            {muted.includes(m.id) ? "Unmute" : "Mute"}</button>
          {me.host && <>
            <button disabled={busy} onClick={()=>act("silence",{target:m.id})}>{m.silenced ? "Unsilence" : "Silence"}</button>
            <button disabled={busy} onClick={()=>{
              if (confirm("Remove "+m.handle+" and revoke the invite link?")) void act("kick",{target:m.id});
            }}>Remove</button>
          </>}
        </div>)}
      </details>
      <div role="log" className="chat-log" ref={log}>
        {notice && <div className="chat-notice">{notice}</div>}
        {!lines.length && <span>Only members can see messages. History lasts up to two hours.</span>}
        {lines.map(m=><div key={m.id} className="chat-line" data-mine={m.sender===me.id}>
          <div><b>#{m.slot} {m.handle}</b>
            {m.reported && <em>Flagged</em>}
            {me.host ? <button disabled={busy} onClick={()=>act("remove",{line:m.id})}>Delete</button> :
              m.sender!==me.id && <button disabled={busy || reported.includes(m.id)} onClick={()=>act("report",{line:m.id})}>
                {reported.includes(m.id) ? "Reported" : "Report"}</button>}
          </div>
          <span>{m.text}</span>
        </div>)}
      </div>
      {error && <span role="alert">{error}</span>}
      <form className="chat-compose" onSubmit={e=>{
        e.preventDefault();
        if (busy || !text.trim()) return;
        retry.current ||= crypto.randomUUID();
        void act("chat",{text,retry:retry.current});
      }}>
        <input aria-label="Message" value={text} maxLength={500} disabled={busy || me.silenced}
          onChange={e=>{retry.current="";setText(e.target.value);}} placeholder={me.silenced ? "Muted by host" : "Message the group"}/>
        <button aria-label="Send message" disabled={!online || !text.trim() || busy || me.silenced}><Send size={16}/></button>
      </form>
    </aside>
  </>;
}
