# Sobe o codigo novo do servidor para a Lambda (filtro-api, sa-east-1).
# Uso:  powershell -ExecutionPolicy Bypass -File server\deploy.ps1
$ErrorActionPreference = 'Stop'
$S = Split-Path -Parent $MyInvocation.MyCommand.Path

Write-Output 'Rodando testes do servidor antes do deploy...'
& node --test "$S\lambda\server.test.mjs"
if ($LASTEXITCODE -ne 0) {
  throw 'Testes do servidor falharam. Deploy cancelado.'
}

$zip = Join-Path $env:TEMP 'filtro-lambda.zip'
if (Test-Path $zip) { Remove-Item $zip }
try {
  Compress-Archive -Path "$S\lambda\index.mjs", "$S\lambda\store.mjs", "$S\lambda\admin.html", "$S\lambda\landing.html", "$S\lambda\portal.html", "$S\lambda\s3.mjs", "$S\lambda\mail.mjs", "$S\lambda\cnefe.mjs", "$S\lambda\municipios.json.gz", "$S\lambda\pois_osm.mjs", "$S\lambda\pois_osm.json.gz", "$S\lambda\secrets.mjs", "$S\lambda\ai_parse.mjs" -DestinationPath $zip
  & aws lambda update-function-code --region sa-east-1 --function-name filtro-api --zip-file "fileb://$zip" --query 'LastModified' --output text
  & aws lambda wait function-updated --region sa-east-1 --function-name filtro-api
  Write-Output 'Servidor atualizado.'
} finally {
  if (Test-Path $zip) { Remove-Item $zip -ErrorAction SilentlyContinue }
}
