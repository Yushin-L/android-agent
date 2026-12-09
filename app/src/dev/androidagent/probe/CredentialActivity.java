package dev.androidagent.probe;

import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.json.*;

/** Activity from the device capability dispatcher. Only public route words leave the call. */
final class CredentialActivity {
    private static final Set<String> ROUTE_WORDS = new HashSet<>(Arrays.asList((
        "api rest graphql search query list create update delete get add send batch users me profile " +
        "repos issues pulls comments commits branches contents releases orgs projects tasks tickets " +
        "channels conversations messages files folders documents pages blocks children databases " +
        "data_sources markdown events calendars meetings contacts items records tables rows sheets " +
        "spreadsheets values drive drives metadata objects uploads downloads attachments members " +
        "status jobs runs models completions responses embeddings chat mail labels threads history").split(" ")));

    static boolean matches(String capability, String operation, JSONObject args) {
        return "network.http".equals(capability) && "request".equals(operation) && args.has("credential");
    }

    static JSONObject describe(JSONObject args, JSONObject outcome) throws JSONException {
        String method = args.optString("method");
        if (!method.matches("GET|HEAD|POST|PUT|PATCH|DELETE")) method = "";
        String request = method;
        String label = "인증된 API 요청";
        try {
            URI uri = URI.create(args.optString("url"));
            if (!method.isEmpty() && "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawFragment() == null) {
                String host = uri.getHost().toLowerCase(Locale.ROOT);
                if (uri.getPort() >= 0 && uri.getPort() != 443) host += ":" + uri.getPort();
                StringBuilder path = new StringBuilder();
                int count = 0;
                for (String part : uri.getRawPath().split("/")) {
                    if (part.isEmpty()) continue;
                    if (++count > 12) { path.append("/…"); break; }
                    path.append('/').append(ROUTE_WORDS.contains(part) || part.matches("v[0-9]{1,2}") ? part : "{…}");
                }
                request = host + " · " + method + " " + (path.length() == 0 ? "/" : path);
                label = request.substring(0, Math.min(96, request.length()));
            }
        } catch (IllegalArgumentException ignored) { /* Invalid URL, keep only the method. */ }
        String state = "HTTP 응답 미확인";
        String status = outcome == null ? "" : outcome.optString("status");
        JSONObject response = outcome == null ? null : outcome.optJSONObject("response");
        int code = response == null ? 0 : response.optInt("httpStatus");
        if (code >= 100 && code <= 599) {
            state = "HTTP " + code;
            request += " · " + state;
            if (code >= 200 && code < 300) {
                try {
                    Object body = new JSONTokener(response.optString("body")).nextValue();
                    if (body instanceof JSONObject) {
                        JSONObject object = (JSONObject)body;
                        body = object.optJSONArray("results");
                        if (body == null) body = object.optJSONArray("items");
                    }
                    if (body instanceof JSONArray) request += " · 이번 응답 " + ((JSONArray)body).length() + "건";
                } catch (JSONException | StackOverflowError ignored) { /* Omit the optional count for malformed or deeply nested JSON. */ }
            }
        } else if (status.equals("approval_required") || status.equals("user_action_required")) state = "승인 대기";
        else if (status.equals("policy_denied")) state = "정책으로 차단";
        else if (status.equals("prepared")) state = "요청 준비됨";
        else if (status.equals("expired") || status.equals("policy_changed") || status.equals("cancelled")) state = "요청 중단됨";
        else if (outcome != null && !outcome.optBoolean("requestSent", true)) state = "미전송";
        return new JSONObject().put("label", label).put("result", request).put("state", state);
    }

    static void appendSteps(JSONArray rows, JSONArray out, int at) throws JSONException {
        for (int i=0; i<rows.length() && out.length()<512; i++) {
            JSONObject row=rows.getJSONObject(i);
            out.put(new JSONObject().put("at",at).put("created",0).put("label",row.getString("label"))
                .put("state",row.getString("state")).put("result",row.getString("result")));
        }
    }
}
