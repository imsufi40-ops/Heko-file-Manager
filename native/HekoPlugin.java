package com.heko.filemanager;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import androidx.activity.result.ActivityResult;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

@CapacitorPlugin(name = "Heko")
public class HekoPlugin extends Plugin {

    private File vaultDir() {
        File d = new File(getContext().getFilesDir(), "vault");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    @PluginMethod
    public void pickFiles(PluginCall call) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        startActivityForResult(call, i, "pickResult");
    }

    @ActivityCallback
    private void pickResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        final Intent data = result.getData();
        if (data == null) {
            JSObject r = new JSObject();
            r.put("files", new JSArray());
            call.resolve(r);
            return;
        }
        final List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int k = 0; k < data.getClipData().getItemCount(); k++) {
                uris.add(data.getClipData().getItemAt(k).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        final boolean del = call.getBoolean("deleteOriginals", false);
        new Thread(() -> {
            ContentResolver cr = getContext().getContentResolver();
            JSArray out = new JSArray();
            for (Uri u : uris) {
                try {
                    String name = "file";
                    Cursor c = cr.query(u, null, null, null, null);
                    if (c != null) {
                        if (c.moveToFirst()) {
                            int ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                            if (ix >= 0) name = c.getString(ix);
                        }
                        c.close();
                    }
                    String type = cr.getType(u);
                    File dest = new File(vaultDir(), System.currentTimeMillis() + "_" + name.replaceAll("[^A-Za-z0-9._-]", "_"));
                    try (InputStream in = cr.openInputStream(u); OutputStream os = new java.io.FileOutputStream(dest)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    boolean deleted = false;
                    if (del) {
                        try {
                            deleted = DocumentsContract.deleteDocument(cr, u);
                        } catch (Exception e) {
                            try {
                                deleted = cr.delete(u, null, null) > 0;
                            } catch (Exception e2) {
                                deleted = false;
                            }
                        }
                    }
                    JSObject o = new JSObject();
                    o.put("name", name);
                    o.put("type", type == null ? "file" : type);
                    o.put("path", dest.getAbsolutePath());
                    o.put("deleted", deleted);
                    out.put(o);
                } catch (Exception e) {
                    // skip file that failed to copy
                }
            }
            JSObject r = new JSObject();
            r.put("files", out);
            call.resolve(r);
        }).start();
    }

    @PluginMethod
    public void exportFile(PluginCall call) {
        final String path = call.getString("path");
        final String name = call.getString("name", "file");
        String type = call.getString("type", "");
        final boolean downloads = call.getBoolean("downloads", true);
        if (path == null) {
            call.reject("No path");
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            call.reject("Android 10 or newer required");
            return;
        }
        if (type == null) type = "";
        final String mime = type.isEmpty() ? "application/octet-stream" : type;
        new Thread(() -> {
            try {
                ContentResolver cr = getContext().getContentResolver();
                Uri coll;
                String rel;
                String where;
                if (!downloads && mime.startsWith("image")) {
                    coll = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                    rel = Environment.DIRECTORY_PICTURES + "/Heko";
                    where = "Pictures/Heko";
                } else if (!downloads && mime.startsWith("video")) {
                    coll = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
                    rel = Environment.DIRECTORY_MOVIES + "/Heko";
                    where = "Movies/Heko";
                } else if (!downloads && mime.startsWith("audio")) {
                    coll = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                    rel = Environment.DIRECTORY_MUSIC + "/Heko";
                    where = "Music/Heko";
                } else {
                    coll = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                    rel = Environment.DIRECTORY_DOWNLOADS + "/Heko";
                    where = "Downloads/Heko";
                }
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
                Uri dst = cr.insert(coll, v);
                if (dst == null) {
                    call.reject("Could not create file");
                    return;
                }
                try (InputStream in = new java.io.FileInputStream(new File(path)); OutputStream os = cr.openOutputStream(dst)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                }
                JSObject r = new JSObject();
                r.put("where", where);
                call.resolve(r);
            } catch (Exception e) {
                call.reject("Export failed: " + e.getMessage());
            }
        }).start();
    }

    @PluginMethod
    public void removeFile(PluginCall call) {
        String path = call.getString("path");
        if (path != null) {
            File f = new File(path);
            // only delete inside our own vault folder
            try {
                if (f.getCanonicalPath().startsWith(vaultDir().getCanonicalPath())) f.delete();
            } catch (Exception e) {
                // ignore
            }
        }
        call.resolve();
    }
}
