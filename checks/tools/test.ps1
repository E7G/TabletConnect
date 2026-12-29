$ErrorActionPreference = 'Stop'
$Root = Split-Path $PSScriptRoot
$Out = Join-Path $Root 'build/jvm-tests'
$JavaBin = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin' } else { '' }
$Javac = if ($JavaBin) { Join-Path $JavaBin 'javac' } else { 'javac' }
$Java = if ($JavaBin) { Join-Path $JavaBin 'java' } else { 'java' }
$Sources = @('../app/src/main/java/local/tabletshare/lyra/ContinuityText.java','../app/src/main/java/local/tabletshare/account/PeerBinding.java','../app/src/main/java/local/tabletshare/lyra/LyraNetworking.java','../app/src/main/java/local/tabletshare/lyra/EndpointRules.java','../app/src/main/java/local/tabletshare/lyra/LyraAdvertisement.java',
    '../app/src/main/java/local/tabletshare/FileTransfer.java',
    '../app/src/main/java/local/tabletshare/PcFileBatch.java',
    '../app/src/main/java/local/tabletshare/ShareDeviceProfile.java',
    '../app/src/main/java/local/tabletshare/HubLayout.java',
    '../app/src/main/java/local/tabletshare/SendPicker.java',
    '../app/src/main/java/local/tabletshare/lyra/ReconnectPolicy.java',
    '../app/src/main/java/local/tabletshare/lyra/LanDiscovery.java',
    '../app/src/main/java/local/tabletshare/lyra/MirrorRelay.java',
    '../app/src/main/java/local/tabletshare/lyra/PhoneNotices.java',
    '../app/src/main/java/local/tabletshare/lyra/PhoneTopic.java',
    '../app/src/main/java/local/tabletshare/lyra/RelayWaiting.java',
    '../app/src/main/java/local/tabletshare/lyra/LyraProtocol.java',
    '../app/src/main/java/local/tabletshare/lyra/LyraChannel.java',
    '../app/src/main/java/local/tabletshare/lyra/LyraAuth.java',
    '../app/src/main/java/local/tabletshare/lyra/LyraAccountAuth.java',
    '../app/src/main/java/local/tabletshare/lyra/LyraDesktopProtocol.java',
    '../app/src/main/java/local/tabletshare/lyra/DesktopRemoteState.java',
    '../app/src/main/java/local/tabletshare/lyra/ProtectedAvc.java',
    '../app/src/main/java/local/tabletshare/lyra/WfdControl.java',
    '../app/src/main/java/local/tabletshare/lyra/MptVideo.java',
    '../app/src/main/java/local/tabletshare/lyra/DesktopScreen.java',
    '../app/src/main/java/local/tabletshare/lyra/TabletDisplayLease.java',
    '../app/src/main/java/local/tabletshare/lyra/DesktopApps.java',
    '../app/src/main/java/local/tabletshare/lyra/TransferProof.java',
    '../app/src/main/java/local/tabletshare/lyra/TransferMeter.java',
    '../app/src/main/java/local/tabletshare/lyra/ClipImage.java',
    '../app/src/main/java/local/tabletshare/lyra/PendingBatch.java',
    '../app/src/main/java/local/tabletshare/lyra/LyraExpress.java',
    '../app/src/main/java/local/tabletshare/lyra/LyraSender.java',
    '../app/src/main/java/local/tabletshare/lyra/InboundShare.java',
    '../app/src/main/java/local/tabletshare/lyra/DirectUpgrade.java',
    '../app/src/main/java/local/tabletshare/lyra/InboundPair.java',
    '../app/src/main/java/local/tabletshare/lyra/ExpressInbox.java',
    '../app/src/main/java/local/tabletshare/lyra/FileReminder.java',
    '../app/src/main/java/local/tabletshare/lyra/PcTextWindow.java',
    '../app/src/main/java/local/tabletshare/lyra/CenterTileStatus.java',
    '../app/src/main/java/local/tabletshare/lyra/CenterChannel.java',
    '../app/src/main/java/local/tabletshare/lyra/LocateTone.java',
    '../app/src/main/java/local/tabletshare/lyra/PcSendRoute.java',
    '../app/src/main/java/local/tabletshare/lyra/ClipboardFile.java',
    '../app/src/main/java/local/tabletshare/lyra/ClipboardControl.java',
    '../app/src/main/java/local/tabletshare/lyra/SdkFileLane.java',
    '../app/src/main/java/local/tabletshare/lyra/SynergyProtocol.java',
    '../app/src/main/java/local/tabletshare/lyra/PcProjection.java',
    '../app/src/main/java/local/tabletshare/lyra/PadHid.java',
    '../app/src/main/java/local/tabletshare/lyra/TabletHid.java',
    '../app/src/main/java/local/tabletshare/account/AccountHttp.java',
    '../app/src/main/java/local/tabletshare/account/MiCredential.java',
    '../app/src/main/java/local/tabletshare/account/DeviceCsr.java',
    '../app/src/main/java/local/tabletshare/account/IdmEnvelope.java'
)
$Tests = @('local.tabletshare.lyra.RelaySmoke','local.tabletshare.lyra.TextSyncSmoke','local.tabletshare.lyra.CenterSmoke','local.tabletshare.lyra.PresenceSmoke','local.tabletshare.lyra.PeerSmoke','local.tabletshare.lyra.DiscoverySmoke',
    'TransferSmoke', 'CommitSmoke', 'SplitCertificateSmoke', 'HeartbeatSmoke',
    'local.tabletshare.ShareDeviceProfileSmoke',
    'local.tabletshare.HubLayoutSmoke',
    'local.tabletshare.SendPickerSmoke',
    'local.tabletshare.lyra.DesktopProtocolSmoke',
    'local.tabletshare.lyra.PcDisplaySmoke',
    'local.tabletshare.lyra.PhoneTopicSmoke',
    'local.tabletshare.lyra.RadioTurnSmoke',
    'local.tabletshare.lyra.DesktopFeaturesSmoke',
    'local.tabletshare.lyra.LyraExpressSmoke',
    'local.tabletshare.lyra.GlobalHidSmoke',
    'local.tabletshare.lyra.PcBatchSmoke',
    'local.tabletshare.lyra.PendingBatchSmoke',
    'local.tabletshare.lyra.StreamWindowSmoke',
    'local.tabletshare.lyra.CastLoopCheck', 'local.tabletshare.lyra.AccountPairSmoke', 'AccountSmoke'
)
New-Item -ItemType Directory -Force "$Out/classes" | Out-Null
$InputFiles = $Sources | ForEach-Object { Join-Path $Root $_ }
$InputFiles += Get-ChildItem "$Root/tests" -Recurse -Filter '*.java' | ForEach-Object FullName
& $Javac -encoding UTF-8 --release 11 -d "$Out/classes" @InputFiles
if ($LASTEXITCODE -ne 0) { throw 'Test compilation failed.' }
foreach ($Test in $Tests) {
    Write-Output "Running $Test"
    $JvmArgs = @()
    if ($Test -in @('local.tabletshare.lyra.StreamWindowSmoke','local.tabletshare.lyra.PcBatchSmoke','local.tabletshare.lyra.PendingBatchSmoke','local.tabletshare.lyra.AccountPairSmoke')) { $JvmArgs += '-Xmx64m' }
    & $Java @JvmArgs -cp "$Out/classes" $Test
    if ($LASTEXITCODE -ne 0) { throw "Test failed: $Test" }
}
Write-Output "All $($Tests.Count) JVM smoke suites passed."
