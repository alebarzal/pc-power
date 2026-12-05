# Crea el keystore de firma de PC Power (una sola vez) y android\keystore.properties.
#   & .\crear-keystore.ps1
# GUARDA UNA COPIA de pcpower-release.jks y keystore.properties fuera del PC:
# si los pierdes, las versiones nuevas no se podrán instalar encima de la vieja.
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

if (Test-Path keystore.properties) {
    Write-Host "Ya existe keystore.properties: no se toca nada." -ForegroundColor Yellow
    exit 0
}

# keytool viene con el JDK (Android Studio trae uno en jbr\bin).
$keytool = (Get-Command keytool -ErrorAction SilentlyContinue).Source
if (-not $keytool -and $env:JAVA_HOME) { $keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe' }
if (-not $keytool -or -not (Test-Path $keytool)) {
    $keytool = 'C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe'
}
if (-not (Test-Path $keytool)) { throw "No encuentro keytool. Instala un JDK o Android Studio." }

# Contraseña aleatoria de 32 caracteres (solo letras y números para evitar líos de escape).
$chars = [char[]]'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789'
$pass = -join (1..32 | ForEach-Object { $chars | Get-Random })

& $keytool -genkeypair -v -keystore pcpower-release.jks -alias pcpower `
    -keyalg RSA -keysize 2048 -validity 10000 `
    -storepass $pass -keypass $pass `
    -dname "CN=PC Power, O=Personal, C=ES" | Out-Null
if ($LASTEXITCODE -ne 0) { throw "keytool ha fallado" }

@"
storeFile=pcpower-release.jks
storePassword=$pass
keyAlias=pcpower
keyPassword=$pass
"@ | Set-Content -Encoding ascii keystore.properties

Write-Host "Keystore creado: $PSScriptRoot\pcpower-release.jks" -ForegroundColor Green
Write-Host "Haz copia de pcpower-release.jks y keystore.properties en lugar seguro." -ForegroundColor Yellow
