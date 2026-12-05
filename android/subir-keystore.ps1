# Sube la clave de firma a los secretos de GitHub (una sola vez) para que
# GitHub Actions compile y publique la APK firmada con la misma clave.
#   & .\subir-keystore.ps1
# Necesita gh con sesión iniciada y android\keystore.properties (crear-keystore.ps1).
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$repo = 'alebarzal/pc-power'

if (-not (Test-Path keystore.properties)) { throw "Falta keystore.properties: ejecuta crear-keystore.ps1" }
$props = @{}
Get-Content keystore.properties | ForEach-Object {
    if ($_ -match '^\s*([^#=]+?)\s*=\s*(.*)$') { $props[$Matches[1]] = $Matches[2] }
}
$jks = Join-Path $PSScriptRoot $props['storeFile']
if (-not (Test-Path $jks)) { throw "No encuentro $jks" }
if ($props['storePassword'] -ne $props['keyPassword']) {
    throw "storePassword y keyPassword son distintas; el workflow espera la misma."
}

[Convert]::ToBase64String([IO.File]::ReadAllBytes($jks)) | gh secret set KEYSTORE_BASE64 --repo $repo
$props['storePassword'] | gh secret set KEYSTORE_PASSWORD --repo $repo
$props['keyAlias'] | gh secret set KEY_ALIAS --repo $repo
if ($LASTEXITCODE -ne 0) { throw "gh secret set ha fallado" }

Write-Host "Secretos subidos. Publica la versión actual con:" -ForegroundColor Green
Write-Host "  gh workflow run android.yml --repo $repo" -ForegroundColor Green
