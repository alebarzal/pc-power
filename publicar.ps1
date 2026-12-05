# Compila la APK firmada y publica una release en GitHub con ella.
#   & .\publicar.ps1 1.0.0
# Antes: subir versionCode/versionName en android\app\build.gradle.kts y añadir
# la entrada de esa versión arriba en android\app\src\main\assets\changelog.json.
# El agente (PCPower-agente.zip) lo compila y adjunta GitHub Actions solo.
param([Parameter(Mandatory)][string]$Version)
$ErrorActionPreference = 'Stop'
$raiz = $PSScriptRoot
$repo = 'alebarzal/pc-power'

# 1) Comprobar que la versión coincide con build.gradle.kts y el changelog
$gradle = Get-Content -Raw "$raiz\android\app\build.gradle.kts"
if ($gradle -notmatch "versionName = `"$([regex]::Escape($Version))`"") {
    throw "versionName en build.gradle.kts no es $Version"
}
$changelog = Get-Content -Raw "$raiz\android\app\src\main\assets\changelog.json" | ConvertFrom-Json
$entrada = $changelog | Where-Object { $_.version -eq $Version } | Select-Object -First 1
if (-not $entrada) { throw "No hay entrada $Version en changelog.json" }
if (-not (Test-Path "$raiz\android\keystore.properties")) {
    throw "Falta android\keystore.properties: ejecuta android\crear-keystore.ps1"
}

# 2) Compilar
Push-Location "$raiz\android"
try {
    .\gradlew.bat :app:assembleRelease --console=plain -q
    if ($LASTEXITCODE -ne 0) { throw "La compilación ha fallado" }
} finally { Pop-Location }
New-Item -ItemType Directory -Force "$raiz\dist" | Out-Null
$apk = "$raiz\dist\pc-power-$Version.apk"
Copy-Item "$raiz\android\app\build\outputs\apk\release\app-release.apk" $apk -Force

# 3) Notas de la release a partir del changelog
$notas = "$raiz\dist\notas-$Version.md"
(@("## Novedades") + ($entrada.items | ForEach-Object { "- $_" }) + @(
    "",
    "**Instalar:** descarga ``pc-power-$Version.apk`` en el móvil y ábrelo.",
    "**Agente de Windows:** ``PCPower-agente.zip`` (aparece en unos minutos), descomprímelo y ejecuta ``install.bat``."
)) -join "`n" | Set-Content -Encoding utf8 $notas

# 4) Commit, push y release
Set-Location $raiz
git add -A
git diff --cached --quiet
if ($LASTEXITCODE -ne 0) { git commit -q -m "$Version" -m "Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>" }
git push origin HEAD
gh release create "v$Version" "$apk#pc-power-$Version.apk" --repo $repo --title "PC Power $Version" --notes-file $notas
Write-Host "Publicada: https://github.com/$repo/releases/tag/v$Version" -ForegroundColor Green
