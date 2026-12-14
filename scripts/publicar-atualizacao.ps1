# Publica no GitHub a versão atual do app para o botão "Atualizar app" (menu ⋮ da biblioteca).
# Uso, na pasta do projeto, com tudo já commitado:
#   .\scripts\publicar-atualizacao.ps1 "O que mudou nesta versão"
# Compila o build debug (assinado com a chave deste PC, a mesma do app instalado) e cria a release build-N,
# onde N é o número de commits. O app compara esse N com o dele e oferece a atualização.
param([string]$Notas = "")

$ErrorActionPreference = "Stop"
Set-Location (Split-Path $PSScriptRoot -Parent)

if (git status --porcelain) { throw "Há mudanças sem commit. Faça o commit antes de publicar." }

$n = [int](git rev-list --count HEAD)
$tag = "build-$n"
if (gh release view $tag 2>$null) { throw "A release $tag já existe. Faça um commit novo antes de publicar." }

.\gradlew.bat :app:assembleDebug --console=plain -q
if ($LASTEXITCODE -ne 0) { throw "A compilação falhou." }

$apk = Join-Path $env:TEMP "Suflyor-atualizacao.apk"
Copy-Item app\build\outputs\apk\debug\app-debug.apk $apk -Force

git push origin HEAD
if (-not $Notas) { $Notas = (git log -1 --pretty=%s) }
gh release create $tag $apk --target (git rev-parse HEAD) --title "Atualização $tag" --notes $Notas --prerelease
if ($LASTEXITCODE -ne 0) { throw "Não consegui criar a release." }
Write-Host "Publicado: $tag"
