import { expect, test, type Page } from "@playwright/test";

// Insert a complete document. Synthesizing a sequence of Enter keys adds editor indentation.
async function replaceCode(page:Page, source:string) {
  await page.evaluate(text => window.CodeFightMonaco!.editor.getModels()[0].setValue(text),source);
}

async function enter(page: Page, name: string, url = "/") {
  await page.goto(url);
  await expect(page.getByRole("status")).toHaveText("Lobby online");
  await page.getByLabel("Your handle").fill(name);
}

test("random queue survives refresh, matches a second guest, and releases both seats", async ({page, browser}) => {
  const rival = await browser.newPage();
  await enter(page, "byte");
  await page.getByRole("button", {name:"Find opponent"}).click();
  await expect(page.getByText("Cancel search")).toBeVisible();
  const before = await (await page.request.get("/api/lobby")).json();
  await page.reload();
  await expect(page.getByText("Cancel search")).toBeVisible();
  expect((await (await page.request.get("/api/lobby")).json()).ticket).toBe(before.ticket);
  await enter(rival, "vector");
  await rival.getByText("Find opponent").click();
  await expect(page.locator(".identity").getByText("vector")).toBeVisible();
  await expect(page.getByText(/Random room/)).toHaveText((await rival.getByText(/Random room/).innerText()));
  await expect(page.locator(".clock")).toHaveAttribute("data-phase","LIVE",{timeout:15000});
  await expect(rival.locator(".clock")).toHaveAttribute("data-phase","LIVE");
  await expect(page.locator(".statement h1")).toHaveText(await rival.locator(".statement h1").innerText());
  await page.getByText("Leave room").click();
  await page.getByText("Confirm leave").click();
  await expect(rival.getByText("You win!")).toBeVisible();
  await rival.getByText("Back to lobby").click();
  await expect(rival.getByText("Find opponent")).toBeVisible();
  await rival.close();
});

test("mobile invite is explicit, single-use and does not leak through the URL", async ({page, browser}) => {
  await page.setViewportSize({width:390,height:844});
  await enter(page, "ninja");
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390);
  await page.getByText("Create private room").click();
  const link = await page.getByLabel("Room link").inputValue();
  expect(link).toContain("/#invite=");
  const rival = await browser.newPage();
  await enter(rival, "hex", link);
  expect(rival.url()).not.toContain("#invite");
  await expect(page.getByText("Room ready")).toBeVisible();
  await rival.getByText("Join private room").click();
  await expect(page.locator(".identity").getByText("hex")).toBeVisible();
  await expect(rival.getByText(/^Private room · /)).toBeVisible();
  await rival.getByText("Leave room").click();
  await rival.getByText("Confirm leave").click();
  await expect(rival.getByText("Find opponent")).toBeVisible();
  await rival.goto(link);
  await rival.getByText("Join private room").click();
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
  await enter(rival, "fox");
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
  const peak = await page.locator(".statement h1").innerText() === "Peak Window";
  const oracle = peak ? "max(sum(a[i:i+k]) for i in range(n-k+1))" : "sum(a[i]+a[j]==k for i in range(n) for j in range(i))";
  await replaceCode(page,`# private_code_marker
import time
for i in range(int(input())):
    n,k=map(int,input().split())
    a=list(map(int,input().split()))
    print(${oracle} if i == 0 else -999999999999999, flush=True)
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
    n,k=map(int,input().split())
    a=list(map(int,input().split()))
    print(${oracle})
`);
  await page.getByRole("button",{name:"Submit code"}).click();
  await expect(rival.getByText("Rival wins")).toBeVisible();
  await expect(page.getByText("You win!")).toBeVisible();
  expect(frames.join(" ")).not.toMatch(/private_code_marker|secret_compile_detail|scenario|language|digest|answerKey|generator|source|seed/i);
  expect(frames.some(raw => raw.includes("RUNNING") && raw.includes('"passed":1'))).toBeTruthy();
  await rival.close();
});
