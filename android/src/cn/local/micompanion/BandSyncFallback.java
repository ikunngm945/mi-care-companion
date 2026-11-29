package cn.local.micompanion;

import org.json.JSONObject;

/** A module acknowledgement means the existing phone database was requested, not that the band synced. */
final class BandSyncFallback {
    private BandSyncFallback() { }

    static final String COPY_REQUESTED = "已请求刷新本机健康副本；此操作未从手环取数";
    static final String COPY_REQUESTED_PREF = "band_health_copy_requested";

    interface CopyRequest { JSONObject request() throws Exception; }

    static String reason(Exception directFailure) {
        String message = directFailure.getMessage();
        return message == null || message.trim().isEmpty() ? "未能完成手环请求" : message;
    }

    static JSONObject afterFailure(Exception directFailure, CopyRequest copy) throws Exception {
        if (directFailure instanceof InterruptedException) throw directFailure;
        String reason = reason(directFailure);
        boolean requested = false;
        try {
            JSONObject reply = copy.request();
            requested = reply != null && "ok".equals(reply.optString("status"))
                    && "sync_database".equals(reply.optString("action"));
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception ignored) { }
        return new JSONObject().put("status", "error").put("copy_requested", requested)
                .put("reason", reason).put("text", "手环直连失败：" + reason + "\n"
                        + (requested ? COPY_REQUESTED : "未收到健康副本刷新确认"));
    }
}
