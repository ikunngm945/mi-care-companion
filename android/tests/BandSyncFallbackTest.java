package cn.local.micompanion;

import java.io.IOException;
import org.json.JSONObject;

public final class BandSyncFallbackTest {
    public static void main(String[] args) throws Exception {
        Exception missingKey = new IllegalStateException("缺少手环密钥");
        JSONObject accepted = BandSyncFallback.afterFailure(missingKey,
                () -> new JSONObject().put("status", "ok").put("action", "sync_database"));
        check("error".equals(accepted.getString("status")), "an accepted export is not a successful band sync");
        check(accepted.getBoolean("copy_requested"), "existing module acknowledgement is accepted");
        check(accepted.getString("text").contains("缺少手环密钥"), "keep the actual direct failure");
        check(accepted.getString("text").contains("未从手环取数") && !accepted.getString("text").contains("通道被占用"),
                "no invented failure cause or native sync");

        check(!BandSyncFallback.afterFailure(missingKey, () -> null).getBoolean("copy_requested"), "offline");
        check(!BandSyncFallback.afterFailure(missingKey, () -> new JSONObject().put("status", "ok"))
                .getBoolean("copy_requested"), "an unrelated reply is not an acknowledgement");
        check(!BandSyncFallback.afterFailure(missingKey,
                () -> new JSONObject().put("status", "error").put("action", "sync_database"))
                .getBoolean("copy_requested"), "negative reply");
        check(!BandSyncFallback.afterFailure(missingKey, () -> { throw new IOException("timeout"); })
                .getBoolean("copy_requested"), "connection error");
        try {
            BandSyncFallback.afterFailure(missingKey, () -> { throw new InterruptedException(); });
            throw new AssertionError("interruption must propagate");
        } catch (InterruptedException expected) { }
        System.out.println("BandSyncFallbackTest OK");
    }

    private static void check(boolean okay, String why) {
        if (!okay) throw new AssertionError(why);
    }
}
