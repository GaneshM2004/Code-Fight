"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { Braces, Clock3, CodeXml, Flag, ShieldCheck, LogOut, Play, Swords, Trophy } from "lucide-react";
import { Editor, languages, type Language } from "./editor";
import { Fighter } from "./scenery";
import { useRoom, type Room, type Player } from "./use-room";
import { Recorder, type Operation } from "./recorder";
import { ReplayButton } from "./replay";
import "./arena.css";

const verdicts: Record<string,string> = {
  ERROR:"Judge error", MLE:"Memory limit exceeded", RE:"Runtime error", OLE:"Output limit exceeded", RUNNING:"Judging…", CE:"Compilation error", AC:"Accepted", WA:"Wrong answer",
  TLE:"Time limit exceeded", CANCELED:"Canceled",
};

function Score({name, side, player, total}: {name:string; side:"left"|"right"; player?:Player; total:number}) {
  const passed = player?.passed ?? 0;
  return <div className={"score " + side}>
    <div className="portrait"><Fighter side={side}/></div>
    <div className="stats">
      <div className="identity"><strong>{name}</strong><small>{side === "left" ? "You" : "Rival"}</small></div>
      <div className="meter">{Array.from({length:total}, (_,i) =>
        <i key={i} className={i < passed ? "lit" : ""}/>)}</div>
      <div className="score-text"><b>{passed}/{total}</b>
        <span>{player?.status ? verdicts[player.status] : player?.ready ? "Ready" : "Joining…"}</span>
      </div>
    </div>
  </div>;
}

// The judge batches cases. Show the arguments and return value for one solve call at a time.
function Examples({input,output,explanation,isText,hasK}:{
  input:string; output:string; explanation?:string; isText:boolean; hasK:boolean;
}) {
  const [count,...lines] = input.trim().split(/\r?\n/);
  const results = output.trim().split(/\r?\n/);
  const notes = explanation?.split(" | ");
  if (Number(count)!==results.length || lines.length!==2*results.length)
    return <p>Examples unavailable for this problem.</p>;

  return results.map((result,i)=>{
    const [,k] = lines[2*i].trim().split(/\s+/);
    const values = lines[2*i+1].trim();
    const argument = isText ? 's = "' + values + '"' : "a = [" + values.split(/\s+/).join(", ") + "]";
    return <article key={i} className="example" aria-label={"Example "+(i+1)}>
      <h3>Example {i+1}</h3>
      <dl>
        <dt>Input</dt><dd>{argument}{hasK && ", k = "+k}</dd>
        <dt>Output</dt><dd>{result.trim()}</dd>
      </dl>
      {notes?.[i] && <p className="worked">{notes[i]}</p>}
    </article>;
  });
}

function format(seconds:number) {
  return [Math.floor(seconds/60),seconds%60].map(x => String(x).padStart(2,"0")).join(":");
}

type Props = {
  record:boolean; room:Room; handle:string; exit:()=>void;
  post:(path:string)=>Promise<unknown>;
  submit:(path:string,body:object)=>Promise<unknown>;
};

export function Arena({record, room, handle, exit, post, submit}:Props) {
  const {frame,now,connected,onReady} = useRoom(room.id);
  const [language, setLanguage] = useState<Language>("cpp20");
  const code = useRef("");
  const recorder = useRef<Recorder | null>(null);
  const model = useRef<Language>("cpp20");
  const [initialized,setInitialized] = useState(false);
  const [lost,setLost] = useState(false);
  const [saved,setSaved] = useState(false);
  const onChange = useCallback((source:string, lang:Language, edits?:Operation[]) => {
    code.current = source;
    model.current = lang;
    if (!edits) {
      recorder.current?.open(lang,source);
      setInitialized(true);
    } else for (const edit of edits) recorder.current?.add(edit);
  }, []);
  const retry = useRef<{source:string; language:Language; requestId:string; replaySeq?:number} | null>(null);
  const [diagnostic, setDiagnostic] = useState("");
  const [sending,setSending] = useState(false);
  const [error,setError] = useState("");
  const confirm = useRef<HTMLDialogElement>(null);
  const phase = frame?.phase ?? "PREPARING";
  const live = phase === "LIVE";
  const ended = phase === "VOID" || phase === "FINISHED";
  const player = frame?.players.find(p => p.seat === room.seat);
  const opponent = frame?.players.find(p => p.seat !== room.seat);
  const seconds = Math.max(0,Math.ceil(((frame?.deadline ?? now) - now)/1000));
  const countdown = Math.max(1, Math.ceil(((frame?.startsAt ?? now)-now)/1000));
  const problem = frame?.problem;
  const inputKind = problem?.inputKind ?? "ARRAY_K";
  const isText = inputKind.startsWith("STRING");
  const hasK = inputKind.endsWith("_K");
  const prefix = "matches/" + room.id;
  const headline = phase === "VOID" ? "Round canceled" : !frame?.winner ? "Draw" :
    frame.winner === room.seat ? "You win!" : "Rival wins";
  const reason:Record<string,string> = {
    JUDGE_ERROR:"The judge was unavailable. No win was awarded.",
    FORFEIT:"A player left the duel.", TIME:"Time expired without a solve.", LEFT:"A player left before the start.",
    SOLVED:"First accepted submission in server order.", NOT_READY:"Both editors did not connect in time.",
  };

  useEffect(() => {
    const saved = sessionStorage.getItem("lang:" + room.id);
    if (saved && Object.hasOwn(languages,saved)) setLanguage(saved as Language);
  }, [room.id]);
  useEffect(() => { if (ended) confirm.current?.close(); }, [ended]);

  useEffect(() => {
    setDiagnostic("");
    if (player?.status !== "CE" || !player.ordinal) return;
    const abort = new AbortController();
    fetch("/api/" + prefix + "/submissions/" + player.ordinal,
      {signal:abort.signal,cache:"no-store"}).then(async response => {
      if (!response.ok) return;
      const details = await response.json();
      if (!abort.signal.aborted) setDiagnostic(details.diagnostic || "Check your program syntax.");
    }).catch(() => {});
    return () => abort.abort();
  }, [prefix, player?.status, player?.ordinal]);

  useEffect(() => {
    if (!record || !initialized || !live || !frame?.startsAt || recorder.current || lost) return;
    try {
      const capture = new Recorder(room.id,()=>setLost(true));
      recorder.current=capture;
      capture.begin(now-frame.startsAt,model.current,code.current);
    } catch {setLost(true);}
  }, [record, initialized, live, frame?.startsAt, now, room.id, lost]);

  useEffect(() => {
    if (!ended || !recorder.current) return;
    const capture=recorder.current;
    recorder.current=null;
    void capture.finish().then(()=>setSaved(true));
  }, [ended]);
  useEffect(() => () => {
    recorder.current?.detach();
    recorder.current=null;
  }, []);

  async function judge() {
    const source = code.current;
    if (model.current !== language) {setError("Wait for the editor to load."); return;}
    if (!source.trim()) {setError("Write a solution first."); return;}
    if (new TextEncoder().encode(source).length > 65536) {setError("Maximum source size is 64 KiB."); return;}
    setSending(true);
    setError("");
    const previous = retry.current;
    const body = previous && source === previous.source && language === previous.language
      ? previous : {source,language,requestId:crypto.randomUUID(),replaySeq:recorder.current?.signal("SUBMIT")};
    retry.current = body;
    try {
      await submit(prefix + "/submissions", body);
      retry.current = null;
    } catch (e) {
      setError((e as Error).message);
    } finally { setSending(false); }
  }

  async function leave() {
    confirm.current?.close();
    try {
      await post(prefix + "/leave");
      void recorder.current?.finish();
      exit();
    }
    catch(e) { setError((e as Error).message); }
  }

  return <div className="arena">
    <header>
      <div className="brand"><Swords size={29}/><span>CODE<b>FIGHT</b></span></div>
      <span className="room-label">{room.mode === "PRIVATE" ? "Private" : "Random"} room · {room.id.slice(0,8)}</span>
      <div className="connection" data-online={connected}>{ended ? "Round over" : connected ? "Connected" : "Reconnecting…"}</div>
      <button className="leave" disabled={phase==="SETTLING"} onClick={() => ended ? exit() : confirm.current?.showModal()}>
        <LogOut size={16}/>{ended ? "Lobby" : "Leave room"}
      </button>
    </header>
    <div className="duel-layout">
      <div className="scoreboard">
        <Score name={handle} side="left" player={player} total={frame?.total ?? 10}/>
        <div className="clock" data-phase={phase}>
          <span><Clock3 size={14}/>{ended ? "Final" : live ? "Live" : phase === "READY" ? "Starts in" :
            phase==="SETTLING" ? "Settling" : "Matching"}</span>
          <strong>{phase === "READY" ? countdown : phase === "PREPARING" ? "VS" :
            ended ? "GG" : format(seconds)}</strong>
        </div>
        <Score name={room.opponent} side="right" player={opponent} total={frame?.total ?? 10}/>
      </div>
      {ended && <section className="result" role="status">
        <Trophy/><div><h2>{headline}</h2>
          <p>{reason[frame?.reason ?? ""]}</p></div>
        {record && saved && !lost && <ReplayButton id={room.id}/>}
        {record && !saved && !lost && phase==="FINISHED" && <span>Saving replay...</span>}
        <button onClick={exit}>Back to lobby</button>
      </section>}
      <div className="workspace">
        <section className="problem-pane">
          <div className="pane-bar"><Braces size={18}/>Problem<span>{problem?.difficulty}</span></div>
          <div className="statement">{problem ? <>
            <h1>{problem.title}</h1>
            <p>{problem.statement}</p>
            <p className="solve-hint">Return one answer from <code>solve</code>. The starter calls it once per test case.</p>
            <Examples input={problem.input} output={problem.output} explanation={problem.explanation}
              isText={isText} hasK={hasK}/>
            <h3>Input format</h3>
            <p>The first line gives the number of test cases <code>T</code>. Each case starts with <code>n</code>
              {hasK && <> and <code>k</code></>}. The next line contains {isText ?
                <>a string <code>s</code> of length <code>n</code></> :
                <><code>n</code> space-separated integers</>}.</p>
            <h3>Output format</h3>
            <p>The starter prints each returned integer on its own line. Use 64-bit integers for sums and counts.</p>
            <h3>Constraints</h3>
            {problem.constraints.split(" | ").map(line => <div className="limit" key={line}>{line}</div>)}
          </> : <><h1>Match found</h1><p>Waiting for both editors to load…</p></>}</div>
        </section>
        <section className="solution-pane">
          <div className="pane-bar"><CodeXml size={18}/>{languages[language][2]}
            <select aria-label="Language" value={language} onChange={e => {
              setLanguage(e.target.value as Language);
              sessionStorage.setItem("lang:"+room.id,e.target.value);
            }}>
              {Object.entries(languages).map(([value,[label]])=><option value={value} key={value}>{label}</option>)}
            </select>
          </div>
          <div className="editor-wrap">
            <Editor room={room.id} inputKind={inputKind} record={record} language={language} locked={!live || seconds===0} onReady={onReady} onChange={onChange}/>
            {phase==="READY" && <div className="countdown" aria-live="polite">Round starts in <b>{countdown}</b></div>}
          </div>
          <div className="judge-controls">
            {record && <div className="capture">{lost ? "Replay incomplete. Your result is unaffected." :
              ended ? "Private replay" : "Private replay enabled"}</div>}
            {diagnostic && <pre className="diagnostic">{diagnostic}</pre>}
            <div className="controls">
              <div className="judge-hint"><ShieldCheck size={17}/><strong>10 hidden tests</strong></div>
              <button className="submit-code" disabled={!live || !seconds || !connected || sending || player?.status==="RUNNING"} onClick={judge}>
                <Play size={15} fill="currentColor"/>{player?.status==="RUNNING" ? "Judging…" : "Submit code"}
              </button>
            </div>
            {error && <p role="alert">{error}</p>}
          </div>
        </section>
      </div>
    </div>
    <dialog ref={confirm}>
      <h2>Leave this duel?</h2>
      <p>{live ? "Your rival will win by forfeit." : "Leaving will cancel this round."}</p>
      <button className="action primary" onClick={()=>confirm.current?.close()}>Keep playing</button>
      <button className="action" onClick={leave}><Flag size={17}/>Confirm leave</button>
    </dialog>
  </div>;
}
