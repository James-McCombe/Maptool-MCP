// SPDX-License-Identifier: AGPL-3.0-or-later
using MapTool.ConsoleApp;

namespace MapTool.Protocol.Tests;

public partial class NativeMcpServerTests
{
    [TestMethod]
    public async Task ActivityFiltersAndPropertyDetailsAreValidatedAndProjected()
    {
        await RunSessionAsync(() => new NativeAdapterProcess(Fixture("""
            [Console]::WriteLine('{"event":"ready","data":{},"version":1}')
            while ($line = [Console]::ReadLine()) {
              $r = $line | ConvertFrom-Json
              $response = @{id=$r.id;success=$true;result=@{}}
              switch ($r.operation) {
                'get_observer_status' { $response.result = @{connected=$true} }
                'get_recent_activity' {
                  $p = $r.parameters
                  $response.result = '{"campaignId":"campaign-fixture","mapId":"map-fixture","nextCursor":"tip","gap":false,"gapReason":"none","hasMore":false,"events":[]}' | ConvertFrom-Json
                  if ($p.after -eq 'native-error') {
                    $response.success = $false
                    $response.error = @{code='invalid_request';message='fixture-private-diagnostic'}
                  } elseif ($p.after -eq 'initiative') {
                    $response.result.events = @('{"sequence":5,"observedAt":"2026-12-21T00:00:00Z","type":"initiative_updated","previousRound":1,"previousCurrent":0,"previousTokenId":"token-a","round":1,"current":1,"tokenId":"token-b","turnChanged":true}' | ConvertFrom-Json)
                  } elseif ($p.after -eq 'removed') {
                    $response.result.events = @('{"sequence":6,"observedAt":"2026-12-21T00:00:00Z","type":"token_removed","tokenId":"token-a","name":"Goblin","x":1,"y":2,"propertyChanges":"fixture-private-diagnostic"}' | ConvertFrom-Json)
                  } else {
                    if ($p.after -eq 'checkpoint' -and ($p.types.Count -ne 2 -or $p.types[0] -cne 'token_updated' -or $p.types[1] -cne 'token_moved' -or $p.tokenId -cne 'token-a' -or $p.propertyChangesOnly -ne $true -or $p.properties.Count -ne 1 -or $p.properties[0] -cne 'HP' -or $p.limit -ne 1)) { exit 1 }
                    $response.result.events = @('{"sequence":2,"observedAt":"2026-12-21T00:00:00Z","type":"token_updated","tokenId":"token-a","name":"Goblin","x":1,"y":2,"propertyComparison":"incomplete","changedProperties":["HP","Secret"],"propertyChanges":[{"name":"HP","previous":{"state":"null","value":"fixture-private-diagnostic"},"current":{"state":"value","value":"10","command":"fixture-private-diagnostic"}},{"name":"Secret","previous":{"state":"value","value":"fixture-private-diagnostic"},"current":{"state":"omitted"}}]}' | ConvertFrom-Json)
                    if ($p.after -eq 'checkpoint') {
                      $response.result.nextCursor = 'next'
                      $response.result.hasMore = $true
                      $response.result.gap = $true
                      $response.result.gapReason = 'history_expired'
                    } elseif ($p.after -eq 'next') {
                      $response.result.events[0].sequence = 4
                      $response.result.events[0].propertyChanges[0].current = @{state='omitted'}
                    } elseif ($p.after -eq 'bad-order') {
                      $response.result.events[0].changedProperties = @('Secret','HP')
                    } elseif ($p.after -eq 'bad-value') {
                      $response.result.events[0].propertyChanges[0].current.value = 'X' * 513
                    } elseif ($p.after -eq 'bad-state') {
                      $response.result.events[0].propertyChanges[0].current.state = 'unknown'
                    } elseif ($p.after -eq 'bad-filter') {
                      $response.result.events[0].propertyComparison = 'unchanged'
                      $response.result.events[0].changedProperties = @()
                    } elseif ($p.after -eq 'bad-empty-name') {
                      $response.result.events[0].changedProperties = @('', 'HP')
                    } elseif ($p.after -eq 'bad-name-budget') {
                      $response.result.events[0].changedProperties = @(1..17 | ForEach-Object { ('{0:D2}' -f $_) + ('x' * 254) })
                    } elseif ($p.after -eq 'bad-equal-null') {
                      $response.result.events[0].propertyChanges[0].current = @{state='null'}
                    } elseif ($p.after -eq 'bad-equal-absent') {
                      $response.result.events[0].propertyChanges[0].previous = @{state='absent'}
                      $response.result.events[0].propertyChanges[0].current = @{state='absent'}
                    } elseif ($p.after -eq 'bad-equal-value') {
                      $response.result.events[0].propertyChanges[0].previous = @{state='value';value=''}
                      $response.result.events[0].propertyChanges[0].current = @{state='value';value=''}
                    } elseif ($p.after -eq 'empty-value') {
                      $response.result.events[0].propertyChanges[0].current = @{state='value';value=''}
                    } elseif ($p.after -eq 'omitted-pair') {
                      $response.result.events[0].propertyChanges[0].previous = @{state='omitted'}
                      $response.result.events[0].propertyChanges[0].current = @{state='omitted'}
                    } elseif ($p.after -eq 'bad-cursor-repeat') {
                      $response.result.hasMore = $true
                      $response.result.nextCursor = 'bad-cursor-repeat'
                    } elseif ($p.after -eq 'bad-short-page' -or $p.tokenId -eq 'initial-more') {
                      $response.result.hasMore = $true
                      if ($p.tokenId -eq 'initial-more') { $response.result.events[0].tokenId = $p.tokenId }
                    } elseif ($p.after -eq 'bad-initial-gap') {
                      $response.result.gap = $true
                      $response.result.gapReason = 'initial_truncated'
                    } elseif ($p.tokenId -eq 'initial-expired') {
                      $response.result.gap = $true
                      $response.result.gapReason = 'history_expired'
                      $response.result.events[0].tokenId = $p.tokenId
                    } elseif ($p.tokenId -eq 'initial-reset') {
                      $response.result.events = @()
                      $response.result.gap = $true
                      $response.result.gapReason = 'cursor_reset'
                    }
                  }
                }
                'shutdown' {}
                default { exit 1 }
              }
              [Console]::WriteLine(($response | ConvertTo-Json -Compress -Depth 9))
              if ($r.operation -eq 'shutdown') { break }
            }
            """)), async (client, token) =>
        {
            await AwaitConnectedAsync(client, token);
            var args = TokenArguments();
            args["types"] = new[] { "token_updated", "token_moved" };
            args["propertyChangesOnly"] = true;
            args["properties"] = new[] { "HP" };
            args["after"] = "checkpoint";
            args["limit"] = 1;
            var page = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.IsTrue(page.GetProperty("hasMore").GetBoolean());
            Assert.AreEqual("history_expired", page.GetProperty("gapReason").GetString());
            var detail = page.GetProperty("events")[0].GetProperty("propertyChanges");
            Assert.AreEqual(1, detail.GetArrayLength());
            Assert.AreEqual("null", detail[0].GetProperty("previous").GetProperty("state").GetString());
            Assert.IsFalse(detail[0].GetProperty("previous").TryGetProperty("value", out _));
            Assert.AreEqual("10", detail[0].GetProperty("current").GetProperty("value").GetString());
            var repeat = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.AreEqual(page.GetRawText(), repeat.GetRawText());
            args["after"] = page.GetProperty("nextCursor").GetString();
            var next = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.AreEqual(4, next.GetProperty("events")[0].GetProperty("sequence").GetInt32());
            Assert.AreEqual("omitted", next.GetProperty("events")[0].GetProperty("propertyChanges")[0].GetProperty("current").GetProperty("state").GetString());
            foreach (var cursor in new[] { "bad-order", "bad-value", "bad-state", "bad-filter", "bad-empty-name",
                "bad-name-budget", "bad-equal-null", "bad-equal-absent", "bad-equal-value", "bad-cursor-repeat",
                "bad-initial-gap", "native-error", "initiative", "removed" })
            {
                args["after"] = cursor;
                Error(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            }
            args["after"] = "empty-value";
            var empty = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.AreEqual("", empty.GetProperty("events")[0].GetProperty("propertyChanges")[0].GetProperty("current").GetProperty("value").GetString());
            args["after"] = "omitted-pair";
            Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            args["limit"] = 2;
            args["after"] = "bad-short-page";
            Error(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            args.Remove("properties");
            args["after"] = "bad-name-budget";
            Error(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            args.Remove("types");
            args.Remove("propertyChangesOnly");
            args["after"] = "initiative";
            Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            args["after"] = "removed";
            var removed = Success(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            Assert.IsFalse(removed.GetProperty("events")[0].TryGetProperty("propertyChanges", out _));
            args["tokenId"] = "token-c";
            Error(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            args.Remove("after");
            args["limit"] = 1;
            foreach (var target in new[] { "initial-more", "initial-expired", "initial-reset" })
            {
                args["tokenId"] = target;
                Error(await client.CallToolAsync("get_recent_activity", args, cancellationToken: token));
            }
        });
    }
}
