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
-> 202 {"ok":true,"buildId":"b...","status":"queued","percent":8,
        "statusUrl":".../v1/apk/status?id=b...","downloadUrl":".../v1/apk/download?id=b..."}
```

## Status / percentage
```
GET /v1/apk/status?id=b...   (একই auth)
-> {"ok":true,"status":"building","percent":42,"stage":"Java code compile হচ্ছে",
    "currentStep":"Compile Java code","completedSteps":4,"totalSteps":10,"steps":[...]}
-> {"ok":true,"status":"done","percent":100,"downloadUrl":"..."}
```
Percent সময়ের অনুমান নয়: GitHub Actions job-এর আসল step গুলোর মধ্যে
যেগুলো completed, সেগুলোর weight যোগ করে হিসাব হয় (queue 8, tools 20,
source 30, resources 42, Java 60, DEX 72, package 80, sign 88, publish 96,
APK download যাচাই হলে 100)। Bot ৫ সেকেন্ড পরপর poll করে stage-সহ
percentage edit করে।

## Download
```
GET /v1/apk/download?id=b...  -> 302 APK file (তৈরি না হলে 409)
```
Bot এই file Telegram-এ পাঠাবে (50 MB limit-এর ভিতরে)।

## Limit
```
GET /v1/me -> {"apkLimitPerDay":3,"apkUsedToday":1,"remaining":2}
```
প্রতি user দিনে 3 APK (default), reset রাত 12টা (00:00) Asia/Dhaka। মোট দিনে 20।

## একবারের setup (Rifat)
Cloudflare chatm-server > Settings > Variables and secrets-এ secret যোগ:
`GITHUB_TOKEN` = fine-grained PAT (শুধু chatm-social repo, Actions: write)।
এটা ছাড়া build endpoint 503 দেবে, বাকি API চলবে।

## Telegram bot @apkinchatbot
Webhook: `POST /telegram/webhook` (secret_token server-এ derived)।
Setup/status (admin X-App-Token): `POST /telegram/setup`, `GET /telegram/status`।
Bot command শুধু দুটি: `/start` আর `/admin help`; বাকি কাজ button দিয়ে
(New app project/Projects/Image/PDF/Chat) — login ছাড়া, প্রতি user আলাদা
limit (chat 500, APK 3, ছবি 30, PDF 30; reset রাত 12টা (00:00)) আর আলাদা memory/history।
APK build percentage আসল GitHub Actions step অনুযায়ী stage-সহ
৫ সেকেন্ড পরপর message edit হয়ে বাড়ে, তৈরি হলে APK file bot-এই আসে।

## Professional + isolated apps
প্রতিটা app শুরু থেকেই professional UI (gradient header, rounded card,
design system, icon, working feature, data save) দিয়ে বানানো হয় — placeholder নয়।
প্রতিটা app-এর আলাদা package (`com.rifat.app.<name>.a<hash>`), আলাদা signing key
(server KV-তে, repo-তে নয়) আর নিজের version ধারা: অন্য app-এর সঙ্গে install/
update clash হবে না, একই app আবার বানালে একই package/key-তে versionCode বেড়ে
update হবে। Build response/status-এ `packageName`, `versionCode`, `versionName`,
`isolated` আসে।
