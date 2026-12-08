package com.vectras.fusion;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Serialized QMP client monitoring all virtual CPUs on a persistent monitor session. */
public final class QmpController {
    private static final Pattern PC_PATTERN = Pattern.compile("\\bPC=([0-9a-fA-Fx]+)");

    public static final class BlockIoTotals {
        public final long totalBytes;
        public final long totalOps;

        public BlockIoTotals(long totalBytes, long totalOps) {
            this.totalBytes = totalBytes;
            this.totalOps = totalOps;
        }
    }

    public static final class CpuSample {
        public final int cpuCount;
        public final String digest;
        public final String programCounters;
        public final String raw;

        public CpuSample(int cpuCount, String digest, String programCounters, String raw) {
            this.cpuCount = cpuCount;
            this.digest = digest;
            this.programCounters = programCounters;
            this.raw = raw;
        }
    }

    private static final class Session implements AutoCloseable {
        final LocalSocket socket;
        final BufferedReader input;
        Session(LocalSocket socket, BufferedReader input) { this.socket = socket; this.input = input; }
        public void close() throws IOException { socket.close(); }
    }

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

    public long queryBalloonBytes() throws Exception {
        return execute("query-balloon").getJSONObject("return").getLong("actual");
    }

    public void setBalloonBytes(long targetBytes) throws Exception {
        execute("balloon", new JSONObject().put("value", targetBytes));
    }

    public List<Integer> queryVcpuThreadIds() throws Exception {
        JSONArray cpus = execute("query-cpus-fast").getJSONArray("return");
        List<Integer> threads = new ArrayList<>(cpus.length());
        for (int index = 0; index < cpus.length(); index++) {
            threads.add(cpus.getJSONObject(index).getInt("thread-id"));
        }
        return threads;
    }

    public String queryStatusName() throws Exception {
        JSONObject reply = execute("query-status");
        JSONObject ret = reply.optJSONObject("return");
        return ret != null ? ret.optString("status", "unknown") : "unknown";
    }

    public BlockIoTotals queryBlockIoTotals() throws Exception {
        JSONObject reply = execute("query-blockstats");
        JSONArray devices = reply.optJSONArray("return");
        long bytes = 0L;
        long ops = 0L;
        if (devices == null) throw new IOException("Incomplete blockstats");
        {
            for (int i = 0; i < devices.length(); i++) {
                JSONObject dev = devices.optJSONObject(i);
                if (dev == null) continue;
                JSONObject stats = dev.optJSONObject("stats");
                if (stats == null) continue;
                bytes += stats.optLong("rd_bytes", 0L) + stats.optLong("wr_bytes", 0L);
                ops += stats.optLong("rd_operations", 0L) + stats.optLong("wr_operations", 0L);
            }
        }
        return new BlockIoTotals(bytes, ops);
    }

    /**
     * Samples registers across every online vCPU over a single persistent QMP connection so HMP
     * 'cpu <index>' selection persists into the subsequent 'info registers' command.
     */
    public synchronized CpuSample sampleAllCpus() throws Exception {
        try (Session session = openAndNegotiate()) {
            LocalSocket socket = session.socket;
            BufferedReader input = session.input;
            JSONObject cpuListReply =
                    request(socket, input, "cpus-list", "query-cpus-fast", null);
            JSONArray cpus = cpuListReply.optJSONArray("return");
            if (cpus == null || cpus.length() == 0) throw new IOException("No vCPU data");
            int count = cpus.length();
            StringBuilder combinedDump = new StringBuilder();
            List<String> pcs = new ArrayList<>();

            if (cpus != null && cpus.length() > 0) {
                for (int i = 0; i < cpus.length(); i++) {
                    JSONObject cpuObj = cpus.optJSONObject(i);
                    if (cpuObj == null || !cpuObj.has("cpu-index")) throw new IOException("Malformed vCPU entry");
                    int cpuIndex = cpuObj.getInt("cpu-index");
                    
                    String regDump =
                            request(
                                            socket,
                                            input,
                                            "hmp-reg-" + cpuIndex,
                                            "human-monitor-command",
                                            new JSONObject().put("command-line", "info registers").put("cpu-index", cpuIndex))
                                    .optString("return", "");
                    combinedDump
                            .append("=== CPU ")
                            .append(cpuIndex)
                            .append(" ===\n")
                            .append(regDump)
                            .append('\n');
                    if ("unknown".equals(extractProgramCounter(regDump))) throw new IOException("Missing CPU register data");
                    pcs.add("cpu" + cpuIndex + ":" + extractProgramCounter(regDump));
                }
            } else {
                String regDump =
                        request(
                                        socket,
                                        input,
                                        "hmp-reg-0",
                                        "human-monitor-command",
                                        new JSONObject().put("command-line", "info registers"))
                                .optString("return", "");
                combinedDump.append(regDump);
                pcs.add("cpu0:" + extractProgramCounter(regDump));
            }

            String full = combinedDump.toString();
            return new CpuSample(count, sha256(full), String.join(", ", pcs), full);
        }
    }

    private static String extractProgramCounter(String dump) {
        Matcher matcher = PC_PATTERN.matcher(dump);
        return matcher.find() ? matcher.group(1) : "unknown";
    }

    private static String sha256(String value) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(value.getBytes(StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            out.append(Character.forDigit((b >> 4) & 0xF, 16));
            out.append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

    private synchronized JSONObject execute(String command, JSONObject arguments) throws Exception {
        try (Session session = openAndNegotiate()) {
            LocalSocket socket = session.socket;
            BufferedReader input = session.input;
            return request(socket, input, "cmd-" + command, command, arguments);
        }
    }

    private Session openAndNegotiate() throws Exception {
        LocalSocket socket = new LocalSocket();
        try {
            socket.connect(
                    new LocalSocketAddress(
                            endpoint.getPath(), LocalSocketAddress.Namespace.FILESYSTEM));
            socket.setSoTimeout(4000);
            BufferedReader input =
                    new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String greeting = input.readLine();
            if (greeting == null || !new JSONObject(greeting).has("QMP")) {
                throw new IOException("QEMU monitor greeting missing");
            }
            request(socket, input, "cap-init", "qmp_capabilities", null);
            return new Session(socket, input);
        } catch (Exception e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    private JSONObject request(
            LocalSocket socket,
            BufferedReader input,
            String requestId,
            String command,
            JSONObject arguments)
            throws Exception {
        JSONObject request = new JSONObject().put("execute", command).put("id", requestId);
        if (arguments != null) request.put("arguments", arguments);
        socket.getOutputStream().write((request + "\n").getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
        for (String line; (line = input.readLine()) != null; ) {
            JSONObject reply = new JSONObject(line);
            if (!requestId.equals(reply.optString("id"))) continue;
            if (reply.has("error"))
                throw new IOException(reply.getJSONObject("error").optString("desc"));
            if (reply.has("return")) return reply;
        }
        throw new IOException("QEMU monitor disconnected");
    }
}
