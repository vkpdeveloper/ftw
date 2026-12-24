Add-Type @"
using System; using System.Runtime.InteropServices;
public class Fg { [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
[DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint p); }
"@
while ($true) { $p = 0; [void][Fg]::GetWindowThreadProcessId([Fg]::GetForegroundWindow(), [ref]$p)
  $proc = Get-Process -Id $p -ErrorAction SilentlyContinue
  if ($proc) { $n = $proc.MainModule.FileVersionInfo.FileDescription; if (-not $n) { $n = $proc.ProcessName }; Write-Output "$p|$n" }
  Start-Sleep -Seconds 2 }
