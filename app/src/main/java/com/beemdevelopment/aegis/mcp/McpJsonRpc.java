package com.beemdevelopment.aegis.mcp;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Minimal MCP Streamable HTTP JSON-RPC dispatcher: initialize, ping,
 * tools/list and tools/call. Tool failures are returned as isError tool
 * results with a stable error code in structuredContent; protocol failures
 * are JSON-RPC errors. Notifications (no id) get no response body.
 */
public class McpJsonRpc {
    private static final Set<String> SUPPORTED_PROTOCOLS = new HashSet<>(Arrays.asList(
            "2024-11-05", "2025-03-26", "2025-06-18"));
    private static final String DEFAULT_PROTOCOL = "2025-03-26";

    private final McpTools _tools;

    public McpJsonRpc(McpTools tools) {
        _tools = tools;
    }

    /** @return response JSON, or null for notifications (HTTP 202) */
    public String handle(String body) {
        JSONObject request;
        try {
            request = new JSONObject(body != null ? body : "");
        } catch (JSONException e) {
            return error(null, -32700, "Parse error").toString();
        }

        boolean hasId = request.has("id") && !request.isNull("id");
        Object id = hasId ? request.opt("id") : null;
        String method = request.optString("method", "");
        JSONObject params = request.optJSONObject("params");
        if (params == null) {
            params = new JSONObject();
        }

        try {
            switch (method) {
                case "initialize":
                    return result(id, initialize(params)).toString();
                case "ping":
                    return result(id, new JSONObject()).toString();
                case "tools/list":
                    return result(id, toolsList()).toString();
                case "tools/call":
                    return result(id, toolsCall(params)).toString();
                default:
                    if (!hasId) {
                        // Notifications such as notifications/initialized.
                        return null;
                    }
                    return error(id, -32601, "Method not found: " + method).toString();
            }
        } catch (JSONException e) {
            return error(id, -32603, "Internal error").toString();
        }
    }

    private JSONObject initialize(JSONObject params) throws JSONException {
        String requested = params.optString("protocolVersion", "");
        String protocol = SUPPORTED_PROTOCOLS.contains(requested) ? requested : DEFAULT_PROTOCOL;
        return new JSONObject()
                .put("protocolVersion", protocol)
                .put("capabilities", new JSONObject()
                        .put("tools", new JSONObject().put("listChanged", false)))
                .put("serverInfo", new JSONObject()
                        .put("name", "aegis-mcp")
                        .put("version", "1.0.0"))
                .put("instructions", "Aegis authenticator codes for accounts the user "
                        + "explicitly shared in MCP settings. Accounts are hidden unless "
                        + "their scope is auto or approval; the vault must be unlocked.");
    }

    private JSONObject toolsList() throws JSONException {
        JSONArray tools = new JSONArray();
        tools.put(new JSONObject()
                .put("name", McpTools.TOOL_LIST)
                .put("description", "List accounts shared over MCP (id, issuer, name, type). "
                        + "Accounts with scope 'never' are hidden.")
                .put("inputSchema", new JSONObject()
                        .put("type", "object")
                        .put("properties", new JSONObject())));
        tools.put(new JSONObject()
                .put("name", McpTools.TOOL_SEARCH)
                .put("description", "Search shared accounts by issuer or account name.")
                .put("inputSchema", new JSONObject()
                        .put("type", "object")
                        .put("properties", new JSONObject()
                                .put("query", new JSONObject()
                                        .put("type", "string")
                                        .put("description", "Substring matched against issuer and name.")))
                        .put("required", new JSONArray().put("query"))));
        tools.put(new JSONObject()
                .put("name", McpTools.TOOL_GET_CODE)
                .put("description", "Get the current one-time code for a shared account. "
                        + "Approval-scope and HOTP accounts need approval on the phone. "
                        + "Rate limited to once per 5 seconds per account.")
                .put("inputSchema", new JSONObject()
                        .put("type", "object")
                        .put("properties", new JSONObject()
                                .put("account_id", new JSONObject()
                                        .put("type", "string")
                                        .put("description", "Account UUID from list_accounts.")))
                        .put("required", new JSONArray().put("account_id"))));
        return new JSONObject().put("tools", tools);
    }

    private JSONObject toolsCall(JSONObject params) throws JSONException {
        String name = params.optString("name", "");
        JSONObject arguments = params.optJSONObject("arguments");
        if (arguments == null) {
            arguments = new JSONObject();
        }
        try {
            JSONObject structured;
            switch (name) {
                case McpTools.TOOL_LIST:
                    structured = _tools.listAccounts();
                    break;
                case McpTools.TOOL_SEARCH:
                    structured = _tools.searchAccounts(arguments.optString("query", ""));
                    break;
                case McpTools.TOOL_GET_CODE:
                    structured = _tools.getCode(arguments.optString("account_id", ""));
                    break;
                default:
                    return toolError(new McpToolException("unknown_tool",
                            "Unknown tool: " + name + ". Available: list_accounts, "
                                    + "search_accounts, get_code."));
            }
            return new JSONObject()
                    .put("content", new JSONArray().put(new JSONObject()
                            .put("type", "text")
                            .put("text", structured.toString())))
                    .put("structuredContent", structured)
                    .put("isError", false);
        } catch (McpToolException e) {
            return toolError(e);
        }
    }

    private JSONObject toolError(McpToolException e) throws JSONException {
        JSONObject structured = new JSONObject()
                .put("error", e.getCode())
                .put("message", e.getMessage());
        if (e.getRetryAfterSeconds() != null) {
            structured.put("retry_after_seconds", e.getRetryAfterSeconds());
        }
        return new JSONObject()
                .put("content", new JSONArray().put(new JSONObject()
                        .put("type", "text")
                        .put("text", e.getCode() + ": " + e.getMessage())))
                .put("structuredContent", structured)
                .put("isError", true);
    }

    private JSONObject result(Object id, JSONObject result) throws JSONException {
        return new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", id != null ? id : JSONObject.NULL)
                .put("result", result);
    }

    private JSONObject error(Object id, int code, String message) {
        try {
            return new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", id != null ? id : JSONObject.NULL)
                    .put("error", new JSONObject()
                            .put("code", code)
                            .put("message", message));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }
}
