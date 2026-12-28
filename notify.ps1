# Shows Windows pop-ups for Self Chat.
# Reads one notification per line: base64 of {"app","title","text"}.
$null = [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime]
$null = [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime]

# Windows needs a registered name to show above the pop-up.
$id = 'SelfChat.Notifications'
$key = "HKCU:\Software\Classes\AppUserModelId\$id"
if (-not (Test-Path $key)) { $null = New-Item $key -Force }
$null = New-ItemProperty $key -Name DisplayName -Value 'Self Chat' -Force

$notifier = [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier($id)
$utf8 = New-Object System.Text.UTF8Encoding $false
$reader = New-Object System.IO.StreamReader ([Console]::OpenStandardInput()), $utf8

while ($null -ne ($line = $reader.ReadLine())) {
    try {
        $n = $utf8.GetString([Convert]::FromBase64String($line)) | ConvertFrom-Json
        $xml = New-Object Windows.Data.Xml.Dom.XmlDocument
        $xml.LoadXml('<toast><visual><binding template="ToastGeneric"><text/><text/><text placement="attribution"/></binding></visual></toast>')
        $slots = $xml.GetElementsByTagName('text')
        # Text nodes, so a message can't add its own XML.
        $null = $slots.Item(0).AppendChild($xml.CreateTextNode([string]$n.title))
        $null = $slots.Item(1).AppendChild($xml.CreateTextNode([string]$n.text))
        $null = $slots.Item(2).AppendChild($xml.CreateTextNode([string]$n.app))
        $notifier.Show((New-Object Windows.UI.Notifications.ToastNotification $xml))
    } catch { [Console]::Error.WriteLine("Pop-up failed: $_") }
}
