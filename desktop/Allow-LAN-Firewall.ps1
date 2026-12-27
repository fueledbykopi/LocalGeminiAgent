# Jalankan sebagai Administrator (Run as Administrator) sekali saja
# untuk mengizinkan HP Oppo A38 terhubung ke LocalGemini Desktop lewat Wi-Fi LAN.
New-NetFirewallRule -DisplayName "LocalGemini Desktop API (8787)" -Direction Inbound -Protocol TCP -LocalPort 8787 -Action Allow -Profile Private,Domain -ErrorAction SilentlyContinue
New-NetFirewallRule -DisplayName "LocalGemini Llama Server (11434)" -Direction Inbound -Protocol TCP -LocalPort 11434 -Action Allow -Profile Private,Domain -ErrorAction SilentlyContinue
Write-Host "Firewall port 8787 & 11434 dibuka untuk Wi-Fi LAN! HP Oppo A38 sekarang bisa terhubung." -ForegroundColor Green
Pause
