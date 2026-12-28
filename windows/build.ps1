# Builds "Self Chat.exe" with the compiler that comes with Windows,
# and puts a shortcut on the desktop. Use -NoShortcut to skip the shortcut.
param([switch]$NoShortcut)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
$exe = Join-Path $root 'Self Chat.exe'
$icon = Join-Path $PSScriptRoot 'app.ico'

if (-not (Test-Path $icon)) {
    # Draw the speech bubble once, then save it as an icon.
    Add-Type -AssemblyName System.Drawing
    $bitmap = New-Object System.Drawing.Bitmap 256, 256
    $g = [System.Drawing.Graphics]::FromImage($bitmap)
    $g.SmoothingMode = 'AntiAlias'
    $green = New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(24, 122, 91))
    $shape = New-Object System.Drawing.Drawing2D.GraphicsPath
    $shape.AddArc(12, 28, 56, 56, 180, 90); $shape.AddArc(188, 28, 56, 56, 270, 90)
    $shape.AddArc(188, 132, 56, 56, 0, 90); $shape.AddLine(120, 188, 64, 236)
    $shape.AddLine(64, 188, 40, 188); $shape.AddArc(12, 132, 56, 56, 90, 90)
    $shape.CloseFigure()
    $g.FillPath($green, $shape)
    foreach ($bar in @(@(84, 128), @(122, 84))) {
        $g.FillRectangle([System.Drawing.Brushes]::White, 60, $bar[0], $bar[1], 16)
    }
    $g.Dispose()
    $png = New-Object System.IO.MemoryStream
    $bitmap.Save($png, [System.Drawing.Imaging.ImageFormat]::Png)
    $out = New-Object System.IO.BinaryWriter ([System.IO.File]::Create($icon))
    $out.Write([uint16]0); $out.Write([uint16]1); $out.Write([uint16]1)   # one icon
    $out.Write([byte[]](0, 0, 0, 0)); $out.Write([uint16]1); $out.Write([uint16]32)
    $out.Write([uint32]$png.Length); $out.Write([uint32]22); $out.Write($png.ToArray())
    $out.Close()
}

$compiler = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
& $compiler /nologo /target:winexe "/out:$exe" "/win32icon:$icon" /reference:System.Windows.Forms.dll /reference:System.Drawing.dll (Join-Path $PSScriptRoot 'SelfChat.cs')
if ($LASTEXITCODE -ne 0) { throw 'Build failed. If Self Chat is open, quit it from the tray and try again.' }
Write-Output "Built $exe"

if (-not $NoShortcut) {
    $link = Join-Path ([Environment]::GetFolderPath('Desktop')) 'Self Chat.lnk'
    $shortcut = (New-Object -ComObject WScript.Shell).CreateShortcut($link)
    $shortcut.TargetPath = $exe
    $shortcut.WorkingDirectory = $root
    $shortcut.Save()
    Write-Output "Shortcut added: $link"
}
