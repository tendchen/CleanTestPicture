# 考卷還原小幫手 — Cloudflare 免費部署指南（網頁版 ＋ 跨平台統計 API）

本專案包含兩個可直接免費託管在 Cloudflare 的資料夾：
1. **`cloudflare-worker/`**：跨平台使用統計 API（區分 Android 手機版與 Web 網頁版的今日／累積次數與使用人數）。
2. **`web/`**：iPhone Safari / 電腦通用的靜態網頁版（支援加入主畫面 PWA）。

---

## 第一步：部署 Cloudflare Worker 統計 API（約 2 分鐘）

```bash
cd cloudflare-worker
npx wrangler login
npx wrangler kv namespace create STATS_KV
```

將終端機輸出的 `id` 貼回 `cloudflare-worker/wrangler.toml` 的 `id = "..."`，接著部署：

```bash
npx wrangler deploy
```

部署成功後會得到一個免費網址，例如：
`https://clean-exam-stats.<你的帳號>.workers.dev`

---

## 第二步：部署網頁版（Cloudflare Pages）讓太太的 iPhone 使用

### 方法 A：網頁後台拖拉上傳（最簡單）
1. 登入 [Cloudflare Dashboard](https://dash.cloudflare.com) → 左側 **Workers & Pages** → **Create** → **Pages** → **Direct Upload**。
2. 將專案內的整個 **`web/`** 資料夾拖拉上傳，即可取得一個 HTTPS 網址（例如 `https://clean-exam.pages.dev`）。

### 方法 B：指令一鍵部署
```bash
npx wrangler pages deploy web --project-name clean-exam-web
```

---

## 第三步：連結 Android 手機版與網頁版統計

1. **在 Android 手機版**：點首頁右上角 **`ⓘ`** →「設定跨平台雲端統計 API 網址」→ 貼上第一步的 Worker 網址 → 儲存並同步。
2. **在太太的 iPhone 網頁版**：
   - 用 **Safari** 開啟第二步的 Pages 網址。
   - 點 Safari 底部「分享」→ **「加入主畫面」**，桌面上就會出現一樣的「考卷還原小幫手」圖示！
   - 點網頁右上角 **`ⓘ`** → 貼上同一個 Worker 網址（或直接填進 `web/js/stats.js` 的 `DEFAULT_STATS_API_URL` 一次永久生效），手機版與網頁版數據就會即時合計同步！
