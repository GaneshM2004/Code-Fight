"use client";

import { useEffect, useRef, useState } from "react";
import { ShieldAlert } from "lucide-react";
import type { Operation } from "./recorder";
import starters from "./starters.json";
import type { editor as Monaco } from "monaco-editor";

type Engine = { editor: typeof Monaco };
declare global {
  interface Window { CodeFightMonaco?: Engine }
}

export const languages = {
  cpp20: ["C++20", "cpp", "main.cpp"],
  java21: ["Java 21", "java", "Main.java"],
  python3: ["Python 3", "python", "main.py"],
  pypy3: ["PyPy3", "python", "main.py"],
  c: ["C", "c", "main.c"],
};
export type Language = keyof typeof languages;

let loading: Promise<Engine> | undefined;
export function preloadEditor() {
  if (!loading) loading = new Promise<Engine>((resolve, reject) => {
    const css = document.createElement("link");
    css.rel = "stylesheet";
    css.href = "/monaco/editor.css";
    const script = document.createElement("script");
    script.src = "/monaco/editor.js";
    script.onload = () => window.CodeFightMonaco ? resolve(window.CodeFightMonaco) : reject();
    script.onerror = reject;
    document.head.append(css, script);
  });
  return loading;
}

export type InputKind = keyof typeof starters;

export function Editor({room, shared, inputKind, language, locked, record, onReady, onChange}: {
  room: string; shared?:string; inputKind: InputKind; language: Language; locked: boolean; record: boolean; onReady: () => void; onChange: (source:string, lang:Language, edits?:Operation[]) => void;
}) {
  const applying = useRef(false);
  const collaborative = shared!==undefined;
  const container = useRef<HTMLDivElement>(null);
  const instance = useRef<Monaco.IStandaloneCodeEditor | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [failed, setFailed] = useState(false);
  const [warning, setWarning] = useState(false);

  useEffect(() => {
    const host = container.current!;
    let timer:number;
    function warn() {
      setWarning(true);
      window.clearTimeout(timer);
      timer=window.setTimeout(()=>setWarning(false),4000);
    }
    function block(event:Event) {
      event.preventDefault();
      event.stopImmediatePropagation();
      warn();
    }
    function shortcut(event:KeyboardEvent) {
      if (event.isComposing || event.getModifierState("AltGraph")) return;
      if (((event.ctrlKey || event.metaKey) && (event.code==="KeyV" || event.key.toLowerCase()==="v"))
          || (event.shiftKey && event.key==="Insert")) block(event);
    }
    function beforeInput(event:InputEvent) {
      if (event.inputType.startsWith("insertFromPaste") || event.inputType==="insertFromDrop") block(event);
    }
    // Capture before Monaco can edit the model, write a draft or emit a replay event.
    const listeners=new AbortController();
    const options={capture:true,signal:listeners.signal};
    host.addEventListener("keydown",shortcut,options);
    host.addEventListener("paste",block,options);
    host.addEventListener("beforeinput",beforeInput,options);
    host.addEventListener("drop",block,options);
    // The editor menu can read the clipboard without firing a browser paste event.
    const commands=loaded ? ["editor.action.clipboardPasteAction","editor.action.pasteAs","editor.action.pasteAsText"]
      .map(id=>window.CodeFightMonaco!.editor.addCommand({id,run:warn})) : [];
    return () => {
      listeners.abort();
      commands.forEach(command=>command.dispose());
      window.clearTimeout(timer);
    };
  }, [loaded]);

  useEffect(() => {
    let disposed = false;
    preloadEditor().then(({editor}) => {
      if (disposed || !container.current) return;
      editor.defineTheme("arena", {
        base: "vs-dark", inherit: true, rules: [
          {token:"keyword", foreground:"97baff"}, {token:"comment", foreground:"86969f"},
          {token:"string", foreground:"7ddab8"}, {token:"number", foreground:"f4c690"},
        ],
        colors: {"editor.background":"#101417", "editor.lineHighlightBackground":"#191f24",
          "editorLineNumber.foreground":"#74818b", "editorCursor.foreground":"#55e2b3"},
      });
      instance.current = editor.create(container.current, {
        model:null, theme:"arena", automaticLayout:true, minimap:{enabled:false}, readOnly:true,
        fontFamily:"JetBrains Mono, monospace", fontSize:14, lineHeight:23, lineNumbersMinChars:3,
        scrollBeyondLastLine:false, padding:{top:14}, ariaLabel:"Solution editor",
        stickyScroll:{enabled:false}, roundedSelection:false, tabSize:4, wordWrap:"on",
        pasteAs:{enabled:false}, dropIntoEditor:{enabled:false}, dragAndDrop:false,
      });
      setLoaded(true);
    }).catch(() => {if (!disposed) setFailed(true);});
    return () => {disposed = true; instance.current?.dispose(); instance.current = null;};
  }, []);

  useEffect(() => {
    if (!loaded || !instance.current || !window.CodeFightMonaco) return;
    const key = "draft:" + room + ":" + language;
    const model = window.CodeFightMonaco.editor.createModel(
      collaborative ? "" : sessionStorage.getItem(key) ?? starters[inputKind][language], languages[language][1]);
    instance.current.setModel(model);
    const host = container.current!;
    let composing = false;
    const start = () => {composing=true;};
    const end = () => {composing=false;};
    if (record) {
      host.addEventListener("compositionstart",start,true);
      host.addEventListener("compositionend",end,true);
    }
    if (!collaborative) onChange(model.getValue(),language);
    const sub = model.onDidChangeContent(event => {
      if (applying.current) return;
      const kind = event.isUndoing ? "UNDO" : event.isRedoing ? "REDO" :
        composing ? "COMPOSE" : "EDIT";
      // Monaco offsets address the old UTF-16 model. Apply highest offsets first.
      const edits = record ? [...event.changes].sort((a,b)=>b.rangeOffset-a.rangeOffset) : [];
      onChange(model.getValue(),language,edits.map(change=>({
        kind,at:change.rangeOffset,remove:change.rangeLength,text:change.text,
      })));
      if (collaborative) return;
      if (model.getValueLength() <= 65536) sessionStorage.setItem(key, model.getValue());
      else sessionStorage.removeItem(key);
    });
    onReady();
    return () => {
      host.removeEventListener("compositionstart",start,true);
      host.removeEventListener("compositionend",end,true);
      sub.dispose();
      model.dispose();
    };
  }, [loaded, room, inputKind, language, record, onReady, onChange, collaborative]);

  useEffect(()=>{
    const model=instance.current?.getModel();
    if (!model || shared===undefined || model.getValue()===shared) return;
    applying.current=true;
    try { model.setValue(shared); } finally { applying.current=false; }
  },[loaded,room,language,shared]);

  useEffect(() => {instance.current?.updateOptions({readOnly:locked});}, [locked, loaded]);

  return <>
    <div className="code-host" ref={container}/>
    {warning && !locked && <div className="paste-warning" role="alert">
      <ShieldAlert size={18} aria-hidden="true"/>
      <span><strong>Paste blocked.</strong> Type your solution in the editor.</span>
    </div>}
    {!loaded && <div className="editor-loading">{failed ? "Editor unavailable. Reload this tab." : "Loading editor…"}</div>}
  </>;
}
