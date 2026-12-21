"use client";

import { useEffect, useRef, useState } from "react";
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

const python = `def solve(a, k):
    # Return one result per case
    return 0

for _ in range(int(input())):
    n, k = map(int, input().split())
    a = list(map(int, input().split()))
    print(solve(a, k))
`;

const starters: Record<Language, string> = {
  python3: python, pypy3: python,
  cpp20: `#include <bits/stdc++.h>
using namespace std;

long long solve(const vector<int>& a, int k) {
    // Return one result per case
    return 0;
}

int main() {
    ios::sync_with_stdio(false);
    cin.tie(nullptr);

    int t;
    cin >> t;
    while (t--) {
        int n, k;
        cin >> n >> k;
        vector<int> a(n);
        for (int& x : a) cin >> x;
        cout << solve(a, k) << '\\n';
    }
}
`,
  java21: `import java.util.*;

public class Main {
    static long solve(int[] a, int k) {
        // Return one result per case
        return 0L;
    }

    public static void main(String[] args) {
        Scanner in = new Scanner(System.in);
        int t = in.nextInt();
        while (t-- > 0) {
            int n = in.nextInt(), k = in.nextInt();
            int[] a = new int[n];
            for (int i = 0; i < n; i++) a[i] = in.nextInt();
            System.out.println(solve(a, k));
        }
    }
}
`,
  c: `#include <stdio.h>

long long solve(int a[], int n, int k) {
    // Return one result per case
    return 0;
}

int main(void) {
    int t;
    scanf("%d", &t);
    while (t--) {
        int n, k, a[100000];
        scanf("%d %d", &n, &k);
        for (int i = 0; i < n; i++) scanf("%d", &a[i]);
        printf("%lld\\n", solve(a, n, k));
    }
    return 0;
}
`
};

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

export function Editor({room, language, locked, onReady, onChange}: {
  room: string; language: Language; locked: boolean; onReady: () => void; onChange: (source:string) => void;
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
    onChange(model.getValue());
    const sub = model.onDidChangeContent(() => {
      onChange(model.getValue());
      if (model.getValueLength() <= 65536) sessionStorage.setItem(key, model.getValue());
      else sessionStorage.removeItem(key);
    });
    onReady();
    return () => {sub.dispose(); model.dispose();};
  }, [loaded, room, language, onReady, onChange]);

  useEffect(() => {instance.current?.updateOptions({readOnly:locked});}, [locked, loaded]);

  return <>
    <div className="code-host" ref={container}/>
    {!loaded && <div className="editor-loading">{failed ? "Editor unavailable. Reload this tab." : "Loading editor…"}</div>}
  </>;
}
