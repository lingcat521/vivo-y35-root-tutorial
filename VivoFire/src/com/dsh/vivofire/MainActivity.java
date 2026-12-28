package com.dsh.vivofire;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

public class MainActivity extends Activity {
    private static final int VID = 0x0E8D;
    private static final int PID = 0x201C;
    private static final String ACTION_USB_PERMISSION = "com.dsh.vivofire.USB_PERMISSION";
    private static final int REQ_PICK_IMG = 1001;

    private static final byte[] PREFIX = "oem getinfo  ".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GADGET = new byte[]{0x45, 0x12, 0x27, 0x48};

    private UsbManager usbManager;
    private TextView statusView;
    private TextView logView;
    private TextView fileView;
    private EditText hexInput;
    private Button flashBtn;
    private byte[] pendingPayload;
    private String pendingLabel;
    private Uri selectedUri;
    private String selectedName = "";
    private long selectedSize = -1;
    private Uri pendingFlashUri;
    private boolean receiverRegistered = false;
    private volatile boolean busy = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (granted && dev != null && dev.getVendorId() == VID && dev.getProductId() == PID) {
                    if (pendingFlashUri != null) {
                        Uri u = pendingFlashUri;
                        pendingFlashUri = null;
                        confirmAndFlash(dev, u);
                    } else if (pendingPayload != null) {
                        byte[] p = pendingPayload;
                        String label = pendingLabel;
                        pendingPayload = null;
                        pendingLabel = null;
                        doSend(dev, label, p);
                    }
                } else {
                    setStatus(granted ? "权限已授予但设备不匹配" : "USB 权限被拒绝");
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)
                    || UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                refreshStatus();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        setContentView(buildUi());
        registerUsbReceiver();
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        if (receiverRegistered) {
            try { unregisterReceiver(receiver); } catch (Throwable ignored) {}
            receiverRegistered = false;
        }
        super.onDestroy();
    }

    private void registerUsbReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        receiverRegistered = true;
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("VivoFire 2.0 — PD2230K .18 解锁 + fastboot 刷 boot");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        root.addView(title);

        TextView hint = new TextView(this);
        hint.setText("第二台手机（OTG 主机）用。刷 boot：先下载 magisk_patched 镜像 → 选镜像 → 目标进 fastboot → 点刷入。");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        root.addView(hint);

        statusView = new TextView(this);
        statusView.setPadding(0, dp(6), 0, dp(6));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        root.addView(statusView);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        Button bRefresh = new Button(this);
        bRefresh.setText("刷新");
        bRefresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { refreshStatus(); }
        });
        Button bCtrl35 = new Button(this);
        bCtrl35.setText("Ctrl35");
        bCtrl35.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("ctrl35", makeCtrl35()); }
        });
        Button bFire = new Button(this);
        bFire.setText("FIRE 解锁");
        bFire.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("FIRE", makeFire()); }
        });
        row1.addView(bRefresh);
        row1.addView(bCtrl35);
        row1.addView(bFire);
        root.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        Button bGetUnlocked = new Button(this);
        bGetUnlocked.setText("getvar:unlocked");
        bGetUnlocked.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("getvar:unlocked", "getvar:unlocked".getBytes(StandardCharsets.US_ASCII)); }
        });
        Button bGetSecure = new Button(this);
        bGetSecure.setText("getvar:secure");
        bGetSecure.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("getvar:secure", "getvar:secure".getBytes(StandardCharsets.US_ASCII)); }
        });
        Button bMaxDl = new Button(this);
        bMaxDl.setText("max-dl-size");
        bMaxDl.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSend("max-download-size", "getvar:max-download-size".getBytes(StandardCharsets.US_ASCII)); }
        });
        row2.addView(bGetUnlocked);
        row2.addView(bGetSecure);
        row2.addView(bMaxDl);
        root.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        Button pickBtn = new Button(this);
        pickBtn.setText("① 选择 boot 镜像");
        pickBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                it.addCategory(Intent.CATEGORY_OPENABLE);
                it.setType("*/*");
                try {
                    startActivityForResult(it, REQ_PICK_IMG);
                } catch (Throwable t) {
                    appendLog("打开文件选择器失败: " + t);
                }
            }
        });
        flashBtn = new Button(this);
        flashBtn.setText("② 刷入 boot 并重启");
        flashBtn.setEnabled(false);
        flashBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startFlashSelected(); }
        });
        row3.addView(pickBtn);
        row3.addView(flashBtn);
        root.addView(row3);

        fileView = new TextView(this);
        fileView.setText("未选择镜像。镜像应为 magisk_patched-*.img（约 96MB）。");
        fileView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        root.addView(fileView);

        hexInput = new EditText(this);
        hexInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        hexInput.setTypeface(android.graphics.Typeface.MONOSPACE);
        hexInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hexInput.setText(bytesToHex(makeFire()));
        hexInput.setHint("自定义十六进制 payload");
        root.addView(hexInput);

        Button bCustom = new Button(this);
        bCustom.setText("发送编辑框 Hex");
        bCustom.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    byte[] p = hexToBytes(hexInput.getText().toString());
                    startSend("custom(" + p.length + "B)", p);
                } catch (Throwable t) {
                    appendLog("Hex 解析失败: " + t.getMessage());
                }
            }
        });
        root.addView(bCustom);

        TextView logTitle = new TextView(this);
        logTitle.setText("日志：");
        root.addView(logTitle);
        ScrollView sc = new ScrollView(this);
        logView = new TextView(this);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        logView.setMovementMethod(new ScrollingMovementMethod());
        sc.addView(logView);
        root.addView(sc, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        ScrollView outer = new ScrollView(this);
        outer.addView(root);
        return outer;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMG && resultCode == RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri == null) return;
            selectedUri = uri;
            selectedName = "";
            selectedSize = -1;
            try {
                ContentResolver cr = getContentResolver();
                Cursor c = cr.query(uri, null, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) {
                            int ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                            if (ni >= 0 && !c.isNull(ni)) selectedName = c.getString(ni);
                            int si = c.getColumnIndex(OpenableColumns.SIZE);
                            if (si >= 0 && !c.isNull(si)) selectedSize = c.getLong(si);
                        }
                    } finally { c.close(); }
                }
            } catch (Throwable t) {
                appendLog("读取文件信息失败: " + t);
            }
            fileView.setText("已选择: " + (selectedName.isEmpty() ? uri.toString() : selectedName) + (selectedSize >= 0 ? "  (" + selectedSize + " bytes)" : ""));
            flashBtn.setEnabled(true);
            appendLog("已选择镜像: " + selectedName + " size=" + selectedSize);
        }
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private static byte[] makeCtrl35() {
        byte[] out = new byte[PREFIX.length + 35];
        System.arraycopy(PREFIX, 0, out, 0, PREFIX.length);
        for (int i = PREFIX.length; i < out.length; i++) out[i] = (byte) 'A';
        return out;
    }

    private static byte[] makeFire() {
        byte[] out = new byte[PREFIX.length + 44 + GADGET.length + 3];
        System.arraycopy(PREFIX, 0, out, 0, PREFIX.length);
        int p = PREFIX.length;
        for (int i = 0; i < 44; i++) out[p++] = (byte) 'A';
        System.arraycopy(GADGET, 0, out, p, GADGET.length);
        p += GADGET.length;
        out[p++] = (byte) 'A';
        out[p++] = (byte) 'A';
        out[p++] = (byte) 'A';
        return out;
    }

    private UsbDevice findTarget() {
        if (usbManager == null) return null;
        Map<String, UsbDevice> list = usbManager.getDeviceList();
        if (list == null) return null;
        for (UsbDevice d : list.values()) {
            if (d.getVendorId() == VID && d.getProductId() == PID) return d;
        }
        return null;
    }

    private void refreshStatus() {
        StringBuilder sb = new StringBuilder();
        Map<String, UsbDevice> list = usbManager == null ? null : usbManager.getDeviceList();
        int n = list == null ? 0 : list.size();
        sb.append("USB 设备数: ").append(n).append("\n");
        if (list != null) {
            for (UsbDevice d : list.values()) {
                sb.append(String.format("  %04x:%04x  %s\n", d.getVendorId(), d.getProductId(), d.getDeviceName()));
            }
        }
        UsbDevice t = findTarget();
        if (t == null) {
            sb.append("未找到目标 fastboot 设备 0e8d:201c。\n请让目标进入 fastboot，用 OTG 线连接后点「刷新」。");
        } else {
            sb.append("找到目标 0e8d:201c，权限=").append(usbManager.hasPermission(t) ? "有" : "无").append("\n");
            UsbInterface intf = t.getInterfaceCount() > 0 ? t.getInterface(0) : null;
            if (intf != null) {
                sb.append("interface0: class=").append(intf.getInterfaceClass()).append(" subclass=").append(intf.getInterfaceSubclass())
                  .append(" protocol=").append(intf.getInterfaceProtocol()).append(" endpoints=").append(intf.getEndpointCount()).append("\n");
                for (int i = 0; i < intf.getEndpointCount(); i++) {
                    UsbEndpoint ep = intf.getEndpoint(i);
                    sb.append(String.format("  ep 0x%02x dir=%s type=%d max=%d\n", ep.getAddress(),
                            ep.getDirection() == UsbConstants.USB_DIR_OUT ? "OUT" : "IN",
                            ep.getType(), ep.getMaxPacketSize()));
                }
            }
        }
        statusView.setText(sb.toString());
    }

    private void setStatus(final String s) {
        runOnUiThread(new Runnable() { public void run() { statusView.setText(s); } });
    }

    private void appendLog(final String s) {
        runOnUiThread(new Runnable() { public void run() { logView.append(s + "\n"); } });
    }

    private void startSend(final String label, final byte[] payload) {
        if (busy) { appendLog("操作进行中，请等当前任务结束"); return; }
        UsbDevice d = findTarget();
        if (d == null) {
            setStatus("未发现 fastboot 设备 0e8d:201c。先让目标进入 fastboot 并连好 OTG。");
            return;
        }
        if (!usbManager.hasPermission(d)) {
            pendingPayload = payload;
            pendingLabel = label;
            pendingFlashUri = null;
            setStatus("请求 USB 权限，请在弹窗点「允许」…");
            requestUsbPermission(d);
            return;
        }
        doSend(d, label, payload);
    }

    private void requestUsbPermission(UsbDevice d) {
        Intent intent = new Intent(ACTION_USB_PERMISSION);
        intent.setPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, intent, flags);
        usbManager.requestPermission(d, pi);
    }

    private void doSend(final UsbDevice dev, final String label, final byte[] payload) {
        busy = true;
        setStatus("发送 " + label + " (" + payload.length + "B)…");
        new Thread(new Runnable() {
            public void run() {
                final String result = transfer(dev, payload);
                busy = false;
                runOnUiThread(new Runnable() {
                    public void run() {
                        logView.append("==== [" + label + "] " + payload.length + "B ====\n" + result + "\n");
                        statusView.setText("完成 " + label + "，见日志。");
                    }
                });
            }
        }).start();
    }

    private String transfer(UsbDevice dev, byte[] payload) {
        StringBuilder out = new StringBuilder();
        UsbDeviceConnection conn = null;
        UsbInterface intf = null;
        try {
            if (dev.getInterfaceCount() < 1) return "设备没有接口\n";
            intf = dev.getInterface(0);
            if (intf == null) return "interface0 为 null\n";
            UsbEndpoint epOut = null, epIn = null;
            for (int i = 0; i < intf.getEndpointCount(); i++) {
                UsbEndpoint ep = intf.getEndpoint(i);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep;
            }
            out.append("interface0: out=").append(epOut == null ? "-" : String.format("0x%02x", epOut.getAddress()))
               .append(" in=").append(epIn == null ? "-" : String.format("0x%02x", epIn.getAddress())).append("\n");
            if (epOut == null) return out.append("没有 BULK OUT 端点\n").toString();
            conn = usbManager.openDevice(dev);
            if (conn == null) return out.append("openDevice 返回 null（权限/占用?）\n").toString();
            boolean claimed = conn.claimInterface(intf, true);
            out.append("claimInterface=").append(claimed).append("\n");
            if (!claimed) return out.append("claimInterface 失败\n").toString();
            int w = conn.bulkTransfer(epOut, payload, payload.length, 3000);
            out.append("OUT ").append(w).append(" / ").append(payload.length).append(" bytes\n");
            if (epIn != null && w >= 0) {
                byte[] buf = new byte[512];
                int r = conn.bulkTransfer(epIn, buf, buf.length, 3000);
                if (r > 0) {
                    byte[] resp = new byte[r];
                    System.arraycopy(buf, 0, resp, 0, r);
                    out.append("IN ").append(r).append("B: ").append(bytesToHex(resp)).append("\n");
                    out.append("ASCII: ").append(printable(resp)).append("\n");
                } else {
                    out.append("IN 读取: ").append(r).append("（超时或设备已复位；FIRE 后这属预期）\n");
                }
            }
        } catch (Throwable t) {
            out.append("异常: ").append(t.toString()).append("\n");
        } finally {
            if (conn != null) {
                try { if (intf != null) conn.releaseInterface(intf); } catch (Throwable ignored) {}
                try { conn.close(); } catch (Throwable ignored) {}
            }
        }
        return out.toString();
    }

    // ================= fastboot flash boot =================

    private void startFlashSelected() {
        if (busy) { appendLog("有任务进行中，请稍候"); return; }
        if (selectedUri == null) { setStatus("还没选镜像"); return; }
        UsbDevice d = findTarget();
        if (d == null) { setStatus("未发现 fastboot 设备 0e8d:201c。先让目标进 fastboot 并连好 OTG。"); return; }
        if (!usbManager.hasPermission(d)) {
            pendingFlashUri = selectedUri;
            pendingPayload = null;
            setStatus("请求 USB 权限，请在弹窗点「允许」…");
            requestUsbPermission(d);
            return;
        }
        confirmAndFlash(d, selectedUri);
    }

    private void confirmAndFlash(final UsbDevice d, final Uri uri) {
        final String name = selectedName == null || selectedName.isEmpty() ? uri.toString() : selectedName;
        new AlertDialog.Builder(this)
            .setTitle("确认刷入 boot")
            .setMessage("将把\n" + name + "\n写入目标机 boot 分区并重启。\n请确认这是刚用 Magisk 修补出的 magisk_patched 镜像。")
            .setPositiveButton("刷入", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface dialog, int which) { doFlash(d, uri, name); }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void doFlash(final UsbDevice dev, final Uri uri, final String name) {
        busy = true;
        setStatus("开始刷入 " + name + "…");
        new Thread(new Runnable() {
            public void run() {
                final String result = flashBoot(dev, uri, name);
                busy = false;
                runOnUiThread(new Runnable() {
                    public void run() {
                        logView.append("==== [FLASH BOOT] " + name + " ====\n" + result + "\n");
                        statusView.setText("刷入流程结束，见日志。");
                    }
                });
            }
        }).start();
    }

    private String readResponse(UsbDeviceConnection conn, UsbEndpoint epIn, int totalTimeoutMs, boolean waitResult) {
        StringBuilder sb = new StringBuilder();
        byte[] buf = new byte[512];
        long deadline = System.currentTimeMillis() + totalTimeoutMs;
        while (System.currentTimeMillis() < deadline) {
            int r = conn.bulkTransfer(epIn, buf, buf.length, 2000);
            if (r > 0) {
                sb.append(new String(buf, 0, r, StandardCharsets.US_ASCII));
                String s = sb.toString();
                if (waitResult) {
                    if (s.contains("OKAY") || s.contains("FAIL")) break;
                } else {
                    break;
                }
            }
        }
        return sb.toString();
    }

    private String flashBoot(UsbDevice dev, Uri uri, String name) {
        StringBuilder out = new StringBuilder();
        UsbDeviceConnection conn = null;
        UsbInterface intf = null;
        InputStream in = null;
        try {
            ContentResolver cr = getContentResolver();
            long size = selectedSize;
            if (size <= 0) {
                Cursor c = cr.query(uri, null, null, null, null);
                if (c != null) {
                    try {
                        if (c.moveToFirst()) {
                            int si = c.getColumnIndex(OpenableColumns.SIZE);
                            if (si >= 0 && !c.isNull(si)) size = c.getLong(si);
                        }
                    } finally { c.close(); }
                }
            }
            if (size <= 0) return "无法获取镜像大小，停止\n";
            out.append("镜像: ").append(name).append("  size=").append(size).append(" (0x").append(Long.toHexString(size)).append(")\n");

            if (dev.getInterfaceCount() < 1) return out.append("设备没有接口\n").toString();
            intf = dev.getInterface(0);
            if (intf == null) return out.append("interface0 为 null\n").toString();
            UsbEndpoint epOut = null, epIn = null;
            for (int i = 0; i < intf.getEndpointCount(); i++) {
                UsbEndpoint ep = intf.getEndpoint(i);
                if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (ep.getDirection() == UsbConstants.USB_DIR_OUT && epOut == null) epOut = ep;
                if (ep.getDirection() == UsbConstants.USB_DIR_IN && epIn == null) epIn = ep;
            }
            out.append("endpoints: out=").append(epOut == null ? "-" : String.format("0x%02x", epOut.getAddress()))
               .append(" in=").append(epIn == null ? "-" : String.format("0x%02x", epIn.getAddress())).append("\n");
            if (epOut == null || epIn == null) return out.append("缺少 BULK 端点\n").toString();

            conn = usbManager.openDevice(dev);
            if (conn == null) return out.append("openDevice 返回 null\n").toString();
            if (!conn.claimInterface(intf, true)) return out.append("claimInterface 失败\n").toString();

            String dl = String.format("download:%08x", size);
            int w = conn.bulkTransfer(epOut, dl.getBytes(StandardCharsets.US_ASCII), dl.length(), 3000);
            out.append("命令 '").append(dl).append("' -> OUT ").append(w).append("\n");
            if (w < 0) return out.append("发送 download 命令失败\n").toString();
            setStatus("等待设备 DATA 响应…");
            String resp = readResponse(conn, epIn, 6000, false);
            out.append("设备: ").append(resp.trim()).append("\n");
            if (!resp.startsWith("DATA")) return out.append("未收到 DATA 响应，停止\n").toString();

            in = cr.openInputStream(uri);
            if (in == null) return out.append("无法打开镜像文件\n").toString();
            byte[] buf = new byte[16384];
            long sent = 0;
            int lastDecile = -1;
            while (sent < size) {
                int want = (int) Math.min(buf.length, size - sent);
                int r = in.read(buf, 0, want);
                if (r < 0) break;
                byte[] chunk = new byte[r];
                System.arraycopy(buf, 0, chunk, 0, r);
                int off = 0;
                int fails = 0;
                while (off < r) {
                    byte[] part = chunk;
                    if (off > 0) {
                        part = new byte[r - off];
                        System.arraycopy(chunk, off, part, 0, part.length);
                    }
                    int n = conn.bulkTransfer(epOut, part, part.length, 5000);
                    if (n < 0) {
                        fails++;
                        if (fails > 5) return out.append("数据发送失败于 offset ").append(sent).append("\n").toString();
                        try { Thread.sleep(50); } catch (InterruptedException ignored) {}
                        continue;
                    }
                    fails = 0;
                    off += n;
                    sent += n;
                }
                int decile = (int) (sent * 10 / size);
                if (decile != lastDecile) {
                    lastDecile = decile;
                    out.append("已发送 ").append(sent).append(" / ").append(size).append(" (")
                       .append(sent * 100 / size).append("%)\n");
                    setStatus("正在发送镜像数据 " + (sent * 100 / size) + "%…");
                }
            }
            try { in.close(); } catch (Throwable ignored) {}
            in = null;
            out.append("镜像发送完成: ").append(sent).append(" / ").append(size).append(" bytes\n");
            if (sent != size) return out.append("发送长度不符，已停止（未执行 flash）\n").toString();

            setStatus("等待 download 的 OKAY…");
            resp = readResponse(conn, epIn, 30000, true);
            out.append("设备: ").append(resp.replace("\n", " | ").trim()).append("\n");
            if (!resp.contains("OKAY") || resp.contains("FAIL")) return out.append("download 未成功（未见 OKAY），停止\n").toString();

            String fl = "flash:boot";
            w = conn.bulkTransfer(epOut, fl.getBytes(StandardCharsets.US_ASCII), fl.length(), 3000);
            out.append("命令 '").append(fl).append("' -> OUT ").append(w).append("\n");
            if (w < 0) return out.append("发送 flash 命令失败\n").toString();
            setStatus("设备正在写入 boot 分区，等待 OKAY…");
            resp = readResponse(conn, epIn, 90000, true);
            out.append("设备: ").append(resp.replace("\n", " | ").trim()).append("\n");
            if (resp.contains("FAIL") || !resp.contains("OKAY")) return out.append("flash:boot 未确认成功，停止（不要重启，请把日志发我）\n").toString();

            String rb = "reboot";
            w = conn.bulkTransfer(epOut, rb.getBytes(StandardCharsets.US_ASCII), rb.length(), 3000);
            out.append("命令 'reboot' -> OUT ").append(w).append("\n");
            out.append("刷入完成！手机正在重启，请等 1-3 分钟进入系统。\n");
            setStatus("刷入完成，手机重启中。");
        } catch (Throwable t) {
            out.append("异常: ").append(t.toString()).append("\n");
        } finally {
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
            if (conn != null) {
                try { if (intf != null) conn.releaseInterface(intf); } catch (Throwable ignored) {}
                try { conn.close(); } catch (Throwable ignored) {}
            }
        }
        return out.toString();
    }

    private static byte[] hexToBytes(String s) {
        String h = s.replaceAll("[^0-9a-fA-F]", "");
        if ((h.length() & 1) != 0) throw new IllegalArgumentException("hex 长度必须为偶数");
        byte[] out = new byte[h.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String bytesToHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    private static String printable(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            int c = x & 0xff;
            sb.append(c >= 32 && c < 127 ? (char) c : '.');
        }
        return sb.toString();
    }
}
