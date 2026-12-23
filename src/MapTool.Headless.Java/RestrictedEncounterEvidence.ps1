# Generated restricted encounter only. Derive counts independently of the Java timeline.
function Get-RestrictedCounts([int] $Step) {
    if ($Step -lt 0 -or $Step -gt 20) { throw 'Invalid restricted operation index' }
    $next = [int][Math]::Floor($Step / 2)
    $moves = $Step - $next
    $deltas = 9 * $next + 6 * ([int]($Step -ge 2) + [int]($Step -ge 12))
    $fog = 3 * ([int]($Step -ge 3) + [int]($Step -ge 13))
    $chat = 2 * $next
    [pscustomobject]@{ Moves = $moves; Next = $next; Deltas = $deltas; Fog = $fog; Chat = $chat
        Frames = $Step + $deltas + $fog + $chat }
}

function Assert-RestrictedHostCounts($Record, [int] $Step, [int] $DataWrites) {
    $counts = Get-RestrictedCounts $Step
    Assert-MutationCount $Record.moveCount $counts.Moves 'restricted moves'
    Assert-MutationCount $Record.nextCount $counts.Next 'restricted initiative'
    Assert-MutationCount $Record.deltaCount $counts.Deltas 'restricted deltas'
    $pcTurns = [int]($Step -ge 2) + [int]($Step -ge 12)
    Assert-MutationCount $Record.encounterStateCount (6 * ($counts.Next - $pcTurns)) 'restricted encounter states'
    Assert-MutationCount $Record.encounterPropertyCount (3 * $counts.Next) 'restricted encounter counters'
    Assert-MutationCount $Record.masterStateCount (6 * $pcTurns) 'restricted master states'
    Assert-MutationCount $Record.copyStateCount (6 * $pcTurns) 'restricted copy states'
    Assert-MutationCount $Record.decoyCount 0 'restricted decoy writes'
    Assert-MutationCount $Record.fogCount $counts.Fog 'restricted fog'
    Assert-MutationCount $Record.chatCount $counts.Chat 'restricted relayed chat'
    Assert-MutationCount $Record.gmChatCount $counts.Next 'restricted hosting GM chat events'
    foreach ($name in @('wireWrites', 'desktopWrites', 'verifiedWrites')) {
        Assert-MutationCount $Record.$name ($counts.Frames + $DataWrites) "restricted $name"
    }
    if ($Record.type -ceq 'clientDeparted' -and ($Record.writesComplete -isnot [bool] -or !$Record.writesComplete)) {
        throw 'Incomplete restricted host departure'
    }
}

function Assert-RestrictedClientCounts($Record, [int] $Step, [int] $DataWrites) {
    $counts = Get-RestrictedCounts $Step
    Assert-MutationCount $Record.movementWrites $counts.Moves 'restricted client moves'
    Assert-MutationCount $Record.initiativeWrites $counts.Next 'restricted client initiative'
    Assert-MutationCount $Record.deltaWrites $counts.Deltas 'restricted client deltas'
    Assert-MutationCount $Record.fogWrites $counts.Fog 'restricted client fog'
    Assert-MutationCount $Record.chatWrites $counts.Chat 'restricted client chat'
    Assert-MutationCount $Record.wireWrites ($counts.Frames + $DataWrites) 'restricted client writes'
}

function Assert-RestrictedReads($Record, [int] $Step, [bool] $Observer) {
    Assert-LinkedMaps $Record
    if ($Observer) {
        Assert-MutationCount $Record.fogWrites 0 'restricted observer fog'
        Assert-MutationCount $Record.chatWrites 0 'restricted observer chat'
        Assert-MutationCount $Record.verifiedFrames 0 'restricted observer gameplay'
        Assert-MutationReadCount $Record 3 3
        return
    }
    Assert-MutationCount $Record.verifiedFrames (Get-RestrictedCounts $Step).Frames 'restricted verified gameplay'
    if ($Record.type -ceq 'ready') { Assert-MutationReadCount $Record 0 0 }
    elseif (!$Step) { Assert-MutationReadCount $Record 3 3 }
    else {
        Assert-MutationReadCount $Record (3 * ($Step + 1)) 510
        if ($Record.getZoneCount % 3 -ne 0) { throw 'Incomplete restricted map read group' }
    }
}

function Assert-RestrictedTransition($Previous, $Current, [int] $Step) {
    Assert-LinkedMaps $Previous
    Assert-LinkedMaps $Current
    $ids = @(Get-LinkedMapIds)
    # The second PC turn repeats equal state writes on both other maps.
    # Their ordered receipts are required even though the digests stay fixed.
    foreach ($id in $ids) {
        $changed = $Previous.mapSha256.$id -cne $Current.mapSha256.$id
        if ($changed -ne ($Step -eq 2 -or $id -ceq $ids[0])) { throw 'Unexpected restricted map transition' }
    }
}

function Assert-RestrictedSchedule($Schedule) {
    $exposureId = $null
    if ($Schedule -isnot [array] -or $Schedule.Count -ne 20) { throw 'Expected twenty restricted operation manifests' }
    for ($step = 1; $step -le 20; $step++) {
        $row = $Schedule[$step - 1]
        $move = $step % 2 -eq 1
        $phase = if ($move) { 'move' } else { 'next' }
        $handler = if ($move) { 'onTokenMove' } else { 'onInitiativeChangeRequest,onInitiativeChange' }
        $count = (Get-RestrictedCounts $step).Frames - (Get-RestrictedCounts ($step - 1)).Frames
        if ($row -isnot [pscustomobject] -or @($row.PSObject.Properties).Count -ne 4 -or
            $row.phase -cne $phase -or $row.handler -cne $handler -or $row.expectedVeto -isnot [bool] -or $row.expectedVeto -or
            $row.effects -isnot [array] -or $row.effects.Count -ne $count) { throw 'Invalid restricted operation manifest' }
        if ($move) {
            if ($row.effects[0].type -cne 'putToken') { throw 'Expected restricted token movement' }
            if ($count -eq 4) {
                $fog = @('exposeLastPath', 'replaceExposureMetadata', 'exposeFinal')
                for ($i = 0; $i -lt 3; $i++) {
                    $entry = $row.effects[$i + 1]
                    if ($entry.type -cne $fog[$i] -or $entry.geometrySha256 -isnot [string] -or
                        $entry.geometrySha256 -cnotmatch '\A[0-9a-f]{64}\z') { throw 'Invalid restricted fog manifest' }
                    if ($i -eq 1) {
                        if ($entry.exposureId -isnot [string] -or $entry.exposureId -cnotmatch '\A[0-9A-F]{32}\z' -or
                            $entry.exposureId -ceq $entry.tokenId -or ($exposureId -and $entry.exposureId -cne $exposureId)) {
                            throw 'Unexpected restricted exposure identity'
                        }
                        $exposureId = $entry.exposureId
                    } elseif ($entry.PSObject.Properties['exposureId']) { throw 'Unexpected exposure identity field' }
                }
            }
        } else {
            for ($i = 0; $i -lt $count - 3; $i++) {
                $effect = $row.effects[$i]
                if ($i -lt $count - 6) {
                    if ($effect.type -cne 'setState' -or $effect.value -isnot [bool]) { throw 'Invalid restricted state effect' }
                } elseif ($effect.type -cne 'setProperty' -or $effect.value -isnot [string]) {
                    throw 'Invalid restricted property effect'
                }
            }
            foreach ($entry in @($row.effects[-3], $row.effects[-2])) {
                if ($entry.type -cne 'chat' -or $entry.messageSha256 -isnot [string] -or
                    $entry.messageSha256 -cnotmatch '\A[0-9a-f]{64}\z') { throw 'Invalid restricted chat manifest' }
            }
            if ($row.effects[-3].audience -cne 'NOTGM' -or $row.effects[-2].audience -cne 'GM' -or
                $row.effects[-3].messageSha256 -cne $row.effects[-2].messageSha256 -or
                $row.effects[-1].type -cne 'updateInitiative') { throw 'Invalid restricted recipient or initiative order' }
        }
    }
}

# The driver independently validates every target and value. Compare its typed
# approval to the host manifest, ignoring only JSON object member order.
function Assert-RestrictedManifest($Actual, $Expected) {
    if ($Actual -isnot [pscustomobject] -or @($Actual.PSObject.Properties).Count -ne 4 -or
        $Actual.phase -isnot [string] -or $Actual.phase -cne $Expected.phase -or
        $Actual.handler -isnot [string] -or $Actual.handler -cne $Expected.handler -or
        $Actual.expectedVeto -isnot [bool] -or $Actual.expectedVeto -or
        $Actual.effects -isnot [array] -or $Actual.effects.Count -ne $Expected.effects.Count) {
        throw 'Restricted operation changed after host preparation'
    }
    for ($i = 0; $i -lt $Expected.effects.Count; $i++) {
        $effect = $Actual.effects[$i]
        $reference = $Expected.effects[$i]
        if ($effect -isnot [pscustomobject] -or @($effect.PSObject.Properties).Count -ne @($reference.PSObject.Properties).Count) {
            throw 'Restricted effect fields changed'
        }
        foreach ($property in $reference.PSObject.Properties) {
            $value = $effect.($property.Name)
            if ($property.Name -cnotin $effect.PSObject.Properties.Name -or $null -eq $value -or
                $value.GetType() -ne $property.Value.GetType() -or $value -cne $property.Value) {
                throw 'Restricted effect changed after host preparation'
            }
        }
    }
}

function Format-RestrictedCounts($Record, [switch] $IncludeTotals) {
    $limits = [ordered]@{ deltaCount = 102; deltaWrites = 102; fogCount = 6; fogWrites = 6; chatCount = 20
        chatWrites = 20; gmChatCount = 10; verifiedFrames = 148; encounterStateCount = 48; encounterPropertyCount = 30
        masterStateCount = 12; copyStateCount = 12; decoyCount = 102 }
    if ($IncludeTotals) {
        foreach ($field in @('wireWrites', 'desktopWrites', 'verifiedWrites')) { $limits[$field] = 150 }
    } else { $limits.importedWrites = 2 }
    $details = ''
    foreach ($field in $limits.Keys) {
        $value = $Record.$field
        if (($value -is [int] -or $value -is [long]) -and $value -ge 0 -and $value -le $limits[$field]) {
            $details += ", $field=$value"
        }
    }
    $details
}

function Test-RestrictedSupervisor {
    $late = [pscustomobject]@{ type = 'failure'; wireWrites = 150; desktopWrites = 149; verifiedWrites = 138
        deltaCount = 102; fogCount = 6; chatCount = 20; importedWrites = 2; reason = 'private' }
    $failure = Format-EncounterFailure $late 'host' 'test' -Restricted
    $last = Format-RestrictedCounts $late -IncludeTotals
    foreach ($entry in @('wireWrites=150','desktopWrites=149','verifiedWrites=138','deltaCount=102','fogCount=6','chatCount=20')) {
        if (!$failure.Contains($entry) -or !$last.Contains($entry)) { throw 'Restricted late failure evidence lost' }
    }
    $late.wireWrites = 151
    $late.chatCount = 'private'
    if ($failure.Contains('private') -or (Format-EncounterFailure $late 'host' 'test' -Restricted) -match 'private|wireWrites=' -or
        (Format-RestrictedCounts $late -IncludeTotals) -match 'private|wireWrites=' -or
        (Format-EncounterFailure $late 'host' 'test').Contains('desktopWrites=')) { throw 'Unsafe restricted failure evidence' }
    $profile = Get-EncounterProfile $false $false $false $false $false $true
    if ($profile.Name -cne 'restricted' -or $profile.ClientClass -cne 'net.rptools.maptool.headless.IsolatedRestrictedClient' -or
        ($profile.Operations -join ',') -cne ((@('move', 'next') * 10) -join ',') -or
        @(Get-EncounterHostSequence $profile.Operations $true).Count -ne 50 -or
        @(Get-EncounterWriterSequence 20 $true).Count -ne 25) { throw 'Invalid restricted encounter profile' }
    Assert-MutationTestReject { Get-EncounterProfile $false $false $false $false $true $true }
    Assert-MutationTestReject { Get-RestrictedCounts 21 }
    $record = [pscustomobject]@{ type = 'clientDeparted'; writesComplete = $true
        moveCount = 10; nextCount = 10; deltaCount = 102; fogCount = 6; chatCount = 20; gmChatCount = 10
        encounterStateCount = 48; encounterPropertyCount = 30; masterStateCount = 12; copyStateCount = 12; decoyCount = 0
        wireWrites = 150; desktopWrites = 150; verifiedWrites = 150 }
    Assert-RestrictedHostCounts $record 20 2
    foreach ($field in @('wireWrites', 'desktopWrites', 'verifiedWrites', 'fogCount', 'chatCount', 'gmChatCount', 'deltaCount',
            'encounterStateCount', 'encounterPropertyCount', 'masterStateCount', 'copyStateCount')) {
        $record.$field--
        Assert-MutationTestReject { Assert-RestrictedHostCounts $record 20 2 }
        $record.$field++
    }
    $record.decoyCount = 1
    Assert-MutationTestReject { Assert-RestrictedHostCounts $record 20 2 }
    $record.decoyCount = 0
    $record.writesComplete = $false
    Assert-MutationTestReject { Assert-RestrictedHostCounts $record 20 2 }
    $client = [pscustomobject]@{ movementWrites = 2; initiativeWrites = 1; deltaWrites = 15
        fogWrites = 3; chatWrites = 2; wireWrites = 25 }
    Assert-RestrictedClientCounts $client 3 2
    $client.fogWrites--
    Assert-MutationTestReject { Assert-RestrictedClientCounts $client 3 2 }

    $maps = @(Get-LinkedMapIds)
    $before = [pscustomobject]@{ zoneSha256 = 'a' * 64; mapSha256 = [pscustomobject]@{
        $maps[0] = 'a' * 64; $maps[1] = 'b' * 64; $maps[2] = 'c' * 64 } }
    $after = $before | ConvertTo-Json -Depth 4 | ConvertFrom-Json
    $after.zoneSha256 = $after.mapSha256.($maps[0]) = 'd' * 64
    Assert-RestrictedTransition $before $after 12
    Assert-MutationTestReject { Assert-RestrictedTransition $before $after 2 }
    $after.mapSha256.($maps[1]) = 'e' * 64
    $after.mapSha256.($maps[2]) = 'f' * 64
    Assert-RestrictedTransition $before $after 2
    Assert-MutationTestReject { Assert-RestrictedTransition $before $after 12 }

    $schedule = @(foreach ($step in 1..20) {
        $move = $step % 2 -eq 1
        $effects = if ($move) {
            [pscustomobject]@{ type = 'putToken' }
            if ($step -in @(3, 13)) {
                foreach ($kind in @('exposeLastPath', 'replaceExposureMetadata', 'exposeFinal')) {
                    $entry = [ordered]@{ type = $kind; geometrySha256 = 'b' * 64; tokenId = 'D' * 32 }
                    if ($kind -ceq 'replaceExposureMetadata') { $entry.exposureId = 'B' * 32 }
                    [pscustomobject]$entry
                }
            }
        } else {
            $states = if ($step -in @(2, 12)) { 12 } else { 6 }
            foreach ($i in 1..$states) { [pscustomobject]@{ type = 'setState'; value = $false } }
            foreach ($i in 1..3) { [pscustomobject]@{ type = 'setProperty'; value = '1' } }
            foreach ($channel in @('NOTGM', 'GM')) { [pscustomobject]@{ type = 'chat'; audience = $channel; messageSha256 = 'a' * 64 } }
            [pscustomobject]@{ type = 'updateInitiative' }
        }
        [pscustomobject]@{ phase = $(if ($move) { 'move' } else { 'next' })
            handler = $(if ($move) { 'onTokenMove' } else { 'onInitiativeChangeRequest,onInitiativeChange' })
            effects = @($effects); expectedVeto = $false }
    })
    Assert-RestrictedSchedule $schedule
    $approved = $schedule[1] | ConvertTo-Json -Depth 5 | ConvertFrom-Json
    Assert-RestrictedManifest $approved $schedule[1]
    $approved.effects[0].value = 'false'
    Assert-MutationTestReject { Assert-RestrictedManifest $approved $schedule[1] }
    $schedule[1].effects[-3].audience = 'GM'
    Assert-MutationTestReject { Assert-RestrictedSchedule $schedule }
    $schedule[1].effects[-3].audience = 'NOTGM'
    foreach ($invalid in @(('C' * 32), 'bad')) {
        $schedule[12].effects[2].exposureId = $invalid
        Assert-MutationTestReject { Assert-RestrictedSchedule $schedule }
    }
    $schedule[12].effects[2].exposureId = 'B' * 32
    $schedule[2].effects[1].geometrySha256 = 'bad'
    Assert-MutationTestReject { Assert-RestrictedSchedule $schedule }
    Write-Host 'PASS restricted synthetic supervisor checks'
}

function Test-RestrictedOffline($HostBuild, $ClientBuild, [string] $TemporaryDirectory) {
    Invoke-IsolatedMutationOfflineTest $HostBuild 'offline' 'net.rptools.maptool.isolatedhost.IsolatedHost$PolicyTests$RestrictedPolicyTests' 'PASS restricted synthetic host policy' $TemporaryDirectory
    Invoke-IsolatedMutationOfflineTest $ClientBuild 'rehearsal' 'net.rptools.maptool.headless.RestrictedFogChatTests' 'PASS restricted synthetic fog and chat projection' $TemporaryDirectory
    Invoke-IsolatedMutationOfflineTest $ClientBuild 'rehearsal' 'net.rptools.maptool.headless.RestrictedFixtureTests' 'PASS restricted timeline' $TemporaryDirectory
    foreach ($scenario in @('restricted-success', 'restricted-first', 'restricted-middle', 'restricted-last', 'restricted-fog-failure', 'restricted-stale-fog', 'restricted-stale-linked', 'restricted-callback-failure')) {
        Invoke-IsolatedMutationOfflineTest $ClientBuild 'client' 'net.rptools.maptool.headless.IsolatedCombinedTests' "PASS isolated combined $scenario" $TemporaryDirectory @($scenario)
    }
}
