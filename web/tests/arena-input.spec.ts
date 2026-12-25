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
  await expect(sweep).toHaveCSS("animation-name","none");
  const clock=page.getByRole("timer");
  await expect(clock).not.toHaveText(await clock.innerText());
  await expect(page.getByRole("button",{name:"Cancel search"})).toBeInViewport();
});

async function openDuel(page:Page,record:boolean) {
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
      id:match.id,revision:1,phase:"LIVE",serverTime:Date.now(),startsAt,deadline:startsAt+600000,
      players:[{seat:1,ready:true},{seat:2,ready:true}],total:10,
    })));
  });
  await page.goto("/");
  await expect(page.getByRole("button",{name:"Submit code"})).toBeEnabled({timeout:15000});
}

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
