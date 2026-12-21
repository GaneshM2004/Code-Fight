// Hand-drawn tiles, mirrored around the lobby. No client-side randomness during hydration.
export function Fighter({ side }: { side: "left" | "right" }) {
  return <div className={"fighter " + side}>
    <svg viewBox="0 0 110 95" fill="#0b0d18" shapeRendering="crispEdges">
      {/* scarf */}
      <path fill="var(--shade)" d="M52 36H35v-5H23v-4H10v3H4v-5h7v-3h15v3h12v4h15zM45 36H25v4H12v4H3v-1h5v-4h10v-5h24z"/>
      <path fill="currentColor" d="M8 24h5v-2h13v2h5v2h7v3h11v3H35v-3h-9v-3H12v1H8zM14 40h5v-3h6v-3h9v2h-7v3h-6v2h-7z"/>
      {/* boots and stance */}
      <path d="M40 50h23v5h9v7h4v13h4v4h5v5H62v-6h2V67H50v6h-6v5h-6v6H16v-5h5v-4h6v-7h5V57h8z"/>
      <path fill="#303148" d="M42 54h18v4h9v5h3v13h-5V65H49v-4H39zM32 69h5v-6h6v6h-3v5h-9zM24 77h9v3H21v-1h3zM69 78h8v2h-8z"/>
      <path fill="var(--shade)" d="M34 60h5v9h-5zM27 71h4v5h-4zM66 68h8v5h-8zM59 57h11v4H59zM39 57h17v3H39z"/>
      <path fill="currentColor" d="M57 56h13v2H57zM71 61h3v7h-3zM73 68h2v8h-2zM78 78h3v2h-3zM33 69h9v2h-9zM37 75h5v2h-5z"/>
      {/* armor */}
      <path d="M41 30h18v4h7v6h11v9H60v8H36v-6H26v-9h5v-6h10z"/>
      <path fill="#292b43" d="M44 36h11v4h9v4h-6v7H46v-7h-8v-5h6zM30 43h5v-5h8v5h-5v5h-8zM65 41h10v5H65z"/>
      <path fill="var(--shade)" d="M39 41h7v6h-5v3h-7v-5h5zM37 52h22v4H37zM58 36h7v6h-7z"/>
      <path fill="currentColor" d="M35 38h9v3h-9zM31 42h4v3h-4zM59 39h5v3h-5zM66 40h7v2h-7zM50 52h9v3h-9zM55 46h4v3h-4z"/>
      {/* hood and mask */}
      <path d="M38 16h5v-5h8V8h14v4h5v5h4v13h-5v6h-8v3H44v-4h-6z"/>
      <path fill="#393b54" d="M41 18h5v-5h7v-3h11v4h4v5H53v3h-7v5h-5z"/>
      <path fill="var(--shade)" d="M43 17h5v-4h14v2H51v3h-5v3h-3zM39 28h6v-5h8v-3h19v3H54v5H43v4h-4zM42 32h13v-3h5v4h8v3H56v3h-7v-3h-7z"/>
      <path fill="currentColor" d="M53 8h12v3H53zM65 11h5v5h-3v-3h-2zM70 16h3v5h-3zM57 25h14v3H60v-1h-3zM42 30h9v2h-9zM50 33h10v2H50zM61 34h7v2h-7z"/>
      <path fill="white" d="M65 25h6v2h-6z"/>
      {/* energy blade */}
      <path fill="var(--shade)" d="M61 56l41-41v6L64 59z"/>
      <path fill="currentColor" d="M77 40l26-26v4L79 43zM75 37l9 9-2 2-9-9z"/>
      <path fill="white" d="M79 41l23-24v2L80 42z"/>
      <path d="M71 42h7v7h-7z"/><path fill="#525774" d="M73 43h4v3h-4z"/>
      {/* platform */}
      <path d="M20 84h67v2h9v4h-9v2H20v-2h-9v-4h9z"/>
      <path fill="currentColor" d="M20 84h67v1H20zM11 87h9v1h-9zM87 87h9v1h-9zM30 91h47v1H30z"/>
      <path fill="var(--shade)" d="M20 86h67v2H20z"/>
    </svg>
  </div>;
}

export function Scenery() {
  return <div className="scenery" aria-hidden>
    <div className="stars"/>
    <div className="skyline">{Array.from({length: 44}, (_, i) =>
      <i key={i} style={{height: (15 + (i * 37 + i * i * 3) % 70) + "%"}} />)}</div>
    <div className="floor"/>
    <Fighter side="left"/><Fighter side="right"/>
  </div>;
}
