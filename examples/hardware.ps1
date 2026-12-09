# Print a local hardware snapshot in a Windows PowerShell or PowerShell terminal.
$os = Get-CimInstance Win32_OperatingSystem
$processors = Get-CimInstance Win32_Processor
$drives = Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=3'
$totalMemory = $os.TotalVisibleMemorySize / 1MB
$usedMemory = $totalMemory - $os.FreePhysicalMemory / 1MB
$uptime = (Get-Date) - $os.LastBootUpTime

Write-Host 'WINDOWS HARDWARE' -ForegroundColor Cyan
Write-Host ('{0}  |  PowerShell {1}.{2}' -f $os.Caption.Replace('Microsoft ', ''), $PSVersionTable.PSVersion.Major, $PSVersionTable.PSVersion.Minor)
Write-Host ('Uptime  {0}d {1}h {2}m' -f $uptime.Days, $uptime.Hours, $uptime.Minutes)

Write-Host
Write-Host 'CPU / MEMORY' -ForegroundColor Cyan
foreach ($processor in $processors) {
    Write-Host $processor.Name.Trim()
    Write-Host ('{0} cores  |  {1} threads' -f $processor.NumberOfCores, $processor.NumberOfLogicalProcessors)
}
Write-Host ('RAM  {0:N1} / {1:N1} GiB used' -f $usedMemory, $totalMemory)

Write-Host
Write-Host 'GRAPHICS' -ForegroundColor Cyan
$nvidia = Get-Command nvidia-smi -CommandType Application -ErrorAction SilentlyContinue
$sampled = @()
if ($nvidia) {
    $rows = & $nvidia.Source --query-gpu=name,memory.used,memory.total,temperature.gpu --format=csv,noheader,nounits 2>$null
    if ($LASTEXITCODE -eq 0) {
        foreach ($row in $rows) {
            $name, $used, $total, $temp = $row -split ',\s*'
            $sampled += $name.Trim()
            Write-Host $name.Trim()
            if ($used -match '^\d+$' -and $total -match '^\d+$') {
                $vram = 'VRAM {0:N1} / {1:N1} GiB' -f ([int]$used / 1024), ([int]$total / 1024)
                if ($temp -match '^\d+(\.\d+)?$') { $vram += '  |  {0:N0} C' -f [double]$temp }
                Write-Host $vram
            }
        }
    }
}
Get-CimInstance Win32_VideoController | Where-Object { $_.PNPDeviceID -like 'PCI\*' -and $_.Name -notin $sampled } | ForEach-Object {
    Write-Host $_.Name
}

Write-Host
Write-Host 'STORAGE' -ForegroundColor Cyan
foreach ($drive in $drives | Sort-Object DeviceID) {
    Write-Host ('{0}  {1:N0} GiB free / {2:N0} GiB' -f $drive.DeviceID, ($drive.FreeSpace / 1GB), ($drive.Size / 1GB))
}
