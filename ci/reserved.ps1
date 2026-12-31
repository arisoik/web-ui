function Show($t) { Write-Host "== $t"; foreach ($f in 'ipv4','ipv6') { Write-Host "-- $f"; netsh int $f show excludedportrange protocol=tcp | Select-String '^\s+\d+' | ForEach-Object { Write-Host $_.Line } } }
function Try-Port($p) { Write-Host "port ${p}: " -NoNewline; '' | java -cp . Ours $p }
Get-Service winnat, hns, docker, vmms, vmcompute, SharedAccess -ErrorAction SilentlyContinue | Format-Table Name, Status, StartType | Out-String | Write-Host
netsh int ipv4 show dynamicport tcp; netsh int ipv6 show dynamicport tcp
Show 'reserved as the machine comes'
foreach ($f in 'ipv4','ipv6') {
  $line = (netsh int $f show excludedportrange protocol=tcp | Select-String '^\s+(\d+)\s+(\d+)\s*$' | Where-Object { [int]$_.Matches[0].Groups[2].Value - [int]$_.Matches[0].Groups[1].Value -gt 5 } | Select-Object -First 1)
  if ($line) { Try-Port ([int]$line.Matches[0].Groups[1].Value + 5) }
}
Write-Host "== the range Windows gives out itself moved down to 7700, as old settings have it"
netsh int ipv4 set dynamicport tcp start=7700 num=300
netsh int ipv6 set dynamicport tcp start=7700 num=300
foreach ($s in 'docker','hns','winnat') { net stop $s /y 2>&1 | Out-String | Write-Host }
foreach ($s in 'winnat','hns','docker') { net start $s 2>&1 | Out-String | Write-Host }
Start-Sleep 3
Show 'reserved after that'
Try-Port 7777
if ((netsh int ipv4 show excludedportrange protocol=tcp | Out-String) -notmatch '\s77\d\d\s') {
  New-NetNat -Name probe -InternalIPInterfaceAddressPrefix 10.99.0.0/24 -ErrorAction Continue | Format-List Name, Active | Out-String | Write-Host
  Start-Sleep 3
  Show 'with a NAT network'
  Try-Port 7777
}
exit 0
