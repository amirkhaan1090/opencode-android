# پل سرور OpenCode Remote

این اسکریپت روی سرور لینوکسی شما نسخهٔ ثابت **OpenCode 1.19.6** را (از بستهٔ رسمی npm با بررسی SHA-512) نصب می‌کند، آن را به‌صورت سرویس systemd با کاربر غیر root اجرا می‌کند و در پایان **لینک اتصال** (و در صورت وجود `qrencode` کد QR) را برای اپ «OpenCode Remote» چاپ می‌کند.

## پیش‌نیازها
- Debian 11+ یا Ubuntu 22.04+، معماری x86_64 یا arm64، با systemd و دسترسی root
- Alpine پشتیبانی نمی‌شود (می‌توانید بستهٔ `opencode-linux-x64-musl` را دستی اجرا کنید)
- حالت دامنه: یک دامنه که رکورد A/AAAA آن به سرور اشاره کند

## نصب با یک دستور
```bash
# حالت ۱: دامنه + گواهی خودکار Let's Encrypt (پیشنهادی)
curl -fsSL https://raw.githubusercontent.com/amirkhaan1090/opencode-android/main/bridge/install.sh | sudo bash -s -- --mode domain --domain code.example.com

# حالت ۲: گواهی خودامضا روی پورت 8443 (اثر انگشت SHA-256 چاپ می‌شود؛ در اپ «اعتماد به گواهی» را روشن کنید)
curl -fsSL https://raw.githubusercontent.com/amirkhaan1090/opencode-android/main/bridge/install.sh | sudo bash -s -- --mode selfsigned --public-port 8443

# حالت ۳: بدون پراکسی، فقط 127.0.0.1 (از طریق تونل SSH یا WireGuard)
curl -fsSL https://raw.githubusercontent.com/amirkhaan1090/opencode-android/main/bridge/install.sh | sudo bash -s -- --mode tunnel
```
بدون `--mode` اسکریپت حالت را می‌پرسد. گزینه‌های دیگر: `--port 4096` (پورت داخلی)، `--workspace /srv/opencode`، `--host IP`.

در حالت تونل، روی دستگاه خود اجرا کنید: `ssh -N -L 4096:127.0.0.1:4096 user@server` و در اپ آدرس `http://127.0.0.1:4096` را بزنید (در اندروید مثلاً با Termux).

## فایروال
- حالت دامنه: پورت‌های **80 و 443/TCP** باز باشند.
- حالت خودامضا: پورت انتخابی (پیش‌فرض **8443/TCP**).
- حالت تونل: هیچ پورتی جز SSH لازم نیست.
اگر `ufw` فعال باشد، اسکریپت خودش پورت را باز می‌کند؛ فایروال ارائه‌دهندهٔ سرور (Security Group) را خودتان باز کنید.

## نکات امنیتی
- لینک اتصال شامل رمز عبور است؛ آن را منتشر نکنید.
- OpenCode روی سرور فرمان اجرا می‌کند؛ هر کس رمز را داشته باشد به کاربر `opencode` و پوشهٔ کاری دسترسی دارد. روی سرورِ شخصی و جداگانه نصب کنید.
- سرور OpenCode فقط روی 127.0.0.1 گوش می‌دهد و فقط Caddy (با TLS) بیرون است. هرگز حالت http بدون TLS را روی اینترنت باز نکنید.
- در حالت خودامضا، اثر انگشت نشان‌داده‌شده در اپ را با خروجی نصب مقایسه کنید.

## تعویض رمز عبور
```bash
sudo bash install.sh --rotate-password   # رمز تازه، راه‌اندازی دوباره و چاپ لینک جدید
sudo bash install.sh --show-link         # نمایش دوبارهٔ لینک
```
(اگر با curl نصب کردید: `curl -fsSL <همان آدرس> | sudo bash -s -- --rotate-password`)

## مدیریت و حذف
- وضعیت و لاگ: `systemctl status opencode-bridge` و `journalctl -u opencode-bridge -f`
- حذف: `sudo bash uninstall.sh` (با `--purge` کاربر و پوشهٔ کاری هم پاک می‌شوند)
