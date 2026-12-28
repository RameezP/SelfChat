# Watches the Windows clipboard for Self Chat.
# Prints newly copied text, and puts text it is given onto the clipboard.
# Text travels as base64, one item per line, so line breaks and emoji survive.
Add-Type -AssemblyName System.Windows.Forms
Add-Type -Namespace SelfChat -Name Native -MemberDefinition '[DllImport("user32.dll")] public static extern uint GetClipboardSequenceNumber();'

$utf8 = New-Object System.Text.UTF8Encoding $false
$reader = New-Object System.IO.StreamReader ([Console]::OpenStandardInput()), $utf8
$next = $reader.ReadLineAsync()
# Windows raises this number on every copy. Start here, so whatever was
# already on the clipboard before the app opened is not sent.
$last = [SelfChat.Native]::GetClipboardSequenceNumber()

# Password managers mark what they copy as private. Respect that.
function Test-Private($data) {
    if ($data.GetDataPresent('ExcludeClipboardContentFromMonitorProcessing')) { return $true }
    if ($data.GetDataPresent('Clipboard Viewer Ignore')) { return $true }
    if ($data.GetDataPresent('CanIncludeInClipboardHistory')) {
        $flag = $data.GetData('CanIncludeInClipboardHistory')
        if ($flag -is [System.IO.Stream] -and $flag.ReadByte() -eq 0) { return $true }
    }
    return $false
}

while ($true) {
    if ($next.IsCompleted) {
        $line = $next.Result
        if ($null -eq $line) { exit } # Self Chat has closed
        try {
            $text = $utf8.GetString([Convert]::FromBase64String($line))
            [System.Windows.Forms.Clipboard]::SetDataObject($text, $true, 10, 50)
            $last = [SelfChat.Native]::GetClipboardSequenceNumber()
        } catch {}
        $next = $reader.ReadLineAsync()
    }

    $now = [SelfChat.Native]::GetClipboardSequenceNumber()
    if ($now -ne $last) {
        try {
            $data = [System.Windows.Forms.Clipboard]::GetDataObject()
            if ($data -and $data.GetDataPresent('UnicodeText') -and -not (Test-Private $data)) {
                $text = [string]$data.GetData('UnicodeText')
                if ($text) {
                    [Console]::Out.WriteLine([Convert]::ToBase64String($utf8.GetBytes($text)))
                    [Console]::Out.Flush()
                }
            }
            $last = $now
        } catch {} # Another app is using the clipboard. Try again in a moment.
    }
    Start-Sleep -Milliseconds 300
}
