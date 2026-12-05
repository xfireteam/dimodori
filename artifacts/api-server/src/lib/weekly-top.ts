/**
 * Emby Playback Reporting adapter. Only fixed SELECT queries are sent upstream.
 * Client addresses only select an allowlisted installation; they are never fetched.
 * No client-supplied SQL, administrative credential or user history is exposed.
 */
import { createHash } from "node:crypto";

export class TopError extends Error {
  constructor(public status: number, public code: string) { super(code); }
}
type Server = { serverId: string; url: string; apiKey: string };
type Candidate = { id: string; plays: number };
type CatalogItem = { Id: string; Type: string; SeriesId?: string };
type ReportRow = { id: string; type: "Movie" | "Episode"; plays: number };
type Snapshot = {
  from: string; to: string; generatedAt: string;
  movies: Candidate[]; series: Candidate[];
};
type Fetcher = typeof fetch;
const ID = /^[A-Za-z0-9-]{1,128}$/;
const LIMIT = 2000;
export const MINIMUM_PLAY_SECONDS = 120;
export const CACHE_MS = 5 * 60_000;

/** Match the optional Emby API prefix without conflating ports, paths or schemes. */
export function serverAddressKey(value: string): string {
  try {
    const url = new URL(value);
    if (value.length > 2048 || !["http:", "https:"].includes(url.protocol) ||
        url.username || url.password || url.search || url.hash) throw Error();
    const path = url.pathname.replace(/\/+$/, "").replace(/\/emby$/, "");
    return `${url.origin}${path}`;
  } catch { throw new TopError(400, "invalid_server_address"); }
}

export function parseServers(raw: string | undefined): Server[] {
  if (!raw) throw new TopError(503, "not_configured");
  try {
    const value: unknown = JSON.parse(raw);
    if (!Array.isArray(value) || !value.length || value.length > 32) throw Error();
    const addresses = new Set<string>();
    return value.map((s): Server => {
      if (!s || !ID.test(s.serverId) || typeof s.apiKey !== "string" ||
          !s.apiKey.trim() || /[\r\n]/.test(s.apiKey) || typeof s.url !== "string") throw Error();
      const url = new URL(s.url);
      const address = serverAddressKey(s.url);
      if (!["http:", "https:"].includes(url.protocol) || url.username || url.password ||
          url.search || url.hash || addresses.has(address)) throw Error();
      addresses.add(address);
      return { serverId: s.serverId, url: url.href.replace(/\/+$/, ""), apiKey: s.apiKey };
    });
  } catch { throw new TopError(503, "invalid_configuration"); }
}

/** Never choose an arbitrary installation when cloned Emby IDs are ambiguous. */
export function selectServer(servers: Server[], serverId: string, address?: string): Server {
  const key = address === undefined ? undefined : serverAddressKey(address);
  const matches = servers.filter(s => s.serverId === serverId &&
    (key === undefined || serverAddressKey(s.url) === key));
  if (!matches.length) throw new TopError(404, "server_not_configured");
  if (matches.length !== 1) throw new TopError(409, "ambiguous_server");
  return matches[0];
}

export function reportingQuery(now: Date): { from: string; to: string; sql: string } {
  const to = now.toISOString();
  const from = new Date(now.getTime() - 7 * 86400_000).toISOString();
  // Deduplicate identical reported starts; count only actual playing time,
  // subtracting paused duration. UTC, inclusive start / exclusive end.
  const sql = `SELECT ItemId, ItemType, COUNT(*) AS Plays FROM (
    SELECT ItemId, ItemType, UserId, DateCreated FROM PlaybackActivity
    WHERE julianday(DateCreated) >= julianday('${from}')
      AND julianday(DateCreated) < julianday('${to}')
      AND ItemType IN ('Movie','Episode')
    GROUP BY ItemId, ItemType, UserId, DateCreated
    HAVING MAX(PlayDuration - COALESCE(PauseDuration,0)) >= ${MINIMUM_PLAY_SECONDS}
  ) GROUP BY ItemId, ItemType ORDER BY Plays DESC, ItemId LIMIT ${LIMIT + 1}`;
  return { from, to, sql };
}

export function parseReport(data: unknown): ReportRow[] {
  const v = data as { colums?: unknown; results?: unknown };
  if (!v || !Array.isArray(v.colums) || !Array.isArray(v.results) || v.results.length > LIMIT) {
    throw new TopError(502, "invalid_or_oversized_report");
  }
  const columns = v.colums;
  const indices = ["ItemId", "ItemType", "Plays"].map(k => columns.indexOf(k));
  if (indices.some(i => i < 0)) throw new TopError(502, "incompatible_report");
  const seen = new Set<string>();
  return v.results.map((row): ReportRow => {
    if (!Array.isArray(row)) throw new TopError(502, "invalid_report");
    const id = String(row[indices[0]] ?? "");
    const type = row[indices[1]];
    const plays = Number(row[indices[2]]);
    if (!ID.test(id) || !["Movie", "Episode"].includes(type) ||
        !Number.isSafeInteger(plays) || plays <= 0 || seen.has(id)) {
      throw new TopError(502, "invalid_report");
    }
    seen.add(id);
    return { id, type, plays } as ReportRow;
  });
}

export function aggregate(rows: ReportRow[], catalog: CatalogItem[]) {
  const byId = new Map(catalog.map(i => [i.Id, i]));
  const movies = new Map<string, number>();
  const series = new Map<string, number>();
  for (const row of rows) {
    const item = byId.get(row.id);
    if (!item || item.Type !== row.type) continue; // Removed or changed items.
    const id = row.type === "Movie" ? item.Id : item.SeriesId;
    if (!id || !ID.test(id)) continue;
    const into = row.type === "Movie" ? movies : series;
    const total = (into.get(id) ?? 0) + row.plays;
    if (!Number.isSafeInteger(total)) throw new TopError(502, "invalid_report");
    into.set(id, total);
  }
  const sorted = (m: Map<string, number>) => [...m].map(([id, plays]) => ({ id, plays }))
    .sort((a, b) => b.plays - a.plays || a.id.localeCompare(b.id, "en"));
  return { movies: sorted(movies), series: sorted(series) };
}

export function visibleTop(candidates: Candidate[], visible: Set<string>) {
  return candidates.filter(i => visible.has(i.id)).slice(0, 10)
    .map((i, index) => ({ id: i.id, rank: index + 1 }));
}

export class WeeklyTopService {
  private cache = new Map<string, Snapshot>();
  private pending = new Map<string, Promise<Snapshot>>();
  constructor(private fetcher: Fetcher = fetch, private clock = () => new Date()) {}

  private async request(server: Server, path: string, token: string | undefined, signal: AbortSignal, body?: object): Promise<any> {
    let response: Response;
    try {
      response = await this.fetcher(`${server.url}/${path}`, {
        method: body ? "POST" : "GET", redirect: "error",
        headers: { ...(token ? { "X-Emby-Token": token } : {}), Accept: "application/json", ...(body ? { "Content-Type": "application/json" } : {}) },
        body: body ? JSON.stringify(body) : undefined,
        signal: AbortSignal.any([signal, AbortSignal.timeout(8_000)]),
      });
    } catch { throw new TopError(502, "server_unavailable"); }
    if (!response.ok) throw new TopError(
      response.status === 401 ? 401 : response.status === 403 ? 403 : 502,
      response.status === 401 ? "invalid_session" : response.status === 403 ? "permission_denied" : "report_unavailable",
    );
    // Do not let a broken plugin exhaust memory or return HTML as an empty Top.
    const reader = response.body?.getReader();
    if (!reader) throw new TopError(502, "invalid_response");
    const chunks: Uint8Array[] = [];
    let size = 0;
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        size += value.byteLength;
        if (size > 4_000_000) { await reader.cancel(); throw new TopError(502, "response_too_large"); }
        chunks.push(value);
      }
      return JSON.parse(Buffer.concat(chunks).toString("utf8"));
    } catch (error) {
      if (error instanceof TopError) throw error;
      throw new TopError(502, "invalid_response");
    } finally { reader.releaseLock(); }
  }

  private async items(server: Server, ids: string[], token: string, signal: AbortSignal, userId?: string): Promise<CatalogItem[]> {
    const result: CatalogItem[] = [];
    // Small bounded batches; user-specific endpoint enforces library restrictions.
    for (let start = 0; start < ids.length; start += 100) {
      const batch = ids.slice(start, start + 100);
      const query = new URLSearchParams({
        Ids: batch.join(","), Fields: "SeriesId", Recursive: "true",
        Limit: "100", EnableImages: "false", EnableUserData: "false",
      });
      const path = userId ? `Users/${encodeURIComponent(userId)}/Items` : "Items";
      const data = await this.request(server, `${path}?${query}`, token, signal);
      if (!data || !Array.isArray(data.Items) || data.Items.length > 100) throw new TopError(502, "invalid_catalog");
      const wanted = new Set(batch);
      for (const i of data.Items) {
        if (!i || typeof i.Id !== "string" || !wanted.has(i.Id) || typeof i.Type !== "string") {
          throw new TopError(502, "invalid_catalog");
        }
        result.push({ Id: i.Id, Type: i.Type, SeriesId: i.SeriesId });
      }
    }
    return result;
  }

  private async snapshot(server: Server): Promise<Snapshot> {
    // Independent Emby installations can share a cloned ID. Scope both cached
    // and in-flight work by installation and credential generation, never ID alone.
    const key = createHash("sha256")
      .update(JSON.stringify([server.serverId, serverAddressKey(server.url), server.apiKey])).digest("hex");
    const cached = this.cache.get(key);
    const now = this.clock();
    const age = cached ? now.getTime() - Date.parse(cached.generatedAt) : -1;
    if (cached && age >= 0 && age < CACHE_MS) return cached;
    const pending = this.pending.get(key);
    if (pending) return pending;
    // One report calculation per configured server. No persistent personal data.
    const work = (async () => {
      const signal = AbortSignal.timeout(45_000);
      const { from, to, sql } = reportingQuery(now);
      const report = await this.request(server, "user_usage_stats/submit_custom_query", server.apiKey, signal,
        { CustomQueryString: sql, ReplaceUserId: false });
      const rows = parseReport(report);
      const catalog = await this.items(server, rows.map(r => r.id), server.apiKey, signal);
      const snapshot = { from, to, generatedAt: now.toISOString(), ...aggregate(rows, catalog) };
      this.cache.set(key, snapshot);
      return snapshot;
    })();
    this.pending.set(key, work);
    try { return await work; } finally { this.pending.delete(key); }
  }

  private async verifySessionOwner(server: Server, token: string, userId: string, signal: AbortSignal) {
    // Emby can return Users/{id} for a different account under a normal token.
    // Request the token's session scope WITHOUT any client-controlled filters or
    // device/user headers. Never pick a convenient user from a multi-user scope.
    const sessions = await this.request(server, "Sessions", token, signal);
    if (!Array.isArray(sessions) || !sessions.length || sessions.length > 256) {
      throw new TopError(502, "session_identity_unavailable");
    }
    const owners = new Set<string>();
    for (const session of sessions) {
      if (!session || typeof session !== "object" ||
          (session.AdditionalUsers !== undefined && !Array.isArray(session.AdditionalUsers))) {
        throw new TopError(502, "session_identity_unavailable");
      }
      // Emby includes anonymous discovery/pre-login sessions alongside the
      // authenticated account. They are not identity evidence for any user.
      if (session.UserId == null || session.UserId === "") {
        if (session.AdditionalUsers?.length) throw new TopError(502, "session_identity_unavailable");
        continue;
      }
      if (typeof session.UserId !== "string" || !ID.test(session.UserId)) {
        throw new TopError(502, "session_identity_unavailable");
      }
      owners.add(session.UserId);
      for (const additional of session.AdditionalUsers ?? []) {
        if (typeof additional?.UserId !== "string" || !ID.test(additional.UserId)) {
          throw new TopError(502, "session_identity_unavailable");
        }
        owners.add(additional.UserId);
      }
    }
    if (!owners.size) throw new TopError(502, "session_identity_unavailable");
    if (owners.size !== 1) throw new TopError(502, "session_identity_ambiguous");
    if (!owners.has(userId)) throw new TopError(403, "account_mismatch");
  }

  async get(server: Server, token: string, userId: string) {
    const signal = AbortSignal.timeout(45_000);
    // Establish server identity BEFORE sending any user's credential.
    const identity = await this.request(server, "System/Info/Public", undefined, signal);
    if (identity?.Id !== server.serverId) throw new TopError(502, "identity_mismatch");
    await this.verifySessionOwner(server, token, userId, signal);
    const user = await this.request(server, `Users/${encodeURIComponent(userId)}`, token, signal);
    if (user?.Id !== userId || user?.Policy?.IsDisabled === true) throw new TopError(403, "account_mismatch");
    let snapshot: Snapshot;
    try { snapshot = await this.snapshot(server); }
    catch { throw new TopError(502, "report_unavailable"); } // Never expose admin auth errors or plugin output.
    const candidates = [...snapshot.movies, ...snapshot.series];
    const visible = await this.items(server, candidates.map(i => i.id), token, signal, userId);
    const movies = new Set(visible.filter(i => i.Type === "Movie").map(i => i.Id));
    const series = new Set(visible.filter(i => i.Type === "Series").map(i => i.Id));
    return {
      serverId: server.serverId, serverAddress: serverAddressKey(server.url),
      from: snapshot.from, to: snapshot.to,
      generatedAt: snapshot.generatedAt, minimumPlaySeconds: MINIMUM_PLAY_SECONDS,
      movies: visibleTop(snapshot.movies, movies), series: visibleTop(snapshot.series, series),
    };
  }
}
