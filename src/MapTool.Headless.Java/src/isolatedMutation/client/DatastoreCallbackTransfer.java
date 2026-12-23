// SPDX-License-Identifier: AGPL-3.0-or-later
package net.rptools.maptool.headless;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.Base64;
import net.rptools.maptool.server.proto.Message;

/** Strict, process-local admission of the one synthetic ordinary callback notification. */
final class DatastoreCallbackTransfer {
    private static final String RUN = "RUN ";
    private static final int FRAME_LENGTH = DatastoreFixture.update().getSerializedSize();
    static final int CONTROL_LENGTH = RUN.length() + ((FRAME_LENGTH + 2) / 3) * 4;

    private DatastoreCallbackTransfer() {}

    static String encode(byte[] capturedFrame) {
        DatastoreFixture.assertUpdate(capturedFrame);
        return Base64.getEncoder().encodeToString(capturedFrame);
    }

    static byte[] decodeRun(String control, boolean callbackWriter) {
        require(callbackWriter && control != null && control.length() == CONTROL_LENGTH && control.startsWith(RUN));
        String encoded = control.substring(RUN.length());
        byte[] capturedFrame;
        try { capturedFrame = Base64.getDecoder().decode(encoded); }
        catch (IllegalArgumentException invalid) { throw new IllegalStateException("Invalid synthetic callback transfer"); }
        require(capturedFrame.length == FRAME_LENGTH && encode(capturedFrame).equals(encoded));
        return capturedFrame;
    }

    static Message message(byte[] capturedFrame) throws IOException {
        DatastoreFixture.assertUpdate(capturedFrame);
        var message = Message.parseFrom(capturedFrame);
        require(message.equals(DatastoreFixture.update()));
        return message;
    }

    /** Read a complete LF or CRLF line without allocating an unbounded control string. */
    static String readControl(BufferedReader input, int limit) throws IOException {
        var value = new StringBuilder();
        for (int character; (character = input.read()) != -1;) {
            if (character == '\n') return value.toString();
            if (character == '\r') {
                require(input.read() == '\n');
                return value.toString();
            }
            require(value.length() < limit);
            value.append((char) character);
        }
        throw new IllegalStateException("Incomplete synthetic callback control");
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("Invalid synthetic callback transfer");
    }
}
