"use client";

import { useEffect, useRef, useState } from "react";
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

export function Editor({room, language, locked, record, onReady, onChange}: {
  room: string; language: Language; locked: boolean; record: boolean; onReady: () => void; onChange: (source:string, lang:Language, edits?:Operation[]) => void;
}) {
  const container = useRef<HTMLDivElement>(null);
  const instance = useRef<Monaco.IStandaloneCodeEditor | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let disposed = false;
    preloadEditor().then(({editor}) => {
      if (disposed || !container.current) return;
      editor.defineTheme("arena", {
        base: "vs-dark", inherit: true, rules: [
          {token:"keyword", foreground:"c49aff"}, {token:"comment", foreground:"80899e"},
          {token:"string", foreground:"c4ee86"}, {token:"number", foreground:"ffb578"},
        ],
        colors: {"editor.background":"#101119", "editor.lineHighlightBackground":"#191b26",
          "editorLineNumber.foreground":"#65697f", "editorCursor.foreground":"#b5ff49"},
      });
      instance.current = editor.create(container.current, {
        model:null, theme:"arena", automaticLayout:true, minimap:{enabled:false}, readOnly:true,
        fontFamily:"JetBrains Mono, monospace", fontSize:14, lineHeight:23, lineNumbersMinChars:3,
        scrollBeyondLastLine:false, padding:{top:14}, ariaLabel:"Solution editor",
        stickyScroll:{enabled:false}, roundedSelection:false, tabSize:4, wordWrap:"on",
      });
      setLoaded(true);
    }).catch(() => {if (!disposed) setFailed(true);});
    return () => {disposed = true; instance.current?.dispose(); instance.current = null;};
  }, []);

  useEffect(() => {
    if (!loaded || !instance.current || !window.CodeFightMonaco) return;
    const key = "draft:" + room + ":" + language;
    const model = window.CodeFightMonaco.editor.createModel(
      sessionStorage.getItem(key) ?? starters[language], languages[language][1]);
    instance.current.setModel(model);
    const host = container.current!;
    let pasting = false;
    let composing = false;
    const paste = () => { pasting=true; setTimeout(()=>{pasting=false;},0); };
    const start = () => {composing=true;};
    const end = () => {composing=false;};
    if (record) {
      host.addEventListener("paste",paste,true);
      host.addEventListener("compositionstart",start,true);
      host.addEventListener("compositionend",end,true);
    }
    onChange(model.getValue(),language);
    const sub = model.onDidChangeContent(event => {
      const kind = event.isUndoing ? "UNDO" : event.isRedoing ? "REDO" :
        pasting ? "PASTE" : composing ? "COMPOSE" : "EDIT";
      // Monaco offsets address the old UTF-16 model. Apply highest offsets first.
      const edits = record ? [...event.changes].sort((a,b)=>b.rangeOffset-a.rangeOffset) : [];
      onChange(model.getValue(),language,edits.map(change=>({
        kind,at:change.rangeOffset,remove:change.rangeLength,text:change.text,
      })));
      if (model.getValueLength() <= 65536) sessionStorage.setItem(key, model.getValue());
      else sessionStorage.removeItem(key);
    });
    onReady();
    return () => {
      host.removeEventListener("paste",paste,true);
      host.removeEventListener("compositionstart",start,true);
      host.removeEventListener("compositionend",end,true);
      sub.dispose();
      model.dispose();
    };
  }, [loaded, room, language, record, onReady, onChange]);

  useEffect(() => {instance.current?.updateOptions({readOnly:locked});}, [locked, loaded]);

  return <>
    <div className="code-host" ref={container}/>
    {!loaded && <div className="editor-loading">{failed ? "Editor unavailable. Reload this tab." : "Loading editor…"}</div>}
  </>;
}
