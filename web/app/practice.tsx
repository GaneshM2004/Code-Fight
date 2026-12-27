import { useCallback, useEffect, useRef, useState } from "react";
import { Braces, CodeXml, Flag, LogOut, Play } from "lucide-react";
import { PaneDivider } from "./pane-divider";
import { Brand } from "./scenery";
import { Editor, languages } from "./editor";
import { Examples, verdicts } from "./arena";
import { publicCases } from "./test-console";
import { Chat, type Group, type Draft } from "./group";


type Props={invite:()=>void;group:Group; draft:Draft; leave:()=>void; finish:()=>void; error:string};

function PracticeConnection({online,dirty,revision}:{online:boolean;dirty:boolean;revision:number}) {
  const [slow,setSlow]=useState(false);
  useEffect(()=>{
    setSlow(false);
    if (!online || !dirty) return;
    const timer=setTimeout(()=>setSlow(true),1500);
    return ()=>clearTimeout(timer);
  },[online,dirty,revision]);
  return <div className="connection" data-online={online}
    title={!online ? "Reconnecting…" : dirty ? "Saving…" : "Synced · r"+revision}>
    {!online ? "Reconnecting…" : slow && dirty ? "Saving…" : "Connected"}
  </div>;
}

export function Practice({invite,group,draft:d,leave,finish,error}:Props) {
  const {send,online,state,me}=group;
  const people=state!.members;
  const writer=people.find(p=>p.id===d.writer);
  const mine=d.leased && me!.id===d.writer;
  const [message,setMessage]=useState("");
  const [pending,setPending]=useState(false);
  const [loaded,setLoaded]=useState(false);
  const [buffer,setBuffer]=useState<{source:string;revision:number}>();
  const [saving,setSaving]=useState(false);
  const [confirm,setConfirm]=useState<"finish"|"leave">();
  const saved=useRef(d.revision);
  const inFlight=useRef(false);
  const firstEdit=useRef(0);
  const afterSave=useRef<{action:string;extra:object;source:string;language:Draft["language"]}|null>(null);
  const problem=d.problem;
  const cases=publicCases(problem.input,problem.output,problem.inputKind.startsWith("STRING"),problem.inputKind.endsWith("_K"));
  const result=d.result;
  const dirty=!!buffer || saving;
  const blocked=!online || !mine || pending || !loaded;

  // Keep local keystrokes while an earlier batch is in flight. Never rebase onto a different writer.
  const edit=useCallback((source:string)=>{
    firstEdit.current ||= Date.now();
    setBuffer({source,revision:saved.current});
  },[]);
  const onReady=useCallback(()=>setLoaded(true),[]);
  useEffect(()=>{
    if (!buffer && !saving) saved.current=d.revision;
  },[buffer,saving,d.revision]);
  useEffect(()=>{
    if (!mine) {
      setBuffer(undefined);
      return;
    }
    if (!online || !buffer || inFlight.current || d.revision<buffer.revision) return;
    if (buffer.source===d.source && d.revision>=buffer.revision) {
      saved.current=d.revision;
      setBuffer(undefined);
      return;
    }
    const timer=setTimeout(async()=>{
      firstEdit.current=0;
      inFlight.current=true;
      setSaving(true);
      try {
        const revision=await send("edit",{session:d.session,generation:d.generation,
          revision:buffer.revision,source:buffer.source});
        saved.current=revision;
        setBuffer(latest=>latest ? {...latest,revision} : undefined);
        setMessage("");
      } catch(e) {
        if (afterSave.current) {
          afterSave.current=null;
          setPending(false);
        }
        setMessage((e as Error).message+" Reloading the shared draft.");
        setBuffer(undefined);
      } finally { inFlight.current=false;setSaving(false); }
    },Math.max(0,Math.min(180,firstEdit.current+400-Date.now())));
    return ()=>clearTimeout(timer);
  },[online,mine,buffer,saving,send,d.session,d.generation,d.source,d.revision]);

  useEffect(()=>{
    if (!mine || !online) return;
    // The next heartbeat refreshes the lease state even if renewal fails.
    const timer=setInterval(()=>void send("renew",{session:d.session,generation:d.generation}).catch(()=>{}),5000);
    return ()=>clearInterval(timer);
  },[mine,online,d.session,d.generation,send]);

  const perform=useCallback(async(action:string,extra:object)=>{
    try { await send(action,{session:d.session,generation:d.generation,revision:d.revision,...extra}); }
    catch(e) {setMessage((e as Error).message);}
    finally {setPending(false);}
  },[send,d.session,d.generation,d.revision]);

  function act(action:string,extra:object={}) {
    if (pending || !online) return;
    setPending(true);
    setMessage("");
    if (dirty) {
      afterSave.current={action,extra,source:buffer?.source ?? d.source,language:d.language};
    } else void perform(action,extra);
  }
  // Lock only after a click. Wait for both the save response and the matching
  // shared snapshot. Session and ownership generation changes remount Practice.
  useEffect(()=>{
    const queued=afterSave.current;
    if (!queued) return;
    if (online && mine && queued.language===d.language) {
      if (dirty) return;
      if (d.source===queued.source) {
        afterSave.current=null;
        void perform(queued.action,queued.extra);
        return;
      }
    }
    afterSave.current=null;
    setPending(false);
    setMessage("Action cancelled. Check the shared draft and try again.");
  },[pending,online,mine,dirty,d.language,d.source,perform]);
  const voters=people.filter(p=>p.shared && p.online);
  const votes=voters.filter(p=>p.voted).length;
  return <div className="arena practice">
    <header>
      <Brand/>
      <span className="practice-label">Practice · Untimed</span>
      <PracticeConnection online={online} dirty={dirty} revision={d.revision}/>
      {me?.host && <button className="leave" onClick={invite}>Invite</button>}
      {me?.host && <button className="leave" onClick={()=>setConfirm("finish")}>End practice</button>}
      <button className="leave" onClick={()=>setConfirm("leave")}><LogOut size={15}/>Leave</button>
    </header>
    <div className="team-bar">
      <strong>{mine ? "You’re editing" : writer && d.leased ? writer.handle+" is editing" : "Editor available"}</strong>
      {people.map(p=><div className="team-member" key={p.id} data-writer={p.id===d.writer && d.leased}>
        #{p.slot} {p.handle}{p.host && " · Host"}{!p.online ? " · Offline" : p.requested ? " · Requested" : ""}
        {p.shared && p.online && p.id!==me?.id && p.id!==d.writer && (mine || me?.host) &&
          <button aria-label={"Give control to "+p.handle} disabled={!online || pending}
            onClick={()=>act("give",{target:p.id})}>Give control</button>}
      </div>)}
      {!mine && (me?.host || !writer || !d.leased ?
        <button disabled={!online || pending} onClick={()=>act("claim")}>Take control</button> :
        <button disabled={!online || pending || me?.requested} onClick={()=>act("ask")}>
          {me?.requested ? "Control requested" : "Request control"}</button>)}
      <button className="next-vote" disabled={!online || pending || me?.voted} onClick={()=>act("vote")}
        title="A majority of online members switches the question and clears all shared drafts">
        <Flag size={13}/>Next question · {votes}/{Math.floor(voters.length/2)+1}</button>
    </div>
    {(message || error) && <div className="team-error" role="alert">{message || error}</div>}
    {confirm && <div className="team-confirm">
      {confirm==="finish" ? "End practice and delete all shared drafts?" : "Leave this practice group?"}
      <button className="leave" onClick={()=>setConfirm(undefined)}>Cancel</button>
      <button className="leave" onClick={()=>{setConfirm(undefined);if (confirm==="finish") finish();else leave();}}>Confirm</button>
    </div>}
    <div className="workspace">
      <section className="problem-pane">
        <div className="pane-bar"><Braces size={16}/>Problem<span data-tier={problem.difficulty}>{problem.difficulty}</span></div>
        <div className="statement">
          <h1>{problem.title}</h1>
          <p>{problem.statement}</p>
          <p className="solve-hint">Complete <code>solve</code>. The starter handles input and output.</p>
          <Examples samples={cases} explanation={problem.explanation}/>
          <h3>Constraints</h3>{problem.constraints.split(" | ").map(x=><div key={x} className="limit">{x}</div>)}
        </div>
      </section>
      <PaneDivider/>
      <section className="solution-pane">
        <div className="pane-bar"><CodeXml size={17}/>{languages[d.language][2]}
          <select aria-label="Language" disabled={blocked} value={d.language} onChange={e=>act("language",{language:e.target.value})}>
            {Object.entries(languages).map(([id,[name]])=><option key={id} value={id}>{name}</option>)}
          </select>
        </div>
        <div className="editor-wrap">
          <Editor key={d.language} room={d.session} shared={buffer?.source ?? d.source} language={d.language}
            inputKind={problem.inputKind} locked={!mine || !online || pending} record={false} onChange={edit} onReady={onReady}/>
        </div>
        <div className="judge-controls">
          {result && <div className="team-result" role="status">
            <b>{result.hidden ? "Team submission" : "Public examples"} · {languages[result.language][0]} · r{result.revision}</b>
            {(result.revision!==d.revision || dirty) && <span> · Earlier draft</span>}
            <div>{result.status==="OUTPUT" ? "Program output" : verdicts[result.status] ?? result.status}
              {result.hidden && ["AC","WA"].includes(result.status) && " · "+result.passed+"/10"}</div>
            {result.status==="OUTPUT" ? <div><pre>{result.output || "(empty)"}</pre>Expected
              <pre>{cases.map(c=>c.expected).join("\n")}</pre></div> : result.output && <pre>{result.output}</pre>}
          </div>}
          <div className="controls">
            <button className="run-code" disabled={blocked || result?.status==="RUNNING"} onClick={()=>act("run")}>
              <Play size={15}/>Run examples</button>
            <button className="submit-code" disabled={blocked || result?.status==="RUNNING"} onClick={()=>act("submit")}>Submit as team</button>
          </div>
        </div>
      </section>
      <Chat team group={group}/>
    </div>
  </div>;
}
