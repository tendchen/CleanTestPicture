/**
 * CleanTestPicture Cross-Platform Usage Statistics API (Cloudflare Worker + KV)
 *
 * Tracks daily & cumulative usage counts plus unique users separately for:
 *   - android (手機版)
 *   - web     (網頁版 / iPhone Safari)
 * And returns combined totals.
 *
 * Endpoints:
 *   GET  /api/stats?date=YYYY-MM-DD
 *   POST /api/stats/hit   body: { "platform": "android" | "web", "deviceId": "...", "date": "YYYY-MM-DD" }
 */

const STATE_KEY = "clean_exam_stats_v1";

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type, Accept",
  "Content-Type": "application/json; charset=utf-8",
  "Cache-Control": "no-store",
};

function defaultTodayTaiwan() {
  const now = new Date(Date.now() + 8 * 3600 * 1000);
  return now.toISOString().slice(0, 10);
}

function sanitizeDate(raw) {
  if (typeof raw === "string" && /^\d{4}-\d{2}-\d{2}$/.test(raw.trim())) {
    return raw.trim();
  }
  return defaultTodayTaiwan();
}

function emptyState() {
  return {
    android: { total: 0, daily: {}, users: [] },
    web: { total: 0, daily: {}, users: [] },
  };
}

function pruneOldDaily(dailyObj, keepDays = 14) {
  const keys = Object.keys(dailyObj || {}).sort();
  if (keys.length <= keepDays) return dailyObj || {};
  const pruned = {};
  for (const k of keys.slice(keys.length - keepDays)) {
    pruned[k] = dailyObj[k];
  }
  return pruned;
}

function buildResponse(state, dateKey) {
  const androidToday = Number(state.android?.daily?.[dateKey] || 0);
  const androidTotal = Number(state.android?.total || 0);
  const androidUsers = Array.isArray(state.android?.users) ? state.android.users.length : 0;

  const webToday = Number(state.web?.daily?.[dateKey] || 0);
  const webTotal = Number(state.web?.total || 0);
  const webUsers = Array.isArray(state.web?.users) ? state.web.users.length : 0;

  return {
    date: dateKey,
    android: {
      today: androidToday,
      total: androidTotal,
      users: androidUsers,
    },
    web: {
      today: webToday,
      total: webTotal,
      users: webUsers,
    },
    combined: {
      today: androidToday + webToday,
      total: androidTotal + webTotal,
      users: androidUsers + webUsers,
    },
  };
}

async function loadState(env) {
  if (!env.STATS_KV) {
    throw new Error("Missing KV binding 'STATS_KV'. Please configure wrangler.toml.");
  }
  const raw = await env.STATS_KV.get(STATE_KEY, "json");
  if (!raw || typeof raw !== "object") return emptyState();
  return {
    android: {
      total: Number(raw.android?.total || 0),
      daily: raw.android?.daily || {},
      users: Array.isArray(raw.android?.users) ? raw.android.users : [],
    },
    web: {
      total: Number(raw.web?.total || 0),
      daily: raw.web?.daily || {},
      users: Array.isArray(raw.web?.users) ? raw.web.users : [],
    },
  };
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: CORS_HEADERS });
    }

    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, "");

    try {
      if (request.method === "GET" && (path === "/api/stats" || path === "")) {
        const dateKey = sanitizeDate(url.searchParams.get("date"));
        const state = await loadState(env);
        return new Response(JSON.stringify(buildResponse(state, dateKey)), {
          status: 200,
          headers: CORS_HEADERS,
        });
      }

      if (request.method === "POST" && path === "/api/stats/hit") {
        let body = {};
        try {
          body = await request.json();
        } catch {
          body = {};
        }

        const platform = body.platform === "android" ? "android" : "web";
        const dateKey = sanitizeDate(body.date);
        const deviceId =
          typeof body.deviceId === "string" ? body.deviceId.trim().slice(0, 64) : "";

        const state = await loadState(env);
        const bucket = state[platform];
        bucket.total = Number(bucket.total || 0) + 1;
        bucket.daily[dateKey] = Number(bucket.daily[dateKey] || 0) + 1;
        bucket.daily = pruneOldDaily(bucket.daily, 14);

        if (deviceId && !bucket.users.includes(deviceId)) {
          bucket.users.push(deviceId);
        }

        await env.STATS_KV.put(STATE_KEY, JSON.stringify(state));

        return new Response(JSON.stringify(buildResponse(state, dateKey)), {
          status: 200,
          headers: CORS_HEADERS,
        });
      }

      return new Response(
        JSON.stringify({ error: "Not Found", endpoints: ["GET /api/stats", "POST /api/stats/hit"] }),
        { status: 404, headers: CORS_HEADERS }
      );
    } catch (err) {
      return new Response(
        JSON.stringify({ error: err?.message || "Internal Server Error" }),
        { status: 500, headers: CORS_HEADERS }
      );
    }
  },
};
