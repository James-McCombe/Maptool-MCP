# Validate only the ordinary initialization evidence produced by the isolated host.
# The supervisor independently validates process ownership, protocol identity and the host milestones.

function Get-PursuitStaticProperties {
    @('pz2e_action', 'pz2e_ammo', 'pz2e_ancestry', 'pz2e_background', 'pz2e_class',
      'pz2e_condition', 'pz2e_effect', 'pz2e_enabledSources', 'pz2e_feat', 'pz2e_hazard',
      'pz2e_heritage', 'pz2e_item', 'pz2e_kit', 'pz2e_npc', 'pz2e_publications',
      'pz2e_source', 'pz2e_spell', 'pz2e_tagData', 'pz2e_vehicle')
}

function Test-PursuitHostDigest($Value) {
    $Value -is [string] -and $Value -cmatch '\A[0-9a-fA-F]{64}\z'
}

function Assert-PursuitHostInteger($Value, [int] $Expected) {
    if (($Value -isnot [int] -and $Value -isnot [long]) -or $Value -ne $Expected) {
        throw 'Invalid ordinary host evidence count'
    }
}

function Assert-PursuitHostTrue($Value) {
    if ($Value -isnot [bool] -or !$Value) { throw 'Missing ordinary host observation' }
}

function Assert-PursuitHostWriteCounts($Record) {
    Assert-PursuitHostInteger $Record.serverWriteCount 23
    Assert-PursuitHostInteger $Record.desktopWriteCount 23
    Assert-PursuitHostInteger $Record.importedWriteCount 23
}

function Assert-PursuitHostEvidence($Records, [switch] $Complete) {
    $static = @(Get-PursuitStaticProperties)
    $counts = @{ serverAccepted = 0; desktopAccepted = 0; desktopImported = 0 }
    $accepted = @{}
    $seenStatic = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $source = $null
    $ready = $null
    $runnerAdmitted = $false
    $runnerArmed = $false
    $runnerApplied = $false
    $runnerDeparted = $false
    $runnerSettled = $false
    $runnerVerified = $false
    $observerAdmitted = $false
    $observerDeparted = $false
    $finalSettled = $false
    $shutdown = $false
    $recordCount = 0
    foreach ($record in $Records) {
        $recordCount++
        if ($recordCount -gt 128) { throw 'Oversize ordinary host evidence' }
        if ($record -isnot [pscustomobject] -or $record.type -isnot [string]) {
            throw 'Malformed ordinary host evidence record'
        }
        if ($shutdown) { throw 'Host produced evidence after shutdown' }
        switch -CaseSensitive ($record.type) {
            'ready' {
                if ($null -ne $ready -or !(Test-PursuitHostDigest $record.normalizedGameDataSha256) -or
                    !(Test-PursuitHostDigest $record.campaignSha256)) {
                    throw 'Invalid ordinary host readiness evidence'
                }
                $ready = $record
            }
            'clientAdmitted' {
                if ($null -eq $ready -or !(Test-PursuitHostDigest $record.wireGameDataSha256) -or
                    !(Test-PursuitHostDigest $record.normalizedWireGameDataSha256) -or
                    !(Test-PursuitHostDigest $record.wireCampaignSha256) -or
                    $record.normalizedWireGameDataSha256 -cne $ready.normalizedGameDataSha256 -or
                    $record.wireCampaignSha256 -cne $ready.campaignSha256 -or
                    $record.name -isnot [string] -or $record.role -isnot [string] -or $record.role -cne 'GM') {
                    throw 'Ordinary host handshake evidence differs from baseline'
                }
                Assert-PursuitHostInteger $record.rosterCount 2
                if (!$runnerAdmitted -and $record.name -ceq 'sixc-runner') {
                    Assert-PursuitHostInteger $record.sessionNumber 0
                    $runnerAdmitted = $true
                } elseif ($runnerVerified -and !$observerAdmitted -and $record.name -ceq 'sixc-observer') {
                    Assert-PursuitHostInteger $record.sessionNumber 1
                    $observerAdmitted = $true
                } else { throw 'Unexpected ordinary host client admission' }
            }
            'runnerArmed' {
                if (!$runnerAdmitted -or $runnerArmed -or $record.name -isnot [string] -or $record.name -cne 'sixc-runner') {
                    throw 'Unexpected ordinary host write authorization'
                }
                $runnerArmed = $true
            }
            'runnerWriteStage' {
                $stage = $record.stage
                if (!$runnerArmed -or $runnerApplied -or $stage -isnot [string] -or
                    $stage -cnotin @('serverAccepted', 'desktopAccepted', 'desktopImported')) {
                    throw 'Unexpected ordinary host write stage'
                }
                $next = $counts[$stage] + 1
                Assert-PursuitHostInteger $record.index $next
                if ($next -gt 23 -or $record.property -isnot [string] -or
                    !(Test-PursuitHostDigest $record.wireSha256) -or !(Test-PursuitHostDigest $record.valueSha256)) {
                    throw 'Invalid ordinary host write identity'
                }
                if ($stage -ceq 'serverAccepted') {
                    $property = $record.property
                    if ($next -eq 1) {
                        if ($property -cne 'image_dict') { throw 'Unexpected image dictionary write' }
                    } elseif ($next -le 20) {
                        if ($property -cnotin $static -or !$seenStatic.Add($property)) {
                            throw 'Unexpected or duplicate static property write'
                        }
                        if ($property -ceq 'pz2e_enabledSources') { $source = $record }
                    } elseif ($next -eq 21) {
                        if ($property -cne 'pz2e_glossary') { throw 'Unexpected glossary write' }
                    } elseif ($next -eq 22) {
                        if ($property -cne 'pz2e_themes') { throw 'Unexpected themes write' }
                    } elseif ($property -cne 'pz2e_enabledSources' -or $null -eq $source -or
                        $source.wireSha256 -cne $record.wireSha256 -or $source.valueSha256 -cne $record.valueSha256) {
                        throw 'Enabled-source restoration differs from its reviewed same-value import'
                    }
                    $accepted[$next] = $record
                } else {
                    $server = $accepted[$next]
                    if ($null -eq $server -or $server.property -cne $record.property -or
                        $server.wireSha256 -cne $record.wireSha256 -or $server.valueSha256 -cne $record.valueSha256) {
                        throw 'Desktop and server write identities differ'
                    }
                    Assert-PursuitHostTrue $record.sameValueBefore
                    if ($stage -ceq 'desktopImported') {
                        if ($counts.desktopAccepted -lt $next) { throw 'Missing desktop acceptance before import' }
                        Assert-PursuitHostTrue $record.sameValueAfter
                        Assert-PursuitHostTrue $record.storeObjectReplaced
                    } elseif ($counts.desktopImported -ne ($next - 1)) {
                        throw 'Previous desktop import was incomplete'
                    }
                }
                $counts[$stage] = $next
            }
            'runnerWritesApplied' {
                if (!$runnerArmed -or $runnerApplied -or $record.name -isnot [string] -or $record.name -cne 'sixc-runner' -or
                    $counts.serverAccepted -ne 23 -or $counts.desktopAccepted -ne 23 -or
                    $counts.desktopImported -ne 23 -or $seenStatic.Count -ne 19) {
                    throw 'Incomplete ordinary host write evidence'
                }
                Assert-PursuitHostWriteCounts $record
                $runnerApplied = $true
            }
            'clientDeparted' {
                if ($record.name -isnot [string]) { throw 'Invalid ordinary host departure identity' }
                Assert-PursuitHostInteger $record.rosterCount 1
                Assert-PursuitHostInteger $record.assetRequestCount 1
                Assert-PursuitHostTrue $record.connectionClosed
                Assert-PursuitHostTrue $record.serverRosterRemoved
                if ($runnerApplied -and !$runnerDeparted -and $record.name -ceq 'sixc-runner') {
                    Assert-PursuitHostInteger $record.sessionNumber 0
                    Assert-PursuitHostWriteCounts $record
                    $runnerDeparted = $true
                } elseif ($observerAdmitted -and !$observerDeparted -and $record.name -ceq 'sixc-observer') {
                    Assert-PursuitHostInteger $record.sessionNumber 1
                    $observerDeparted = $true
                } else { throw 'Unexpected ordinary host client departure' }
            }
            'runnerFinalBaseline' {
                if (!$runnerDeparted -or $runnerSettled -or
                    !(Test-PursuitHostDigest $record.normalizedGameDataSha256) -or
                    !(Test-PursuitHostDigest $record.campaignSha256) -or
                    $record.normalizedGameDataSha256 -cne $ready.normalizedGameDataSha256 -or
                    $record.campaignSha256 -cne $ready.campaignSha256) {
                    throw 'Runner final host baseline differs'
                }
                $runnerSettled = $true
            }
            'runnerWritesVerified' {
                if (!$runnerSettled -or $runnerVerified -or $record.name -isnot [string] -or $record.name -cne 'sixc-runner' -or
                    !(Test-PursuitHostDigest $record.normalizedGameDataSha256) -or
                    $record.normalizedGameDataSha256 -cne $ready.normalizedGameDataSha256) {
                    throw 'Settled ordinary host datastore evidence differs'
                }
                Assert-PursuitHostTrue $record.initializationFlagFalse
                Assert-PursuitHostWriteCounts $record
                $runnerVerified = $true
            }
            'finalBaseline' {
                if (!$observerDeparted -or $finalSettled -or
                    !(Test-PursuitHostDigest $record.normalizedGameDataSha256) -or
                    !(Test-PursuitHostDigest $record.campaignSha256) -or
                    $record.normalizedGameDataSha256 -cne $ready.normalizedGameDataSha256 -or
                    $record.campaignSha256 -cne $ready.campaignSha256) {
                    throw 'Final ordinary host baseline differs'
                }
                $finalSettled = $true
            }
            'shutdown' {
                if (!$finalSettled) { throw 'Missing fresh observer departure or final baseline before shutdown' }
                Assert-PursuitHostInteger $record.admissionCount 2
                Assert-PursuitHostInteger $record.departureCount 2
                Assert-PursuitHostInteger $record.assetRequestCount 2
                Assert-PursuitHostWriteCounts $record
                $shutdown = $true
            }
            'runnerWriteRejected' { throw 'Ordinary host reported a rejected write' }
            'clientDepartureRejected' { throw 'Ordinary host reported rejected departure' }
            'failure' { throw 'Ordinary host reported failure' }
            'blockedPeer' { throw 'Ordinary host reported a blocked peer operation' }
            'remoteConnectionRejected' { throw 'Ordinary host reported a rejected connection' }
            'gameplayCallbackBlocked' { throw 'Ordinary host reported a blocked gameplay callback' }
        }
    }
    if ($Complete -and !$shutdown) { throw 'Ordinary host evidence did not reach verified shutdown' }
}

function Format-PursuitHostEvidence($Records) {
    # Validate prefixes before counting them, and retain only allowlisted diagnostic metadata.
    $prefix = @()
    $counts = @{ serverAccepted = 0; desktopAccepted = 0; desktopImported = 0 }
    $fresh = $false
    $detail = $null
    $properties = @('image_dict', 'pz2e_glossary', 'pz2e_themes') + @(Get-PursuitStaticProperties)
    foreach ($record in $Records) {
        if ($prefix.Count -ge 128 -or $record -isnot [pscustomobject] -or $record.type -isnot [string]) {
            $detail = 'Malformed or oversize ordinary host evidence.'
            break
        }
        if ($record.type -ceq 'runnerWriteRejected') {
            $stage = if ($record.stage -is [string] -and $record.stage -cin @('server', 'desktop', 'import')) { $record.stage } else { 'unknown' }
            $detail = "Ordinary host rejected a write at $stage."
            if ($record.check -is [string] -and $record.check -cin @('frame', 'record', 'order', 'beforeValue', 'context', 'afterValue', 'completion')) {
                $detail += " Check $($record.check)."
            }
            if (($record.index -is [int] -or $record.index -is [long]) -and $record.index -ge 1 -and $record.index -le 23) {
                $detail += " Index $($record.index)."
            }
            if ($record.property -is [string] -and $record.property -cin $properties) {
                $detail += " Property $($record.property)."
            }
            foreach ($field in @('admittedByGuard', 'expectedEnvelope', 'expectedOrder', 'exactFrame', 'exactNativeValue',
                'jsonContentEqual', 'sameValueAfter', 'storeObjectReplaced')) {
                if ($record.$field -is [bool]) { $detail += " $field=$($record.$field)." }
            }
            break
        }
        if ($record.type -ceq 'clientDepartureRejected') {
            $detail = 'Ordinary host rejected client departure.'
            if ($record.name -is [string] -and $record.name -cin @('sixc-runner', 'sixc-observer')) {
                $detail += " Client $($record.name)."
            }
            if ($record.check -is [string] -and $record.check -cin @('session', 'writes', 'roster')) {
                $detail += " Check $($record.check)."
            }
            if ($record.connectionClosed -is [bool]) { $detail += " connectionClosed=$($record.connectionClosed)." }
            break
        }
        try { Assert-PursuitHostEvidence ($prefix + @($record)) }
        catch {
            $detail = 'Further ordinary host evidence was unavailable or invalid.'
            break
        }
        $prefix += $record
        if ($record.type -ceq 'runnerWriteStage') { $counts[$record.stage] = $record.index }
        if ($record.type -ceq 'clientAdmitted' -and $record.name -ceq 'sixc-observer') { $fresh = $true }
    }
    "Ordinary host validated stage prefix: server $($counts.serverAccepted)/23, desktop $($counts.desktopAccepted)/23, imported $($counts.desktopImported)/23. Fresh observer admitted: $fresh."
    if ($detail) { $detail }
}
