/**
 * Cross-platform usage statistics client for the Web / iPhone Safari edition.
 * Syncs with the Cloudflare Worker + KV Stats API (and falls back gracefully to localStorage).
 */

/**
 * Optional default Cloudflare Worker URL (e.g. "https://clean-exam-stats.yourname.workers.dev").
 * Leave empty to let users enter/save it from the ⓘ Info modal.
 */
export const DEFAULT_STATS_API_URL = "https://cleantestpicture.tend-chen.workers.dev";

const LS_DEVICE_ID = "ctp_web_device_id";
const LS_SYNC_URL = "ctp_stats_api_url";
const LS_CACHE = "ctp_stats_cache_v1";

export function todayDateKey() {
  const now = new Date();
  const y = now.getFullYear();
  const m = String(now.getMonth() + 1).padStart(2, "0");
  const d = String(now.getDate()).padStart(2, "0");
  return `${y}-${m}-${d}`;
}

export function normalizeBaseUrl(raw) {
  const trimmed = (raw || "").trim().replace(/\/+$/, "");
  if (!trimmed) return "";
  if (/^https?:\/\//i.test(trimmed)) return trimmed;
  return `https://${trimmed}`;
}

export function getOrCreateWebDeviceId() {
  let id = localStorage.getItem(LS_DEVICE_ID);
  if (!id) {
    const rand = Math.random().toString(36).slice(2, 10) + Date.now().toString(36).slice(-4);
    id = `web_${rand}`;
    localStorage.setItem(LS_DEVICE_ID, id);
  }
  return id;
}

export function getSavedSyncUrl() {
  const saved = (localStorage.getItem(LS_SYNC_URL) || "").trim();
  if (saved) return saved;
  if (DEFAULT_STATS_API_URL) return DEFAULT_STATS_API_URL;
  // When hosted on Cloudflare Workers with Static Assets, /api/stats lives on the same origin
  if (typeof window !== "undefined" && /^https?:$/i.test(window.location.protocol)) {
    return window.location.origin;
  }
  return "";
}

export function saveSyncUrl(raw) {
  const normalized = normalizeBaseUrl(raw);
  if (normalized) {
    localStorage.setItem(LS_SYNC_URL, normalized);
  } else {
    localStorage.removeItem(LS_SYNC_URL);
  }
  return normalized;
}

function loadRawCache() {
  try {
    const parsed = JSON.parse(localStorage.getItem(LS_CACHE) || "{}");
    return parsed && typeof parsed === "object" ? parsed : {};
  } catch {
    return {};
  }
}

function saveRawCache(obj) {
  try {
    localStorage.setItem(LS_CACHE, JSON.stringify(obj));
  } catch {
    // Ignore storage quota errors in Safari private browsing
  }
}

export function loadCachedStats() {
  const today = todayDateKey();
  const c = loadRawCache();
  const syncUrl = getSavedSyncUrl();

  const webToday = c.dateKey === today ? Number(c.webToday || 0) : 0;
  const webTotal = Number(c.webTotal || 0);
  const webUsers = Math.max(1, Number(c.webUsers || 1));

  const androidToday = c.androidDateKey === today ? Number(c.androidToday || 0) : 0;
  const androidTotal = Number(c.androidTotal || 0);
  const androidUsers = Number(c.androidUsers || 0);

  return {
    dateKey: today,
    androidToday,
    androidTotal,
    androidUsers,
    webToday,
    webTotal,
    webUsers,
    combinedToday: androidToday + webToday,
    combinedTotal: androidTotal + webTotal,
    combinedUsers: androidUsers + webUsers,
    syncEndpoint: syncUrl,
    isCloudSynced: false,
    syncStatusMessage: syncUrl
      ? "正在連線 Cloudflare 統計伺服器…"
      : "本機統計模式（填入 Cloudflare Worker API 網址後即可即時合計手機版與網頁版）",
  };
}

function mergeRemoteToCache(remote, syncUrl) {
  const c = loadRawCache();
  const today = remote.date || todayDateKey();
  const androidToday = Number(remote.android?.today || 0);
  const androidTotal = Number(remote.android?.total || 0);
  const androidUsers = Number(remote.android?.users || 0);
  const webToday = Number(remote.web?.today || 0);
  const webTotal = Number(remote.web?.total || 0);
  const webUsers = Math.max(1, Number(remote.web?.users || 1));

  saveRawCache({
    dateKey: today,
    webToday: Math.max(webToday, c.dateKey === today ? Number(c.webToday || 0) : 0),
    webTotal: Math.max(webTotal, Number(c.webTotal || 0)),
    webUsers,
    androidDateKey: today,
    androidToday,
    androidTotal,
    androidUsers,
  });

  return {
    dateKey: today,
    androidToday,
    androidTotal,
    androidUsers,
    webToday,
    webTotal,
    webUsers,
    combinedToday: androidToday + webToday,
    combinedTotal: androidTotal + webTotal,
    combinedUsers: androidUsers + webUsers,
    syncEndpoint: syncUrl,
    isCloudSynced: true,
    syncStatusMessage: "已與 Cloudflare Worker 統計 API 即時同步",
  };
}

export async function recordWebSessionAndSync() {
  const today = todayDateKey();
  const deviceId = getOrCreateWebDeviceId();

  // Always increment local web counters immediately
  const c = loadRawCache();
  const nextLocalToday = (c.dateKey === today ? Number(c.webToday || 0) : 0) + 1;
  const nextLocalTotal = Number(c.webTotal || 0) + 1;
  saveRawCache({
    ...c,
    dateKey: today,
    webToday: nextLocalToday,
    webTotal: nextLocalTotal,
    webUsers: Math.max(1, Number(c.webUsers || 1)),
  });

  const syncUrl = getSavedSyncUrl();
  if (!syncUrl) {
    return loadCachedStats();
  }

  try {
    const res = await fetch(`${syncUrl}/api/stats/hit`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "application/json" },
      body: JSON.stringify({ platform: "web", deviceId, date: today }),
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    return mergeRemoteToCache(data, syncUrl);
  } catch (err) {
    const fallback = loadCachedStats();
    fallback.syncStatusMessage = `雲端同步失敗（改顯示本機統計）：${err.message || "網路錯誤"}`;
    return fallback;
  }
}

export async function refreshStats() {
  const today = todayDateKey();
  const syncUrl = getSavedSyncUrl();
  if (!syncUrl) {
    return loadCachedStats();
  }

  try {
    const res = await fetch(`${syncUrl}/api/stats?date=${encodeURIComponent(today)}`, {
      method: "GET",
      headers: { Accept: "application/json" },
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    return mergeRemoteToCache(data, syncUrl);
  } catch (err) {
    const fallback = loadCachedStats();
    fallback.syncStatusMessage = `無法連線同步伺服器：${err.message || "請檢查網址"}`;
    return fallback;
  }
}
