package com.vectras.fusion;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** One request per connection. Events may arrive between the request and its reply. */
public final class QmpController {
    private final File endpoint;

    public QmpController(File endpoint) {
        this.endpoint = endpoint;
    }

    public JSONObject execute(String command) throws Exception {
        return execute(command, null);
    }

    public JSONObject human(String command) throws Exception {
        return execute("human-monitor-command", new JSONObject().put("command-line", command));
    }

    private JSONObject execute(String command, JSONObject arguments) throws Exception {
        try (LocalSocket socket = new LocalSocket()) {
            socket.connect(
                    new LocalSocketAddress(
                            endpoint.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            socket.setSoTimeout(3000);
            BufferedReader input =
                    new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String greeting = input.readLine();
            if (greeting == null || !new JSONObject(greeting).has("QMP")) {
                throw new IOException("QEMU monitor greeting missing");
            }
            request(socket, input, "qmp_capabilities", null);
            return request(socket, input, command, arguments);
        }
    }

    private JSONObject request(LocalSocket socket, BufferedReader input, String command, JSONObject arguments)
            throws Exception {
        JSONObject request = new JSONObject().put("execute", command).put("id", command);
        if (arguments != null) request.put("arguments", arguments);
        socket.getOutputStream().write((request + "\n").getBytes(StandardCharsets.UTF_8));
        for (String line; (line = input.readLine()) != null; ) {
            JSONObject reply = new JSONObject(line);
            if (!command.equals(reply.optString("id"))) continue;
            if (reply.has("error"))
                throw new IOException(reply.getJSONObject("error").optString("desc"));
            if (reply.has("return")) return reply;
        }
        throw new IOException("QEMU monitor disconnected");
    }
}
