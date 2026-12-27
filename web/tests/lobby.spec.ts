import { expect, test, type Page } from "@playwright/test";

async function easyAnswer(page:Page) {
  const answers:Record<string,string> = {
    "Best Sales Window":"max(sum(a[i:i+k]) for i in range(len(a)-k+1))",
    "Qualifying Scores":"sum(x>k for x in a)",
    "Longest Winning Streak":"max(map(len,''.join('10'[x!=k] for x in a).split('0')))",
    "Choose Your Contracts":"sum(sorted(a)[-k:])",
    "First Duplicate Character":"next((i for i,x in enumerate(s) if x in s[:i]),-1)",
    "Steepest Trail":"max([abs(x-y) for x,y in zip(a,a[1:])] or [0])",
    "Letters for a Sign":"len(set(s))",
    "Alternating Lock Code":"min(sum((i+x+b)%2 for i,x in enumerate(a)) for b in [0,1])",
    "Find the Pivot Index":"next((i for i in range(len(a)) if sum(a[:i])==sum(a[i+1:])),-1)",
    "Mountain Lookouts":"sum(x<y>z for x,y,z in zip(a,a[1:],a[2:]))",
  };
  await expect(page.locator(".problem-pane .pane-bar")).toContainText("EASY");
  const title=await page.locator(".statement h1").innerText();
  expect(answers[title],title).toBeTruthy();
  return answers[title];
}

// Insert a complete document. Synthesizing a sequence of Enter keys adds editor indentation.
async function replaceCode(page:Page, source:string) {
  await page.evaluate(text => window.CodeFightMonaco!.editor.getModels()[0].setValue(text),source);
}

async function enter(page: Page, name: string, url = "/") {
  await page.goto(url);
  await expect(page.getByRole("status")).toHaveText("Lobby online");
  await page.getByLabel("Your handle").fill(name);
}

test("a small starter edit earns a private Clean Solve badge", async ({page,browser}) => {
  test.setTimeout(75000);
  const rival=await browser.newPage();
  await enter(page,"lynx");
  await page.getByRole("checkbox",{name:/Save my private replay/}).check();
  await enter(rival,"kestrel");
  await page.getByRole("button",{name:"Easy",exact:true}).click();
  await page.getByText("Find opponent").click();
  await rival.getByText("Find opponent").click();
  const submit=page.getByRole("button",{name:"Submit code"});
  await expect(submit).toBeEnabled({timeout:18000});
  await page.getByLabel("Language").selectOption("python3");
  await expect(page.locator(".view-lines").first()).toContainText("def solve");
  const run=page.getByRole("button",{name:"Run code"});
  await run.click();
  await expect(page.locator(".run-summary")).toContainText(/^[01] \/ 2 public tests passed/,{timeout:15000});
  await expect(page.locator(".public-case")).toHaveCount(2);
  await expect(page.locator(".public-case div:nth-child(3) pre")).toHaveText(["0","0"]);
  await expect(rival.locator(".right .score-text")).toContainText("0/10");
  const code=await easyAnswer(page);
  await page.evaluate(solution=>{
    const m=window.CodeFightMonaco!.editor.getModels()[0];
    m.pushEditOperations([], [{range:{startLineNumber:3,startColumn:12,endLineNumber:3,endColumn:13},
      text:solution}],()=>null);
  },code);
  await expect(page.getByText("Code changed since this run.")).toBeVisible();
  await run.click();
  await expect(page.locator(".run-summary")).toHaveText("2 / 2 public tests passed",{timeout:15000});
  await expect(page.locator(".public-case strong")).toHaveText(["Passed","Passed"]);
  await expect(page.locator(".left .score-text")).toContainText("0/10");
  await submit.click();
  await expect(page.getByText("You win!")).toBeVisible({timeout:12000});
  await page.getByRole("button",{name:"My replay"}).click();
  await expect(page.getByText("Clean Solve",{exact:true})).toBeVisible();
  await expect(page.getByLabel("Replayed code")).toContainText(code);
  await expect(rival.getByRole("button",{name:"My replay"})).toHaveCount(0);
  await rival.close();
});

test("random queue survives refresh, matches a second guest, and releases both seats", async ({page, browser}) => {
  const rival = await browser.newPage();
  await enter(page, "byte");
  await page.getByRole("button",{name:"Medium",exact:true}).click();
  await page.getByRole("button", {name:"Find opponent"}).click();
  await expect(page.getByText("Cancel search")).toBeVisible();
  const before = await (await page.request.get("/api/lobby")).json();
  await page.reload();
  await expect(page.getByText("Cancel search")).toBeVisible();
  expect((await (await page.request.get("/api/lobby")).json()).ticket).toBe(before.ticket);
  await expect(page.getByText("Medium difficulty · 30 min")).toBeVisible();
  await enter(rival, "vector");
  await rival.getByRole("button",{name:"Medium",exact:true}).click();
  await rival.getByText("Find opponent").click();
  await expect(page.locator(".identity").getByText("vector")).toBeVisible();
  await expect(page.getByText(/Random room/)).toHaveText((await rival.getByText(/Random room/).innerText()));
  await expect(page.locator(".clock")).toHaveAttribute("data-phase","LIVE",{timeout:15000});
  await expect(rival.locator(".clock")).toHaveAttribute("data-phase","LIVE");
  await expect(page.locator(".clock strong")).toHaveText(/^(30:00|29:5\d)$/);
  await expect(page.locator(".worked")).toHaveCount(2);
  await expect(page.locator(".statement")).not.toContainText("unused");
  await expect(page.locator(".statement h1")).toHaveText(await rival.locator(".statement h1").innerText());
  await page.getByText("Leave room").click();
  await page.getByText("Confirm leave").click();
  await expect(rival.getByText("You win!")).toBeVisible();
  await rival.getByText("Back to lobby").click();
  await expect(rival.getByText("Find opponent")).toBeVisible();
  await rival.close();
});

test("mobile invite is explicit, single-use and does not leak through the URL", async ({page, browser}) => {
  test.setTimeout(60000);
  await page.setViewportSize({width:390,height:844});
  await enter(page, "ninja");
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await page.getByRole("button",{name:"Hard",exact:true}).click();
  await expect(page.getByLabel("Private round duration")).toHaveValue("0");
  await page.getByText("Create private room").click();
  const link = await page.getByLabel("Room link").inputValue();
  expect(link).toContain("/#invite=");
  const rival = await browser.newPage();
  await enter(rival, "hex", link);
  expect(rival.url()).not.toContain("#invite");
  await expect(page.getByText("Room ready")).toBeVisible();
  for (const guest of [page,rival]) await expect(guest.getByText("Hard difficulty · 60 min")).toBeVisible();
  await rival.getByText("Join private room").click();
  await expect(page.locator(".identity").getByText("hex")).toBeVisible();
  await expect(page.locator(".clock")).toHaveAttribute("data-phase","LIVE",{timeout:15000});
  await expect(page.getByLabel("Language")).toHaveValue("cpp20");
  await page.getByRole("button",{name:"Run code"}).click();
  await expect(page.locator(".public-case div:nth-child(3) pre")).toHaveText(["0","0"],{timeout:15000});
  await expect(rival.locator(".right .score-text")).toContainText("0/10");
  await expect(rival.getByText(/^Private room · /)).toBeVisible();
  await rival.getByText("Leave room").click();
  await rival.getByText("Confirm leave").click();
  await expect(rival.getByText("Find opponent")).toBeVisible();
  await rival.goto(link);
  await expect(rival.getByText("Join private room")).toBeDisabled();
  await expect(rival.getByText(/expired, used or host offline/)).toBeVisible();
  await rival.close();
});

test("live progress, private drafts, reconnection and a real Python solve", async ({page,browser}) => {
  test.setTimeout(50000);
  const rival = await browser.newPage();
  // Drop one verdict before the app receives it. The next SYNC must repair the gap.
  await rival.addInitScript(() => {
    const Native = WebSocket;
    window.WebSocket = class extends Native {
      constructor(url:string | URL, protocols?:string | string[]) {
        super(url, protocols);
        this.addEventListener("message", event => {
          if (event.data.includes('"status":"WA"') && !sessionStorage.getItem("dropped")) {
            sessionStorage.setItem("dropped", "1");
            event.stopImmediatePropagation();
          }
        });
      }
    };
  });
  const frames: string[] = [];
  rival.on("websocket", ws => ws.on("framereceived", ({payload}) => frames.push(String(payload))));
  await enter(page, "night_owl");
  await page.getByRole("checkbox", {name:/Save my private replay/}).check();
  await enter(rival, "fox");
  await page.getByRole("button",{name:"Easy",exact:true}).click();
  await page.getByText("Find opponent").click();
  const start = Date.now();
  await rival.getByText("Find opponent").click();
  for (const p of [page,rival]) {
    await expect(p.locator(".monaco-editor").first()).toBeVisible({timeout:10000});
    await expect(p.locator(".clock")).toHaveAttribute("data-phase","READY");
  }
  console.log("Both editors ready after %d ms",Date.now()-start);
  await expect(page.getByText("Submit code",{exact:true})).toBeEnabled({timeout:7000});
  await page.getByLabel("Language").selectOption("python3");
  await page.locator(".monaco-editor .view-lines").first().click();
  await page.keyboard.press("Control+a");
  const room = (await (await page.request.get("/api/lobby")).json()).match.id;
  const replay = "/api/matches/"+room+"/replay";
  expect((await page.request.get(replay)).status()).toBe(404);
  const oracle=await easyAnswer(page);
  const draft=await page.evaluate(()=>window.CodeFightMonaco!.editor.getModels()[0].getValue());
  const parser=draft.slice(draft.indexOf("    n"),draft.indexOf("    print("));
  await replaceCode(page,`# private_code_marker
import time
for i in range(int(input())):
${parser}    print(${oracle} if i == 0 else -999999999999999, flush=True)
    time.sleep(0.08)
`);
  await page.getByRole("button",{name:"Submit code"}).click();
  await expect(rival.locator(".score.right")).toContainText("Wrong answer",{timeout:8500});
  expect(await rival.evaluate(() => sessionStorage.getItem("dropped"))).toBe("1");
  await expect(rival.locator(".score.right")).toContainText("1/10");
  await page.reload();
  await expect(page.locator(".view-lines").first()).toContainText("private_code_marker");
  await expect(page.locator(".score.left")).toContainText("1/10");
  await page.getByLabel("Language").selectOption("cpp20");
  await page.locator(".monaco-editor .view-lines").first().click();
  await page.keyboard.press("Control+a");
  await page.keyboard.insertText("#error secret_compile_detail");
  await page.getByRole("button",{name:"Submit code"}).click();
  await expect(page.locator(".diagnostic")).toContainText("secret_compile_detail",{timeout:10000});
  await expect(rival.locator(".score.right")).toContainText("Compilation error");
  await page.getByLabel("Language").selectOption("python3");
  await page.locator(".monaco-editor .view-lines").first().click();
  await page.keyboard.press("Control+a");
  await replaceCode(page,`for _ in range(int(input())):
${parser}    print(${oracle})
`);
  await page.getByRole("button",{name:"Submit code"}).click();
  await expect(rival.getByText("Rival wins")).toBeVisible();
  await expect(page.getByText("You win!")).toBeVisible();
  await page.getByRole("button",{name:"My replay",exact:true}).click();
  const film = page.getByRole("dialog",{name:"Private replay"});
  await expect(film.getByLabel("Replayed code")).toContainText(oracle);
  await expect(film.getByText("Unverified solve")).toBeVisible();
  await film.getByRole("button",{name:"Start",exact:true}).click();
  await expect(film.getByLabel("Replayed code")).toContainText("#include");
  await film.getByRole("button",{name:"Accepted"}).click();
  await expect(film.getByLabel("Replayed code")).toContainText(oracle);
  await film.getByRole("button",{name:"Close replay"}).click();
  expect((await rival.request.get(replay)).status()).toBe(404);
  expect(await (await rival.request.get("/api/replays")).json()).toEqual([]);
  const saved=await (await page.request.get(replay)).json();
  expect(JSON.stringify(saved)).toContain("private_code_marker");
  await page.getByText("Back to lobby").click();
  await page.getByText("My replays").click();
  await page.locator(".film-item").first().click();
  await expect(film.getByLabel("Replayed code")).toContainText(oracle);
  expect(frames.join(" ")).not.toMatch(/replay|badge|private_code_marker|secret_compile_detail|scenario|language|digest|answerKey|generator|source|seed/i);
  expect(frames.some(raw => raw.includes("RUNNING") && raw.includes('"passed":1'))).toBeTruthy();
  await rival.close();
});

test("incompatible searches wait until a player switches to Any", async ({page,browser})=>{
  const rival=await browser.newPage();
  await enter(page,"alpha");
  await enter(rival,"beta");
  await page.getByRole("button",{name:"Hard",exact:true}).click();
  await page.getByText("Find opponent").click();
  await expect(page.getByText("Cancel search")).toBeVisible();
  await rival.getByRole("button",{name:"Easy",exact:true}).click();
  await rival.getByText("Find opponent").click();
  await expect(rival.getByText("Cancel search")).toBeVisible();
  await rival.getByText("Switch to Any").click();
  for (const guest of [page,rival])
    await expect(guest.locator(".problem-pane .pane-bar")).toContainText("HARD",{timeout:15000});
  await expect(page.locator(".clock")).toHaveAttribute("data-phase","LIVE",{timeout:10000});
  await expect(page.locator(".clock strong")).toHaveText(/^(60:00|59:5\d)$/);
  await page.getByText("Leave room").click();
  await page.getByText("Confirm leave").click();
  await rival.close();
});

test("three friends race, reconnect, solve, withdraw and start a rematch",async ({page,browser})=>{
  test.setTimeout(110000);
  page.setDefaultTimeout(12000);
  const second=await browser.newPage();
  const third=await browser.newPage({viewport:{width:390,height:844}});
  try {
    second.setDefaultTimeout(12000);
    third.setDefaultTimeout(12000);
    await enter(page,"sprinter");
    await page.getByRole("button",{name:"Group race"}).click();
    await page.getByRole("button",{name:"Easy",exact:true}).click();
    await page.getByLabel("Player limit").selectOption("3");
    await page.getByRole("button",{name:"Create race"}).click();
    const link=await page.getByLabel("Race link").inputValue();
    expect(link).toContain("/#race=");
    await expect(page.getByRole("button",{name:"Start race"})).toBeDisabled();
    for (const [guest,name] of [[second,"runner"],[third,"chaser"]] as const) {
      await enter(guest,name,link);
      expect(guest.url()).not.toContain("#race");
      await guest.getByRole("button",{name:"Join race"}).click();
      await guest.getByRole("button",{name:"Ready up"}).click();
    }
    await expect(page.locator(".race-roster li")).toHaveCount(3);
    await expect(third.locator(".race-roster li")).toHaveCount(3);
    expect(await third.evaluate(()=>document.documentElement.scrollWidth)).toBe(390);
    await page.getByRole("button",{name:"Ready up"}).click();
    await page.getByRole("button",{name:"Start race"}).click();
    for (const guest of [page,second,third]) {
      await expect(guest.locator(".clock")).toHaveAttribute("data-phase","LIVE",{timeout:30000});
      await expect(guest.locator(".race-board [role=listitem]")).toHaveCount(3);
      await expect(guest.locator(".statement h1")).toHaveText(await page.locator(".statement h1").innerText());
    }

    await third.getByLabel("Language").selectOption("python3");
    await expect(third.locator(".view-lines").first()).toContainText("def solve");
    await replaceCode(third,"input()\nprint(input().split()[0], input())");
    await third.getByRole("button",{name:"Custom input"}).click();
    const input=third.locator(".custom-fields textarea");
    const value=(await input.getAttribute("placeholder"))==="banana" ? "abc" : "4, -2, 10";
    await input.fill(value);
    const parameter=third.locator(".custom-fields input");
    if (await parameter.count()) await parameter.fill("2");
    await third.getByRole("button",{name:"Run code"}).click();
    await expect(third.locator(".test-panel pre")).toHaveText("3 "+value.replaceAll(",",""),{timeout:15000});
    expect(await third.evaluate(()=>document.documentElement.scrollWidth)).toBe(390);
    await expect(page.locator(".race-board")).not.toContainText("Solved");
    expect(await third.locator(".solution-pane").evaluate(pane=>{
      const controls=pane.querySelector(".controls")!.getBoundingClientRect();
      return controls.bottom<=pane.getBoundingClientRect().bottom;
    })).toBe(true);
    await third.getByRole("button",{name:"Close test cases"}).click();
    await replaceCode(third,"print('debug')\nprint(1)\nprint(2)");
    await third.getByRole("button",{name:"Run code"}).click();
    await expect(third.locator(".run-summary")).toContainText("Unexpected output",{timeout:15000});
    await expect(third.locator(".test-panel pre").last()).toHaveText("debug\n1\n2");
    await third.getByRole("button",{name:"Close test cases"}).click();
    const title=await page.locator(".statement h1").innerText();
    await page.getByLabel("Language").selectOption("python3");
    await expect(page.locator(".view-lines").first()).toContainText("def solve");
    const draft=await page.evaluate(()=>window.CodeFightMonaco!.editor.getModels()[0].getValue());
    await replaceCode(page,draft.replace("return 0","return "+await easyAnswer(page)));
    await page.getByRole("button",{name:"Submit code"}).click();
    await expect(second.locator(".race-board [role=listitem]").first()).toContainText("Solved",{timeout:15000});
    await expect(second.getByRole("button",{name:"Submit code"})).toBeEnabled();
    await second.reload();
    await expect(second.locator(".race-board [role=listitem]").first()).toContainText("sprinter",{timeout:12000});
    await expect(second.locator(".race-board [role=listitem]").first()).toContainText("#1");
    for (const guest of [second,third]) {
      await guest.getByRole("button",{name:"Withdraw"}).click();
      await guest.getByRole("button",{name:"Confirm leave"}).click();
      await expect(guest.locator(".race-roster")).toBeVisible();
    }
    await expect(page.getByText("You win!")).toBeVisible({timeout:10000});
    await page.getByRole("button",{name:"Back to race room"}).click();
    for (const guest of [page,second]) await guest.getByRole("button",{name:"Ready up"}).click();
    await page.getByRole("button",{name:"Start rematch"}).click();
    await expect(page.locator(".clock")).toHaveAttribute("data-phase","LIVE",{timeout:22000});
    await expect(page.locator(".statement h1")).not.toHaveText(title);
    await expect(page.locator(".race-board [role=listitem]")).toHaveCount(2);
    await expect(third.getByText(/Round 2 is underway/)).toBeVisible();
    await third.getByRole("button",{name:"Leave group"}).click();
    await expect(third.getByText("Find opponent")).toBeVisible();
  } finally {
    await second.close();
    await third.close();
  }
});

test("practice keeps the host connected through sustained edits and restores chat after a socket close",async ({page,browser})=>{
  test.setTimeout(60000);
  const peer=await browser.newPage();
  const reactErrors:string[]=[];
  for (const p of [page,peer]) {
    p.on("pageerror",e=>reactErrors.push(e.message));
    p.on("console",m=>{
      if (m.type()==="error" && /useEffect|order of Hooks|Rendered (more|fewer) hooks/i.test(m.text()))
        reactErrors.push(m.text());
    });
  }
  const button=(p:Page,name:string)=>p.getByRole("button",{name,exact:true});
  const code=(p:Page)=>p.evaluate(()=>window.CodeFightMonaco?.editor.getModels()[0]?.getValue());
  let connections=0;
  let disconnect!:()=>Promise<void>;
  await page.routeWebSocket("**/api/group-ws/*",socket=>{
    connections++;
    const server=socket.connectToServer();
    disconnect=async ()=>{
      await socket.close({code:1008});
      await server.close();
    };
  });
  try {
    await enter(page,"host");
    await button(page,"Practice").click();
    await button(page,"Create practice").click();
    const link=await page.getByLabel("Practice link").inputValue();
    await button(page,"I agree to share").click();
    await enter(peer,"teammate",link);
    await button(peer,"Join practice").click();
    await button(peer,"I agree to share").click();
    await button(page,"Start practice").click();
    for (const p of [page,peer]) await expect.poll(()=>code(p),{timeout:12000}).toContain("int main");
    const initial=connections;
    // Catch even a single frame of dimmed controls or changing status text.
    const watchers=await Promise.all([page,peer].map(p=>p.evaluateHandle(()=>{
      const changes:string[]=[];
      const observer=new MutationObserver(records=>{
        for (const r of records) changes.push(r.target.textContent ?? "");
      });
      for (const node of document.querySelectorAll(".practice .connection, .team-bar, .controls, .practice select"))
        observer.observe(node,{subtree:true,attributeFilter:["disabled"],childList:true,characterData:true});
      return {observer,changes};
    })));
    for (let i=1;i<=20;i++) {
      await replaceCode(page,"// edit "+i);
      await expect(page.locator(".practice .connection")).toHaveAttribute("title","Synced · r"+(i+1));
    }
    await expect.poll(()=>code(peer)).toBe("// edit 20");
    for (const watcher of watchers) {
      expect(await watcher.evaluate(({observer,changes})=>{observer.disconnect();return changes;})).toEqual([]);
      await watcher.dispose();
    }
    await button(page,"Give control to teammate").click();
    await expect(peer.getByLabel("Language")).toBeEnabled();
    expect(connections).toBe(initial);
    await disconnect();
    await expect(page.locator(".practice .connection")).toHaveText("Reconnecting…");
    await replaceCode(peer,"// teammate kept editing");
    await peer.getByRole("textbox",{name:"Message"}).fill("still here");
    await button(peer,"Send message").click();
    await expect.poll(()=>code(page),{timeout:10000}).toBe("// teammate kept editing");
    await expect(page.locator(".chat-line span")).toHaveText("still here");
    await expect(page.getByLabel("Language")).toBeDisabled();
    await button(page,"Take control").click();
    await expect(page.getByLabel("Language")).toBeEnabled();
    await replaceCode(page,"// queued before interruption");
    await disconnect();
    await expect(page.locator(".practice .connection")).toHaveText("Reconnecting…");
    await expect(page.getByLabel("Language")).toBeDisabled();
    await expect.poll(()=>code(peer),{timeout:10000}).toBe("// queued before interruption");
    await page.locator(".chat-members summary").click();
    page.once("dialog",dialog=>dialog.accept());
    await button(page,"Remove").click();
    await expect(peer.getByText(/room or session has expired/)).toBeVisible();
    await expect(peer.locator(".practice")).toHaveCount(0);
    await button(page,"End practice").click();
    await button(page,"Confirm").click();
    await button(page,"Leave group").click();
    expect(reactErrors).toEqual([]);
  } finally {
    await peer.close();
  }
});

test("three teammates share one editor, chat, hand off, judge and vote",async ({page,browser})=>{
  test.setTimeout(100000);
  const second=await browser.newPage();
  const phone=await browser.newPage({viewport:{width:390,height:844}});
  const guests=[page,second,phone];
  const button=(p:Page,name:string)=>p.getByRole("button",{name,exact:true});
  const code=(p:Page)=>p.evaluate(()=>window.CodeFightMonaco?.editor.getModels()[0]?.getValue());
  try {
    for (const p of guests) p.setDefaultTimeout(12000);
    await enter(page,"atlas");
    await button(page,"Practice").click();
    await button(page,"Easy").click();
    await button(page,"Create practice").click();
    const link=await page.getByLabel("Practice link").inputValue();
    await button(page,"I agree to share").click();
    await expect(button(page,"Start practice")).toBeDisabled();
    for (const [p,name] of [[second,"delta"],[phone,"echo"]] as const) {
      await enter(p,name,link);
      await button(p,"Join practice").click();
      await button(p,"I agree to share").click();
    }
    await button(page,"Start practice").click();
    for (const p of guests) await expect.poll(()=>code(p),{timeout:15000}).toContain("int main");
    await expect(second.getByLabel("Language")).toBeDisabled();
    await expect(page.locator(".clock")).toHaveCount(0);
    await expect(phone.locator(".pane-divider")).toBeHidden();
    expect(await phone.locator(".solution-pane").evaluate(pane=>{
      const controls=pane.querySelector(".controls")!.getBoundingClientRect();
      return controls.bottom<=pane.getBoundingClientRect().bottom;
    })).toBe(true);
    await page.getByRole("textbox",{name:"Message"}).fill("<b>try a loop</b>");
    await button(page,"Send message").click();
    await expect(second.locator(".chat-line span")).toHaveText("<b>try a loop</b>");
    await expect(second.locator(".chat-line span b")).toHaveCount(0);
    await expect(phone.locator(".drawer-toggle b")).toHaveText("1");
    await phone.locator(".drawer-toggle").click();
    await expect(phone.locator(".chat-line")).toContainText("atlas");
    await button(phone,"Close chat").click();
    expect(await phone.evaluate(()=>document.documentElement.scrollWidth)).toBe(390);
    await replaceCode(page,"// shared cpp");
    await expect.poll(()=>code(second)).toBe("// shared cpp");
    await button(second,"Request control").click();
    await expect(page.locator(".team-bar")).toContainText("Requested");
    await button(page,"Give control to delta").click();
    await expect(second.getByLabel("Language")).toBeEnabled();
    await second.getByLabel("Language").selectOption("python3");
    await expect.poll(()=>code(phone)).toContain("def solve");
    const solution=(await code(second))!.replace("return 0","return "+await easyAnswer(second));
    // Hold each save until the click so an action using the old revision fails the test.
    const actions:string[]=[];
    second.on("request",r=>{
      if (/\/groups\/[^/]+\/(run|submit)$/.test(r.url())) actions.push(r.url().split("/").pop()!);
    });
    async function clickBeforeSave(source:string,label:string,fail=false) {
      let release!:()=>void;
      const gate=new Promise<void>(resolve=>{release=resolve;});
      await second.route("**/api/groups/*/edit",async route=>{
        await gate;
        if (fail) await route.fulfill({status:409,json:{detail:"Save rejected."}});
        else await route.continue();
      },{times:1});
      const count=actions.length;
      try {
        await replaceCode(second,source);
        await expect(second.locator(".practice .connection")).toHaveAttribute("title","Saving…");
        await button(second,label).click({timeout:3000});
        expect(actions).toHaveLength(count);
      } finally {release();}
    }
    await clickBeforeSave("broken draft","Submit as team",true);
    await expect(second.locator(".team-error")).toContainText("Save rejected.");
    expect(actions).toEqual([]);
    await clickBeforeSave("print(71)\nprint(72)","Run examples");
    await expect(phone.locator(".team-result")).toContainText("Program output",{timeout:15000});
    await expect(phone.locator(".team-result pre").first()).toHaveText("71\n72");
    await clickBeforeSave(solution,"Submit as team");
    await expect(page.locator(".team-result")).toContainText("Accepted · 10/10",{timeout:15000});
    await expect.poll(()=>code(page)).toBe(solution);
    expect(actions).toEqual(["run","submit"]);
    await second.context().setOffline(true);
    await button(page,"Take control").click();
    await expect(page.getByLabel("Language")).toBeEnabled();
    await page.getByLabel("Language").selectOption("cpp20");
    await expect.poll(()=>code(page)).toBe("// shared cpp");
    await second.context().setOffline(false);
    await second.reload();
    await expect.poll(()=>code(second),{timeout:12000}).toBe("// shared cpp");
    await expect(second.getByLabel("Language")).toBeDisabled();
    await expect(second.locator(".team-result")).toContainText("Earlier draft");
    const title=await page.locator(".statement h1").innerText();
    await page.locator(".next-vote").click();
    await second.locator(".next-vote").click();
    await expect(phone.locator(".statement h1")).not.toHaveText(title);
    await expect.poll(()=>code(page)).toContain("int main");
    await button(page,"End practice").click();
    await button(page,"Confirm").click();
    for (const p of guests) {
      await expect(button(p,"I agree to share")).toBeVisible();
      await button(p,"Leave group").click();
    }
  } finally {
    await second.close();
    await phone.close();
  }
});
