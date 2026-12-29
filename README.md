# OpenCode Android

The real [OpenCode](https://opencode.ai) agent engine (`opencode serve`, official `opencode-linux-arm64` 1.19.6 build) running on the phone inside a rootless Debian 13 (proot), with a native Jetpack Compose client over OpenCode's HTTP + SSE server API. Persian (RTL, Vazirmatn) by default, English switchable.

## نصب و اجرای اول (فارسی)
1. فایل APK را نصب کن (فقط گوشی‌های arm64، اندروید ۸ به بالا).
2. در اولین اجرا «شروع نصب» را بزن: لینوکس Debian (حدود ۲۰۰ مگابایت)، ابزارها (git، ripgrep، Python، Node.js) و نسخه رسمی OpenCode (۷۸ مگابایت، با بررسی SHA-512) نصب می‌شوند. اگر قطع شد، «دوباره امتحان کن» از همان مرحله ادامه می‌دهد.
3. سرور OpenCode در یک سرویس پیش‌زمینه (با اعلان) اجرا می‌شود. پروژه بساز، گفتگو شروع کن. مدل‌های رایگان OpenCode Zen بدون کلید کار می‌کنند؛ برای بقیه از «ارائه‌دهنده‌ها و کلیدها» کلید API بده (رمزگذاری‌شده با Keystore ذخیره می‌شود).

## First run (English)
Install the APK (arm64, Android 8+). Tap Install: Debian rootfs → apt tools → pinned OpenCode release (SRI sha512 checked) → `opencode --version` check. Resumable. The server runs in a foreground service on 127.0.0.1 with a random per-launch password (HTTP basic auth).

## Why Debian/glibc, not Alpine/musl
Agent Studio already runs the glibc `opencode` binary under this exact proot + Debian setup on real phones; the musl build under Alpine is lighter but unproven with Bun's runtime here. Proven beats lighter.

## Architecture
- `linux/` proot + rootfs install (resumable, from Agent Studio). `engine/` pinned release + installer + `opencode serve` service.
- `api/` typed client for the v1 API; every endpoint is checked in CI against the server's own OpenAPI (`GET /doc`, saved in `app/src/test/resources/oc/openapi.json`). One `/global/event` SSE stream with auto-reconnect and resync.
- `ui/` Compose: projects, sessions, streaming chat (text, reasoning, tool calls with input/output/diff, files, todos), permission and question cards, model picker, agent switcher, `/` commands, `@file` mentions, `!` shell, attachments, providers & API keys, logs, settings. Phone: single pane; ≥720dp: two panes; ≥1100dp: three panes.

## Limits
See the release notes / report: no device test was possible in CI; `opencode serve` under proot is expected to work (same binary as `opencode run` in Agent Studio) but is unverified on hardware.

## Build
CI only (GitHub Actions): `gradle assembleDebug testDebugUnitTest`. Signed with the committed debug keystore.
