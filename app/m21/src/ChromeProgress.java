package dev.androidagent.probe;

import org.json.*;

/** Report only Android tool receipts. Assistant prose cannot turn a request into an input. */
final class ChromeProgress {
    private static String label(String op) {
        switch (op) {
            case "tap": return "터치";
            case "input": return "글자 입력";
            case "enter": return "Enter";
            case "scroll": return "스크롤";
            default: return "";
        }
    }

    static String summary(String state,JSONArray items) throws JSONException {
        int images = 0, inputs = 0;
        String last = "";
        boolean requested = false;
        for (int i=0;i<items.length();i++) {
            JSONObject item = items.getJSONObject(i);
            if (!"dynamicToolCall".equals(item.optString("type")) || !"device_execute".equals(item.optString("tool")))
                continue;
            JSONObject args = item.optJSONObject("arguments");
            if (args==null || !"android.computer".equals(args.optString("capability"))) continue;
            String op = args.optString("operation"), action = label(op);
            boolean observe = "observe".equals(op);
            if (!observe && action.isEmpty()) continue;
            if (!observe) requested = true;
            if ("inProgress".equals(item.optString("status"))) {
                last = observe ? "공유할 화면 확인 중" : action+" 승인·처리 중";
                continue;
            }
            JSONArray content = item.optJSONArray("contentItems");
            JSONObject result = null;
            boolean image = false;
            for (int j=0;content!=null && j<content.length();j++) {
                JSONObject part = content.getJSONObject(j);
                if ("image".equals(part.optString("type"))) image = true;
                if ("inputText".equals(part.optString("type"))) {
                    try { result = new JSONObject(part.optString("text")); }
                    catch (JSONException ignored) { result = null; }
                }
            }
            String status = item.optBoolean("success") && result!=null
                    && "completed".equals(item.optString("status")) ? result.optString("status") : "";
            if (observe) {
                if (image && "read".equals(status)) {
                    images++;
                    last = "승인한 화면 "+result.optInt("frame")+" 준비 완료";
                } else last = "화면 공유가 중단됐어요.";
            } else if ("input_sent".equals(status)) {
                inputs++;
                last = action+" 전달 후 화면을 받았어요.";
            } else if ("input_not_sent".equals(status)) {
                last = "화면이 바뀌거나 만료돼 "+action+" 동작을 보내지 않았어요.";
            } else last = action+" 결과를 확인하지 못했어요. 직접 확인하세요.";
        }
        if ("completed".equals(state) && images>0 && !requested)
            last = "화면만 확인했어요. Chrome에 보낸 입력은 없어요.";
        if (last.isEmpty()) return "Chrome 가상 화면과 연결하고 있어요.";
        return "승인한 화면 "+images+"장  ·  전달한 입력 "+inputs+"회\n"+last;
    }
}
