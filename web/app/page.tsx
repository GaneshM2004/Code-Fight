"use client";

import { useEffect, useRef, useState } from "react";
import { Check, CircleHelp, Copy, Dices, Link2, LoaderCircle, Swords, UserRound, X } from "lucide-react";
import { Scenery } from "./scenery";

type View = {
  handle: string;
  state: "IDLE" | "QUEUED" | "PAIRING" | "HOSTING" | "PAIRED";
  ticket?: string;
  inviteId?: string;
  match?: { id: string; mode: "RANDOM" | "PRIVATE"; seat: number; opponent: string };
};
type Link = { inviteId: string; fragment: string };

class ApiError extends Error {
  constructor(public status: number, message: string) { super(message); }
}

async function request<T>(path: string, body?: object): Promise<T> {
  const response = await fetch("/api/" + path, {
    method: body ? "POST" : "GET",
    headers: { "X-Code-Fight": "1", "Content-Type": "application/json" },
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(8000),
    cache: "no-store",
  });
  if (response.status === 204) return undefined as T;
  const data = await response.json().catch(() => null);
  if (!response.ok) throw new ApiError(response.status, data?.detail ?? "Could not connect to the lobby.");
  return data as T;
}

export default function Home() {
  const [view, setView] = useState<View | null>(null);
  const [online, setOnline] = useState<boolean | null>(null);
  const [pending, setPending] = useState(false);
  const [message, setMessage] = useState("");
  const [handle, setHandle] = useState("");
  const [incoming, setIncoming] = useState("");
  const [link, setLink] = useState<Link | null>(null);
  const [copied, setCopied] = useState(false);
  const how = useRef<HTMLDialogElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const generation = useRef(0);
  const state = view?.state ?? "IDLE";
  const idle = state === "IDLE";
  const paired = state === "PAIRED";
  const hosting = state === "HOSTING";
  const share = link && link.inviteId === view?.inviteId ? window.location.origin + "/" + link.fragment : "";

  useEffect(() => {
    function readInvite() {
      const code = new URLSearchParams(window.location.hash.slice(1)).get("invite");
      if (!code) return;
      history.replaceState(history.state, "", "/");
      if (/^[a-zA-Z0-9_-]{43}$/.test(code)) {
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

  // One poll at a time. Invalidate any outstanding response before a user action.
  useEffect(() => {
    if (pending) return;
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
        if (next.state === "IDLE" && !idle) setMessage(paired ? "Room closed." : "Your spot expired. Try again.");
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
        timer = setTimeout(refresh, retry ? 3000 : idle ? 15000 : paired ? 2500 : 800);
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

  async function act(path: string) {
    if (pending || (!view && !input.current?.reportValidity())) return;
    generation.current++;
    setPending(true);
    setMessage("");
    try {
      if (!view) await request("guests", { handle });
      if (path === "invites") {
        const created = await request<Link>("invites", {});
        setLink(created);
        sessionStorage.setItem("host", JSON.stringify(created));
        setView(await request<View>("lobby"));
      } else {
        const next = await request<View>(path, path === "invites/redeem" ? { token: incoming } : {});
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

  const title = paired ? "Match found" : hosting ? "Room ready" : !idle ? "Finding rival" :
    incoming ? "Join a duel" : "Enter the arena";

  return <div className="shell">
    <header>
      <div className="brand"><Swords size={31} strokeWidth={2.5} /><span>CODE<b>FIGHT</b></span></div>
      <button className="help" onClick={() => how.current?.showModal()}><CircleHelp size={17} />How it works</button>
    </header>
    <main>
      <Scenery />
      <section className="panel" aria-label="Matchmaking">
        <div className="kicker"><i /> 1v1 coding duel <i /></div>
        <h1 aria-live="polite">{title}</h1>
        {idle ? <form onSubmit={e => {e.preventDefault(); void act(incoming ? "invites/redeem" : "queue");}}>
          <label htmlFor="handle">Your handle</label>
          <div className="field">
            <UserRound size={18}/>
            <input id="handle" ref={input} required minLength={2} maxLength={24} pattern="[A-Za-z0-9_]{2,24}"
              title="Use 2–24 letters, numbers or underscores" spellCheck={false} autoComplete="off"
              placeholder="e.g. byte_ninja" readOnly={!!view} value={view?.handle ?? handle}
              onChange={e => setHandle(e.target.value)} />
            {!view && <button type="button" aria-label="Random handle" title="Random handle" onClick={randomize}><Dices size={19} /></button>}
          </div>
          <button className="action primary" disabled={pending || online !== true}>
            <Swords size={20}/>{incoming ? "Join private room" : "Find opponent"}
          </button>
          {incoming ? <button className="action" type="button" onClick={() => { setIncoming(""); setMessage(""); }}>Back to lobby</button>
            : <button type="button" className="action" disabled={pending || online !== true} onClick={() => act("invites")}>
                <Link2 size={20}/> Create private room
              </button>}
          <small>{view ? "Guest session active" : "No sign-up required"}</small>
        </form> : paired && view?.match ? <>
          <div className="duel"><strong>{view.handle}</strong><em>VS</em><strong>{view.match.opponent}</strong></div>
          <p>{view.match.mode === "PRIVATE" ? "Private" : "Random"} room · {view.match.id.slice(0, 8)}</p>
          <p>Both seats are reserved. This matchmaking preview ends here.</p>
          <button className="action" disabled={pending} onClick={() => act("matches/" + view.match!.id + "/leave")}>Leave room</button>
        </> : hosting ? <>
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
          <LoaderCircle className="spinner" size={42}/>
          <p>{state === "QUEUED" ? "Waiting for another player…" : "Reserving your seats…"}</p>
          {view?.ticket && <button className="action" disabled={pending} onClick={() => act("queue/" + view.ticket + "/cancel")}>Cancel search</button>}
        </>}
        {message && <p role="alert">{message}</p>}
      </section>
    </main>
    <footer><span className={online ? "ok" : ""} role="status">{online === null ? "Connecting" : online ? "Lobby online" : "Reconnecting"}</span><span>Code Fight / v0.1</span></footer>
    <dialog ref={how}>
      <button className="close" aria-label="Close" onClick={() => how.current?.close()}><X/></button>
      <h2>How it works</h2>
      <p>Choose a temporary handle. Your guest session lasts two hours in this browser.</p>
      <p>Find the next available player or share a private room link. Links expire after ten minutes. Keep this tab open to stay available.</p>
      <p>This preview tests matchmaking. Paired rooms close after two minutes or when either player leaves.</p>
    </dialog>
  </div>;
}
