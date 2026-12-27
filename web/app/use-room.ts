import { useCallback, useEffect, useRef, useState } from "react";

import type { InputKind } from "./editor";

export type Room = { id:string; mode:"RANDOM" | "PRIVATE" | "RACE"; seat:number; opponent:string };
export type Player = { seat:number; handle:string; ready:boolean; ordinal?:number; passed:number; status?:string; place?:number; provisional?:boolean; withdrawn?:boolean };
type Frame = {
  id:string; revision:number; serverTime:number;
  phase:"PREPARING"|"READY"|"LIVE"|"SETTLING"|"FINISHED"|"VOID";
  startsAt?:number; deadline?:number; winner?:number; reason?:string;
  problem?:{inputKind:InputKind;explanation?:string;difficulty:string;title:string;statement:string;constraints:string;input:string;output:string};
  players:Player[]; total:number;
};

export function useRoom(id:string) {
  const socket = useRef<WebSocket | null>(null);
  const editorReady = useRef(false);
  const [connected, setConnected] = useState(false);
  const [frame, setFrame] = useState<Frame>();
  const [now, setNow] = useState(0);

  const onReady = useCallback(() => {
    if (editorReady.current) return;
    editorReady.current = true;
    if (socket.current?.readyState === WebSocket.OPEN) socket.current.send("READY");
  }, []);

  useEffect(() => {
    let closed = false;
    let terminal = false;
    let revision = -1;
    let failures = 0;
    let received = performance.now();
    let serverTime = 0;
    let retry: ReturnType<typeof setTimeout>;
    function connect() {
      const protocol = location.protocol === "https:" ? "wss:" : "ws:";
      const ws = new WebSocket(protocol + "//" + location.host + "/api/ws/" + id);
      socket.current = ws;
      received = performance.now();
      ws.onopen = () => {
        if (closed) return ws.close();
        if (editorReady.current) ws.send("READY");
      };
      ws.onmessage = event => {
        const next:Frame = JSON.parse(event.data);
        if (closed || next.id !== id || next.revision < revision || ws !== socket.current ||
            (next.revision === revision && next.serverTime < serverTime)) return;
        revision = next.revision;
        failures = 0;
        received = performance.now();
        serverTime = next.serverTime;
        setConnected(true);
        setNow(serverTime);
        setFrame(next);
        if (["FINISHED","VOID"].includes(next.phase)) {
          terminal = true;
          ws.close();
        }
      };
      ws.onclose = () => {
        if (closed || terminal || ws !== socket.current) return;
        setConnected(false);
        retry = setTimeout(connect, Math.min(5000, 300 * 2 ** failures++));
      };
    }
    connect();
    const tick = setInterval(() => {
      if (!terminal) setNow(serverTime + performance.now() - received);
    }, 150);
    const sync = setInterval(() => {
      if (terminal) return;
      if (performance.now() - received > 12000) socket.current?.close();
      else if (socket.current?.readyState === WebSocket.OPEN) socket.current.send("SYNC");
    }, 4000);
    return () => {
      closed = true;
      clearTimeout(retry);
      clearInterval(sync);
      clearInterval(tick);
      socket.current?.close();
    };
  }, [id]);

  return {frame, now, connected, onReady};
}
