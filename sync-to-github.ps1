param(
  [switch]$Watch,
  [switch]$Reconfigure,
  [string]$Message = ""
)

$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$root = $PSScriptRoot
$configPath = Join-Path $root ".github-sync.json"

function Load-Or-Create-Config {
  if ((-not $Reconfigure) -and (Test-Path $configPath)) {
    $cfg = (Get-Content -Raw -Encoding UTF8 $configPath | ConvertFrom-Json)
    if ([string]::IsNullOrWhiteSpace($cfg.owner) -or $cfg.owner -eq "AUTO") {
      $me = Invoke-GhApi -Cfg $cfg -Method GET -Path "/user"
      $cfg.owner = $me.login
      $cfg | ConvertTo-Json | Set-Content -Encoding UTF8 $configPath
      Write-Host "👤 已自動偵測 GitHub 帳號：$($cfg.owner)" -ForegroundColor Green
    }
    return $cfg
  }

  Write-Host "==========================================================" -ForegroundColor Cyan
  Write-Host "  GitHub 自動同步與 APK 雲端編譯設定（僅需設定一次）" -ForegroundColor Cyan
  Write-Host "==========================================================" -ForegroundColor Cyan
  Write-Host ""
  Write-Host "請先準備一個 GitHub Personal Access Token (classic)，需勾選 [repo] 與 [workflow] 權限：" -ForegroundColor Yellow
  Write-Host "建立網址：https://github.com/settings/tokens/new?scopes=repo,workflow&description=CyberVocabSync" -ForegroundColor Green
  Write-Host ""

  $owner = (Read-Host "1. 請輸入您的 GitHub 帳號 (Username)").Trim()
  $repo  = (Read-Host "2. 請輸入倉庫名稱 (預設：cyber-vocab-app，直接按 Enter 使用預設)").Trim()
  if ([string]::IsNullOrWhiteSpace($repo)) { $repo = "cyber-vocab-app" }
  $token = (Read-Host "3. 請貼上您的 GitHub Token (ghp_...)").Trim()

  if ([string]::IsNullOrWhiteSpace($owner) -or [string]::IsNullOrWhiteSpace($token)) {
    throw "GitHub 帳號與 Token 不可為空！"
  }

  $cfg = [PSCustomObject]@{
    owner = $owner
    repo  = $repo
    branch = "main"
    token = $token
  }
  $cfg | ConvertTo-Json | Set-Content -Encoding UTF8 $configPath
  Write-Host "✅ 設定已儲存至 .github-sync.json（此檔絕不會上傳到 GitHub）" -ForegroundColor Green
  return $cfg
}

function Invoke-GhApi {
  param($Cfg, [string]$Method, [string]$Path, $Body = $null)
  $headers = @{
    Authorization = "Bearer $($Cfg.token)"
    Accept        = "application/vnd.github+json"
    "User-Agent"  = "CyberVocab-AutoSync"
    "X-GitHub-Api-Version" = "2022-11-28"
  }
  $uri = "https://api.github.com$Path"
  if ($null -ne $Body) {
    $json = ($Body | ConvertTo-Json -Depth 12 -Compress)
    $bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
    return Invoke-RestMethod -Method $Method -Uri $uri -Headers $headers -Body $bytes -ContentType "application/json; charset=utf-8"
  } else {
    return Invoke-RestMethod -Method $Method -Uri $uri -Headers $headers
  }
}

function Ensure-Repo-Ready($Cfg) {
  $repoPath = "/repos/$($Cfg.owner)/$($Cfg.repo)"
  try {
    $null = Invoke-GhApi -Cfg $Cfg -Method GET -Path $repoPath
  } catch {
    Write-Host "📦 偵測到倉庫 $($Cfg.owner)/$($Cfg.repo) 尚未建立，正在自動為您建立公開倉庫..." -ForegroundColor Yellow
    $null = Invoke-GhApi -Cfg $Cfg -Method POST -Path "/user/repos" -Body @{
      name        = $Cfg.repo
      description = "英文單字特訓隨身寶 - Cyber Neon Android APK"
      private     = $false
      auto_init   = $true
    }
    Start-Sleep -Seconds 2
    Write-Host "✅ 倉庫建立完成！" -ForegroundColor Green
  }

  # Ensure main branch exists (in case user created a completely empty repo manually)
  try {
    $null = Invoke-GhApi -Cfg $Cfg -Method GET -Path "$repoPath/git/ref/heads/$($Cfg.branch)"
  } catch {
    Write-Host "🌱 倉庫為空，正在初始化 main 分支..." -ForegroundColor Yellow
    $readmeB64 = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes("# CyberVocab Android App`n"))
    $null = Invoke-GhApi -Cfg $Cfg -Method PUT -Path "$repoPath/contents/README.md" -Body @{
      message = "chore: initialize repository"
      content = $readmeB64
      branch  = $Cfg.branch
    }
    Start-Sleep -Seconds 1
  }
}

function Get-SyncFiles {
  $excludeDirs = @(".git", ".gradle", "build", ".idea")
  $excludeFiles = @(".github-sync.json", "serve.ps1", "CyberVocab.apk")
  $all = Get-ChildItem -Path $root -Recurse -File -Force
  $selected = @()

  foreach ($f in $all) {
    $rel = $f.FullName.Substring($root.Length).TrimStart('\', '/').Replace('\', '/')
    if ($excludeFiles -contains $f.Name) { continue }
    $skip = $false
    foreach ($d in $excludeDirs) {
      if ($rel -like "$d/*" -or $rel -like "*/$d/*") { $skip = $true; break }
    }
    if ($rel -like "app/src/main/assets/*") { $skip = $true }
    if ($skip) { continue }
    $selected += [PSCustomObject]@{ FullPath = $f.FullName; RelPath = $rel }
  }
  return $selected
}

function Sync-Now($Cfg, [string]$CommitMsg) {
  Ensure-Repo-Ready $Cfg
  $repoPath = "/repos/$($Cfg.owner)/$($Cfg.repo)"
  $files = Get-SyncFiles

  Write-Host "🚀 正在同步 $($files.Count) 個檔案至 GitHub ($($Cfg.owner)/$($Cfg.repo))..." -ForegroundColor Cyan

  $ref = Invoke-GhApi -Cfg $Cfg -Method GET -Path "$repoPath/git/ref/heads/$($Cfg.branch)"
  $latestCommitSha = $ref.object.sha

  $treeItems = @()
  foreach ($file in $files) {
    $rawBytes = [System.IO.File]::ReadAllBytes($file.FullPath)
    $b64 = [Convert]::ToBase64String($rawBytes)
    $blob = Invoke-GhApi -Cfg $Cfg -Method POST -Path "$repoPath/git/blobs" -Body @{
      content  = $b64
      encoding = "base64"
    }
    $treeItems += @{
      path = $file.RelPath
      mode = "100644"
      type = "blob"
      sha  = $blob.sha
    }
  }

  $newTree = Invoke-GhApi -Cfg $Cfg -Method POST -Path "$repoPath/git/trees" -Body @{
    tree = $treeItems
  }

  $msg = if ([string]::IsNullOrWhiteSpace($CommitMsg)) {
    "update: sync CyberVocab Android app ($(Get-Date -Format 'yyyy-MM-dd HH:mm:ss'))"
  } else {
    $CommitMsg
  }

  $newCommit = Invoke-GhApi -Cfg $Cfg -Method POST -Path "$repoPath/git/commits" -Body @{
    message = $msg
    tree    = $newTree.sha
    parents = @($latestCommitSha)
  }

  $null = Invoke-GhApi -Cfg $Cfg -Method PATCH -Path "$repoPath/git/refs/heads/$($Cfg.branch)" -Body @{
    sha   = $newCommit.sha
    force = $false
  }

  Write-Host ""
  Write-Host "✅ 已成功推送更新至 GitHub！雲端正在自動編譯最新版 Android APK（約 1.5~2 分鐘）" -ForegroundColor Green
  Write-Host "🔧 查看編譯進度： https://github.com/$($Cfg.owner)/$($Cfg.repo)/actions" -ForegroundColor Cyan
  Write-Host "📲 手機永久下載最新版 APK 網址（可存書籤）：" -ForegroundColor Yellow
  Write-Host "   https://github.com/$($Cfg.owner)/$($Cfg.repo)/releases/latest/download/CyberVocab.apk" -ForegroundColor Magenta
  Write-Host ""
}

$cfg = Load-Or-Create-Config
Sync-Now -Cfg $cfg -CommitMsg $Message

if ($Watch) {
  Write-Host "👀 已開啟「即時監控自動同步模式」！之後只要修改並儲存 index.html 或任何專案檔案，就會自動更新 GitHub 並重新編譯 APK（按 Ctrl+C 停止）..." -ForegroundColor Yellow
  $lastSig = ""
  function Get-FolderSig {
    $files = Get-SyncFiles | Sort-Object RelPath
    return (($files | ForEach-Object { "$($_.RelPath):$((Get-Item $_.FullPath).LastWriteTimeUtc.Ticks):$((Get-Item $_.FullPath).Length)" }) -join "|")
  }
  $lastSig = Get-FolderSig
  while ($true) {
    Start-Sleep -Seconds 3
    $curSig = Get-FolderSig
    if ($curSig -ne $lastSig) {
      $lastSig = $curSig
      Write-Host "⚡ 偵測到檔案變更，正在自動同步至 GitHub..." -ForegroundColor Cyan
      try {
        Sync-Now -Cfg $cfg -CommitMsg ""
      } catch {
        Write-Host "❌ 自動同步失敗：$($_.Exception.Message)" -ForegroundColor Red
      }
    }
  }
}
