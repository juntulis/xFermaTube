# Desk test: start the "Phone apps" shell server (CarDisplayServer) over USB adb for the installed debug build.
# Runs in the foreground until the server exits (it exits on its own after a reinstall or when the app writes
# carapps.stop); start it in a background terminal. Usage: scripts\xf-carapps-server.ps1 [package]
param([string]$Package = "me.app.fermataX.auto.debug")
$env:PATH = "$env:LOCALAPPDATA\Android\Sdk\platform-tools;$env:PATH"
$apk = ((adb shell pm path $Package) -replace '^package:', '').Trim()
if (-not $apk) { Write-Error "$Package is not installed"; exit 1 }
$uid = ((adb shell "dumpsys package $Package" | Select-String 'appId=(\d+)' | Select-Object -First 1).Matches[0].Groups[1].Value)
$ver = ((adb shell "dumpsys package $Package" | Select-String 'versionCode=(\d+)' | Select-Object -First 1).Matches[0].Groups[1].Value)
"apk=$apk uid=$uid version=$ver"
adb shell "CLASSPATH='$apk' app_process / me.app.fermatax.auto.carapps.server.Main $uid $ver $Package persist"
