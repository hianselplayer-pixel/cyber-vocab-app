@echo off
chcp 65001 >nul
echo ====================================================
echo   英文單字特訓隨身寶 - 自動更新 GitHub 與編譯 APK
echo ====================================================
echo   [1] 立即推送一次更新到 GitHub（並自動編譯 APK）
echo   [2] 開啟即時監控模式（只要存檔就自動更新 GitHub）
echo   [3] 重新設定 GitHub 帳號與 Token
echo ====================================================
set /p choice=請選擇 (1/2/3，預設 1): 
if "%choice%"=="2" (
  powershell -ExecutionPolicy Bypass -File "%~dp0sync-to-github.ps1" -Watch
) else if "%choice%"=="3" (
  powershell -ExecutionPolicy Bypass -File "%~dp0sync-to-github.ps1" -Reconfigure
) else (
  powershell -ExecutionPolicy Bypass -File "%~dp0sync-to-github.ps1"
)
pause
