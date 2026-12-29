package com.esmail.esmailar;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends BridgeActivity implements SensorEventListener {
    private static final int CAMERA_REQ = 101;
    private static final int TCP_PORT = 45678;
    private static final int UDP_PORT = 45679;

    private PermissionRequest pendingRequest;

    // --- Native Zero-Lag Landscape 360° Gyroscope ---
    private SensorManager sensorManager;
    private Sensor rotSensor;
    private Sensor rawGyroSensor;
    private Sensor accelSensor;
    private Sensor magSensor;

    private final float[] rotMat = new float[9];
    private final float[] lastAccel = new float[3];
    private final float[] lastMag = new float[3];
    private boolean hasAccel = false;
    private boolean hasMag = false;
    private long lastGyroTs = 0L;

    private volatile float curYaw = 0f;
    private volatile float curPitch = 0f;
    private volatile float curRoll = 0f;
    private volatile int sensorSource = 0; // 0=none, 1=RotVec(best), 2=RawGyro, 3=AccelMag

    // --- Local Hotspot Host / Client Multiplayer ---
    private volatile boolean isHosting = false;
    private volatile boolean isClientConnected = false;
    private volatile String hostMetaName = "Esmail AR";
    private volatile String hostMetaMode = "ffa";
    private volatile String hostMetaStyle = "irl";

    private ServerSocket serverSocket;
    private DatagramSocket udpResponderSocket;
    private Socket clientSocket;
    private PrintWriter clientOut;
    private final CopyOnWriteArrayList<PrintWriter> hostClients = new CopyOnWriteArrayList<>();
    private final ExecutorService netSender = Executors.newSingleThreadExecutor();

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveFullscreen();

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
            if (rotSensor == null) {
                rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            }
            if (rotSensor == null) {
                rawGyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            }
            if (rotSensor == null && rawGyroSensor == null) {
                accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
            }
        }

        WebView wv = this.bridge.getWebView();
        wv.addJavascriptInterface(new EsmailNativeBridge(), "EsmailNative");

        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA)
                            == PackageManager.PERMISSION_GRANTED) {
                        request.grant(request.getResources());
                    } else {
                        pendingRequest = request;
                        ActivityCompat.requestPermissions(
                            MainActivity.this,
                            new String[]{Manifest.permission.CAMERA},
                            CAMERA_REQ
                        );
                    }
                });
            }
        });
    }

    private void applyImmersiveFullscreen() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                    controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                );
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveFullscreen();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        applyImmersiveFullscreen();
        lastGyroTs = 0L;
        if (sensorManager != null) {
            if (rotSensor != null) {
                sensorManager.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_FASTEST);
            } else if (rawGyroSensor != null) {
                sensorManager.registerListener(this, rawGyroSensor, SensorManager.SENSOR_DELAY_FASTEST);
            } else {
                if (accelSensor != null) {
                    sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME);
                }
                if (magSensor != null) {
                    sensorManager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_GAME);
                }
            }
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
    }

    @Override
    public void onDestroy() {
        stopAllNetworking();
        netSender.shutdownNow();
        super.onDestroy();
    }

    private int getDisplayRotationSafe() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Display d = getDisplay();
                if (d != null) return d.getRotation();
            } else {
                WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
                if (wm != null && wm.getDefaultDisplay() != null) {
                    return wm.getDefaultDisplay().getRotation();
                }
            }
        } catch (Exception ignored) {}
        return Surface.ROTATION_90;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.values == null) return;
        int type = event.sensor.getType();

        if (type == Sensor.TYPE_GAME_ROTATION_VECTOR || type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotMat, event.values);
            extractWorldCameraVector(rotMat, 1);
        } else if (type == Sensor.TYPE_GYROSCOPE) {
            if (lastGyroTs != 0L) {
                float dt = (event.timestamp - lastGyroTs) * 1e-9f;
                if (dt > 0f && dt < 0.25f) {
                    int rot = getDisplayRotationSafe();
                    float gx = (float) Math.toDegrees(event.values[0]);
                    float gy = (float) Math.toDegrees(event.values[1]);
                    float gz = (float) Math.toDegrees(event.values[2]);
                    float dYaw;
                    float dPitch;
                    if (rot == Surface.ROTATION_90) {
                        dYaw = -gx * dt;
                        dPitch = -gy * dt;
                    } else if (rot == Surface.ROTATION_270) {
                        dYaw = gx * dt;
                        dPitch = gy * dt;
                    } else {
                        dYaw = -gy * dt;
                        dPitch = gx * dt;
                    }
                    float ny = (curYaw + dYaw) % 360f;
                    if (ny < 0f) ny += 360f;
                    curYaw = ny;
                    curPitch = Math.max(-75f, Math.min(75f, curPitch + dPitch));
                    curRoll = Math.max(-30f, Math.min(30f, curRoll - gz * dt * 0.4f));
                    sensorSource = 2;
                }
            }
            lastGyroTs = event.timestamp;
        } else if (type == Sensor.TYPE_ACCELEROMETER) {
            for (int i = 0; i < 3; i++) {
                lastAccel[i] = hasAccel ? (lastAccel[i] * 0.72f + event.values[i] * 0.28f) : event.values[i];
            }
            hasAccel = true;
            if (hasMag && SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) {
                extractWorldCameraVector(rotMat, 3);
            }
        } else if (type == Sensor.TYPE_MAGNETIC_FIELD) {
            for (int i = 0; i < 3; i++) {
                lastMag[i] = hasMag ? (lastMag[i] * 0.72f + event.values[i] * 0.28f) : event.values[i];
            }
            hasMag = true;
            if (hasAccel && SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) {
                extractWorldCameraVector(rotMat, 3);
            }
        }
    }

    private void extractWorldCameraVector(float[] r, int srcCode) {
        // Direct back-camera forward vector (-column 2 of row-major 3x3 matrix r)
        // 100% orientation-independent: works identically in ROTATION_90 & ROTATION_270 with ZERO gimbal lock!
        float fx = -r[2];
        float fy = -r[5];
        float fz = Math.max(-1f, Math.min(1f, -r[8]));

        float yawDeg = (float) Math.toDegrees(Math.atan2(fx, fy));
        if (yawDeg < 0f) yawDeg += 360f;
        float pitchDeg = (float) Math.toDegrees(Math.asin(fz));

        int rot = getDisplayRotationSafe();
        float rightZ;
        float upZ;
        if (rot == Surface.ROTATION_90) {
            rightZ = -r[7];
            upZ = r[6];
        } else if (rot == Surface.ROTATION_270) {
            rightZ = r[7];
            upZ = -r[6];
        } else {
            rightZ = r[6];
            upZ = r[7];
        }
        float rollDeg = (float) Math.toDegrees(Math.atan2(-rightZ, upZ));

        curYaw = yawDeg;
        curPitch = pitchDeg;
        curRoll = rollDeg;
        sensorSource = srcCode;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == CAMERA_REQ && pendingRequest != null) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                pendingRequest.grant(pendingRequest.getResources());
            } else {
                pendingRequest.deny();
            }
            pendingRequest = null;
        }
    }

    private void emitJs(final String fnName, final String arg1) {
        runOnUiThread(() -> {
            try {
                if (bridge != null && bridge.getWebView() != null) {
                    String js = "window." + fnName + " && window." + fnName + "(" + JSONObject.quote(arg1) + ");";
                    bridge.getWebView().evaluateJavascript(js, null);
                }
            } catch (Exception ignored) {}
        });
    }

    private void emitJs2(final String fnName, final String arg1, final String arg2) {
        runOnUiThread(() -> {
            try {
                if (bridge != null && bridge.getWebView() != null) {
                    String js = "window." + fnName + " && window." + fnName + "(" +
                        JSONObject.quote(arg1) + "," + JSONObject.quote(arg2) + ");";
                    bridge.getWebView().evaluateJavascript(js, null);
                }
            } catch (Exception ignored) {}
        });
    }

    private String findBestLocalIp() {
        String best = "";
        int bestScore = -1;
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() != null ? ni.getName().toLowerCase(Locale.US) : "";
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip == null) continue;
                        int score = 1;
                        if (ip.startsWith("192.168.")) score = 5;
                        else if (ip.startsWith("10.")) score = 4;
                        else if (ip.startsWith("172.")) score = 3;

                        if (name.contains("ap") || name.contains("swlan") || name.contains("tether")) score += 20;
                        else if (name.contains("wlan")) score += 12;
                        else if (name.contains("rmnet") || name.contains("ccmni")) score -= 10;

                        if (score > bestScore) {
                            bestScore = score;
                            best = ip;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return best.isEmpty() ? "192.168.43.1" : best;
    }

    private String findGatewayIp() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                DhcpInfo dhcp = wm.getDhcpInfo();
                if (dhcp != null && dhcp.gateway != 0) {
                    int g = dhcp.gateway;
                    return (g & 0xff) + "." + ((g >> 8) & 0xff) + "." + ((g >> 16) & 0xff) + "." + ((g >> 24) & 0xff);
                }
            }
        } catch (Exception ignored) {}

        String myIp = findBestLocalIp();
        int lastDot = myIp.lastIndexOf('.');
        if (lastDot > 0) {
            return myIp.substring(0, lastDot + 1) + "1";
        }
        return "192.168.43.1";
    }

    private Set<String> getBroadcastAddresses() {
        Set<String> list = new HashSet<>();
        list.add("255.255.255.255");
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                List<InterfaceAddress> ias = ni.getInterfaceAddresses();
                for (InterfaceAddress ia : ias) {
                    InetAddress bc = ia.getBroadcast();
                    if (bc instanceof Inet4Address) {
                        list.add(bc.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    private synchronized void stopAllNetworking() {
        isHosting = false;
        isClientConnected = false;

        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        serverSocket = null;

        try { if (udpResponderSocket != null) udpResponderSocket.close(); } catch (Exception ignored) {}
        udpResponderSocket = null;

        for (PrintWriter pw : hostClients) {
            try { pw.close(); } catch (Exception ignored) {}
        }
        hostClients.clear();

        try { if (clientOut != null) clientOut.close(); } catch (Exception ignored) {}
        clientOut = null;

        try { if (clientSocket != null) clientSocket.close(); } catch (Exception ignored) {}
        clientSocket = null;
    }

    private void relayToClients(String line, PrintWriter exclude) {
        for (PrintWriter pw : hostClients) {
            if (pw == exclude) continue;
            try {
                pw.println(line);
                pw.flush();
                if (pw.checkError()) hostClients.remove(pw);
            } catch (Exception e) {
                hostClients.remove(pw);
            }
        }
    }

    private void startHostThreads(String hostName, String mode, String style) {
        stopAllNetworking();
        hostMetaName = hostName;
        hostMetaMode = mode;
        hostMetaStyle = style;
        isHosting = true;

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress(TCP_PORT));
                String ip = findBestLocalIp();
                emitJs2("onHotspotStatus", "host_ready", ip);

                while (isHosting && serverSocket != null && !serverSocket.isClosed()) {
                    final Socket sock = serverSocket.accept();
                    sock.setTcpNoDelay(true);
                    final PrintWriter pw = new PrintWriter(
                        new OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8), true
                    );
                    hostClients.add(pw);

                    new Thread(() -> {
                        try (BufferedReader br = new BufferedReader(
                                new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))) {
                            String line;
                            while (isHosting && (line = br.readLine()) != null) {
                                if (line.trim().isEmpty()) continue;
                                emitJs("onHotspotMsg", line);
                                final String fwd = line;
                                netSender.execute(() -> relayToClients(fwd, pw));
                            }
                        } catch (Exception ignored) {
                        } finally {
                            hostClients.remove(pw);
                            try { sock.close(); } catch (Exception ignored) {}
                        }
                    }).start();
                }
            } catch (Exception e) {
                if (isHosting) {
                    emitJs2("onHotspotStatus", "error", "تعذر فتح منفذ الاستضافة: " + e.getMessage());
                }
            }
        }).start();

        new Thread(() -> {
            try {
                udpResponderSocket = new DatagramSocket(null);
                udpResponderSocket.setReuseAddress(true);
                udpResponderSocket.setBroadcast(true);
                udpResponderSocket.bind(new InetSocketAddress(UDP_PORT));
                udpResponderSocket.setSoTimeout(1500);

                byte[] buf = new byte[512];
                long lastBeacon = 0;

                while (isHosting && udpResponderSocket != null && !udpResponderSocket.isClosed()) {
                    long now = System.currentTimeMillis();
                    if (now - lastBeacon >= 1500) {
                        lastBeacon = now;
                        try {
                            String ip = findBestLocalIp();
                            JSONObject info = new JSONObject();
                            info.put("hostName", hostMetaName);
                            info.put("ip", ip);
                            info.put("mode", hostMetaMode);
                            info.put("style", hostMetaStyle);
                            info.put("players", hostClients.size() + 1);
                            byte[] outBytes = ("ESMAIL_HOST:" + info.toString()).getBytes(StandardCharsets.UTF_8);

                            for (String bc : getBroadcastAddresses()) {
                                try {
                                    DatagramPacket bp = new DatagramPacket(
                                        outBytes, outBytes.length, InetAddress.getByName(bc), UDP_PORT
                                    );
                                    udpResponderSocket.send(bp);
                                } catch (Exception ignored) {}
                            }
                        } catch (Exception ignored) {}
                    }

                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        udpResponderSocket.receive(pkt);
                        String txt = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                        if (txt.startsWith("ESMAIL_PROBE")) {
                            String ip = findBestLocalIp();
                            JSONObject info = new JSONObject();
                            info.put("hostName", hostMetaName);
                            info.put("ip", ip);
                            info.put("mode", hostMetaMode);
                            info.put("style", hostMetaStyle);
                            info.put("players", hostClients.size() + 1);
                            byte[] reply = ("ESMAIL_HOST:" + info.toString()).getBytes(StandardCharsets.UTF_8);
                            DatagramPacket rp = new DatagramPacket(
                                reply, reply.length, pkt.getAddress(), pkt.getPort()
                            );
                            udpResponderSocket.send(rp);
                        }
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}
        }).start();
    }

    private void runHostScanner() {
        new Thread(() -> {
            Set<String> reportedIps = new HashSet<>();
            String gwIp = findGatewayIp();

            if (gwIp != null && !gwIp.isEmpty()) {
                try (Socket probe = new Socket()) {
                    probe.connect(new InetSocketAddress(gwIp, TCP_PORT), 650);
                    JSONObject obj = new JSONObject();
                    obj.put("hostName", "مضيف نقطة الاتصال (تلقائي)");
                    obj.put("ip", gwIp);
                    obj.put("mode", "ffa");
                    obj.put("style", "irl");
                    obj.put("players", 1);
                    reportedIps.add(gwIp);
                    emitJs("onHotspotFound", obj.toString());
                } catch (Exception ignored) {}
            }

            try (DatagramSocket ds = new DatagramSocket()) {
                ds.setBroadcast(true);
                ds.setSoTimeout(350);
                byte[] probeMsg = "ESMAIL_PROBE".getBytes(StandardCharsets.UTF_8);

                Set<String> targets = getBroadcastAddresses();
                if (gwIp != null && !gwIp.isEmpty()) targets.add(gwIp);

                for (String t : targets) {
                    try {
                        DatagramPacket p = new DatagramPacket(
                            probeMsg, probeMsg.length, InetAddress.getByName(t), UDP_PORT
                        );
                        ds.send(p);
                    } catch (Exception ignored) {}
                }

                long deadline = System.currentTimeMillis() + 2400;
                byte[] buf = new byte[1024];
                while (System.currentTimeMillis() < deadline) {
                    try {
                        DatagramPacket rx = new DatagramPacket(buf, buf.length);
                        ds.receive(rx);
                        String txt = new String(rx.getData(), 0, rx.getLength(), StandardCharsets.UTF_8);
                        if (txt.startsWith("ESMAIL_HOST:")) {
                            String jsonPart = txt.substring("ESMAIL_HOST:".length());
                            JSONObject obj = new JSONObject(jsonPart);
                            String senderIp = rx.getAddress().getHostAddress();
                            if (senderIp != null && !senderIp.isEmpty()) {
                                obj.put("ip", senderIp);
                            }
                            reportedIps.add(obj.optString("ip", senderIp));
                            emitJs("onHotspotFound", obj.toString());
                        }
                    } catch (Exception ignored) {}
                }
            } catch (Exception ignored) {}

            emitJs2("onHotspotStatus", "scan_done", String.valueOf(reportedIps.size()));
        }).start();
    }

    private void connectClientThread(final String rawIp) {
        stopAllNetworking();
        final String targetIp = (rawIp == null || rawIp.trim().isEmpty()) ? findGatewayIp() : rawIp.trim();

        new Thread(() -> {
            try {
                emitJs2("onHotspotStatus", "connecting", "جاري الاتصال بـ " + targetIp + "...");
                Socket sock = new Socket();
                sock.connect(new InetSocketAddress(targetIp, TCP_PORT), 4000);
                sock.setTcpNoDelay(true);
                clientSocket = sock;
                clientOut = new PrintWriter(
                    new OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8), true
                );
                isClientConnected = true;
                emitJs2("onHotspotStatus", "connected", targetIp);

                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while (isClientConnected && (line = br.readLine()) != null) {
                        if (!line.trim().isEmpty()) {
                            emitJs("onHotspotMsg", line);
                        }
                    }
                }
            } catch (Exception e) {
                emitJs2("onHotspotStatus", "error", "تعذر الاتصال بالمضيف (" + targetIp + ") — تأكد من الاتصال بنقطة الاتصال.");
            } finally {
                boolean wasConn = isClientConnected;
                isClientConnected = false;
                try { if (clientSocket != null) clientSocket.close(); } catch (Exception ignored) {}
                if (wasConn) {
                    emitJs2("onHotspotStatus", "disconnected", "انقطع الاتصال بالمضيف");
                }
            }
        }).start();
    }

    private class EsmailNativeBridge {
        @JavascriptInterface
        public String getOrientation() {
            return String.format(Locale.US, "%.2f,%.2f,%.2f,%d",
                curYaw, curPitch, curRoll, sensorSource);
        }

        @JavascriptInterface
        public String getLocalIp() { return findBestLocalIp(); }

        @JavascriptInterface
        public String getGatewayIp() { return findGatewayIp(); }

        @JavascriptInterface
        public String startHost(String hostName, String mode, String style) {
            startHostThreads(hostName, mode, style);
            return findBestLocalIp();
        }

        @JavascriptInterface
        public void updateHostMeta(String mode, String style) {
            hostMetaMode = mode;
            hostMetaStyle = style;
        }

        @JavascriptInterface
        public void scanHosts() { runHostScanner(); }

        @JavascriptInterface
        public void connectToHost(String ip) { connectClientThread(ip); }

        @JavascriptInterface
        public void sendNet(final String jsonLine) {
            if (jsonLine == null) return;
            final String clean = jsonLine.replace("\n", " ").replace("\r", " ");
            netSender.execute(() -> {
                if (isHosting) {
                    relayToClients(clean, null);
                } else if (isClientConnected && clientOut != null) {
                    try {
                        clientOut.println(clean);
                        clientOut.flush();
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void disconnectNet() { stopAllNetworking(); }
    }
}
