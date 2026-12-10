# Instalador do Jarvis Pessoal (Windows 10/11). Normalmente chamado pelo
# instalar-jarvis.bat (dois cliques). Instala tudo, guarda a chave do Claude
# com segurança e deixa o Jarvis ouvindo em segundo plano, ligando sozinho
# quando você entra no Windows.
#
#   instalar-jarvis.bat                  instala e liga
#   instalar-jarvis.bat -SemServico      instala sem ligar em segundo plano
#   instalar-jarvis.bat -Desinstalar     desliga e remove o segundo plano
#
# Depois, para controlar:  jarvis-pessoal parar | iniciar | status | log | chave
param([switch]$SemServico, [switch]$Desinstalar)

$ErrorActionPreference = 'Stop'
$RepoUrl = 'https://github.com/cachorrospike25-arch/OpenJarvis.git'
$Branch = 'ccr-7b4c78af-qlmd3a'

$OJHome = if ($env:OPENJARVIS_HOME) { $env:OPENJARVIS_HOME } else { Join-Path $HOME '.openjarvis' }
$EnvFile = Join-Path $OJHome 'jarvis.env'
$Settings = Join-Path $OJHome 'instalacao.txt'
$BinDir = Join-Path $OJHome 'bin'
$Runner = Join-Path $BinDir 'jarvis-servico.ps1'
$Control = Join-Path $BinDir 'jarvis-pessoal.ps1'
$ControlCmd = Join-Path $BinDir 'jarvis-pessoal.cmd'
$Startup = [Environment]::GetFolderPath('Startup')
$Shortcut = Join-Path $Startup 'Jarvis Pessoal.lnk'

function Ok($m)   { Write-Host "[ok] $m" -ForegroundColor Green }
function Info($m) { Write-Host "-> $m" -ForegroundColor Cyan }
function Warn($m) { Write-Host "[!] $m" -ForegroundColor Yellow }
function Die($m)  { Write-Host "[x] $m" -ForegroundColor Red; exit 1 }

function Refresh-Path {
  $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' +
              [Environment]::GetEnvironmentVariable('Path', 'User') + ';' +
              (Join-Path $HOME '.local\bin')
}

# ---------------------------------------------------------------------------
# Scripts fixos gravados em $BinDir (lêem caminhos de instalacao.txt)
# ---------------------------------------------------------------------------

$CommonPs = @'
$OJHome = Split-Path $PSScriptRoot -Parent
$Cfg = @{}
Get-Content (Join-Path $OJHome 'instalacao.txt') | ForEach-Object {
  if ($_ -match '^([A-Za-z_]+)=(.*)$') { $Cfg[$Matches[1]] = $Matches[2] }
}
$Log = Join-Path $OJHome 'logs\jarvis-pessoal.log'
function Import-JarvisEnv {
  Get-Content (Join-Path $OJHome 'jarvis.env') | ForEach-Object {
    if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
      [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2].Trim(), 'Process')
    }
  }
  $env:OPENJARVIS_HOME = $OJHome
  $env:PYTHONUNBUFFERED = '1'
  $env:PYTHONUTF8 = '1'
  $env:PYTHONIOENCODING = 'utf-8'
  $env:COLUMNS = '120'
}
function Get-JarvisProcesses {
  Get-CimInstance Win32_Process | Where-Object {
    $_.ProcessId -ne $PID -and $_.CommandLine -and (
      $_.CommandLine -match 'jarvis-servico\.ps1' -or
      $_.CommandLine -match 'jarvis(\.exe)?"?\s+escutar')
  }
}
'@

$RunnerPs = $CommonPs + @'

# Liga o Jarvis ouvindo; religa se cair (até 5 vezes seguidas).
Import-JarvisEnv
New-Item -ItemType Directory -Force -Path (Split-Path $Log) | Out-Null
$falhas = 0
while ($true) {
  if ((Test-Path $Log) -and ((Get-Item $Log).Length -gt 5MB)) { Move-Item $Log "$Log.1" -Force }
  & $Cfg.UV run --project $Cfg.REPO jarvis escutar --log $Log
  if ($LASTEXITCODE -eq 0) { break }       # "Jarvis, encerrar"
  $falhas++
  if ($falhas -ge 5) { break }
  Start-Sleep -Seconds 10
}
'@

$ControlPs = $CommonPs + @'

$acao = if ($args.Count -gt 0) { $args[0] } else { 'status' }
$runner = Join-Path $PSScriptRoot 'jarvis-servico.ps1'
function Start-Jarvis {
  Start-Process powershell.exe -WindowStyle Hidden -ArgumentList @(
    '-NoProfile', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File', "`"$runner`"")
}
function Stop-Jarvis {
  # O vigia (jarvis-servico.ps1) primeiro, para ele não religar o Jarvis.
  Get-JarvisProcesses | Sort-Object { $_.CommandLine -notmatch 'jarvis-servico' } |
    ForEach-Object { Invoke-CimMethod -InputObject $_ -MethodName Terminate | Out-Null }
}
switch ($acao) {
  { $_ -in 'iniciar', 'start' } {
    if (Get-JarvisProcesses) { Write-Host 'O Jarvis já está ligado.' }
    else { Start-Jarvis; Write-Host 'Jarvis ligado. Diga: Jarvis, ...' }
  }
  { $_ -in 'parar', 'stop' } {
    Stop-Jarvis
    Write-Host "Jarvis desligado até 'jarvis-pessoal iniciar' ou até entrar de novo no Windows."
  }
  { $_ -in 'reiniciar', 'restart' } { Stop-Jarvis; Start-Sleep 2; Start-Jarvis; Write-Host 'Jarvis religado.' }
  'status' {
    $p = Get-JarvisProcesses
    if ($p) { Write-Host "Ligado (processos: $(($p | ForEach-Object ProcessId) -join ', '))" }
    else { Write-Host 'Desligado.' }
  }
  { $_ -in 'log', 'logs' } { Get-Content $Log -Tail 40 -Wait -Encoding UTF8 }
  'chave' {
    $sec = Read-Host 'Nova chave do Claude' -AsSecureString
    $k = [Runtime.InteropServices.Marshal]::PtrToStringBSTR(
      [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)).Trim()
    if (-not $k.StartsWith('sk-ant-')) { Write-Host 'Chave inválida.'; exit 1 }
    $envFile = Join-Path $OJHome 'jarvis.env'
    $linhas = @(Get-Content $envFile | Where-Object { $_ -notmatch '^ANTHROPIC_API_KEY=' })
    Set-Content -Path $envFile -Value ($linhas + "ANTHROPIC_API_KEY=$k") -Encoding ASCII
    Stop-Jarvis; Start-Sleep 2; Start-Jarvis; Write-Host 'Chave trocada e Jarvis religado.'
  }
  { $_ -in 'conversar', 'teclado' } {
    Import-JarvisEnv
    & $Cfg.UV run --project $Cfg.REPO jarvis escutar --teclado --mudo
  }
  'desinstalar' {
    & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Cfg.REPO 'scripts\jarvis-pessoal\instalar-jarvis.ps1') -Desinstalar
  }
  default { Write-Host 'Uso: jarvis-pessoal iniciar | parar | reiniciar | status | log | chave | conversar | desinstalar' }
}
'@

# ---------------------------------------------------------------------------
# Desinstalar
# ---------------------------------------------------------------------------

if ($Desinstalar) {
  if (Test-Path $Control) { & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $Control parar | Out-Null }
  Remove-Item -Force -ErrorAction SilentlyContinue $Shortcut, $Runner, $Control, $ControlCmd
  $userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
  if ($userPath -and $userPath.Contains($BinDir)) {
    $novo = ($userPath.Split(';') | Where-Object { $_ -and $_ -ne $BinDir }) -join ';'
    [Environment]::SetEnvironmentVariable('Path', $novo, 'User')
  }
  Ok 'Jarvis removido do segundo plano.'
  Info "A chave continua em $EnvFile e a configuração em $OJHome (apague se quiser)."
  exit 0
}

# ---------------------------------------------------------------------------
# 1. Programas: git, adb (celular), espeak-ng (voz em português)
# ---------------------------------------------------------------------------

Info 'Conferindo programas (git, adb, espeak-ng)...'
$winget = Get-Command winget -ErrorAction SilentlyContinue
function Install-Winget($id, $nome) {
  if (-not $winget) { Warn "Instale $nome manualmente (sem winget)."; return }
  Info "Instalando $nome..."
  & winget install --id $id -e --silent --accept-source-agreements --accept-package-agreements | Out-Null
  if ($LASTEXITCODE -ne 0) { Warn "Não consegui instalar $nome pelo winget; instale depois." }
  Refresh-Path
}
if (-not (Get-Command git -ErrorAction SilentlyContinue)) { Install-Winget 'Git.Git' 'Git' }
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) { Install-Winget 'Google.PlatformTools' 'adb (Android Platform Tools)' }
$espeak = (Get-Command espeak-ng -ErrorAction SilentlyContinue) -or
          (Test-Path "$env:ProgramFiles\eSpeak NG\espeak-ng.exe")
if (-not $espeak) { Install-Winget 'eSpeak-NG.eSpeak-NG' 'eSpeak NG (voz em português)' }
if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
  Die 'O Git é necessário. Instale em https://git-scm.com e rode de novo.'
}
Ok 'Programas prontos.'

# ---------------------------------------------------------------------------
# 2. uv (gerenciador do Python)
# ---------------------------------------------------------------------------

Refresh-Path
$uvCmd = Get-Command uv -ErrorAction SilentlyContinue
if (-not $uvCmd) {
  Info 'Instalando o uv...'
  & powershell.exe -NoProfile -ExecutionPolicy Bypass -Command 'irm https://astral.sh/uv/install.ps1 | iex'
  Refresh-Path
  $uvCmd = Get-Command uv -ErrorAction SilentlyContinue
}
if (-not $uvCmd) { Die 'Não achei o uv depois de instalar. Feche e abra o terminal e rode de novo.' }
$Uv = $uvCmd.Source
Ok "uv: $Uv"

# ---------------------------------------------------------------------------
# 3. Código do Jarvis
# ---------------------------------------------------------------------------

$here = if ($PSScriptRoot) { $PSScriptRoot } else { '' }
$candidate = if ($here) { Join-Path $here '..\..\pyproject.toml' } else { '' }
if ($env:JARVIS_DIR) {
  $Repo = $env:JARVIS_DIR
} elseif ($candidate -and (Test-Path $candidate) -and
          (Select-String -Path $candidate -Pattern '^name = "openjarvis"' -Quiet)) {
  $Repo = (Resolve-Path (Join-Path $here '..\..')).Path
} else {
  $Repo = Join-Path $HOME 'OpenJarvis'
}
if (Test-Path (Join-Path $Repo '.git')) {
  Info "Usando o código em $Repo"
} else {
  Info "Baixando o Jarvis em $Repo..."
  & git clone --depth 1 -b $Branch $RepoUrl $Repo
  if ($LASTEXITCODE -ne 0) { Die 'Falha ao baixar o código (git clone).' }
}

Info 'Instalando ouvido, voz e Claude (a primeira vez demora alguns minutos)...'
Push-Location $Repo
& $Uv sync --extra speech --extra voice --extra inference-cloud
$syncOk = $LASTEXITCODE -eq 0
Pop-Location
if (-not $syncOk) { Die 'Falha ao instalar as dependências (uv sync).' }
Ok 'Jarvis instalado.'

# ---------------------------------------------------------------------------
# 4. Configuração do Jarvis Pessoal
# ---------------------------------------------------------------------------

New-Item -ItemType Directory -Force -Path $OJHome, $BinDir, (Join-Path $OJHome 'logs') | Out-Null
$Config = Join-Path $OJHome 'config.toml'
if ((Test-Path $Config) -and (Select-String -Path $Config -Pattern 'Você é o Jarvis' -Quiet -Encoding UTF8)) {
  Ok 'Configuração do Jarvis Pessoal já existe (mantida).'
} else {
  if (Test-Path $Config) {
    $backup = "$Config.antes-do-jarvis-$(Get-Date -Format yyyyMMdd-HHmmss)"
    Copy-Item $Config $backup
    Info "Sua configuração anterior foi guardada em $backup"
  }
  $env:OPENJARVIS_HOME = $OJHome
  $env:PYTHONUTF8 = '1'
  & $Uv run --project $Repo jarvis init --preset jarvis-pessoal --force --no-download --no-scan | Out-Null
  if ($LASTEXITCODE -ne 0) { Die 'Falha ao criar a configuração (jarvis init).' }
  Ok 'Configuração do Jarvis Pessoal instalada.'
}

# ---------------------------------------------------------------------------
# 5. Chave do Claude (só no seu computador, legível só pelo seu usuário)
# ---------------------------------------------------------------------------

function Save-Key($key) {
  $linhas = @()
  if (Test-Path $EnvFile) { $linhas = @(Get-Content $EnvFile | Where-Object { $_ -notmatch '^ANTHROPIC_API_KEY=' }) }
  Set-Content -Path $EnvFile -Value ($linhas + "ANTHROPIC_API_KEY=$key") -Encoding ASCII
  & icacls $EnvFile /inheritance:r /grant:r "$($env:USERNAME):(F)" | Out-Null
}
$hasKey = (Test-Path $EnvFile) -and (Select-String -Path $EnvFile -Pattern '^ANTHROPIC_API_KEY=sk-ant-' -Quiet)
if ($hasKey) {
  Ok 'Chave do Claude já guardada.'
} elseif ($env:ANTHROPIC_API_KEY -and $env:ANTHROPIC_API_KEY.StartsWith('sk-ant-')) {
  Save-Key $env:ANTHROPIC_API_KEY
  Ok 'Chave do Claude guardada a partir do ambiente.'
} else {
  Write-Host ''
  Write-Host 'Cole a sua chave do Claude (começa com sk-ant-; gere em'
  Write-Host 'https://console.anthropic.com/settings/keys). Ela não aparece na tela.'
  while ($true) {
    $sec = Read-Host 'Chave' -AsSecureString
    $key = [Runtime.InteropServices.Marshal]::PtrToStringBSTR(
      [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)).Trim()
    if ($key.StartsWith('sk-ant-')) { break }
    Warn 'Isso não parece uma chave do Claude (deve começar com sk-ant-). Tente de novo.'
  }
  Save-Key $key
  Remove-Variable key
  Ok "Chave guardada em $EnvFile (só o seu usuário lê)."
}

# ---------------------------------------------------------------------------
# 6. Segundo plano: atalho escondido na pasta Inicializar do Windows
# ---------------------------------------------------------------------------

Set-Content -Path $Settings -Value @("UV=$Uv", "REPO=$Repo") -Encoding UTF8
Set-Content -Path $Runner -Value $RunnerPs -Encoding UTF8
Set-Content -Path $Control -Value $ControlPs -Encoding UTF8
Set-Content -Path $ControlCmd -Encoding ASCII -Value '@powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0jarvis-pessoal.ps1" %*'

$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
if (-not $userPath -or -not $userPath.Contains($BinDir)) {
  [Environment]::SetEnvironmentVariable('Path', (@($userPath, $BinDir) | Where-Object { $_ }) -join ';', 'User')
}
Ok "Comando 'jarvis-pessoal' criado (abra um terminal novo para usar)."

if ($SemServico) {
  Ok 'Instalado sem segundo plano. Para conversar digitando: jarvis-pessoal conversar'
  exit 0
}

$shell = New-Object -ComObject WScript.Shell
$lnk = $shell.CreateShortcut($Shortcut)
$lnk.TargetPath = (Get-Command powershell.exe).Source
$lnk.Arguments = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$Runner`""
$lnk.WindowStyle = 7
$lnk.Description = 'Jarvis Pessoal (assistente de voz)'
$lnk.Save()

& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $Control iniciar | Out-Null

Write-Host ''
Ok 'Pronto! O Jarvis está ouvindo em segundo plano e liga sozinho quando você entra no Windows.'
Write-Host @'

  Fale:     "Jarvis, que horas são?"   -   "Jarvis, lê minhas notificações"
            "Jarvis, liga pra mãe"     -   "Jarvis, abre o Spotify"
  Desligar: "Jarvis, encerrar"  ou  jarvis-pessoal parar
  Ver o que ele ouviu e respondeu:  jarvis-pessoal log

  A primeira resposta demora ~1 minuto (ele baixa os modelos de voz).
  Se o Windows perguntar, permita o acesso ao microfone.
'@
