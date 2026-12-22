package dev.chustatsu;

import static org.junit.Assert.*;
import org.junit.Test;

public class ApiKeyCaptureTest {
    private static final String KEY = "pika_0123456789abcdefghijklmnop";

    @Test
    public void requestsOnlyMissingOrRejectedKeysInLobbyAndBoundsRetries() {
        ApiKeyCapture capture = new ApiKeyCapture();
        Object connection = new Object();
        assertFalse(capture.shouldRequest(connection, true, true, "", false, 0));
        assertFalse(capture.shouldRequest(connection, false, true, "", false, 4_000));
        assertFalse(capture.shouldRequest(connection, true, false, "", false, 4_000));
        assertFalse(capture.shouldRequest(connection, true, true, KEY, false, 4_000));
        assertTrue(capture.shouldRequest(connection, true, true, "", false, 4_000));
        assertFalse(capture.shouldRequest(connection, true, true, "", false, 5_000));
        assertTrue(capture.shouldRequest(connection, true, true, KEY, true, 64_000));
        assertTrue(capture.shouldRequest(connection, true, true, "", false, 124_000));
        assertFalse(capture.shouldRequest(connection, true, true, "", false, 184_000));
        assertFalse(capture.shouldRequest(null, true, true, "", false, 185_000));
        assertFalse(capture.shouldRequest(connection, true, true, "", false, 186_000));
        assertTrue(capture.shouldRequest(connection, true, true, "", false, 190_000));
    }

    @Test
    public void capturesFormattedServerResponseAndNeverPlayerChat() {
        ApiKeyCapture capture = new ApiKeyCapture();
        assertNull(capture.observe(KEY, 1));
        assertNull(capture.observe("Alice: (!) Your stats API key:", 2));
        assertNull(capture.observe(KEY, 3));
        assertNull(capture.observe("§e(!) Your stats API key:", 4));
        assertNull(capture.observe("Alice: " + KEY, 5));
        assertEquals(KEY, capture.observe("§b" + KEY + "§r", 6));
        assertNull(capture.observe(KEY, 7));
        capture.observe("(!) Your stats API key:", 10);
        assertNull(capture.observe(KEY, 10_011));
    }

    @Test
    public void acceptsAResponseDeliveredInOneMultilineMessage() {
        ApiKeyCapture capture = new ApiKeyCapture();
        assertEquals(KEY, capture.observe("(!) Your stats API key:\n\n" + KEY
            + "\nSend it in the X-Api-Key header.", 1));
    }

    @Test
    public void disconnectDropsAnyPartialKeyResponse() {
        ApiKeyCapture capture = new ApiKeyCapture();
        capture.shouldRequest(new Object(), true, true, "", false, 0);
        capture.observe("(!) Your stats API key:", 1);
        capture.shouldRequest(null, true, false, "", false, 2);
        assertNull(capture.observe(KEY, 3));
    }

    @Test
    public void setApiKeyAcceptsOnlyAWholeKey() {
        assertEquals(KEY, ApiKeyCapture.parseManual("  " + KEY + " "));
        assertNull(ApiKeyCapture.parseManual(""));
        assertNull(ApiKeyCapture.parseManual("pika_"));
        assertNull(ApiKeyCapture.parseManual("my key " + KEY));
        assertNull(ApiKeyCapture.parseManual("something_else"));
    }

    @Test
    public void trimsManualKeysAndRejectsHeaderInjection() {
        assertEquals(KEY, ApiKeyCapture.normalize(" " + KEY + " "));
        assertEquals("", ApiKeyCapture.normalize(KEY + "\r\nOther: value"));
        assertEquals("", ApiKeyCapture.normalize(null));
    }
}
