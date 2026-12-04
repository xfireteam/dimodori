import { Router, type IRouter } from "express";
import { createHash } from "node:crypto";
import { GetWeeklyTopBody, GetWeeklyTopResponse } from "@workspace/api-zod";
import { parseServers, TopError, WeeklyTopService } from "../lib/weekly-top";

const router: IRouter = Router();
const service = new WeeklyTopService();
// Bound both concurrency and request rate without retaining credentials.
const buckets = new Map<string, { count: number; until: number }>();
let active = 0;
router.post("/weekly-top", async (req, res): Promise<void> => {
  res.setHeader("Cache-Control", "no-store");
  const body = GetWeeklyTopBody.safeParse(req.body);
  const token = req.get("X-Emby-Token");
  if (!body.success || !token || token.length > 4096 || /[\r\n]/.test(token)) {
    res.status(400).json({ error: "invalid_request" }); return;
  }
  const key = createHash("sha256").update(token).digest("hex");
  const now = Date.now();
  for (const [id, value] of buckets) if (value.until <= now) buckets.delete(id);
  const bucket = buckets.get(key) ?? { count: 0, until: now + 60_000 };
  if (active >= 8 || bucket.count >= 30 || (!buckets.has(key) && buckets.size >= 10_000)) {
    res.setHeader("Retry-After", "60");
    res.status(429).json({ error: "retry_later" }); return;
  }
  bucket.count++; buckets.set(key, bucket); active++;
  try {
    const server = parseServers(process.env.DIMODORI_WEEKLY_TOP_SERVERS)
      .find(s => s.serverId === body.data.serverId);
    if (!server) throw new TopError(404, "server_not_configured");
    const result = await service.get(server, token, body.data.userId);
    res.json(GetWeeklyTopResponse.parse(result));
  } catch (error) {
    // Never log upstream responses, URLs, request bodies or any token.
    const safe = error instanceof TopError ? error : new TopError(502, "top_unavailable");
    res.status(safe.status).json({ error: safe.code });
  } finally { active--; }
});
export default router;
