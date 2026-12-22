package com.favour.cast;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.text.format.Formatter;
import android.util.DisplayMetrics;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

public class ScreenMirrorService extends Service {
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_DATA = "projectionData";
    public static final String ACTION_STOP = "com.favour.cast.STOP_MIRROR";
    private static final int PORT = 8766;
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private ServerSocket server;
    private volatile boolean running;
    private volatile byte[] latestFrame;
    private Thread serverThread;
    private int width, height;

    @Override public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel("cast_mirror", "Screen mirroring", NotificationManager.IMPORTANCE_LOW);
            getSystemService(NotificationManager.class).createNotificationChannel(channel);
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "cast_mirror")
                : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("Cast screen mirroring")
                .setContentText("Screen sharing is active on your Wi-Fi network")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(7, notification);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED);
        Intent data = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra(EXTRA_DATA, Intent.class)
                : intent.getParcelableExtra(EXTRA_DATA);
        if (data == null || resultCode != Activity.RESULT_OK) { stopSelf(); return START_NOT_STICKY; }
        MediaProjectionManager manager = (MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = manager.getMediaProjection(resultCode, data);
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        startMirror();
        return START_NOT_STICKY;
    }

    private void startMirror() {
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        float scale = Math.min(1f, 960f / Math.max(metrics.widthPixels, metrics.heightPixels));
        width = Math.max(1, (int)(metrics.widthPixels * scale));
        height = Math.max(1, (int)(metrics.heightPixels * scale));
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(source -> {
            Image image = null;
            try {
                image = source.acquireLatestImage();
                if (image == null) return;
                Image.Plane plane = image.getPlanes()[0];
                ByteBuffer buffer = plane.getBuffer();
                int pixelStride = plane.getPixelStride();
                int rowStride = plane.getRowStride();
                int paddedWidth = width + Math.max(0, (rowStride - pixelStride * width) / pixelStride);
                Bitmap padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888);
                byte[] pixelBytes = new byte[paddedWidth * height * 4];
                buffer.rewind();
                int bytesToCopy = Math.min(buffer.remaining(), pixelBytes.length);
                buffer.get(pixelBytes, 0, bytesToCopy);
                padded.copyPixelsFromBuffer(ByteBuffer.wrap(pixelBytes));
                Bitmap frame = paddedWidth == width ? padded : Bitmap.createBitmap(padded, 0, 0, width, height);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                frame.compress(Bitmap.CompressFormat.JPEG, 60, bytes);
                latestFrame = bytes.toByteArray();
                if (frame != padded) frame.recycle();
                padded.recycle();
            } catch (Exception ignored) {
            } finally { if (image != null) image.close(); }
        }, null);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { stopSelf(); }
        }, null);
        display = projection.createVirtualDisplay("CastScreenMirror", width, height,
                metrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, null);
        startServer();
    }

    private void startServer() {
        running = true;
        serverThread = new Thread(() -> {
            try (ServerSocket socket = new ServerSocket(PORT)) {
                server = socket;
                while (running) {
                    Socket client = socket.accept();
                    Thread worker = new Thread(() -> serve(client), "CastMirrorClient");
                    worker.start();
                }
            } catch (IOException ignored) { }
        }, "CastMirrorServer");
        serverThread.start();
    }

    private void serve(Socket socket) {
        try {
            socket.setSoTimeout(10000);
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream()));
            String request = in.readLine();
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) { }
            OutputStream out = socket.getOutputStream();
            if (request != null && request.startsWith("GET /tv")) {
                String page = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><title>Cast</title><style>html,body{margin:0;background:#05070b;width:100%;height:100%;overflow:hidden}img{width:100%;height:100%;object-fit:contain}</style></head><body><img src='/stream.mjpg'></body></html>";
                byte[] body = page.getBytes("UTF-8");
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "+body.length+"\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                out.write(body);
            } else if (request != null && request.startsWith("GET /stream.mjpg")) {
                out.write("HTTP/1.1 200 OK\r\nCache-Control: no-cache, no-store\r\nConnection: close\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n\r\n".getBytes("UTF-8"));
                while (running && !socket.isClosed()) {
                    byte[] frame = latestFrame;
                    if (frame != null) {
                        out.write(("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: "+frame.length+"\r\n\r\n").getBytes("UTF-8"));
                        out.write(frame);
                        out.write("\r\n".getBytes("UTF-8"));
                        out.flush();
                    }
                    Thread.sleep(100);
                }
            } else {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes("UTF-8"));
            }
        } catch (Exception ignored) {
        } finally { try { socket.close(); } catch (Exception ignored) { } }
    }

    public static String getMirrorUrl(android.content.Context context) {
        try {
            WifiManager wifi = (WifiManager)context.getApplicationContext().getSystemService(WIFI_SERVICE);
            String ip = Formatter.formatIpAddress(wifi.getConnectionInfo().getIpAddress());
            return "http://" + ip + ":" + PORT + "/tv";
        } catch (Exception e) { return "http://PHONE-IP:" + PORT + "/tv"; }
    }

    @Override public void onDestroy() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) { }
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}