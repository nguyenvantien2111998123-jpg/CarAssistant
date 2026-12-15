package com.carassistant.standalone;

import android.content.Context;
import android.content.SharedPreferences;
import net.prototux.aare.aap.PinStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

final class AapHeadUnitPinStore implements PinStore {
    private final SharedPreferences prefs;
    AapHeadUnitPinStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("aap_head_unit_pins", Context.MODE_PRIVATE);
    }
    @Override public Set<String> get(String peerKey) {
        Set<String> saved = prefs.getStringSet(storageKey(peerKey), Collections.<String>emptySet());
        return saved == null ? Collections.<String>emptySet() : new HashSet<>(saved);
    }
    @Override public void add(String peerKey, String sha256) {
        Set<String> pins = get(peerKey);
        pins.add(sha256.toLowerCase(java.util.Locale.ROOT));
        prefs.edit().putStringSet(storageKey(peerKey), pins).apply();
    }
    private static String storageKey(String peerKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(peerKey.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("peer_");
            for (byte b : digest) out.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
