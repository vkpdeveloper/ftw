try {
  Add-Type -AssemblyName System.Runtime.WindowsRuntime
  $null = [Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcher, Windows.Devices.Bluetooth, ContentType = WindowsRuntime]
  $null = [Windows.Storage.Streams.DataReader, Windows.Storage.Streams, ContentType = WindowsRuntime]
  $watcher = New-Object Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcher
  $watcher.ScanningMode = [Windows.Devices.Bluetooth.Advertisement.BluetoothLEScanningMode]::Passive
  $null = Register-ObjectEvent -InputObject $watcher -EventName Received -SourceIdentifier calmnear
  $watcher.Start()
} catch {
  [Console]::Out.WriteLine('OFF unsupported')
  exit 0
}
[Console]::Out.WriteLine('READY')
$clock = [Diagnostics.Stopwatch]::StartNew()
while ($true) {
  $got = Wait-Event -SourceIdentifier calmnear -Timeout 5
  if ($got) {
    $info = $got.SourceEventArgs
    foreach ($maker in $info.Advertisement.ManufacturerData) {
      if ($maker.CompanyId -eq 65535 -and $maker.Data.Length -le 27) {
        $bytes = New-Object byte[] ($maker.Data.Length)
        [Windows.Storage.Streams.DataReader]::FromBuffer($maker.Data).ReadBytes($bytes)
        [Console]::Out.WriteLine('ADV ffff ' + (($bytes | ForEach-Object { $_.ToString('x2') }) -join '') + ' ' + $info.RawSignalStrengthInDBm)
      }
    }
    Remove-Event -EventIdentifier $got.EventIdentifier
  }
  if ($watcher.Status -eq [Windows.Devices.Bluetooth.Advertisement.BluetoothLEAdvertisementWatcherStatus]::Aborted) {
    [Console]::Out.WriteLine('OFF bluetooth')
    exit 0
  }
  if ($clock.ElapsedMilliseconds -ge 5000) {
    [Console]::Out.WriteLine('TICK')
    $clock.Restart()
  }
}
