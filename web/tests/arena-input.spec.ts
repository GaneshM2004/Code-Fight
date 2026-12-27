import { expect, test, type Page } from "@playwright/test";

// Keep these UI checks independent of the live matchmaking queue and judge.
test("rival search stays animated through polls and accessible with reduced motion", async ({page}) => {
  await page.emulateMedia({reducedMotion:"no-preference"});
  await page.route("**/api/**",route=>route.fulfill({json:{
    handle:"test_player",state:"QUEUED",ticket:"search",
  }}));
  await page.goto("/");
  const sweep=page.locator(".radar-sweep");
  await expect(sweep).toBeVisible();
  const rotation=()=>sweep.evaluate(el=>getComputedStyle(el).transform);
  const first=await rotation();
  await expect.poll(rotation).not.toBe(first);
  await expect(page.getByRole("timer")).not.toHaveText("00:00");
  await page.setViewportSize({width:390,height:844});
  await page.emulateMedia({reducedMotion:"reduce"});
  const slow=await rotation();
  await expect.poll(rotation).not.toBe(slow);
  await page.getByRole("button",{name:"Pause radar"}).click();
  await expect(sweep).toHaveCSS("animation-play-state","paused");
  await page.reload();
  await expect(sweep).toHaveCSS("animation-play-state","paused");
  await page.getByRole("button",{name:"Resume radar"}).click();
  const resumed=await rotation();
  await expect.poll(rotation).not.toBe(resumed);
  const clock=page.getByRole("timer");
  await expect(clock).not.toHaveText(await clock.innerText());
  await expect(page.getByRole("button",{name:"Cancel search"})).toBeInViewport();
});

async function openDuel(page:Page,record:boolean,problem?:object) {
  const match={id:"test-duel",mode:"PRIVATE",seat:1,opponent:"rival"};
  await page.addInitScript(on=>sessionStorage.setItem("replayOptIn",on ? "yes":"no"),record);
  await page.route("**/api/lobby",route=>route.fulfill({json:{handle:"test_player",state:"PAIRED",match}}));
  await page.route("**/api/matches/*/replay",route=>{
    const {first,events}=route.request().postDataJSON();
    return route.fulfill({json:{through:first+events.length-1}});
  });
  await page.routeWebSocket("**/api/ws/*",socket=>{
    const startsAt=Date.now();
    socket.onMessage(()=>socket.send(JSON.stringify({
      id:match.id,revision:1,phase:"LIVE",serverTime:Date.now(),startsAt,deadline:startsAt+(problem ? 3600000 : 600000),problem,
      players:[{seat:1,ready:true},{seat:2,ready:true}],total:10,
    })));
  });
  await page.goto("/");
  await expect(page.getByRole("button",{name:"Submit code"})).toBeEnabled({timeout:15000});
}

test("Run code identifies an outdated API and preserves specific room errors", async ({page})=>{
  await openDuel(page,false,{
    title:"Sum of Subarray Minimums",difficulty:"HARD",inputKind:"ARRAY",
    statement:"Sum the subarray minimums.",input:"2\n4\n3 1 2 4\n2\n-2 -2",
    output:"17\n-6",constraints:"1 <= n <= 6000",
  });
  const run=page.getByRole("button",{name:"Run code"});
  await expect(run).toBeEnabled();
  const route="**/api/matches/*/runs";
  await page.route(route,r=>r.fulfill({status:404,json:{error:"Not Found"}}));
  await run.click();
  const alert=page.locator(".test-panel [role=alert]");
  await expect(alert).toContainText("stop.bat, then start.bat");
  await page.route(route,r=>r.fulfill({status:404,json:{detail:"Room not found"}}));
  await run.click();
  await expect(alert).toHaveText("Room not found");
  await page.route(route,r=>r.fulfill({status:502,body:"Bad Gateway"}));
  await run.click();
  await expect(alert).toContainText("Test run unavailable (HTTP 502)");
});

for (const record of [false,true]) {
  test("paste is blocked before edits with replay "+(record ? "on":"off"),async ({page})=>{
    await openDuel(page,record);
    const content=()=>page.evaluate(()=>window.CodeFightMonaco!.editor.getModels()[0].getValue());
    const original=await content();
    await page.locator(".monaco-editor .view-lines").first().click();
    await page.keyboard.press("Control+a");
    await page.keyboard.press("Control+v");
    const warning=page.getByRole("alert").filter({hasText:"Paste blocked"});
    await expect(warning).toBeVisible();
    expect(await content()).toBe(original);
    await page.keyboard.press("Shift+Insert");
    await page.keyboard.press("Control+Shift+v");
    const blocked=await page.evaluate(()=>{
      const input=document.activeElement!;
      const data=new DataTransfer();
      data.setData("text/plain","must never be inserted");
      const options={bubbles:true,cancelable:true};
      return [
        new ClipboardEvent("paste",{...options,clipboardData:data}),
        new InputEvent("beforeinput",{...options,inputType:"insertFromPaste",data:"blocked"}),
        new DragEvent("drop",{...options,dataTransfer:data}),
      ].map(event=>!input.dispatchEvent(event));
    });
    expect(blocked).toEqual([true,true,true]);
    expect(await content()).toBe(original);
    await page.keyboard.type("hello");
    expect(await content()).toBe("hello");
    await page.keyboard.press("Control+z");
    expect(await content()).toBe(original);
    await page.getByLabel("Language").selectOption("python3");
    await expect.poll(content).toContain("def solve");
    const python=await content();
    await expect(warning).toBeHidden({timeout:6000});
    await page.locator(".monaco-editor .view-lines").first().click({button:"right"});
    // Monaco ignores mouse-up for the first 100 ms after opening a menu.
    await page.getByText("Paste",{exact:true}).first().click({delay:180});
    await expect(warning).toBeVisible();
    expect(await content()).toBe(python);
  });
}

test("each pair-distance example shows only its own input, answer and explanation",async ({page})=>{
  await openDuel(page,false,{
    title:"Kth Smallest Pair Distance",difficulty:"HARD",inputKind:"ARRAY_K",
    statement:"Return the kth smallest pair distance.",
    input:"2\n4 3\n1 6 1 3\n3 1\n4 4 9",output:"2\n0",
    explanation:"The third distance is 2. | The equal values have distance 0.",
    constraints:"1 <= k <= n(n-1)/2",
  });
  const first=page.getByRole("article",{name:"Example 1"});
  const second=page.getByRole("article",{name:"Example 2"});
  await expect(first.locator("dd")).toHaveText(["a = [1, 6, 1, 3], k = 3","2"]);
  await expect(first.locator(".worked")).toHaveText("The third distance is 2.");
  await expect(second.locator("dd")).toHaveText(["a = [4, 4, 9], k = 1","0"]);
  await expect(second.locator(".worked")).toHaveText("The equal values have distance 0.");
});

test("subarray minimums uses a one-argument starter and explains the total",async ({page})=>{
  await openDuel(page,false,{
    title:"Sum of Subarray Minimums",difficulty:"HARD",inputKind:"ARRAY",
    statement:"Take the minimum of every nonempty contiguous subarray and return their sum.",
    input:"2\n4\n3 1 2 4\n2\n-2 -2",output:"17\n-6",
    explanation:"The total is 10 + 4 + 2 + 1 = 17. | All three minimums are -2.",
    constraints:"1 <= n <= 6000",
  });
  const code=()=>page.evaluate(()=>window.CodeFightMonaco!.editor.getModels()[0].getValue());
  await expect.poll(code).toContain("solve(const vector<int>& a)");
  await expect(page.getByText("Input format")).toBeVisible();
  await expect(page.locator(".example dd")).toHaveText(["a = [3, 1, 2, 4]","17","a = [-2, -2]","-6"]);
  await expect(page.locator(".worked").first()).toContainText("10 + 4 + 2 + 1 = 17");
  await expect(page.locator(".statement")).not.toContainText(/\bk\b/);
  await page.getByLabel("Language").selectOption("python3");
  await expect.poll(code).toContain("def solve(a):");
  expect(await code()).not.toMatch(/\bk\b/);
});

test("string tasks read the word directly",async ({page})=>{
  await openDuel(page,false,{
    title:"Substrings with Exactly K Distinct Letters",difficulty:"HARD",inputKind:"STRING_K",
    statement:"Count all substrings containing exactly k different letters.",
    input:"1\n4 2\nabac",output:"4",explanation:"The substrings are ab, aba, ba and ac.",
    constraints:"1 <= k <= 26",
  });
  await expect(page.locator(".statement")).toContainText("a string s of length n");
  await expect(page.locator(".example dd")).toHaveText(['s = "abac", k = 2',"4"]);
  await page.getByLabel("Language").selectOption("python3");
  const code=()=>page.evaluate(()=>window.CodeFightMonaco!.editor.getModels()[0].getValue());
  await expect.poll(code).toContain("def solve(s, k):");
  expect(await code()).toContain("s = input().strip()");
});

test("string examples without k keep the input and output together",async ({page})=>{
  await openDuel(page,false,{
    title:"Letters for a Sign",difficulty:"EASY",inputKind:"STRING",
    statement:"Count distinct letters.",constraints:"1 <= n <= 6000",
    input:"2\n6\nbanana\n4\nzzzz",output:"3\n1",
  });
  await expect(page.locator(".example dd")).toHaveText(['s = "banana"',"3",'s = "zzzz"',"1"]);
});
