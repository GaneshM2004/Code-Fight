"use client";

import { useEffect, useRef, useState } from "react";
import { Check, CircleHelp, Copy, Shuffle, Link2, Pause, Play, Search, UserRound, X, ArrowRight, CodeXml, Users, Braces, CheckCircle2 } from "lucide-react";
import { Brand, Intro } from "./scenery";
import { ReplayButton } from "./replay";
import { Arena } from "./arena";
import { preloadEditor } from "./editor";

import { ApiError, request, tiers, duration, type Tier } from "./api";
import { RaceRoom, saveRaceLink } from "./race-room";
import "./race.css";

type Settings = { practice?:boolean; difficulty:Tier; minutes?:number | null; capacity?:number; members?:number; playing?:boolean };

function RoundSettings({ settings }: { settings:Settings }) {
  return <p className="round-settings">{tiers[settings.difficulty]} difficulty · {settings.minutes ? settings.minutes+" min" : duration[settings.difficulty]}</p>;
}

type View = {
  settings?: Settings;
  handle: string;
  state: "IDLE" | "QUEUED" | "PAIRING" | "HOSTING" | "PAIRED" | "RACING";
  raceId?: string;
  ticket?: string;
  inviteId?: string;
  match?: { id: string; mode: "RANDOM" | "PRIVATE"; seat: number; opponent: string };
};
type Link = { inviteId: string; fragment: string };

function RivalSearch({pairing}:{pairing:boolean}) {
  const [paused,setPaused] = useState(false);
  useEffect(() => {
    try { setPaused(localStorage.getItem("pauseRadar")==="yes"); } catch { /* Storage is optional. */ }
  }, []);
  const [elapsed,setElapsed] = useState(0);
  useEffect(() => {
    const start = performance.now();
    const timer = window.setInterval(() => setElapsed(Math.floor((performance.now()-start)/1000)),1000);
    return () => window.clearInterval(timer);
  }, []);
  const time = [Math.floor(elapsed/60),elapsed%60].map(n=>String(n).padStart(2,"0")).join(":");

  return <>
    <div className="rival-radar" data-paused={paused} aria-hidden="true">
      <div className="radar-sweep"/>
      <i/><i/><i/>
      <Search size={23}/>
    </div>
    <button className="radar-control" type="button" onClick={()=>{
      setPaused(!paused);
      try { localStorage.setItem("pauseRadar",paused ? "no" : "yes"); } catch { /* Storage is optional. */ }
    }}>
      {paused ? <Play size={13}/> : <Pause size={13}/>}
      {paused ? "Resume radar" : "Pause radar"}
    </button>
    <div className="search-time" role="timer" aria-label="Search time">{time}</div>
    <p>{pairing ? "Reserving your seats…" : "Waiting for another player…"}</p>
  </>;
}

export default function Home() {
  const [view, setView] = useState<View | null>(null);
  const [record,setRecord] = useState(false);
  const [online, setOnline] = useState<boolean | null>(null);
  const [pending, setPending] = useState(false);
  const [message, setMessage] = useState("");
  const [handle, setHandle] = useState("");
  const [practice,setPractice]=useState(false);
  const [collaboration,setCollaboration]=useState(false);
  const [group,setGroup] = useState(false);
  const [racesEnabled,setRacesEnabled] = useState(false);
  const [capacity,setCapacity] = useState(4);
  const [incoming, setIncoming] = useState("");
  const [difficulty, setDifficulty] = useState<Tier>("ANY");
  const [minutes, setMinutes] = useState(0);
  const [preview, setPreview] = useState<Settings | null>(null);
  const [previewAttempt, setPreviewAttempt] = useState(0);
  const [link, setLink] = useState<Link | null>(null);
  const [copied, setCopied] = useState(false);
  const how = useRef<HTMLDialogElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const generation = useRef(0);
  const state = view?.state ?? "IDLE";
  const idle = state === "IDLE";
  const paired = state === "PAIRED" || state === "RACING";
  const hosting = state === "HOSTING";
  const share = link && link.inviteId === view?.inviteId ? window.location.origin + "/" + link.fragment : "";

  useEffect(() => {
    setRecord(sessionStorage.getItem("replayOptIn")==="yes");
    void preloadEditor().catch(() => {});
    void request<boolean>("groups").then(ok=>setCollaboration(ok===true)).catch(()=>{});
    void request<boolean>("races").then(enabled=>setRacesEnabled(enabled===true)).catch(()=>{});
    function readInvite() {
      const params = new URLSearchParams(window.location.hash.slice(1));
      const code = params.get("race") || params.get("invite");
      if (!code) return;
      history.replaceState(history.state, "", "/");
      if (/^[a-zA-Z0-9_-]{43}$/.test(code)) {
        setPractice(false);
        setGroup(!!params.get("race"));
        setPreview(null);
        setIncoming(code);
        setMessage("");
      } else setMessage("Invalid room link.");
    }
    readInvite();
    window.addEventListener("hashchange", readInvite);
    const saved = sessionStorage.getItem("host");
    if (saved) setLink(JSON.parse(saved));
    return () => window.removeEventListener("hashchange", readInvite);
  }, []);

  useEffect(() => {
    if (!incoming) return;
    let active = true;
    request<Settings>(group ? "races/preview" : "invites/preview", { token:incoming })
      .then(settings => { if (active) { setPreview(settings); setPractice(!!settings.practice); } })
      .catch(error => {
        if (active) setMessage(error instanceof ApiError ? error.message : "Could not load room settings.");
      });
    return () => { active = false; };
  }, [incoming, previewAttempt, group]);

  // One poll at a time. Invalidate any outstanding response before a user action.
  useEffect(() => {
    if (pending || paired) return;
    const current = ++generation.current;
    let timer: ReturnType<typeof setTimeout>;
    let beat = Date.now();
    async function refresh() {
      const heartbeat = Date.now() - beat >= 4500;
      const path = state === "QUEUED" ? "queue/" + view?.ticket :
        state === "HOSTING" ? "invites/" + view?.inviteId : "";
      let retry = false;
      try {
        const next = path && heartbeat
          ? await request<View>(path + "/heartbeat", {})
          : await request<View>("lobby");
        if (current !== generation.current) return;
        if (heartbeat) beat = Date.now();
        setOnline(true);
        setView(next);
        if (next.state === "IDLE" && !idle) setMessage("Your spot expired. Try again.");
      } catch (error) {
        if (current !== generation.current) return;
        if (error instanceof ApiError && error.status === 401) {
          setView(null);
          setOnline(true);
        } else {
          retry = true;
          setOnline(false);
        }
      }
      if (current === generation.current) {
        timer = setTimeout(refresh, retry ? 3000 : idle ? 15000 : 700);
      }
    }
    void refresh();
    return () => { generation.current++; clearTimeout(timer); };
  }, [pending, state, view?.ticket, view?.inviteId, idle, paired]);

  function clearLink() {
    setLink(null);
    setCopied(false);
    sessionStorage.removeItem("host");
  }

  async function act(path: string, switchToAny = false) {
    if (pending || (incoming && !preview && idle) || (!view && !input.current?.reportValidity())) return;
    generation.current++;
    setPending(true);
    setMessage("");
    try {
      if (!view) await request("guests", { handle });
      if (path==="races" || path==="races/join") {
        const ticket=await request<{id:string;fragment?:string}>(path,incoming ? {token:incoming} : {difficulty,capacity,practice});
        if (ticket.fragment) saveRaceLink(ticket.id,ticket.fragment);
        setIncoming("");
        setView(await request<View>("lobby"));
      } else if (path === "invites") {
        const created = await request<Link>("invites", { difficulty, minutes:minutes || undefined });
        setLink(created);
        sessionStorage.setItem("host", JSON.stringify(created));
        setView(await request<View>("lobby"));
      } else {
        const body = path === "invites/redeem" ? { token: incoming } : path === "queue" ? { difficulty } : {};
        let next = await request<View>(path, body);
        if (switchToAny && next.state === "IDLE") {
          setDifficulty("ANY");
          next = await request<View>("queue", { difficulty:"ANY" });
        }
        setView(next);
        if (next.state !== "HOSTING") clearLink();
        if (path === "invites/redeem") setIncoming("");
      }
      setOnline(true);
    } catch (error) {
      setMessage(error instanceof ApiError ? error.message : "Connection lost. Checking your lobby…");
    } finally {
      setPending(false);
    }
  }

  function randomize() {
    const words = ["byte", "heap", "stack", "hash", "pixel", "loop", "binary", "swift"];
    const pick = () => words[Math.floor(Math.random() * words.length)];
    setHandle(pick() + "_" + pick() + Math.floor(Math.random() * 100));
    input.current?.focus();
  }

  if (view?.state==="RACING" && view.raceId) {
    return <RaceRoom key={view.raceId} id={view.raceId} handle={view.handle} record={record}
      exit={()=>{ setIncoming(""); setMessage(""); setGroup(false); setPractice(false); setView(null); }}/>;
  }

  if (paired && view?.match) {
    return <Arena record={record} key={view.match.id} room={view.match} handle={view.handle}
      post={path => request(path, {})} submit={(path, body) => request(path, body)}
      exit={() => {
        clearLink();
        setMessage("");
        setView({handle:view.handle, state:"IDLE"});
      }} />;
  }

  const title = hosting ? "Room ready" : !idle ? "Finding rival" :
    incoming ? practice ? "Join practice" : group ? "Join a race" : "Join a duel" : "Match setup";

  return <div className="shell">
    <header>
      <Brand/>
      <div className="top-tools">
        <span className="status" data-ready={online} role="status">{online === null ? "Connecting" : online ? "Lobby online" : "Reconnecting"}</span>
        <button className="help" aria-label="How it works" onClick={() => how.current?.showModal()}><CircleHelp size={17} />How it works</button>
      </div>
    </header>
    <main className="lobby-layout" data-waiting={!idle || !!incoming}>
      <Intro group={group} practice={practice}/>
      <section className="panel setup" aria-label="Matchmaking">
        <h2 aria-live="polite">{title}</h2>
        {idle ? <form onSubmit={e => {e.preventDefault(); void act(group ? incoming ? "races/join" : "races" : incoming ? "invites/redeem" : "queue");}}>
          {!incoming && racesEnabled && <div className="mode-switch" role="group" aria-label="Game mode">
            <button type="button" disabled={pending} aria-pressed={!group} onClick={()=>{setGroup(false);setPractice(false);}}><UserRound size={16}/>1v1 duel</button>
            <button type="button" disabled={pending} aria-pressed={group && !practice} onClick={()=>{setGroup(true);setPractice(false);}}><Users size={16}/>Group race</button>
            {collaboration && <button type="button" disabled={pending} aria-pressed={practice} onClick={()=>{
              setGroup(true);setPractice(true);setCapacity(n=>Math.min(6,n));
            }}><Braces size={16}/>Practice</button>}
          </div>}
          <label htmlFor="handle">Your handle</label>
          <div className="field">
            <UserRound size={18}/>
            <input id="handle" ref={input} required minLength={2} maxLength={24} pattern="[A-Za-z0-9_]{2,24}"
              title="Use 2–24 letters, numbers or underscores" spellCheck={false} autoComplete="off"
              placeholder="e.g. byte_runner" readOnly={!!view} value={view?.handle ?? handle}
              onChange={e => setHandle(e.target.value)} />
            {!view && <button type="button" aria-label="Random handle" title="Random handle" onClick={randomize}><Shuffle size={16} /></button>}
          </div>
          {incoming ? preview ? <>
            {practice ? <p>{tiers[preview.difficulty]} difficulty · Untimed shared editor</p> : <RoundSettings settings={preview}/>}
            {group && <p>{preview.members}/{preview.capacity} seats filled{preview.playing && " · Join the next round"}</p>}
          </> : message ?
            <button className="action" type="button" onClick={() => {
              setMessage("");
              setPreviewAttempt(n => n+1);
            }}>Retry preview</button> : <p>Checking room settings…</p>
          : <fieldset className="tiers" disabled={pending}>
              <legend>Difficulty <span>{practice ? "Untimed" : duration[difficulty]}</span></legend>
              <div>{(Object.keys(tiers) as Tier[]).map(tier =>
                <button type="button" key={tier} aria-pressed={difficulty===tier}
                  onClick={()=>{setDifficulty(tier);setMinutes(0);}} aria-label={tiers[tier]}>
                  <b>{tier!=="ANY" && <i data-level={tier}/>}{tiers[tier]}</b>
                  {!practice && <span>{tier==="ANY" ? "Mixed" : duration[tier]}</span>}
                </button>)}</div>
            </fieldset>}
          {group && !incoming && <label className="race-capacity">Player limit
            <select value={capacity} disabled={pending} onChange={e=>setCapacity(Number(e.target.value))}>
              {[2,3,4,5,6,7,8].slice(0,practice ? 5 : 7).map(n=><option key={n} value={n}>{n} players</option>)}
            </select>
          </label>}
          <button className="action primary" disabled={pending || online !== true || (!!incoming && !preview)}>
            {practice ? incoming ? "Join practice" : "Create practice" : group ? incoming ? "Join race" : "Create race" : incoming ? "Join private room" : "Find opponent"}<ArrowRight size={17}/>
          </button>
          {incoming ? <button className="action" type="button" onClick={() => { setIncoming(""); setGroup(false); setPractice(false); setMessage(""); }}>Back to lobby</button>
            : group ? null : <div className="private-actions">
              <button type="button" className="action" disabled={pending || online !== true} onClick={() => act("invites")}>
                <Link2 size={16}/> Create private room
              </button>
              <select aria-label="Private round duration" value={minutes} disabled={pending}
                onChange={e=>setMinutes(Number(e.target.value))}>
                <option value={0}>Auto</option>
                {[10,20,30,60].map(value=><option key={value} value={value}>{value} min</option>)}
              </select>
            </div>}
          {practice ? <p>Share one editor, take turns coding and chat with up to five friends. No ranking or replay.</p> : <label className="opt-in">
            <input type="checkbox" checked={record} disabled={pending} onChange={e=>{
              setRecord(e.target.checked);
              sessionStorage.setItem("replayOptIn",e.target.checked ? "yes":"no");
            }}/>
            <span>Save my private replay
              <span>Records edits, timing and tab visibility for up to 2 hours.</span>
            </span>
          </label>}
          {view && !practice && <ReplayButton/>}

        </form> : hosting ? <>
          {view?.settings && <RoundSettings settings={view.settings}/>}
          <p>Share this single-use link. Keep this tab open while your rival joins.</p>
          {share ? <>
            <input className="share" aria-label="Room link" readOnly value={share} onFocus={e => e.target.select()}/>
            <button className="action primary" onClick={async () => {
              try { await navigator.clipboard.writeText(share); setCopied(true); }
              catch { setMessage("Select the room link above and copy it manually."); }
            }}>{copied ? <Check/> : <Copy/>}{copied ? "Copied" : "Copy link"}</button>
          </> : <p>Open the original tab to copy the link, or close this room to create a new one.</p>}
          <button className="action" disabled={pending} onClick={() => act("invites/" + view?.inviteId + "/cancel")}>Close room</button>
        </> : <>
          <RivalSearch pairing={state==="PAIRING"}/>
          {view?.settings && <RoundSettings settings={view.settings}/>}
          {view?.ticket && view.settings && view.settings.difficulty!=="ANY" &&
            <button className="action" disabled={pending} onClick={() => act("queue/" + view.ticket + "/cancel",true)}>
              Switch to Any
            </button>}
          {view?.ticket && <button className="action" disabled={pending} onClick={() => act("queue/" + view.ticket + "/cancel")}>Cancel search</button>}
        </>}
        {message && <p role="alert">{message}</p>}
      </section>
    </main>
    <footer>
      <span><CodeXml size={16}/> C <i/> C++20 <i/> Java 21 <i/> Python 3 <i/> PyPy3</span>
      <span><CheckCircle2 size={14}/>{view ? "Guest session active" : "No sign-up required"}</span>
    </footer>
    <dialog ref={how}>
      <button className="close" aria-label="Close" onClick={() => how.current?.close()}><X/></button>
      <h2>How it works</h2>
      <p>Choose a temporary handle. Your guest session lasts two hours. Joining or waiting for a duel renews a session that would expire too soon.</p>
      <p>Select a difficulty or choose Any to match across tiers. Easy rounds last 10 minutes, Medium rounds 30 minutes and Hard rounds 60 minutes. Any uses the selected problem’s time limit. Private rooms use the same limits on Auto. Hosts can also set a fixed timer. Links expire after ten minutes. Keep this tab open to stay available.</p>
      <p>Group races support 2 to 8 friends. Share the 15-minute link, mark yourself ready and let the host start. The first correct submission wins. Everyone else can finish until time runs out.</p>
      <p>In Practice, 2 to 6 teammates share a draft after confirming access. Take turns editing, run examples and submit together. A majority vote switches problems and clears shared drafts.</p>
      <p>When both editors load, a countdown starts your duel. Submit a solution to run it against ten hidden tests. Your opponent sees your progress and verdict, never your source.</p>
      <p>Type your solution in the editor. Pasting and dropping code are disabled in every duel.</p>
      <p>Opt in to replay your own code and qualify for Clean Solve. The badge requires an accepted solution with matching edits and no hidden interval over 10 seconds. Missing data is unverified. Recording never changes the winner.</p>
    </dialog>
  </div>;
}
