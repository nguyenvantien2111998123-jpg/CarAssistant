package com.carassistant.v10.voice;

import com.carassistant.v10.MediaSessionBridge;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Small, typed Car Tools surface inspired by AARE.
 *
 * Actions delegate to the existing CarAssistant host and MediaSession bridge.
 * This layer deliberately does not create a second MediaSession, USB transport,
 * AudioPolicy or root process.
 */
public final class CarAssistantTools {
    public static final class Result {
        public final boolean success;
        public final String message;
        public final JSONObject data;

        Result(boolean success, String message, JSONObject data) {
            this.success = success;
            this.message = message == null ? "" : message;
            this.data = data == null ? new JSONObject() : data;
        }

        public JSONObject toJson() {
            return object("success", success, "message", message, "data", data);
        }
    }

    private final VoiceCommandRouter.Host host;

    public CarAssistantTools(VoiceCommandRouter.Host host) {
        if (host == null) throw new IllegalArgumentException("host must not be null");
        this.host = host;
    }

    /** Function-calling style definitions for local and future AI assistant adapters. */
    public JSONArray getDefinitions() {
        JSONArray tools = new JSONArray();
        tools.put(definition("car_open_app", "Open an installed app on the requested display.",
                schema(new String[]{"app", "target"}, new String[]{"app"})));
        tools.put(definition("car_home", "Return CarAssistant to its home screen.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("car_show_apps", "Show the installed app picker.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("car_expand_pane", "Expand the left or right pane to full screen.",
                schema(new String[]{"pane"}, new String[]{"pane"})));
        tools.put(definition("car_open_task", "Open a navigation, music, video or TV task.",
                schema(new String[]{"category", "query", "provider", "target"}, new String[]{"category"})));
        tools.put(definition("media_play", "Resume the selected real media session.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("media_pause", "Pause the selected real media session.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("media_toggle", "Toggle play or pause on the selected real media session.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("media_next", "Skip to the next item in the selected media session.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("media_previous", "Skip to the previous item in the selected media session.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("media_seek_forward", "Seek forward by 15 seconds.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("media_seek_backward", "Seek backward by 15 seconds.",
                schema(new String[]{}, new String[]{})));
        tools.put(definition("media_status", "Read the current media title, artist, source and playback state.",
                schema(new String[]{}, new String[]{})));
        return tools;
    }

    public Result openApp(String app, VoiceCommandParser.TargetScreen target) {
        String requested = app == null ? "" : app.trim();
        if (requested.isEmpty()) return failure("Thiếu tên ứng dụng.");
        String opened = host.openApp(requested, target == null
                ? VoiceCommandParser.TargetScreen.AUTO : target);
        return opened == null ? failure("Không tìm thấy ứng dụng " + requested + ".")
                : success("Đang mở " + opened + ".", object("app", opened));
    }

    public Result home() {
        host.goHome();
        return success("Đã về màn hình chính.", object());
    }

    public Result showApps() {
        host.showAppPicker();
        return success("Đã mở danh sách ứng dụng.", object());
    }

    public Result expandPane(boolean left) {
        String expanded = host.expandPane(left);
        return expanded == null ? failure("Vùng màn hình chưa có ứng dụng.")
                : success("Đang phóng to " + expanded + ".", object("app", expanded));
    }

    public Result openTask(String category, String query, String provider,
                           VoiceCommandParser.TargetScreen target) {
        String selectedCategory = category == null ? "" : category.trim().toLowerCase(java.util.Locale.ROOT);
        if (!("navigation".equals(selectedCategory) || "nearby".equals(selectedCategory)
                || "music".equals(selectedCategory) || "video".equals(selectedCategory)
                || "tv".equals(selectedCategory))) return failure("Danh mục không được hỗ trợ.");
        String opened = host.openVoiceTask(selectedCategory, query == null ? "" : query,
                provider == null ? "" : provider,
                target == null ? VoiceCommandParser.TargetScreen.AUTO : target);
        return opened == null ? failure("Không tìm thấy ứng dụng phù hợp.")
                : success("Đang mở " + opened + ".", object("app", opened, "category", selectedCategory));
    }

    /** Execute only allow-listed tools. Unknown names never fall through to arbitrary intents. */
    public Result execute(String name, JSONObject args) {
        JSONObject input = args == null ? new JSONObject() : args;
        try {
            if ("car_open_app".equals(name))
                return openApp(input.optString("app", ""), parseTarget(input.optString("target", "auto")));
            if ("car_home".equals(name)) return home();
            if ("car_show_apps".equals(name)) return showApps();
            if ("car_expand_pane".equals(name)) {
                String pane = input.optString("pane", "").trim().toLowerCase(java.util.Locale.ROOT);
                if (!"left".equals(pane) && !"right".equals(pane))
                    return failure("pane phải là left hoặc right.");
                return expandPane("left".equals(pane));
            }
            if ("car_open_task".equals(name))
                return openTask(input.optString("category", ""), input.optString("query", ""),
                        input.optString("provider", ""), parseTarget(input.optString("target", "auto")));
            if (name != null && name.startsWith("media_")) return executeMedia(name);
            return failure("Công cụ không tồn tại hoặc không được phép.");
        } catch (RuntimeException error) {
            return failure("Không thể thực hiện thao tác: " + error.getClass().getSimpleName());
        }
    }

    private Result executeMedia(String name) {
        MediaSessionBridge.Snapshot snapshot = MediaSessionBridge.getSnapshot();
        if ("media_status".equals(name)) {
            JSONObject data = object("title", snapshot.title, "artist", snapshot.artist,
                    "package", snapshot.packageName, "playing", snapshot.playing,
                    "position_ms", snapshot.position, "duration_ms", snapshot.duration);
            String message = snapshot.packageName.isEmpty() || snapshot.title.isEmpty()
                    ? "Chưa có thông tin bài đang phát."
                    : "Đang " + (snapshot.playing ? "phát " : "tạm dừng ")
                    + snapshot.title + (snapshot.artist.isEmpty() ? "" : " – " + snapshot.artist)
                    + " trên " + snapshot.packageName + ".";
            return success(message, data);
        }
        if (snapshot.packageName == null || snapshot.packageName.isEmpty())
            return failure("Chưa có phiên phát media đang hoạt động.");
        switch (name) {
            case "media_play":
                MediaSessionBridge.play();
                return success("Đã gửi lệnh tiếp tục phát.", object("source", snapshot.packageName));
            case "media_pause":
                MediaSessionBridge.pause();
                return success("Đã gửi lệnh tạm dừng.", object("source", snapshot.packageName));
            case "media_toggle":
                MediaSessionBridge.togglePlayPause();
                return success("Đã gửi lệnh phát hoặc tạm dừng.", object("source", snapshot.packageName));
            case "media_next":
                MediaSessionBridge.skipNext();
                return success("Đã gửi lệnh chuyển bài tiếp theo.", object("source", snapshot.packageName));
            case "media_previous":
                MediaSessionBridge.skipPrevious();
                return success("Đã gửi lệnh quay lại bài trước.", object("source", snapshot.packageName));
            case "media_seek_forward":
                MediaSessionBridge.seekBy(15000L);
                return success("Đã gửi lệnh tua tiến 15 giây.", object("source", snapshot.packageName));
            case "media_seek_backward":
                MediaSessionBridge.seekBy(-15000L);
                return success("Đã gửi lệnh tua lùi 15 giây.", object("source", snapshot.packageName));
            default:
                return failure("Lệnh media không được hỗ trợ.");
        }
    }

    private static JSONObject definition(String name, String description, JSONObject parameters) {
        return object("name", name, "description", description, "parameters", parameters);
    }

    private static JSONObject schema(String[] properties, String[] required) {
        JSONObject fields = new JSONObject();
        for (String property : properties) put(fields, property, object("type", "string"));
        JSONObject schema = object("type", "object", "properties", fields);
        JSONArray requiredArray = new JSONArray();
        for (String item : required) requiredArray.put(item);
        put(schema, "required", requiredArray);
        put(schema, "additionalProperties", false);
        return schema;
    }

    private static VoiceCommandParser.TargetScreen parseTarget(String target) {
        if ("left".equalsIgnoreCase(target)) return VoiceCommandParser.TargetScreen.LEFT;
        if ("right".equalsIgnoreCase(target)) return VoiceCommandParser.TargetScreen.RIGHT;
        if ("fullscreen".equalsIgnoreCase(target)) return VoiceCommandParser.TargetScreen.FULLSCREEN;
        return VoiceCommandParser.TargetScreen.AUTO;
    }

    private static Result success(String message, JSONObject data) {
        return new Result(true, message, data);
    }

    private static Result failure(String message) {
        return new Result(false, message, object());
    }

    private static JSONObject object(Object... values) {
        JSONObject result = new JSONObject();
        for (int i = 0; i + 1 < values.length; i += 2)
            put(result, String.valueOf(values[i]), values[i + 1]);
        return result;
    }

    private static void put(JSONObject target, String key, Object value) {
        try { target.put(key, value); } catch (org.json.JSONException ignored) { }
    }
}
