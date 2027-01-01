$proc = Get-Process -Id $p -ErrorAction SilentlyContinue
if ($proc) { $n = $proc.MainModule.FileVersionInfo.FileDescription; if (-not $n) { $n = $proc.ProcessName }; Write-Output "$p|$n" }
