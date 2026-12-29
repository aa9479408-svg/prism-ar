package com.esmail.esmailar;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PointF;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.DhcpInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.view.Display;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.pose.Pose;
import com.google.mlkit.vision.pose.PoseDetection;
import com.google.mlkit.vision.pose.PoseDetector;
import com.google.mlkit.vision.pose.PoseLandmark;
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions;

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
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends BridgeActivity implements SensorEventListener {
    private static final int CAMERA_REQ = 101;
    private static final int FILE_CHOOSER_REQ = 102;
    private static final int TCP_PORT = 45678;
    private static final int UDP_PORT = 45679;

    private PermissionRequest pendingRequest;
    private ValueCallback<Uri[]> filePathCallback;

    // --- On-Device Offline Neural Network AI (ML Kit Pose Detection) ---
    private PoseDetector poseDetector;
    private final AtomicBoolean aiBusy = new AtomicBoolean(false);
    private final ExecutorService aiExecutor = Executors.newSingleThreadExecutor();

    // --- Smooth Hardware 360° Landscape Gyroscope ---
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

    private float sFx = 0f, sFy = 1f, sFz = 0f;
    private boolean hasVecInit = false;

    private volatile float curYaw = 0f;
    private volatile float curPitch = 0f;
    private volatile float curRoll = 0f;
    private volatile int sensorSource = 0;

    // --- Offline Mobile Hotspot Host / Client Multiplayer ---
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

        // Initialize Offline On-Device ML Kit Person AI
        try {
            PoseDetectorOptions opts = new PoseDetectorOptions.Builder()
                .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
                .build();
            poseDetector = PoseDetection.getClient(opts);
        } catch (Exception ignored) {
            poseDetector = null;
        }

        // Initialize Hardware Sensors
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR);
            if (rotSensor == null) rotSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
            if (rotSensor == null) rawGyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            if (rotSensor == null && rawGyroSensor == null) {
                accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                magSensor = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD);
            }
        }

        WebView wv = this.bridge.getWebView();
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        WebSettings ws = wv.getSettings();
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);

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

            @Override
            public boolean onShowFileChooser(
                WebView webView,
                ValueCallback<Uri[]> callback,
                FileChooserParams fileChooserParams
            ) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                    MainActivity.this.filePathCallback = null;
                }
                MainActivity.this.filePathCallback = callback;
                try {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    // Use */* so MP3, WAV, OGG, M4A, and HTML files from Downloads/Telegram are NEVER greyed out on Android 14
                    intent.setType("*/*");
                    startActivityForResult(intent, FILE_CHOOSER_REQ);
                    return true;
                } catch (Exception e1) {
                    try {
                        Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                        fallback.addCategory(Intent.CATEGORY_OPENABLE);
                        fallback.setType("*/*");
                        startActivityForResult(Intent.createChooser(fallback, "اختر ملفاً"), FILE_CHOOSER_REQ);
                        return true;
                    } catch (Exception e2) {
                        MainActivity.this.filePathCallback = null;
                        return false;
                    }
                }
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
        if (hasFocus) applyImmersiveFullscreen();
    }

    @Override
    public void onResume() {
        super.onResume();
        applyImmersiveFullscreen();
        lastGyroTs = 0L;
        hasVecInit = false;
        if (sensorManager != null) {
            if (rotSensor != null) {
                sensorManager.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_GAME);
            } else if (rawGyroSensor != null) {
                sensorManager.registerListener(this, rawGyroSensor, SensorManager.SENSOR_DELAY_GAME);
            } else {
                if (accelSensor != null) sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME);
                if (magSensor != null) sensorManager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_GAME);
            }
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        if (sensorManager != null) sensorManager.unregisterListener(this);
    }

    @Override
    public void onDestroy() {
        stopAllNetworking();
        netSender.shutdownNow();
        aiExecutor.shutdownNow();
        if (poseDetector != null) {
            try { poseDetector.close(); } catch (Exception ignored) {}
            poseDetector = null;
        }
        super.onDestroy();
    }

    // --- On-Device AI Person & Torso Signature Analyzer ---
    private void processAiFrame(final String base64Jpeg) {
        if (poseDetector == null || base64Jpeg == null || base64Jpeg.isEmpty()) return;
        if (!aiBusy.compareAndSet(false, true)) return;

        aiExecutor.execute(() -> {
            Bitmap decoded = null;
            try {
                byte[] bytes = Base64.decode(base64Jpeg, Base64.DEFAULT);
                decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (decoded == null) {
                    aiBusy.set(false);
                    return;
                }
                final Bitmap bmp = decoded;
                final int bw = bmp.getWidth();
                final int bh = bmp.getHeight();
                InputImage image = InputImage.fromBitmap(bmp, 0);

                poseDetector.process(image)
                    .addOnSuccessListener(pose -> {
                        try {
                            JSONObject res = buildAiPoseResult(pose, bmp, bw, bh);
                            emitJs("onAiTargetResult", res.toString());
                        } catch (Exception ignored) {
                        } finally {
                            try { bmp.recycle(); } catch (Exception ignored) {}
                            aiBusy.set(false);
                        }
                    })
                    .addOnFailureListener(e -> {
                        try { bmp.recycle(); } catch (Exception ignored) {}
                        aiBusy.set(false);
                    });
            } catch (Exception e) {
                if (decoded != null) { try { decoded.recycle(); } catch (Exception ignored) {} }
                aiBusy.set(false);
            }
        });
    }

    private JSONObject buildAiPoseResult(Pose pose, Bitmap bmp, int bw, int bh) throws Exception {
        JSONObject res = new JSONObject();
        List<PoseLandmark> all = pose.getAllPoseLandmarks();
        if (all == null || all.isEmpty()) {
            res.put("found", false);
            return res;
        }

        // Core human upper-body / torso landmarks (walls & furniture never produce confident pose landmarks!)
        int[] coreTypes = new int[] {
            PoseLandmark.NOSE,
            PoseLandmark.LEFT_SHOULDER, PoseLandmark.RIGHT_SHOULDER,
            PoseLandmark.LEFT_ELBOW, PoseLandmark.RIGHT_ELBOW,
            PoseLandmark.LEFT_HIP, PoseLandmark.RIGHT_HIP
        };

        int strongCoreCount = 0;
        float minX = bw, minY = bh, maxX = 0, maxY = 0;
        float confSum = 0f;
        int validCount = 0;

        for (int t : coreTypes) {
            PoseLandmark lm = pose.getPoseLandmark(t);
            if (lm != null && lm.getInFrameLikelihood() >= 0.50f) {
                PointF p = lm.getPosition();
                if (p.x >= -bw * 0.1f && p.x <= bw * 1.1f && p.y >= -bh * 0.1f && p.y <= bh * 1.1f) {
                    strongCoreCount++;
                }
            }
        }

        // Require at least 3 confident human body landmarks to eliminate false alarms
        if (strongCoreCount < 3) {
            res.put("found", false);
            return res;
        }

        for (PoseLandmark lm : all) {
            float lik = lm.getInFrameLikelihood();
            if (lik < 0.45f) continue;
            PointF p = lm.getPosition();
            float px = Math.max(0f, Math.min(bw - 1f, p.x));
            float py = Math.max(0f, Math.min(bh - 1f, p.y));
            if (px < minX) minX = px;
            if (px > maxX) maxX = px;
            if (py < minY) minY = py;
            if (py > maxY) maxY = py;
            confSum += lik;
            validCount++;
        }

        if (validCount < 3 || (maxX - minX) < 6f || (maxY - minY) < 8f) {
            res.put("found", false);
            return res;
        }

        // Expand slightly to encompass full silhouette neatly
        float padX = Math.max(8f, (maxX - minX) * 0.18f);
        float padY = Math.max(8f, (maxY - minY) * 0.14f);
        float bx1 = Math.max(0f, minX - padX) / bw;
        float by1 = Math.max(0f, minY - padY) / bh;
        float bx2 = Math.min(bw, maxX + padX) / bw;
        float by2 = Math.min(bh, maxY + padY) / bh;

        // Head landmark for headshot detection
        PoseLandmark nose = pose.getPoseLandmark(PoseLandmark.NOSE);
        float headX = -1f, headY = -1f;
        if (nose != null && nose.getInFrameLikelihood() >= 0.50f) {
            headX = Math.max(0f, Math.min(1f, nose.getPosition().x / bw));
            headY = Math.max(0f, Math.min(1f, nose.getPosition().y / bh));
        }

        // Sample opponent's exact torso/shirt HSV signature ONLY inside shoulders-to-hips box!
        PoseLandmark lSh = pose.getPoseLandmark(PoseLandmark.LEFT_SHOULDER);
        PoseLandmark rSh = pose.getPoseLandmark(PoseLandmark.RIGHT_SHOULDER);
        PoseLandmark lHip = pose.getPoseLandmark(PoseLandmark.LEFT_HIP);
        PoseLandmark rHip = pose.getPoseLandmark(PoseLandmark.RIGHT_HIP);

        float tx1 = minX + (maxX - minX) * 0.25f;
        float tx2 = maxX - (maxX - minX) * 0.25f;
        float ty1 = minY + (maxY - minY) * 0.22f;
        float ty2 = minY + (maxY - minY) * 0.65f;

        if (lSh != null && rSh != null && lSh.getInFrameLikelihood() > 0.45f && rSh.getInFrameLikelihood() > 0.45f) {
            float sx1 = Math.min(lSh.getPosition().x, rSh.getPosition().x);
            float sx2 = Math.max(lSh.getPosition().x, rSh.getPosition().x);
            float sy = (lSh.getPosition().y + rSh.getPosition().y) * 0.5f;
            if (sx2 - sx1 > 6f) {
                tx1 = sx1 + (sx2 - sx1) * 0.18f;
                tx2 = sx2 - (sx2 - sx1) * 0.18f;
                ty1 = sy + 2f;
                if (lHip != null && rHip != null && lHip.getInFrameLikelihood() > 0.4f && rHip.getInFrameLikelihood() > 0.4f) {
                    ty2 = (lHip.getPosition().y + rHip.getPosition().y) * 0.5f;
                } else {
                    ty2 = Math.min(bh - 1f, sy + (sx2 - sx1) * 1.15f);
                }
            }
        }

        int ix1 = Math.max(0, Math.min(bw - 1, (int) tx1));
        int ix2 = Math.max(ix1 + 1, Math.min(bw, (int) tx2));
        int iy1 = Math.max(0, Math.min(bh - 1, (int) ty1));
        int iy2 = Math.max(iy1 + 1, Math.min(bh, (int) ty2));

        float[] hsv = new float[3];
        double sinSum = 0, cosSum = 0, sSum = 0, vSum = 0;
        int samples = 0;
        int stepX = Math.max(1, (ix2 - ix1) / 8);
        int stepY = Math.max(1, (iy2 - iy1) / 8);

        for (int y = iy1; y < iy2; y += stepY) {
            for (int x = ix1; x < ix2; x += stepX) {
                int c = bmp.getPixel(x, y);
                Color.RGBToHSV(Color.red(c), Color.green(c), Color.blue(c), hsv);
                double rad = Math.toRadians(hsv[0]);
                sinSum += Math.sin(rad);
                cosSum += Math.cos(rad);
                sSum += hsv[1];
                vSum += hsv[2];
                samples++;
            }
        }

        double avgH = Math.toDegrees(Math.atan2(sinSum / Math.max(1, samples), cosSum / Math.max(1, samples)));
        if (avgH < 0) avgH += 360.0;

        res.put("found", true);
        res.put("conf", Math.round((confSum / validCount) * 100));
        res.put("x1", Math.round(bx1 * 1000f) / 1000f);
        res.put("y1", Math.round(by1 * 1000f) / 1000f);
        res.put("x2", Math.round(bx2 * 1000f) / 1000f);
        res.put("y2", Math.round(by2 * 1000f) / 1000f);
        res.put("hx", Math.round(headX * 1000f) / 1000f);
        res.put("hy", Math.round(headY * 1000f) / 1000f);
        res.put("th", Math.round(avgH));
        res.put("ts", Math.round((sSum / Math.max(1, samples)) * 100) / 100.0);
        res.put("tv", Math.round((vSum / Math.max(1, samples)) * 100) / 100.0);
        return res;
    }

    private int getDisplayRotationSafe() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Display d = getDisplay();
                if (d != null) return d.getRotation();
            } else {
                WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
                if (wm != null && wm.getDefaultDisplay() != null) return wm.getDefaultDisplay().getRotation();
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
            extractWorldCameraVector(rotMat, 1, 0.45f);
        } else if (type == Sensor.TYPE_GYROSCOPE) {
            if (lastGyroTs != 0L) {
                float dt = (event.timestamp - lastGyroTs) * 1e-9f;
                if (dt > 0f && dt < 0.25f) {
                    int rot = getDisplayRotationSafe();
                    float gx = (float) Math.toDegrees(event.values[0]);
                    float gy = (float) Math.toDegrees(event.values[1]);
                    float gz = (float) Math.toDegrees(event.values[2]);
                    float dYaw, dPitch;
                    if (rot == Surface.ROTATION_90) { dYaw = -gx * dt; dPitch = -gy * dt; }
                    else if (rot == Surface.ROTATION_270) { dYaw = gx * dt; dPitch = gy * dt; }
                    else { dYaw = -gy * dt; dPitch = gx * dt; }
                    float ny = (curYaw + dYaw) % 360f;
                    if (ny < 0f) ny += 360f;
                    curYaw = ny;
                    curPitch = Math.max(-70f, Math.min(70f, curPitch + dPitch));
                    curRoll = Math.max(-25f, Math.min(25f, curRoll - gz * dt * 0.35f));
                    sensorSource = 2;
                }
            }
            lastGyroTs = event.timestamp;
        } else if (type == Sensor.TYPE_ACCELEROMETER) {
            for (int i = 0; i < 3; i++) lastAccel[i] = hasAccel ? (lastAccel[i] * 0.78f + event.values[i] * 0.22f) : event.values[i];
            hasAccel = true;
            if (hasMag && SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) extractWorldCameraVector(rotMat, 3, 0.25f);
        } else if (type == Sensor.TYPE_MAGNETIC_FIELD) {
            for (int i = 0; i < 3; i++) lastMag[i] = hasMag ? (lastMag[i] * 0.78f + event.values[i] * 0.22f) : event.values[i];
            hasMag = true;
            if (hasAccel && SensorManager.getRotationMatrix(rotMat, null, lastAccel, lastMag)) extractWorldCameraVector(rotMat, 3, 0.25f);
        }
    }

    private void extractWorldCameraVector(float[] r, int srcCode, float alpha) {
        float fx = -r[2];
        float fy = -r[5];
        float fz = Math.max(-1f, Math.min(1f, -r[8]));

        if (!hasVecInit) {
            sFx = fx; sFy = fy; sFz = fz;
            hasVecInit = true;
        } else {
            sFx += (fx - sFx) * alpha;
            sFy += (fy - sFy) * alpha;
            sFz += (fz - sFz) * alpha;
            float invLen = (float) (1.0 / Math.max(1e-5, Math.sqrt(sFx * sFx + sFy * sFy + sFz * sFz)));
            sFx *= invLen; sFy *= invLen; sFz *= invLen;
        }

        float yawDeg = (float) Math.toDegrees(Math.atan2(sFx, sFy));
        if (yawDeg < 0f) yawDeg += 360f;
        float pitchDeg = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, sFz))));

        int rot = getDisplayRotationSafe();
        float rightZ, upZ;
        if (rot == Surface.ROTATION_90) { rightZ = -r[7]; upZ = r[6]; }
        else if (rot == Surface.ROTATION_270) { rightZ = r[7]; upZ = -r[6]; }
        else { rightZ = r[6]; upZ = r[7]; }
        float rollDeg = (float) Math.toDegrees(Math.atan2(-rightZ, upZ));

        curYaw = yawDeg; curPitch = pitchDeg; curRoll = rollDeg; sensorSource = srcCode;
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == CAMERA_REQ && pendingRequest != null) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) pendingRequest.grant(pendingRequest.getResources());
            else pendingRequest.deny();
            pendingRequest = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQ && filePathCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            if (results == null && resultCode == Activity.RESULT_OK && data != null) {
                Uri uri = data.getData();
                if (uri != null) {
                    results = new Uri[]{ uri };
                } else if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                    Uri clipUri = data.getClipData().getItemAt(0).getUri();
                    if (clipUri != null) results = new Uri[]{ clipUri };
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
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
                        if (score > bestScore) { bestScore = score; best = ip; }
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
        if (lastDot > 0) return myIp.substring(0, lastDot + 1) + "1";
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
                    if (bc instanceof Inet4Address) list.add(bc.getHostAddress());
                }
            }
        } catch (Exception ignored) {}
        return list;
    }

    private synchronized void stopAllNetworking() {
        isHosting = false; isClientConnected = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        serverSocket = null;
        try { if (udpResponderSocket != null) udpResponderSocket.close(); } catch (Exception ignored) {}
        udpResponderSocket = null;
        for (PrintWriter pw : hostClients) { try { pw.close(); } catch (Exception ignored) {} }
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
                pw.println(line); pw.flush();
                if (pw.checkError()) hostClients.remove(pw);
            } catch (Exception e) { hostClients.remove(pw); }
        }
    }

    private void startHostThreads(String hostName, String mode, String style) {
        stopAllNetworking();
        hostMetaName = hostName; hostMetaMode = mode; hostMetaStyle = style; isHosting = true;

        new Thread(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                serverSocket.bind(new InetSocketAddress(TCP_PORT));
                emitJs2("onHotspotStatus", "host_ready", findBestLocalIp());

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
                if (isHosting) emitJs2("onHotspotStatus", "error", "تعذر فتح منفذ الاستضافة: " + e.getMessage());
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
                            JSONObject info = new JSONObject();
                            info.put("hostName", hostMetaName);
                            info.put("ip", findBestLocalIp());
                            info.put("mode", hostMetaMode);
                            info.put("style", hostMetaStyle);
                            info.put("players", hostClients.size() + 1);
                            byte[] outBytes = ("ESMAIL_HOST:" + info.toString()).getBytes(StandardCharsets.UTF_8);
                            for (String bc : getBroadcastAddresses()) {
                                try {
                                    udpResponderSocket.send(new DatagramPacket(outBytes, outBytes.length, InetAddress.getByName(bc), UDP_PORT));
                                } catch (Exception ignored) {}
                            }
                        } catch (Exception ignored) {}
                    }
                    try {
                        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                        udpResponderSocket.receive(pkt);
                        String txt = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                        if (txt.startsWith("ESMAIL_PROBE")) {
                            JSONObject info = new JSONObject();
                            info.put("hostName", hostMetaName);
                            info.put("ip", findBestLocalIp());
                            info.put("mode", hostMetaMode);
                            info.put("style", hostMetaStyle);
                            info.put("players", hostClients.size() + 1);
                            byte[] reply = ("ESMAIL_HOST:" + info.toString()).getBytes(StandardCharsets.UTF_8);
                            udpResponderSocket.send(new DatagramPacket(reply, reply.length, pkt.getAddress(), pkt.getPort()));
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
                    obj.put("ip", gwIp); obj.put("mode", "ffa"); obj.put("style", "irl"); obj.put("players", 1);
                    reportedIps.add(gwIp);
                    emitJs("onHotspotFound", obj.toString());
                } catch (Exception ignored) {}
            }
            try (DatagramSocket ds = new DatagramSocket()) {
                ds.setBroadcast(true); ds.setSoTimeout(350);
                byte[] probeMsg = "ESMAIL_PROBE".getBytes(StandardCharsets.UTF_8);
                Set<String> targets = getBroadcastAddresses();
                if (gwIp != null && !gwIp.isEmpty()) targets.add(gwIp);
                for (String t : targets) {
                    try { ds.send(new DatagramPacket(probeMsg, probeMsg.length, InetAddress.getByName(t), UDP_PORT)); } catch (Exception ignored) {}
                }
                long deadline = System.currentTimeMillis() + 2400;
                byte[] buf = new byte[1024];
                while (System.currentTimeMillis() < deadline) {
                    try {
                        DatagramPacket rx = new DatagramPacket(buf, buf.length);
                        ds.receive(rx);
                        String txt = new String(rx.getData(), 0, rx.getLength(), StandardCharsets.UTF_8);
                        if (txt.startsWith("ESMAIL_HOST:")) {
                            JSONObject obj = new JSONObject(txt.substring("ESMAIL_HOST:".length()));
                            String senderIp = rx.getAddress().getHostAddress();
                            if (senderIp != null && !senderIp.isEmpty()) obj.put("ip", senderIp);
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
                clientOut = new PrintWriter(new OutputStreamWriter(sock.getOutputStream(), StandardCharsets.UTF_8), true);
                isClientConnected = true;
                emitJs2("onHotspotStatus", "connected", targetIp);
                try (BufferedReader br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while (isClientConnected && (line = br.readLine()) != null) {
                        if (!line.trim().isEmpty()) emitJs("onHotspotMsg", line);
                    }
                }
            } catch (Exception e) {
                emitJs2("onHotspotStatus", "error", "تعذر الاتصال بالمضيف (" + targetIp + ") — تأكد من الاتصال بنقطة الاتصال.");
            } finally {
                boolean wasConn = isClientConnected; isClientConnected = false;
                try { if (clientSocket != null) clientSocket.close(); } catch (Exception ignored) {}
                if (wasConn) emitJs2("onHotspotStatus", "disconnected", "انقطع الاتصال بالمضيف");
            }
        }).start();
    }

    private class EsmailNativeBridge {
        @JavascriptInterface
        public String getOrientation() {
            return String.format(Locale.US, "%.2f,%.2f,%.2f,%d", curYaw, curPitch, curRoll, sensorSource);
        }
        @JavascriptInterface
        public boolean hasPersonAI() { return poseDetector != null; }
        @JavascriptInterface
        public void analyzePersonAI(String base64Jpeg) { processAiFrame(base64Jpeg); }
        @JavascriptInterface
        public String getLocalIp() { return findBestLocalIp(); }
        @JavascriptInterface
        public String getGatewayIp() { return findGatewayIp(); }
        @JavascriptInterface
        public String startHost(String hostName, String mode, String style) {
            startHostThreads(hostName, mode, style); return findBestLocalIp();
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
                if (isHosting) relayToClients(clean, null);
                else if (isClientConnected && clientOut != null) {
                    try { clientOut.println(clean); clientOut.flush(); } catch (Exception ignored) {}
                }
            });
        }
        @JavascriptInterface
        public void disconnectNet() { stopAllNetworking(); }
    }
}
