// Isolated rehearsal only. Never print raw headers, credentials or frames.
import { chromium, expect } from "@playwright/test";
import { env } from "node:process";

const baseURL = env.AIRHIVE_E2E_URL;
const api = env.VITE_API_BASE_URL;
for (const url of [baseURL, api, env.VITE_WS_URL]) {
  if (new URL(url).hostname !== "127.0.0.1") throw new Error("Local rehearsal only");
}
const browser = await chromium.launch();
const page = await browser.newPage({ baseURL });
const sockets = [];
page.on("websocket", (ws) => {
  const socket = { ws, subs: [], messages: [] };
  sockets.push(socket);
  for (const event of ["framesent", "framereceived"]) {
    ws.on(event, ({ payload }) => {
      const frame = String(payload);
      const topic = frame.match(/destination:([^\r\n]+)/)?.[1];
      if (frame.startsWith("SUBSCRIBE")) socket.subs.push(topic);
      if (frame.startsWith("MESSAGE")) socket.messages.push(topic);
    });
  }
});
await page.addInitScript(() => {
  window.WebSocket = class extends WebSocket {
    constructor(...args) {
      super(...args);
      window.rehearsalSocket = this;
    }
  };
});
async function signIn(kind) {
  await page.goto("/login");
  const key = "AIRHIVE_IMPORT_" + kind;
  await page.getByLabel("Username").fill(env[key]);
  await page.getByLabel("Password").fill(env[key + "_PASSWORD"]);
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page).toHaveURL(/\/$/);
  return page.evaluate(() => JSON.parse(localStorage.getItem("airhive_auth")));
}
async function logout() {
  const socket = sockets.at(-1);
  await page.locator("summary").click();
  await page.getByRole("button", { name: "Sign out" }).click();
  await expect(page).toHaveURL(/\/login$/);
  await expect.poll(() => socket.ws.isClosed()).toBe(true);
  expect(await page.evaluate(() => localStorage.getItem("airhive_auth") === null)).toBe(true);
}
const visible = (text) => expect(page.getByText(text).first()).toBeVisible({ timeout: 10000 });
const flights = "/topic/flights";
const notices = (user) => "/topic/notifications/" + user.userId;
async function topics(expected, index) {
  await expect
    .poll(() => sockets[index]?.subs.slice().sort(), { timeout: 12000 })
    .toEqual(expected.sort());
  expect(sockets[index].ws.url()).toBe(env.VITE_WS_URL);
}
async function denied(token, topic) {
  const result = await page.evaluate(
    ({ url, token, topic }) =>
      new Promise((resolve) => {
        const ws = new WebSocket(url, "v12.stomp");
        const timer = setTimeout(() => {
          ws.close();
          resolve(false);
        }, 5000);
        ws.onopen = () =>
          ws.send(
            "CONNECT\naccept-version:1.2\nhost:localhost\nAuthorization:Bearer " + token + "\n\n\0",
          );
        let connected = false;
        ws.onmessage = ({ data }) => {
          if (data.startsWith("CONNECTED")) {
            connected = true;
            ws.send("SUBSCRIBE\nid:denied\ndestination:" + topic + "\n\n\0");
          } else if (data.startsWith("ERROR")) {
            clearTimeout(timer);
            ws.close();
            resolve(connected);
          }
        };
      }),
    { url: env.VITE_WS_URL, token, topic },
  );
  expect(result).toBe(true);
}
try {
  const admin = await signIn("ADMIN");
  if (env.CHECK_EMPTY) {
    await visible("No flights found.");
    let release;
    const hold = new Promise((resolve) => {
      release = resolve;
    });
    await page.route(api + "/airports", async (route) => {
      await hold;
      await route.continue();
    });
    await page.goto("/airports");
    await visible("Loading airports...");
    release();
    await visible("No airports found.");
    await page.unroute(api + "/airports");
    await page.route(api + "/airports", (route) => route.abort());
    await page.reload();
    await visible("Failed to fetch");
    await expect(page.getByText("No airports found.")).toHaveCount(0);
    console.log("Loading, empty and network failure passed");
  } else {
    await visible(/^120$/);
    await visible(/86\s*%/);
    const staff = [flights, notices(admin)];
    await topics(staff, 0);
    await page.evaluate(() => window.rehearsalSocket.close());
    await topics(staff, 1);
    const headers = { Authorization: "Bearer " + admin.token };
    const list = await (await page.request.get(api + "/flights", { headers })).json();
    const flight = list.at(-1);
    const response = await page.request.patch(api + "/flights/" + flight.id + "/status", {
      headers,
      data: { status: "DELAYED", reason: "AirHive rehearsal" },
    });
    expect(response.status()).toBe(200);
    await expect.poll(() => sockets[1].messages.slice().sort()).toEqual(staff);
    expect(sockets[1].subs.slice().sort()).toEqual(staff);
    console.log("Dashboard, reconnect and live flight and notification delivery passed");
    const missing = [];
    for (const [path, text] of [
      ["airports", "Indira Gandhi"],
      ["aircraft", "SIM-AH-101"],
      ["aircraft", "Airbus A320neo"],
      ["routes", "DEL → BOM"],
      ["flights", /^AH\d{10}$/],
      ["crew", "AirHive Crew 42"],
      ["maintenance", "CHECK-SIM-AH-113"],
      ["passengers", "AirHive Guest"],
      ["bookings", "AirHive Guest"],
      ["notifications", "AirHive simulation ready"],
      ["users", "demo_guest_a"],
      ["profile", "User Profile"],
    ]) {
      console.log("Checking", path);
      await page.goto("/" + path);
      await visible(text).catch(() => missing.push(path));
    }
    console.log("Missing page data", missing);
    await logout();
    const next = sockets.length;
    const guest = await signIn("PASSENGER_A");
    await topics([notices(guest)], next);
    await visible("Book a flight");
    await denied(guest.token, flights);
    await denied(guest.token, notices(admin));
    expect(sockets[next].subs).toEqual([notices(guest)]);
    expect(sockets[next].ws.isClosed()).toBe(false);
    await page.goto("/bookings");
    await visible("Confirmed");
    await logout();
    expect(missing).toEqual([]);
    console.log(
      "Passenger private subscription, restricted topics, persisted booking and logout passed",
    );
  }
} finally {
  await browser.close();
}
