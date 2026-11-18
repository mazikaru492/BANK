$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    $sources = @(Get-ChildItem -LiteralPath 'src/main/java/com/example/bank' -Filter '*.java' -File | ForEach-Object { $_.FullName })
    & javac --release 17 -encoding UTF-8 -d .build @sources
    if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed' }
    & java -cp .build com.example.bank.BankServer
    if ($LASTEXITCODE -ne 0) { throw 'Java API stopped with an error' }
} finally { Pop-Location }
