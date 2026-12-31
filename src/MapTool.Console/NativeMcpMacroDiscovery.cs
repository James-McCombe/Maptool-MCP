// SPDX-License-Identifier: AGPL-3.0-or-later
using System.Text.Json;
using ModelContextProtocol.Protocol;

namespace MapTool.ConsoleApp;

public static partial class NativeMcpServer
{
    private static readonly JsonElement ListNativeMacrosSchema = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{
          "scope":{"enum":["all","context","gm","campaign","token","library","addon"]},
          "namespace":{"type":"string","minLength":1}
        },"required":["scope"],"additionalProperties":false}
        """);
    private static readonly JsonElement InspectNativeMacroSchema = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{
          "category":{"enum":["gm","campaign","token","library","addon"]},
          "index":{"type":"integer"},"id":{"type":"string"},
          "mapId":{"type":"string"},"tokenId":{"type":"string"},
          "namespace":{"type":"string"},"version":{"type":"string"},
          "assetKey":{"type":"string"},"name":{"type":"string"}
        },"required":["category"],"additionalProperties":false,
        "oneOf":[
          {"properties":{"category":{"enum":["gm","campaign"]}},"required":["index","id"]},
          {"properties":{"category":{"enum":["token","library"]}},"required":["index","id","mapId","tokenId"]},
          {"properties":{"category":{"const":"addon"}},"required":["namespace","version","assetKey","name"]}
        ]}
        """);
    private static readonly JsonElement ListNativeFunctionsSchema = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"kind":{"enum":["javascript","user_defined","native"]}},
        "required":["kind"],"additionalProperties":false}
        """);
    private static readonly JsonElement InspectNativeFunctionSchema = JsonSerializer.Deserialize<JsonElement>("""
        {"type":"object","properties":{"kind":{"enum":["javascript","user_defined","native"]},
        "name":{"type":"string","minLength":1}},"required":["kind","name"],"additionalProperties":false}
        """);

    private static bool IsNativeDiscovery(string? operation) =>
        operation is "list_macros" or "inspect_macro" or "list_functions" or "inspect_function";

    private static bool ValidNativeDiscoveryQuery(string operation, IDictionary<string, JsonElement>? query)
    {
        if (query is null) return false;
        string? String(string key) => query.TryGetValue(key, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString() : null;
        bool Has(params string[] fields) => query.Count == fields.Length && fields.All(query.ContainsKey);
        bool Nonblank(params string[] fields) => fields.All(field => !string.IsNullOrWhiteSpace(String(field)));
        bool Button() => String("id") is not null && query.TryGetValue("index", out var index) &&
            index.ValueKind == JsonValueKind.Number && index.TryGetInt32(out _);
        bool FunctionKind() => String("kind") is "javascript" or "user_defined" or "native";
        return operation switch
        {
            "list_macros" => String("scope") is "all" or "context" or "gm" or "campaign" or "token" or "library" or "addon"
                && (Has("scope") || (String("scope") == "addon" && Has("scope", "namespace") && Nonblank("namespace"))),
            "inspect_macro" => String("category") switch
            {
                "gm" or "campaign" => Has("category", "index", "id") && Button(),
                "token" or "library" => Has("category", "index", "id", "mapId", "tokenId") &&
                    Button() && Nonblank("mapId", "tokenId"),
                "addon" => Has("category", "namespace", "version", "assetKey", "name") &&
                    Nonblank("namespace", "version", "assetKey", "name"),
                _ => false
            },
            "list_functions" => Has("kind") && FunctionKind(),
            "inspect_function" => Has("kind", "name") && FunctionKind() && Nonblank("name"),
            _ => false
        };
    }

    private static CallToolResult NativeDiscoveryResult(string operation, IDictionary<string, JsonElement> query,
        JsonElement response)
    {
        if (!response.GetProperty("success").GetBoolean())
        {
            var code = response.GetProperty("error").GetProperty("code").GetString();
            return code switch
            {
                "state_unavailable" => NativeDiscoveryError(code, "Native campaign state is unavailable."),
                "unsupported_operation" => NativeDiscoveryError(code, "The selected Java runtime does not support this operation."),
                _ => NativeDiscoveryError("native_request_rejected", "Native discovery rejected the request. Refresh the inventory and verify the identity and source.")
            };
        }
        var result = response.GetProperty("result");
        bool Match(JsonElement record, string field) =>
            record.ValueKind == JsonValueKind.Object && record.TryGetProperty(field, out var value) &&
            JsonElement.DeepEquals(value, query[field]);
        bool IsProperty(JsonElement record, string field, JsonValueKind kind) =>
            record.ValueKind == JsonValueKind.Object && record.TryGetProperty(field, out var value) && value.ValueKind == kind;
        var valid = operation switch
        {
            "list_macros" => Match(result, "scope") && IsProperty(result, "macros", JsonValueKind.Array),
            "list_functions" => IsProperty(result, "functions", JsonValueKind.Array) &&
                result.GetProperty("functions").EnumerateArray().All(item => Match(item, "kind") &&
                    IsProperty(item, "name", JsonValueKind.String)),
            "inspect_function" => Match(result, "kind") && Match(result, "name"),
            "inspect_macro" => IsProperty(result, "identity", JsonValueKind.Object) &&
                query.Keys.All(key => Match(result.GetProperty("identity"), key)) &&
                IsProperty(result, "definition", JsonValueKind.Object) &&
                IsProperty(result.GetProperty("definition"), query["category"].GetString() == "addon" ? "macro" : "command",
                    JsonValueKind.String),
            _ => false
        };
        return valid ? Success(result) : NativeDiscoveryError("invalid_native_response", "Native discovery returned an unexpected result.");
    }

    private static CallToolResult NativeDiscoveryError(string code, string message)
    {
        var result = Error(message);
        result.StructuredContent = JsonSerializer.SerializeToElement(new { code, message });
        return result;
    }
}
