package com.carassistant.v10.voice;

/** Routes parsed voice intents to the existing CarAssistant projection UI. */
public final class VoiceCommandRouter {
    public interface Host {
        /** Opens a matching installed app and returns its visible label, or null when not found. */
        String openApp(String spokenName, VoiceCommandParser.TargetScreen targetScreen);
        /** Opens a category's explicit app or configured default. */
        String openVoiceTask(String category, String query, String explicitProvider, VoiceCommandParser.TargetScreen targetScreen);
        /** Expands the currently projected app in the requested Home pane. */
        String expandPane(boolean leftPane);
        void showAppPicker();
        void goHome();
    }

    public static final class Result {
        public final boolean understood;
        public final String response;
        public final boolean cancelled;

        Result(boolean understood, String response, boolean cancelled) {
            this.understood = understood;
            this.response = response;
            this.cancelled = cancelled;
        }
    }

    private final VoiceCommandParser parser = new VoiceCommandParser();
    private final Host host;
    private final CarAssistantTools tools;
    private final boolean phoneMode;

    public VoiceCommandRouter(Host host) {
        this(host, false);
    }

    public VoiceCommandRouter(Host host, boolean phoneMode) {
        if (host == null) throw new IllegalArgumentException("host must not be null");
        this.host = host;
        this.tools = new CarAssistantTools(host);
        this.phoneMode = phoneMode;
    }

    /**
     * Uses the recognizer's ranked alternatives. Prefer the first candidate that
     * maps to a supported command instead of failing on an imperfect top transcript.
     * Only the selected command is ever executed.
     */
    public Result routeCandidates(java.util.List<String> transcripts) {
        if (transcripts == null || transcripts.isEmpty()) return route("");
        String first = null;
        for (String transcript : transcripts) {
            if (transcript == null || transcript.trim().isEmpty()) continue;
            if (first == null) first = transcript;
            if (parser.parse(transcript).type != VoiceCommandParser.Type.UNKNOWN) {
                return route(transcript);
            }
        }
        return route(first == null ? "" : first);
    }

    public Result route(String transcript) {
        VoiceCommandParser.Command command = parser.parse(transcript);
        switch (command.type) {
            case OPEN_APP: {
                CarAssistantTools.Result action = tools.openApp(command.argument, command.targetScreen);
                return new Result(action.success, action.success ? action.message
                        : "Tôi chưa tìm thấy ứng dụng " + command.argument + ".", false);
            }
            case NAVIGATE:
                return openCategory(command, "navigation", "Đang mở bản đồ");
            case SEARCH_NEARBY:
                return openCategory(command, "nearby", "Đang mở bản đồ để tìm");
            case PLAY_MUSIC:
                return openCategory(command, "music", "Đang mở ứng dụng nhạc");
            case PLAY_VIDEO:
                return openCategory(command, "video", "Đang mở ứng dụng video");
            case OPEN_TV:
                return openCategory(command, "tv", "Đang mở ứng dụng TV");
            case MEDIA_PLAY:
                return fromTool("media_play");
            case MEDIA_PAUSE:
                return fromTool("media_pause");
            case MEDIA_TOGGLE:
                return fromTool("media_toggle");
            case MEDIA_NEXT:
                return fromTool("media_next");
            case MEDIA_PREVIOUS:
                return fromTool("media_previous");
            case MEDIA_SEEK_FORWARD:
                return fromTool("media_seek_forward");
            case MEDIA_SEEK_BACKWARD:
                return fromTool("media_seek_backward");
            case MEDIA_STATUS:
                return fromTool("media_status");
            case SHOW_APPS:
                return fromTool("car_show_apps");
            case HOME:
                return fromTool("car_home");
            case CANCEL:
                return new Result(true, "Đã hủy lệnh.", true);
            case EXPAND_PANE: {
                CarAssistantTools.Result action = tools.expandPane(
                        command.targetScreen == VoiceCommandParser.TargetScreen.LEFT);
                String expanded = action.data.optString("app", "");
                return new Result(action.success, action.success
                        ? "Đang phóng to " + expanded + " lên toàn màn hình."
                        : "Vùng màn hình đó chưa có ứng dụng để phóng to.", false);
            }
            case UNKNOWN:
            default:
                return new Result(false,
                        "Tôi chưa hiểu lệnh đó. Bạn có thể nói dẫn đường đến một địa điểm, tìm địa điểm gần đây, mở nhạc, mở video, mở kênh TV hoặc mở một ứng dụng.",
                        false);
        }
    }

    /** Exposes the same typed tool catalogue to local or future AI assistants. */
    public CarAssistantTools getTools() { return tools; }

    private Result fromTool(String name) {
        CarAssistantTools.Result result = tools.execute(name, new org.json.JSONObject());
        return new Result(result.success, result.message, false);
    }

    private Result openCategory(VoiceCommandParser.Command command, String category, String prefix) {
        CarAssistantTools.Result action = tools.openTask(category, command.argument,
                command.provider, command.targetScreen);
        String opened = action.success ? action.data.optString("app", "") : null;
        if (opened == null) {
            String categoryName = ("navigation".equals(category) || "nearby".equals(category)) ? "bản đồ"
                    : category.equals("music") ? "ứng dụng nhạc"
                    : category.equals("video") ? "ứng dụng video" : "ứng dụng TV";
            return new Result(true, "Chưa chọn được " + categoryName
                    + ". Hãy chọn ứng dụng mặc định trong phần cài đặt trợ lý.", false);
        }
        if ("music".equals(category) || "video".equals(category)) {
            String mediaType = "music".equals(category) ? "nhạc" : "video";
            if (command.argument.isEmpty()) {
                return new Result(true, "Đang mở " + opened
                        + (phoneMode ? " trên điện thoại." : " trên màn hình chiếu."), false);
            }
            return new Result(true, "Đang mở " + opened + (phoneMode ? " trên điện thoại" : " trên màn hình chiếu")
                    + " để tìm và phát " + mediaType + " \"" + command.argument
                    + "\". Khả năng tự phát còn tùy ứng dụng.", false);
        }
        if ("tv".equals(category)) {
            if (command.argument.isEmpty()) {
                return new Result(true, "Đang mở ứng dụng TV " + opened + ".", false);
            }
            return new Result(true, "Đã mở " + opened + " và gửi yêu cầu tìm kênh "
                    + command.argument + ". Việc tự chuyển kênh phụ thuộc ứng dụng TV.", false);
        }
        String detail = command.argument.isEmpty() ? "" : " cho nội dung " + command.argument;
        if (!command.provider.isEmpty()) detail += " bằng " + command.provider;
        return new Result(true, prefix + " " + opened + detail
                + ". Nếu ứng dụng chưa tự nhận truy vấn, hãy xác nhận trên màn hình.", false);
    }
}
