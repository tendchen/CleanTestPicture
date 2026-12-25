# 考卷還原小幫手 — 網頁版（支援 iPhone Safari / iPad / 電腦）

本資料夾為純靜態前端（HTML / CSS / ES Modules），與 Android App 共存於同一個專案，零伺服器維運成本，可直接免費託管於 **Cloudflare Pages** 或 **GitHub Pages**。

## 1. 一分鐘部署到 Cloudflare Pages（推薦）

1. 登入 [Cloudflare Dashboard](https://dash.cloudflare.com/) → **Workers & Pages** → **Create** → **Pages**。
2. 選擇 **Direct Upload**（直接拖曳上傳整個 `web/` 資料夾）或連接 GitHub Repository 並將 **Build output directory** 設為 `web`。
3. 部署完成後會得到一個免費的 HTTPS 網址（例如 `https://clean-exam.pages.dev`）。
4. 在 iPhone Safari 開啟該網址，點下方分享按鈕 ⍐ → **「加入主畫面」**，即可像原生 App 一樣全螢幕使用！

## 2. 開啟「手機版 + 網頁版」即時跨平台統計

1. 依照 `../cloudflare-worker/README.md` 的步驟部署免費的 Cloudflare Worker + KV 統計 API，取得網址（例如 `https://clean-exam-stats.xxx.workers.dev`）。
2. 有兩種方式套用：
   - **直接內建（推薦，家人不用手動輸入）**：把網址貼到
     - `web/js/stats.js` 的 `DEFAULT_STATS_API_URL`
     - `app/src/main/java/com/tendchen/cleantestpicture/data/UsageStatsRepository.kt` 的 `DEFAULT_STATS_API_URL`
   - **不改程式碼即時設定**：在網頁版或 Android App 點右上角 **ⓘ** → 展開「跨平台即時同步設定」→ 貼上 Worker 網址並按儲存。

## 3. 本機預覽

由於使用 ES Modules (`<script type="module">`)，請透過任意靜態伺服器開啟（不要直接雙擊 `file://`）：

```powershell
# Python
python -m http.server 8080 -d web

# 或 Node.js
npx serve web
```
