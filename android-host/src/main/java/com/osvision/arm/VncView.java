package com.osvision.arm;

import android.content.Context;
import android.graphics.*;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.view.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class VncView extends View {
    private final Consumer<String> log;
    private final Object frameLock = new Object();
    private final ExecutorService input = Executors.newSingleThreadExecutor();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private volatile Session current;
    private Bitmap frame;
    private int button = 1, activeButton = 0;

    private static class Session {
        volatile boolean closed;
        volatile LocalSocket socket;
        volatile DataOutputStream out;
        int w, h;

        synchronized void send(byte[] b) throws IOException {
            if (!closed && out != null) {
                out.write(b);
                out.flush();
            }
        }

        void close() {
            closed = true;
            try {
                if (socket != null) socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    public VncView(Context c, Consumer<String> logger) {
        super(c);
        log = logger;
        setBackgroundColor(0xff080d12);
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    public void connect(File path, Process p) {
        log.accept("Connecting to local display socket");
        disconnect();
        Session s = new Session();
        current = s;
        new Thread(() -> run(s, path, p), "rfb-display").start();
    }

    public void disconnect() {
        Session s = current;
        current = null;
        if (s != null) s.close();
        activeButton = 0;
        synchronized (frameLock) {
            frame = null;
        }
        postInvalidate();
    }

    public void dispose() {
        disconnect();
        input.shutdownNow();
    }

    private void run(Session s, File path, Process process) {
        try {
            LocalSocket connected = null;
            for (int retry = 0; retry < 120 && !s.closed && process.isAlive(); retry++) {
                LocalSocket candidate = new LocalSocket();
                s.socket = candidate;
                try {
                    candidate.connect(
                            new LocalSocketAddress(
                                    path.getAbsolutePath(),
                                    LocalSocketAddress.Namespace.FILESYSTEM));
                    connected = candidate;
                    break;
                } catch (IOException e) {
                    candidate.close();
                    Thread.sleep(250);
                }
            }
            if (s.closed) return;
            if (connected == null) throw new IOException("VNC socket not ready");
            DataInputStream in =
                    new DataInputStream(new BufferedInputStream(connected.getInputStream()));
            DataOutputStream out =
                    new DataOutputStream(new BufferedOutputStream(connected.getOutputStream()));
            byte[] version = new byte[12];
            in.readFully(version);
            String v = new String(version, StandardCharsets.US_ASCII);
            if (!v.startsWith("RFB 003.")) throw new IOException("Unknown RFB version: " + v);
            int minor = Integer.parseInt(v.substring(8, 11));
            if (minor < 7) throw new IOException("RFB 3.7 or 3.8 required");
            int chosen = minor >= 8 ? 8 : 7;
            out.write(
                    (chosen == 8 ? "RFB 003.008\n" : "RFB 003.007\n")
                            .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            int count = in.readUnsignedByte();
            if (count == 0) throw new IOException("VNC server refused connection");
            boolean none = false;
            for (int i = 0; i < count; i++) if (in.readUnsignedByte() == 1) none = true;
            if (!none) throw new IOException("Unexpected VNC security mode");
            out.writeByte(1);
            out.flush();
            if (in.readInt() != 0) throw new IOException("VNC security failed");
            out.writeByte(1);
            out.flush();
            int w = in.readUnsignedShort(), h = in.readUnsignedShort();
            byte[] fmt = new byte[16];
            in.readFully(fmt);
            int n = in.readInt();
            if (n < 0 || n > 65536) throw new IOException("Invalid desktop name");
            byte[] name = new byte[n];
            in.readFully(name);
            resize(s, w, h);
            // 32 bits/pixel, 24-bit depth, little-endian true colour: B G R pad.
            out.write(
                    new byte[] {
                        0,
                        0,
                        0,
                        0,
                        32,
                        24,
                        0,
                        1,
                        0,
                        (byte) 255,
                        0,
                        (byte) 255,
                        0,
                        (byte) 255,
                        16,
                        8,
                        0,
                        0,
                        0,
                        0
                    });
            // Request Raw (0) and DesktopSize (-223), no optional compressed encodings.
            out.writeByte(2);
            out.writeByte(0);
            out.writeShort(2);
            out.writeInt(0);
            out.writeInt(-223);
            out.flush();
            s.out = out;
            request(s, false);
            log.accept("Integrated display connected: " + w + " x " + h);
            while (!s.closed && process.isAlive()) {
                int type = in.readUnsignedByte();
                if (type == 0) {
                    in.readUnsignedByte();
                    int rects = in.readUnsignedShort();
                    boolean resized = false;
                    for (int r = 0; r < rects; r++) {
                        int x = in.readUnsignedShort(),
                                y = in.readUnsignedShort(),
                                rw = in.readUnsignedShort(),
                                rh = in.readUnsignedShort(),
                                enc = in.readInt();
                        if (enc == -223) {
                            resize(s, rw, rh);
                            resized = true;
                            continue;
                        }
                        if (enc == -224) break;
                        if (enc != 0) throw new IOException("Unsupported RFB encoding: " + enc);
                        if (rw < 1 || rh < 1 || x + rw > s.w || y + rh > s.h)
                            throw new IOException("Invalid framebuffer rectangle");
                        byte[] bytes = new byte[rw * 4];
                        int[] pixels = new int[rw];
                        for (int line = 0; line < rh; line++) {
                            in.readFully(bytes);
                            for (int col = 0; col < rw; col++) {
                                int k = col * 4;
                                pixels[col] =
                                        0xff000000
                                                | ((bytes[k + 2] & 255) << 16)
                                                | ((bytes[k + 1] & 255) << 8)
                                                | (bytes[k] & 255);
                            }
                            synchronized (frameLock) {
                                if (current == s && frame != null)
                                    frame.setPixels(pixels, 0, rw, x, y + line, rw, 1);
                            }
                        }
                    }
                    postInvalidate();
                    request(s, !resized);
                } else if (type == 1) {
                    in.readUnsignedByte();
                    in.readUnsignedShort();
                    int colours = in.readUnsignedShort();
                    byte[] discard = new byte[colours * 6];
                    in.readFully(discard);
                } else if (type == 2) {
                    /* bell */
                } else if (type == 3) {
                    in.readUnsignedByte();
                    in.readUnsignedByte();
                    in.readUnsignedByte();
                    int len = in.readInt();
                    if (len < 0 || len > 1048576) throw new IOException("Invalid clipboard length");
                    byte[] discard = new byte[len];
                    in.readFully(discard);
                } else throw new IOException("Unknown RFB message: " + type);
            }
        } catch (Exception e) {
            if (!s.closed && process.isAlive()) log.accept("Display: " + e);
        } finally {
            s.close();
        }
    }

    private void resize(Session s, int w, int h) throws IOException {
        if (w < 1 || h < 1 || w > 4096 || h > 4096 || (long) w * h > 12000000)
            throw new IOException("Unsupported framebuffer dimensions");
        s.w = w;
        s.h = h;
        synchronized (frameLock) {
            if (current == s) {
                frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                frame.eraseColor(Color.BLACK);
            }
        }
        postInvalidate();
    }

    private byte[] packet(int type, int flag, int x, int y, int w, int h) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bytes);
        d.writeByte(type);
        d.writeByte(flag);
        d.writeShort(x);
        d.writeShort(y);
        if (type == 3) {
            d.writeShort(w);
            d.writeShort(h);
        }
        return bytes.toByteArray();
    }

    private void request(Session s, boolean incremental) throws IOException {
        s.send(packet(3, incremental ? 1 : 0, 0, 0, s.w, s.h));
    }

    private void sendKey(Session s, int sym, boolean down) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(b);
        d.writeByte(4);
        d.writeByte(down ? 1 : 0);
        d.writeShort(0);
        d.writeInt(sym);
        s.send(b.toByteArray());
    }

    public void tapKey(int sym) {
        combo(new int[] {sym});
    }

    /** Translate US shifted punctuation to a physical Shift chord for the firmware keyboard. */
    public void typeCharacter(int character) {
        String shifted = "~!@#$%^&*()_+{}|:\"<>?";
        String base = "`1234567890-=[]\\;',./";
        int index = shifted.indexOf(character);
        if (index >= 0) {
            combo(new int[] {0xffe1, base.charAt(index)});
        } else {
            tapKey(character <= 255 ? character : 0x01000000 | character);
        }
    }

    public void combo(int[] keys) {
        Session s = current;
        if (s == null || s.closed) return;
        input.execute(
                () -> {
                    try {
                        for (int k : keys) sendKey(s, k, true);
                        for (int i = keys.length - 1; i >= 0; i--) sendKey(s, keys[i], false);
                    } catch (IOException e) {
                        if (!s.closed) log.accept("Input: keyboard send failed: " + e);
                        s.close();
                    }
                });
    }

    public boolean forwardKey(KeyEvent event) {
        Session session = current;
        if (session == null || session.closed) return false;
        int symbol;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_ESCAPE:
                symbol = 0xff1b;
                break;
            case KeyEvent.KEYCODE_ENTER:
                symbol = 0xff0d;
                break;
            case KeyEvent.KEYCODE_DEL:
                symbol = 0xff08;
                break;
            case KeyEvent.KEYCODE_TAB:
                symbol = 0xff09;
                break;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                symbol = 0xff51;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                symbol = 0xff52;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                symbol = 0xff53;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                symbol = 0xff54;
                break;
            default:
                int character = event.getUnicodeChar();
                if (character <= 0) return false;
                symbol = character <= 255 ? character : 0x01000000 | character;
        }
        input.execute(
                () -> {
                    try {
                        sendKey(session, symbol, event.getAction() == KeyEvent.ACTION_DOWN);
                    } catch (IOException error) {
                        if (!session.closed) log.accept("Input: keyboard send failed: " + error);
                        session.close();
                    }
                });
        return true;
    }

    public void setButton(int b) {
        button = b;
    }

    private RectF destination(int w, int h) {
        float scale = Math.min(getWidth() / (float) w, getHeight() / (float) h);
        float dw = w * scale, dh = h * scale;
        return new RectF(
                (getWidth() - dw) / 2,
                (getHeight() - dh) / 2,
                (getWidth() + dw) / 2,
                (getHeight() + dh) / 2);
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        synchronized (frameLock) {
            if (frame != null)
                c.drawBitmap(frame, null, destination(frame.getWidth(), frame.getHeight()), paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        Session s = current;
        if (s == null || s.closed || s.w == 0 || s.h == 0) return false;
        RectF d = destination(s.w, s.h);
        if (d.width() <= 0 || d.height() <= 0) return false;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN && !d.contains(e.getX(), e.getY())) return false;
        if (action != MotionEvent.ACTION_DOWN
                && action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_UP
                && action != MotionEvent.ACTION_CANCEL) return true;
        if (action == MotionEvent.ACTION_DOWN) {
            requestFocus();
            activeButton = button;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
            activeButton = 0;
        int x = Math.max(0, Math.min(s.w - 1, (int) ((e.getX() - d.left) * s.w / d.width()))),
                y = Math.max(0, Math.min(s.h - 1, (int) ((e.getY() - d.top) * s.h / d.height())));
        final int mask = activeButton;
        input.execute(
                () -> {
                    try {
                        s.send(packet(5, mask, x, y, 0, 0));
                    } catch (IOException ex) {
                        if (!s.closed) log.accept("Input: pointer send failed: " + ex);
                        s.close();
                    }
                });
        if (action == MotionEvent.ACTION_UP) performClick();
        return true;
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }
}
