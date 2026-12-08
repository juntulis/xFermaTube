<#
  xFermaTube automobilio ekrano UI testai per Android Auto Desktop Head Unit (DHU).

  Reikia: telefonas prijungtas per USB (adb), jame debug versija, AA kūrėjo režime paleistas
  „Start head unit server“. DHU turi tik paspaudimus (tap), todėl meniu slinkimą ir dydį
  keičia debug programos XfTestHook (adb broadcast).

  Komandos:
    .\scripts\xf-dhu.ps1 start 1280x720 200   # paleidžia DHU tokiu ekranu (senas DHU uždaromas)
    .\scripts\xf-dhu.ps1 tap 640 300          # paspaudimas DHU ekrane
    .\scripts\xf-dhu.ps1 shot pavadinimas     # ekrano vaizdas į dist\ui-test\<ekranas>\pavadinimas.png
    .\scripts\xf-dhu.ps1 app size 150         # programai: juostos dydis 150 %
    .\scripts\xf-dhu.ps1 app bar|more|scroll|close|dump   # dump – juostos matmenys į programos žurnalą
    .\scripts\xf-dhu.ps1 app click speed      # More meniu punktas pagal id vardą
    .\scripts\xf-dhu.ps1 sweep                # video jau atidarytas: visi dydžiai + meniu vaizdai
    .\scripts\xf-dhu.ps1 quit                 # uždaro DHU
#>
param(
	[Parameter(Position = 0, Mandatory = $true)][string]$Cmd,
	[Parameter(Position = 1)][string]$A1,
	[Parameter(Position = 2)][string]$A2
)

$ErrorActionPreference = 'Stop'
$Dir = Join-Path $env:TEMP 'wb-dhu'
$State = Join-Path $Dir 'xf-dhu-state.txt'
$Dhu = Join-Path $env:LOCALAPPDATA 'Android\Sdk\extras\google\auto\desktop-head-unit.exe'
$Pkg = 'me.app.fermataX.auto.debug'
$Action = 'me.app.fermataX.XF_TEST'
$OutRoot = Join-Path (Split-Path $PSScriptRoot -Parent) 'dist\ui-test'
$Sizes = 70, 80, 90, 100, 110, 120, 130, 150

New-Item -ItemType Directory -Force $Dir | Out-Null

function Get-State {
	if (-not (Test-Path $State)) { throw 'DHU nepaleistas: .\scripts\xf-dhu.ps1 start 1280x720 200' }
	$s = Get-Content $State
	@{ Cmd = $s[0]; Name = $s[1] }
}

function Send-Dhu([string]$line) {
	Add-Content (Get-State).Cmd $line
}

function Stop-Dhu {
	if (-not (Test-Path $State)) { return }
	$cmd = (Get-State).Cmd
	Add-Content $cmd 'quit'
	for ($i = 0; ($i -lt 40) -and (Get-Process desktop-head-unit -ErrorAction SilentlyContinue); $i++) {
		Start-Sleep -Milliseconds 250
	}
	# Dar viena eilutė: Get-Content -Wait pastebi, kad DHU nebėra, ir baigiasi
	Add-Content $cmd ''
	Start-Sleep 1
	Remove-Item $State
}

function Save-Shot([string]$name) {
	$st = Get-State
	$dir = Join-Path $OutRoot $st.Name
	New-Item -ItemType Directory -Force $dir | Out-Null
	$file = Join-Path $dir "$name.png"
	if (Test-Path $file) { Remove-Item $file }
	Send-Dhu "screenshot $file"
	for ($i = 0; ($i -lt 20) -and -not (Test-Path $file); $i++) { Start-Sleep -Milliseconds 250 }
	if (Test-Path $file) { $file } else { Write-Warning "nėra vaizdo: $file" }
}

function Send-App([string[]]$extra) {
	adb shell am broadcast -a $Action -p $Pkg @extra | Out-Null
}

switch ($Cmd) {
	'start' {
		$res = if ($A1) { $A1 } else { '1280x720' }
		$dpi = if ($A2) { $A2 } else { '200' }
		Stop-Dhu
		$name = "$res-$dpi"
		$ini = Join-Path $Dir "xf-$name.ini"
		@"
[general]
touch = true
touchpad = false
controller = false
instrumentcluster = false
resolution = $res
dpi = $dpi
framerate = 30

[sensors]
location = true
night_mode = true
driving_status = true
"@ | Set-Content $ini
		$stamp = Get-Date -Format 'HHmmss'
		$cmd = Join-Path $Dir "xf-cmd-$stamp.txt"
		Set-Content $cmd ''
		$log = Join-Path $Dir "xf-dhu-$name-$stamp.log"
		adb forward tcp:5277 tcp:5277 | Out-Null
		$inner = "Get-Content '$cmd' -Wait | & '$Dhu' -c '$ini' *> '$log'"
		Start-Process pwsh -WindowStyle Hidden -ArgumentList '-NoProfile', '-Command', $inner | Out-Null
		Set-Content $State @($cmd, $name)
		Start-Sleep 12
		if (-not (Get-Process desktop-head-unit -ErrorAction SilentlyContinue)) {
			Remove-Item $State
			throw "DHU nepasileido, žr. $log"
		}
		"DHU $res dpi $dpi paleistas"
	}
	'tap' { Send-Dhu "tap $A1 $A2"; Start-Sleep -Milliseconds 800 }
	'shot' { Save-Shot $A1 }
	'app' {
		switch ($A1) {
			'size' { Send-App @('--ei', 'size', $A2) }
			'click' { Send-App @('--es', 'cmd', 'click', '--es', 'id', $A2) }
			default { Send-App @('--es', 'cmd', $A1) }
		}
		Start-Sleep -Milliseconds 1200
	}
	'sweep' {
		foreach ($s in $Sizes) {
			Send-App @('--ei', 'size', "$s"); Start-Sleep 2
			Send-App @('--es', 'cmd', 'bar'); Start-Sleep 1.5
			Save-Shot ("bar-{0:D3}" -f $s)
			Send-App @('--es', 'cmd', 'dump'); Start-Sleep 0.5
		}
		# Matmenys iš programos žurnalo (xfTest dump) – šalia vaizdų
		$dumps = adb shell "run-as $Pkg cat no_backup/diagnostics/xf-log.txt" |
			Select-String 'player bar size|xfTest: dump' | Select-Object -Last ($Sizes.Count * 3)
		$dumps | ForEach-Object { $_.Line } | Set-Content (Join-Path (Join-Path $OutRoot (Get-State).Name) 'dump.txt')
		Send-App @('--ei', 'size', '100'); Start-Sleep 2
		Send-App @('--es', 'cmd', 'bar'); Start-Sleep 1
		Send-App @('--es', 'cmd', 'more'); Start-Sleep 1.5
		Save-Shot 'more-top'
		Send-App @('--es', 'cmd', 'scroll'); Start-Sleep 1
		Save-Shot 'more-bottom'
		Send-App @('--es', 'cmd', 'click', '--es', 'id', 'speed'); Start-Sleep 1.5
		Save-Shot 'menu-speed'
		Send-App @('--es', 'cmd', 'close'); Start-Sleep 1
		Send-App @('--es', 'cmd', 'bar'); Start-Sleep 1
		Send-App @('--es', 'cmd', 'more'); Start-Sleep 1.5
		Send-App @('--es', 'cmd', 'scroll'); Start-Sleep 1
		Send-App @('--es', 'cmd', 'click', '--es', 'id', 'xf_controls_size'); Start-Sleep 1.5
		Save-Shot 'menu-size'
		Send-App @('--es', 'cmd', 'close')
		"vaizdai: $(Join-Path $OutRoot (Get-State).Name)"
	}
	'quit' { Stop-Dhu; 'DHU uždarytas' }
	default { throw "nežinoma komanda: $Cmd" }
}
