Add-Type -Namespace CalmOS -Name Keys -MemberDefinition '[DllImport("user32.dll")] public static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);'
[Console]::Out.WriteLine('READY')
while ($null -ne ($line = [Console]::In.ReadLine())) {
  foreach ($k in $line.Split(' ')) {
    if ($k -notmatch '^[0-9a-f]{2}$') { continue }
    $v = [Convert]::ToByte($k, 16)
    [CalmOS.Keys]::keybd_event($v, 0, 1, [UIntPtr]::Zero)
    [CalmOS.Keys]::keybd_event($v, 0, 3, [UIntPtr]::Zero)
  }
  [Console]::Out.WriteLine('DONE')
}
