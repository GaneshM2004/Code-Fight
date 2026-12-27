import { useEffect, useRef, useState, type ReactNode } from "react";
import { ListChecks, Play, Terminal, X } from "lucide-react";
import { request } from "./api";
import type { Language } from "./editor";
import "./test-console.css";

export function publicCases(input:string,output:string,isText:boolean,hasK:boolean) {
  const [count,...lines]=input.trim().split(/\r?\n/);
  const results=output.trim().split(/\r?\n/);
  if (Number(count)!==results.length || lines.length!==2*results.length) return [];
  return results.map((answer,i)=>{
    const [,k]=lines[2*i].trim().split(/\s+/);
    const values=lines[2*i+1].trim();
    const arg=isText ? 's = "'+values+'"' : "a = ["+values.split(/\s+/).join(", ")+"]";
    return {input:arg+(hasK ? ", k = "+k : ""),expected:answer.trim()};
  });
}

type Mode = "public" | "custom";
type Feedback = {status:string;output:string;truncated:boolean};
type Props = {
  samples: ReturnType<typeof publicCases>; isText:boolean; hasK:boolean;
  prefix:string; language:Language; revision:number; source:()=>string;
  disabled:boolean; verdicts:Record<string,string>; children:ReactNode;
};

function equal(line:string,expected:string) {
  const value=line.trim();
  return value.length<=21 && /^[+-]?\d+$/.test(value) && BigInt(value)===BigInt(expected);
}

function PublicResults({samples,result}:{samples:Props["samples"];result?:Feedback}) {
  const output=result?.status==="OUTPUT" ? result.output : undefined;
  const lines=output ? output.replace(/\r\n?/g,"\n").replace(/\n$/,"").split("\n") : [];
  const extra=lines.length>samples.length || result?.truncated;
  const passed=samples.filter((s,i)=>equal(lines[i] ?? "",s.expected)).length;
  return <>
    {output!==undefined && <strong className="run-summary" data-pass={!extra && passed===samples.length}>
      {extra ? "Unexpected output · Print one answer per case" : passed+" / "+samples.length+" public tests passed"}
    </strong>}
    {samples.map(({input,expected},i)=>{
      const ok=equal(lines[i] ?? "",expected);
      return <div className="public-case" key={i}>
        <div><b>Case {i+1}</b><pre>{input}</pre></div>
        <div>Expected<pre>{expected}</pre></div>
        <div>Your output<pre>{output===undefined || extra ? "—" : lines[i]?.trim() || "(empty)"}</pre></div>
        <strong data-pass={ok}>{output!==undefined && !extra && (ok ? "Passed" : "Failed")}</strong>
      </div>;
    })}
    {extra && <div>Program output<pre>{output}</pre></div>}
  </>;
}

export function TestConsole({samples,isText,hasK,prefix,language,revision,source,disabled,verdicts,children}:Props) {
  const [mode,setMode]=useState<Mode>("public");
  const [open,setOpen]=useState(false);
  const [values,setValues]=useState("");
  const [k,setK]=useState("");
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState("");
  const [last,setLast]=useState<{data:Feedback;mode:Mode;revision:number;language:Language}>();
  const active=useRef(false);
  useEffect(()=>{
    active.current=true;
    return ()=>{active.current=false;};
  },[]);
  const result=last?.mode===mode ? last.data : undefined;

  async function run() {
    setOpen(true);
    setError("");
    setLast(undefined);
    const text=source();
    if (!text.trim()) return setError("Load a solution in the editor first.");
    if (new TextEncoder().encode(text).length>65536) return setError("Maximum source size is 64 KiB.");
    if (mode==="custom") {
      if (!values.trim()) return setError(isText ? "Enter a lowercase word." : "Enter your array.");
      if (hasK && (!/^[+-]?\d+$/.test(k.trim()) || Number(k)<-2147483648 || Number(k)>2147483647))
        return setError("Enter a 32-bit integer for k.");
    }
    setBusy(true);
    try {
      const custom=mode==="custom" ? {values,k:hasK ? Number(k) : undefined} : undefined;
      const {id}=await request<{id:string}>(prefix+"/runs",{language,source:text,custom});
      const until=Date.now()+60000;
      while (active.current && Date.now()<until) {
        await new Promise(resolve=>setTimeout(resolve,600));
        if (!active.current) return;
        const data=await request<Feedback>(prefix+"/runs/"+id);
        if (data.status!=="RUNNING") {
          setLast({data,mode,revision,language});
          return;
        }
      }
      setError("Run expired. Try again.");
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  function close() {
    setOpen(false);
    setMode("public");
    setError("");
  }

  function choose(next:Mode) {
    setError("");
    if (open && mode===next) return close();
    setOpen(true);
    setMode(next);
  }
  function edited() {
    setError("");
    if (last?.mode==="custom") setLast(undefined);
  }

  return <>
    {open && <div className="test-panel" role="region" aria-label="Test cases">
      <div className="test-caption">
        <span>{mode==="public" ? "Public examples" : "One custom case"} · Private run. Submit checks 10 hidden tests.</span>
        <button aria-label="Close test cases" onClick={close} disabled={busy}><X size={16}/></button>
      </div>
      {mode==="custom" && <div className="custom-fields">
        <label>{isText ? "Word (s)" : "Array (a)"}
          <textarea disabled={busy} rows={1} maxLength={65536} value={values} spellCheck={false}
            placeholder={isText ? "banana" : "4, -2, 7, 1"} onChange={e=>{edited();setValues(e.target.value);}}/>
        </label>
        {hasK && <label>k<input disabled={busy} value={k} maxLength={11} placeholder="2"
          onChange={e=>{edited();setK(e.target.value);}}/></label>}
      </div>}
      <div aria-live="polite">
        {busy && <span>Running in the sandbox…</span>}
        {error && <span role="alert">{error}</span>}
        {result && (last?.revision!==revision || last.language!==language) &&
          <div className="stale">Code changed since this run.</div>}
        {result && result.status!=="OUTPUT" && <div className="run-failure">
          {verdicts[result.status] ?? "Run failed"}{result.output && <pre>{result.output}</pre>}
        </div>}
        {mode==="public" ? <PublicResults samples={samples} result={result}/> :
          result?.status==="OUTPUT" && <div>Your output<pre>{result.output || "(empty)"}</pre></div>}
        {result?.truncated && <span>Showing the first 16 KiB of output.</span>}
      </div>
    </div>}
    <div className="controls">
      <button className="test-toggle" disabled={busy || !samples.length} aria-pressed={open && mode==="public"}
        onClick={()=>choose("public")}><ListChecks size={16}/>Public tests ({samples.length})</button>
      <button className="test-toggle" disabled={busy || !samples.length} aria-pressed={open && mode==="custom"}
        onClick={()=>choose("custom")}><Terminal size={16}/>Custom input</button>
      <button className="run-code" disabled={disabled || busy} onClick={run}>
        <Play size={14}/>{busy ? "Running…" : "Run code"}</button>
      {children}
    </div>
  </>;
}
