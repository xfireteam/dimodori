import test from "node:test";
import assert from "node:assert/strict";
import {
  aggregate, CACHE_MS, parseReport, parseServers, reportingQuery, selectServer, serverAddressKey,
  TopError, visibleTop, WeeklyTopService,
} from "./weekly-top";

const now = new Date("2026-12-04T20:00:00.000Z");
const server = { serverId: "server1", url: "https://emby.invalid/emby", apiKey: "test-admin" };
const report = {
  colums: ["ItemId", "ItemType", "Plays"], message: "",
  results: [["movie1", "Movie", "4"], ["episode1", "Episode", 3], ["episode2", "Episode", 2]],
};
const catalog = [
  { Id: "movie1", Type: "Movie" },
  { Id: "episode1", Type: "Episode", SeriesId: "series1" },
  { Id: "episode2", Type: "Episode", SeriesId: "series1" },
];
const json = (v: unknown, status = 200) => new Response(JSON.stringify(v), {
  status, headers: { "Content-Type": "application/json" },
});
type FakeOptions = {
  identity?: string; authStatus?: number; userId?: string; disabled?: boolean;
  pluginStatus?: number; malformedReport?: boolean; visible?: string[]; wrongCatalog?: boolean;
  sessions?: unknown;
};
function fixture(options: FakeOptions = {}) {
  const calls: { path: string; token: string | null }[] = [];
  const fetcher: typeof fetch = async (input, init) => {
    const url = new URL(String(input));
    assert.equal(url.origin, "https://emby.invalid");
    assert.equal(init?.redirect, "error");
    const token = new Headers(init?.headers).get("X-Emby-Token");
    const path = url.pathname.replace("/emby/", "");
    calls.push({ path, token });
    if (path === "System/Info/Public") {
      assert.equal(token, null);
      return json({ Id: options.identity ?? "server1" });
    }
    if (path === "Sessions") {
      assert.ok(token === "test-user" || token === "second-user-token");
      assert.equal(url.search, "");
      assert.equal(new Headers(init?.headers).get("X-Emby-Authorization"), null);
      return json(options.sessions ?? [{ UserId: "user1" }], options.authStatus ?? 200);
    }
    if (path === "Users/user1") {
      assert.ok(token === "test-user" || token === "second-user-token");
      return json({ Id: options.userId ?? "user1", Policy: { IsDisabled: options.disabled ?? false } },
        options.authStatus ?? 200);
    }
    if (path === "user_usage_stats/submit_custom_query") {
      assert.equal(token, "test-admin");
      assert.equal(init?.method, "POST");
      const body = JSON.parse(String(init?.body));
      assert.match(body.CustomQueryString, /^SELECT ItemId, ItemType, COUNT\(\*\)/);
      assert.match(body.CustomQueryString, /MAX\(PlayDuration - COALESCE\(PauseDuration,0\)\) >= 120/);
      assert.equal(body.ReplaceUserId, false);
      return json(options.malformedReport ? {} : report, options.pluginStatus ?? 200);
    }
    const ids = (url.searchParams.get("Ids") ?? "").split(",");
    assert.ok(ids.length <= 100);
    if (path === "Items") {
      assert.equal(token, "test-admin");
      return json({ Items: options.wrongCatalog ? [{ Id: "not-requested", Type: "Movie" }]
        : catalog.filter(i => ids.includes(i.Id)) });
    }
    if (path === "Users/user1/Items") {
      assert.notEqual(token, "test-admin");
      const visible = options.visible ?? ["movie1", "series1"];
      return json({ Items: [
        { Id: "movie1", Type: "Movie" }, { Id: "series1", Type: "Series" },
      ].filter(i => ids.includes(i.Id) && visible.includes(i.Id)) });
    }
    throw new Error(`Unexpected test path: ${path}`);
  };
  return { calls, fetcher };
}

test("configuration is explicit, bounded and rejects URL credentials or duplicate addresses", () => {
  assert.deepEqual(parseServers(JSON.stringify([server])), [server]);
  for (const raw of [undefined, "{}", "[]", "not-json", JSON.stringify([server, server]),
    JSON.stringify([{ ...server, url: "file:///private" }]),
    JSON.stringify([{ ...server, url: "https://user:password@emby.invalid" }]),
    JSON.stringify([{ ...server, url: "https://emby.invalid?api_key=secret" }]),
    JSON.stringify([{ ...server, apiKey: "" }])]) {
    assert.throws(() => parseServers(raw), TopError);
  }
});

test("cloned Emby IDs are allowed only at distinct configured addresses", () => {
  const clone = { ...server, url: "https://clone.invalid/emby" };
  assert.equal(parseServers(JSON.stringify([server, clone])).length, 2);
  assert.throws(() => parseServers(JSON.stringify([
    server, { ...clone, url: "https://EMBY.invalid:443/emby/" },
  ])), TopError);
  assert.throws(() => parseServers(JSON.stringify([
    server, { ...clone, url: "https://emby.invalid" },
  ])), TopError);
  assert.equal(serverAddressKey("https://EMBY.invalid:443/emby/"), "https://emby.invalid");
  assert.notEqual(serverAddressKey("http://emby.invalid:8100"), serverAddressKey("http://emby.invalid:8102"));
  assert.notEqual(serverAddressKey("https://emby.invalid/other"), serverAddressKey(server.url));
});

test("selection requires address for cloned IDs and never accepts an unconfigured target", () => {
  const clone = { ...server, url: "https://clone.invalid/emby" };
  const servers = [server, clone];
  assert.equal(selectServer(servers, server.serverId, "https://clone.invalid"), clone);
  assert.equal(selectServer(servers, server.serverId, "https://EMBY.invalid:443/emby/"), server);
  assert.equal(selectServer([server], server.serverId), server); // Legacy, unambiguous client.
  assert.throws(() => selectServer(servers, server.serverId),
    (e: TopError) => e.status === 409 && e.code === "ambiguous_server");
  assert.throws(() => selectServer(servers, "different-id", clone.url),
    (e: TopError) => e.status === 404);
  assert.throws(() => selectServer(servers, server.serverId, "http://169.254.169.254"),
    (e: TopError) => e.status === 404);
  for (const url of ["file:///private", "https://user:pass@clone.invalid", "https://clone.invalid?key=x"]) {
    assert.throws(() => selectServer(servers, server.serverId, url),
      (e: TopError) => e.status === 400);
  }
});

test("query uses a rolling 168-hour UTC window and subtracts paused time", () => {
  const q = reportingQuery(now);
  assert.equal(q.from, "2026-11-27T20:00:00.000Z");
  assert.equal(q.to, now.toISOString());
  assert.match(q.sql, /julianday\(DateCreated\) >=/);
  assert.match(q.sql, /julianday\(DateCreated\) </);
  assert.match(q.sql, /PlayDuration - COALESCE\(PauseDuration,0\)/);
  assert.match(q.sql, />= 120/);
  assert.match(q.sql, /GROUP BY ItemId, ItemType, UserId, DateCreated/);
  assert.doesNotMatch(q.sql, /DELETE|UPDATE|INSERT|ItemName|DeviceName|RemoteAddress/);
});

test("report parses plugin's colums envelope and rejects incompatible or truncated data", () => {
  assert.equal(parseReport(report)[0].plays, 4);
  assert.deepEqual(parseReport({ colums: report.colums, results: [] }), []);
  for (const value of [{}, { colums: [], results: [] },
    { ...report, results: [...report.results, report.results[0]] },
    { ...report, results: [["x", "Series", 1]] },
    { ...report, results: [["x", "Movie", -1]] },
    { ...report, results: [["../unsafe", "Movie", 1]] },
    { ...report, results: [["x", "Movie", Number.MAX_SAFE_INTEGER + 1]] },
    { ...report, results: Array.from({ length: 2001 }, (_, n) => [`m${n}`, "Movie", 1]) }]) {
    assert.throws(() => parseReport(value), TopError);
  }
});

test("episodes are grouped by real SeriesId, not title, with deleted items excluded", () => {
  const top = aggregate(parseReport(report), catalog);
  assert.deepEqual(top.movies, [{ id: "movie1", plays: 4 }]);
  assert.deepEqual(top.series, [{ id: "series1", plays: 5 }]);
  assert.deepEqual(aggregate(parseReport(report), []).movies, []);
  assert.deepEqual(aggregate(parseReport(report), [{ Id: "episode1", Type: "Episode" }]).series, []);
});

test("ranks are contiguous after permissions and only ten visible items are returned", () => {
  const candidates = Array.from({ length: 25 }, (_, n) => ({ id: `m${n}`, plays: 25 - n }));
  const top = visibleTop(candidates, new Set(candidates.slice(8).map(i => i.id)));
  assert.equal(top.length, 10);
  assert.deepEqual(top[0], { id: "m8", rank: 1 });
  assert.deepEqual(top[9], { id: "m17", rank: 10 });
  assert.deepEqual(visibleTop(candidates, new Set()), []);
});

test("complete service keeps admin credentials upstream and filters cards per user", async () => {
  const f = fixture({ visible: ["series1"] });
  const top = await new WeeklyTopService(f.fetcher, () => now).get(server, "test-user", "user1");
  assert.deepEqual(top.movies, []);
  assert.deepEqual(top.series, [{ id: "series1", rank: 1 }]);
  assert.equal(top.minimumPlaySeconds, 120);
  assert.equal(top.serverAddress, "https://emby.invalid");
  for (const secret of ["test-admin", "test-user", "episode1", "plays", "UserId"]) {
    assert.ok(!JSON.stringify(top).includes(secret));
  }
});

test("identity mismatch is detected before sending any user or administrative credential", async () => {
  const f = fixture({ identity: "different-server" });
  await assert.rejects(new WeeklyTopService(f.fetcher).get(server, "test-user", "user1"),
    (e: TopError) => e.code === "identity_mismatch");
  assert.deepEqual(f.calls, [{ path: "System/Info/Public", token: null }]);
});

test("disabled, invalid and mismatched accounts cannot fetch global statistics", async () => {
  for (const options of [{ authStatus: 401 }, { authStatus: 403 }, { userId: "other" }, { disabled: true }]) {
    const f = fixture(options);
    await assert.rejects(new WeeklyTopService(f.fetcher).get(server, "test-user", "user1"), TopError);
    assert.ok(f.calls.length <= 3);
    assert.ok(!f.calls.some(c => c.path.includes("submit_custom_query")));
  }
});

test("a real token cannot select another user's account even when Emby exposes user profiles", async () => {
  const f = fixture();
  await assert.rejects(new WeeklyTopService(f.fetcher).get(server, "test-user", "other"),
    (e: TopError) => e.status === 403 && e.code === "account_mismatch");
  assert.deepEqual(f.calls.map(c => c.path), ["System/Info/Public", "Sessions"]);
});

test("ambiguous, shared or missing session identity fails before user profiles or reports", async () => {
  for (const sessions of [
    [], {}, [{ UserId: "user1" }, { UserId: "other" }],
    [{ UserId: "user1", AdditionalUsers: [{ UserId: "other" }] }],
    [{ UserId: "user1", AdditionalUsers: {} }], [{ UserId: "../invalid" }],
    Array.from({ length: 257 }, () => ({ UserId: "user1" })),
  ]) {
    const f = fixture({ sessions });
    await assert.rejects(new WeeklyTopService(f.fetcher).get(server, "test-user", "user1"),
      (e: TopError) => e.status === 502 && e.code.startsWith("session_identity_"));
    assert.deepEqual(f.calls.map(c => c.path), ["System/Info/Public", "Sessions"]);
  }
});

test("anonymous discovery sessions are ignored but can never establish a user identity", async () => {
  const anonymous = [{ AdditionalUsers: [] }, { UserId: null }, { UserId: "" }];
  const f = fixture({ sessions: [{ UserId: "user1" }, ...anonymous] });
  const top = await new WeeklyTopService(f.fetcher, () => now).get(server, "test-user", "user1");
  assert.equal(top.movies.length, 1);
  const noUser = fixture({ sessions: anonymous });
  await assert.rejects(new WeeklyTopService(noUser.fetcher).get(server, "test-user", "user1"),
    (e: TopError) => e.code === "session_identity_unavailable");
});

test("multiple sessions of the same user are allowed but never cached as authorization", async () => {
  const sessions = [{ UserId: "user1" }, { UserId: "user1", AdditionalUsers: [] }];
  const f = fixture({ sessions });
  const service = new WeeklyTopService(f.fetcher, () => now);
  await service.get(server, "test-user", "user1");
  sessions.push({ UserId: "other" });
  await assert.rejects(service.get(server, "test-user", "user1"),
    (e: TopError) => e.code === "session_identity_ambiguous");
  assert.equal(f.calls.filter(c => c.path.includes("submit_custom_query")).length, 1);
});

test("report or metadata failures are explicit and are never an empty successful ranking", async () => {
  for (const options of [{ pluginStatus: 404 }, { pluginStatus: 403 },
    { pluginStatus: 429 }, { malformedReport: true }, { wrongCatalog: true }]) {
    const f = fixture(options);
    await assert.rejects(new WeeklyTopService(f.fetcher, () => now).get(server, "test-user", "user1"),
      (e: TopError) => e.status === 502 && e.code === "report_unavailable");
  }
});

test("cache and in-flight sharing only cover aggregates; account permissions are always rechecked", async () => {
  const f = fixture();
  let clock = now;
  const service = new WeeklyTopService(f.fetcher, () => clock);
  await Promise.all([service.get(server, "test-user", "user1"), service.get(server, "second-user-token", "user1")]);
  assert.equal(f.calls.filter(c => c.path.includes("submit_custom_query")).length, 1);
  assert.equal(f.calls.filter(c => c.path === "Users/user1/Items").length, 2);
  await service.get(server, "test-user", "user1");
  assert.equal(f.calls.filter(c => c.path.includes("submit_custom_query")).length, 1);
  assert.equal(f.calls.filter(c => c.path === "Users/user1/Items").length, 3);
  // Expiry triggers another upstream read with a new seven-day window.
  clock = new Date(now.getTime() + CACHE_MS);
  const refreshed = await service.get(server, "test-user", "user1");
  assert.equal(refreshed.generatedAt, clock.toISOString());
  assert.equal(f.calls.filter(c => c.path.includes("submit_custom_query")).length, 2);
});

test("cloned IDs never share cached or in-flight reports across installations", async () => {
  const first = fixture();
  const second = fixture();
  const clone = { ...server, url: "https://clone.invalid/emby" };
  const fetcher: typeof fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.hostname !== "clone.invalid") return first.fetcher(input, init);
    url.hostname = "emby.invalid";
    const ids = url.searchParams.get("Ids");
    if (ids) url.searchParams.set("Ids", ids.replaceAll("movie2", "movie1"));
    const response = await second.fetcher(url.href, init);
    return new Response((await response.text()).replaceAll("movie1", "movie2"), {
      status: response.status, headers: response.headers,
    });
  };
  const service = new WeeklyTopService(fetcher, () => now);
  const [one, two] = await Promise.all([
    service.get(server, "test-user", "user1"), service.get(clone, "test-user", "user1"),
  ]);
  assert.equal(one.serverId, two.serverId);
  assert.notEqual(one.serverAddress, two.serverAddress);
  assert.deepEqual(one.movies, [{ id: "movie1", rank: 1 }]);
  assert.deepEqual(two.movies, [{ id: "movie2", rank: 1 }]);
  await service.get(clone, "test-user", "user1");
  await service.get(server, "test-user", "user1");
  assert.equal(first.calls.filter(c => c.path.includes("submit_custom_query")).length, 1);
  assert.equal(second.calls.filter(c => c.path.includes("submit_custom_query")).length, 1);
  assert.equal(first.calls.filter(c => c.path === "Users/user1/Items").length, 2);
  assert.equal(second.calls.filter(c => c.path === "Users/user1/Items").length, 2);
});

test("rotating the configured API key invalidates the installation's aggregate cache", async () => {
  const f = fixture();
  const fetcher: typeof fetch = async (input, init) => {
    const headers = new Headers(init?.headers);
    if (headers.get("X-Emby-Token") === "rotated-test-admin") headers.set("X-Emby-Token", "test-admin");
    return f.fetcher(input, { ...init, headers });
  };
  const service = new WeeklyTopService(fetcher, () => now);
  await service.get(server, "test-user", "user1");
  await service.get({ ...server, apiKey: "rotated-test-admin" }, "test-user", "user1");
  assert.equal(f.calls.filter(c => c.path.includes("submit_custom_query")).length, 2);
});

test("network failures and malformed identity fail closed", async () => {
  const fail: typeof fetch = async () => { throw new Error("private upstream details"); };
  await assert.rejects(new WeeklyTopService(fail).get(server, "test-user", "user1"),
    (e: TopError) => e.code === "server_unavailable" && !e.message.includes("private"));
  const invalid: typeof fetch = async () => new Response("invalid JSON");
  await assert.rejects(new WeeklyTopService(invalid).get(server, "test-user", "user1"), TopError);
});
