import { memo } from "react";
import { Activity } from "lucide-react";

export function Brand() {
  return <div className="brand">
    <svg width="34" height="34" viewBox="0 0 36 36" fill="currentColor" aria-hidden="true">
      <path d="M16 5h7L11 18l6 7-4 5L2 18zM20 31h-7l12-13-6-7 4-5 11 12z"/>
    </svg>
    CodeFight
  </div>;
}

// Two families of cubic contours meet in the middle. Only the small markers animate.
const Signal = memo(function Signal() {
  return <svg className="signal" viewBox="0 0 620 218" fill="none" aria-hidden="true">
    <defs>
      <pattern id="points" width="20" height="20" patternUnits="userSpaceOnUse">
        <circle cx="10" cy="10" r=".9" fill="#8ea8ad" opacity=".4"/>
      </pattern>
      <linearGradient id="fade">
        <stop stopColor="white" stopOpacity="0"/><stop offset=".17" stopColor="white"/>
        <stop offset=".8" stopColor="white"/><stop offset="1" stopColor="white" stopOpacity="0"/>
      </linearGradient>
      <mask id="edges"><rect width="620" height="218" fill="url(#fade)"/></mask>
    </defs>
    <g mask="url(#edges)">
      <rect width="620" height="218" fill="url(#points)"/>
      <path d="M0 170H620M170 0V218M430 0V218" stroke="#9db6c0" strokeOpacity=".25" strokeDasharray="2 5"/>
      {Array.from({length:29},(_,i)=><g key={i}>
        <path d={"M-10 "+(102+i*2)+" C90 100 127 "+(181-i*2)+" 210 "+(181-i*2)+
          " S350 "+(30+i*4)+" 430 "+(30+i*4)+" S560 "+(166-i*2)+" 640 120"}
          stroke="#80aaff" strokeWidth={i ? .85 : 1.7} opacity={i ? .52-i*.015 : 1}/>
        <path d={"M-10 "+(130+i)+" C65 138 95 "+(50+i*3.7)+" 170 "+(50+i*3.7)+
          " S305 "+(166-i*2.5)+" 398 "+(166-i*2.5)+" S530 55 640 "+(90+i*2.3)}
          stroke="#45e5b1" strokeWidth={i ? .9 : 1.8} opacity={i ? .62-i*.017 : 1}/>
      </g>)}
      <path d="M84 170h12m-6-6v12M344 50h12m-6-6v12M484 170h12m-6-6v12" stroke="#859298"/>
      {[[170,50],[430,30]].map(([x,y],i)=><g key={x} transform={"translate("+x+" "+y+")"}
          style={{color:i ? "#90b6ff" : "#50ebbb"}}>
        <circle r="13" fill="currentColor" opacity=".15" className="beacon"/>
        <circle r="5" fill="currentColor" stroke="#0b1012" strokeWidth="2"/>
      </g>)}
    </g>
  </svg>;
});

export function Intro({group,practice}:{group:boolean;practice:boolean}) {
  return <div className="intro">
    <div className="eyebrow"><Activity size={17}/>Live coding arena</div>
    <h1>{practice ? "One editor." : "One problem."}<br/>
      <span>{practice ? "One team." : group ? "Up to eight." : "Two coders."}</span>
    </h1>
    <p>{practice ? "Take turns writing code, chat through ideas and test your solution together. No timer." :
      group ? "Invite 2 to 8 players to a private race. Follow the live standings as each solution comes in." :
      "Go head-to-head on the same coding challenge. The first correct solution wins."}</p>
    <Signal/>
  </div>;
}
