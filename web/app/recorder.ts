import type { Language } from "./editor";

export type Kind = "OPEN" | "EDIT" | "PASTE" | "UNDO" | "REDO" | "COMPOSE" |
  "HIDDEN" | "VISIBLE" | "PULSE" | "SUBMIT";
export type Operation = {kind:Kind; at:number; remove:number; text:string; lang?:Language};
export type Recorded = Operation & {ms:number};
type Batch = {first:number; events:Recorded[]};
type Pending = {next:number; last:number; batches:Batch[]; tail:Recorded[]};

const bytes = (value:unknown) => new TextEncoder().encode(JSON.stringify(value)).length;

// Keep exact unacknowledged batch boundaries across reloads, including a lost ACK.
export class Recorder {
  private key:string;
  private state:Pending;
  private start=0;
  private busy:Promise<void> | null=null;
  private stopped=false;
  private failed=false;
  private timer=0;
  private pulse=0;
  private retryAfter=0;

  constructor(private room:string, private disabled:()=>void) {
    this.key="record:"+room;
    this.state=JSON.parse(sessionStorage.getItem(this.key) || "null") ??
      {next:1,last:0,batches:[],tail:[]};
  }

  begin(elapsed:number, lang:Language, source:string) {
    this.start=performance.now()-Math.max(0,elapsed);
    this.open(lang,source);
    this.visibility();
    document.addEventListener("visibilitychange",this.visibility);
    window.addEventListener("pagehide",this.hide);
    this.timer=window.setInterval(()=>void this.flush(),1000);
    this.pulse=window.setInterval(()=>this.signal("PULSE"),5000);
  }

  private hide=()=>{this.signal("HIDDEN"); void this.flush();};
  private visibility=()=>{
    this.signal(document.hidden ? "HIDDEN":"VISIBLE");
    if (document.hidden) void this.flush();
  };

  signal(kind:Kind) {return this.add({kind,at:0,remove:0,text:""});}
  open(lang:Language,text:string) {this.add({kind:"OPEN",at:0,remove:0,lang,text});}

  private save() {
    try {sessionStorage.setItem(this.key,JSON.stringify(this.state));}
    catch {this.fail();}
  }

  private fail() {
    this.failed=true;
    this.disabled();
    this.detach();
    sessionStorage.removeItem(this.key);
  }

  add(op:Operation):number|undefined {
    if (this.stopped || this.failed) return;
    const s=this.state;
    if (s.next>12000 || op.text.length>65536 || s.batches.length>=64) {
      this.fail();
      return;
    }
    if (s.tail.length && bytes(s.tail)+bytes(op)>390000) this.seal();
    s.last=Math.max(s.last,Math.round(performance.now()-this.start));
    s.tail.push({...op,ms:s.last});
    const seq=s.next++;
    this.save();
    if (s.tail.length>=32 || op.kind==="SUBMIT") void this.flush();
    return seq;
  }

  private seal() {
    const s=this.state;
    if (!s.tail.length) return;
    s.batches.push({first:s.next-s.tail.length,events:s.tail});
    s.tail=[];
    this.save();
  }

  async flush() {
    if (this.failed) return;
    this.seal();
    if (this.busy) return this.busy;
    if (performance.now()<this.retryAfter || !this.state.batches.length) return;
    this.busy=this.upload();
    try {await this.busy;} finally {this.busy=null;}
  }

  private async upload() {
    const queue=this.state.batches;
    while (queue.length && !this.failed) {
      const batch=queue[0];
      try {
        const response=await fetch("/api/matches/"+this.room+"/replay",{
          method:"POST",headers:{"Content-Type":"application/json","X-Code-Fight":"1"},
          body:JSON.stringify(batch),signal:AbortSignal.timeout(4000),
        });
        if (response.status===429 || response.status>=500) throw Error();
        if (!response.ok || (await response.json()).through !== batch.first+batch.events.length-1) {
          this.fail();
          return;
        }
        queue.shift();
        if (!this.failed) this.save();
      } catch {
        this.retryAfter=performance.now()+1000;
        return;
      }
    }
  }

  detach() {
    this.stopped=true;
    window.clearInterval(this.timer);
    window.clearInterval(this.pulse);
    document.removeEventListener("visibilitychange",this.visibility);
    window.removeEventListener("pagehide",this.hide);
  }

  async finish() {
    this.detach();
    for (let i=0;i<3 && !this.failed;i++) {
      await this.flush();
      if (!this.state.batches.length) break;
      await new Promise(resolve=>setTimeout(resolve,1100));
    }
    if (this.state.batches.length) this.fail();
    sessionStorage.removeItem(this.key);
  }
}
