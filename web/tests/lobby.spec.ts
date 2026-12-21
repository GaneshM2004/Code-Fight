import { expect, test, type Page } from "@playwright/test";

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
  await expect(page.getByText("Match found")).toBeVisible();
  await expect(rival.getByText("Match found")).toBeVisible();
  await expect(page.getByText("vector")).toBeVisible();
  await expect(page.getByText(/Random room/)).toHaveText((await rival.getByText(/Random room/).innerText()));
  await page.getByText("Leave room").click();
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
  await expect(page.getByText("Match found")).toBeVisible();
  await expect(rival.getByText(/^Private room · /)).toBeVisible();
  await rival.getByText("Leave room").click();
  await rival.goto(link);
  await rival.getByText("Join private room").click();
  await expect(rival.getByText(/expired, used or host offline/)).toBeVisible();
  await rival.close();
});
