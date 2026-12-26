# Rifat API

Base: `https://chatm-server.rifathossainraa17.workers.dev`

Bot দিয়ে APK বানানোর API। Secret সব server-এ (Cloudflare), bot/app-এ নয়।

## Auth
- Bot (master): header `X-App-Token: <server app token>` + `X-User-Id: <telegram user id>`
- অথবা per-user key: header `X-Api-Key: cmk_...`

Per-user key বানানো (admin):
```
POST /v1/keys   (X-App-Token)
{"userId":"telegram-123","limit":3}
-> {"ok":true,"apiKey":"cmk_...","limitPerDay":3}   // key একবারই দেখায়
```

## APK বানানো
```
POST /v1/apk/build   (X-Api-Key অথবা X-App-Token + X-User-Id)
{"prompt":"একটা calculator app বানাও","appName":"Calculator","userId":"telegram-123"}
-> 202 {"ok":true,"buildId":"b...","status":"queued","percent":5,
        "statusUrl":".../v1/apk/status?id=b...","downloadUrl":".../v1/apk/download?id=b..."}
```

## Status / percentage
```
GET /v1/apk/status?id=b...   (একই auth)
-> {"ok":true,"status":"building","percent":55}
-> {"ok":true,"status":"done","percent":100,"downloadUrl":"..."}
```
Bot প্রতি 15-20 সেকেন্ডে poll করে percentage দেখাবে।

## Download
```
GET /v1/apk/download?id=b...  -> 302 APK file (তৈরি না হলে 409)
```
Bot এই file Telegram-এ পাঠাবে (50 MB limit-এর ভিতরে)।

## Limit
```
GET /v1/me -> {"apkLimitPerDay":3,"apkUsedToday":1,"remaining":2}
```
প্রতি user দিনে 3 APK (default), reset বিকেল 3টা Asia/Dhaka। মোট দিনে 20।

## একবারের setup (Rifat)
Cloudflare chatm-server > Settings > Variables and secrets-এ secret যোগ:
`GITHUB_TOKEN` = fine-grained PAT (শুধু chatm-social repo, Actions: write)।
এটা ছাড়া build endpoint 503 দেবে, বাকি API চলবে।

## Telegram bot @apkinchatbot
Webhook: `POST /telegram/webhook` (secret_token server-এ derived)।
Setup/status (admin X-App-Token): `POST /telegram/setup`, `GET /telegram/status`।
Bot-এ: chat, `/apk`, `/image`, `/pdf`, `/limit` — login ছাড়া, প্রতি user আলাদা
limit (chat 500, APK 3, ছবি 30, PDF 30; reset বিকেল 3টা) আর আলাদা memory/history।
APK build percentage message edit হয়ে বাড়ে (cron প্রতি মিনিটে check), তৈরি হলে
APK file bot-এই আসে।
