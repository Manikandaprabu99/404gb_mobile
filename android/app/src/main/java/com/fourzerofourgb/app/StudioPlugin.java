package com.fourzerofourgb.app;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;
import org.json.JSONException;

/** Trip Studio exports: files made in the app, staged in the cache in chunks, then saved to the gallery or shared. */
@CapacitorPlugin(
    name = "Studio",
    permissions = { @Permission(alias = StudioPlugin.ALIAS_STORAGE_WRITE, strings = { Manifest.permission.WRITE_EXTERNAL_STORAGE }) }
)
public class StudioPlugin extends Plugin {

    static final String ALIAS_STORAGE_WRITE = "storageWrite";
    private static final String TAG = "StudioPlugin";
    private static final String STAGING_DIR = "studio";
    private static final String FOLDER = "404 Studio";
    private static final long STALE_MS = 24L * 60 * 60 * 1000;
    private static final Pattern TOKEN = Pattern.compile("^[0-9a-f-]{36}$");
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9 ._()-]{0,120}\\.(jpg|jpeg|png|mp4|webm)$");

    private ExecutorService io;

    @Override
    public void load() {
        io = Executors.newSingleThreadExecutor();
        io.execute(this::removeStale);
    }

    @Override
    protected void handleOnDestroy() {
        if (io != null) io.shutdown();
    }

    @PluginMethod
    public void begin(PluginCall call) {
        String name = call.getString("name");
        if (name == null || !NAME.matcher(name).matches()) {
            call.reject("A file name ending in .jpg, .png, .mp4 or .webm is required", "INVALID_ARGUMENT");
            return;
        }
        run(call, () -> {
            String token = UUID.randomUUID().toString();
            File dir = new File(stagingRoot(), token);
            if (!dir.mkdirs()) {
                call.reject("Could not prepare the file", "SAVE_FAILED");
                return;
            }
            try {
                if (!new File(dir, name).createNewFile()) throw new IOException("exists");
            } catch (IOException e) {
                call.reject("Could not prepare the file", "SAVE_FAILED", e);
                return;
            }
            JSObject result = new JSObject();
            result.put("token", token);
            call.resolve(result);
        });
    }

    @PluginMethod
    public void append(PluginCall call) {
        String token = call.getString("token");
        String data = call.getString("data");
        if (data == null) {
            call.reject("data is required", "INVALID_ARGUMENT");
            return;
        }
        run(call, () -> {
            try {
                File file = staged(token);
                byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                try (OutputStream out = new FileOutputStream(file, true)) {
                    out.write(bytes);
                }
                call.resolve();
            } catch (IllegalArgumentException | IOException e) {
                call.reject("Could not write the file: " + e.getMessage(), "SAVE_FAILED", e);
            }
        });
    }

    @PluginMethod
    public void save(PluginCall call) {
        if (needsLegacyWritePermission()) {
            requestPermissionForAlias(ALIAS_STORAGE_WRITE, call, "onSavePermission");
            return;
        }
        runSave(call);
    }

    @PermissionCallback
    private void onSavePermission(PluginCall call) {
        if (needsLegacyWritePermission()) {
            call.reject("Storage access was denied", "PERMISSION_DENIED");
            return;
        }
        runSave(call);
    }

    private void runSave(PluginCall call) {
        run(call, () -> {
            try {
                JSArray uris = new JSArray();
                for (String token : tokens(call)) {
                    File file = staged(token);
                    Uri uri = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? saveScoped(file) : saveLegacy(file);
                    uris.put(uri.toString());
                    deleteStaged(token);
                }
                JSObject result = new JSObject();
                result.put("uris", uris);
                call.resolve(result);
            } catch (IOException | JSONException | RuntimeException e) {
                call.reject("Could not save to your phone: " + e.getMessage(), "SAVE_FAILED", e);
            }
        });
    }

    @PluginMethod
    public void share(PluginCall call) {
        String text = call.getString("text");
        Context context = getContext();
        run(call, () -> {
            try {
                ArrayList<Uri> uris = new ArrayList<>();
                List<String> mimes = new ArrayList<>();
                for (String token : tokens(call)) {
                    File file = staged(token);
                    uris.add(FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file));
                    mimes.add(mimeOf(file.getName()));
                }
                if (uris.isEmpty()) {
                    call.reject("Nothing to share", "INVALID_ARGUMENT");
                    return;
                }
                String mimeType = shareType(mimes);
                getBridge()
                    .executeOnMainThread(() -> {
                        Intent send;
                        if (uris.size() == 1) {
                            send = new Intent(Intent.ACTION_SEND);
                            send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                        } else {
                            send = new Intent(Intent.ACTION_SEND_MULTIPLE);
                            send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                        }
                        send.setType(mimeType);
                        if (text != null && !text.isEmpty()) send.putExtra(Intent.EXTRA_TEXT, text);
                        ClipData clip = ClipData.newRawUri("404", uris.get(0));
                        for (int i = 1; i < uris.size(); i++) clip.addItem(new ClipData.Item(uris.get(i)));
                        send.setClipData(clip);
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        Intent chooser = Intent.createChooser(send, context.getString(R.string.share_chooser_title));
                        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        if (tryStart(chooser)) {
                            call.resolve();
                        } else {
                            call.reject("No app can share this", "SHARE_FAILED");
                        }
                    });
            } catch (IOException | JSONException | IllegalArgumentException e) {
                call.reject("Could not share: " + e.getMessage(), "SHARE_FAILED", e);
            }
        });
    }

    @PluginMethod
    public void discard(PluginCall call) {
        run(call, () -> {
            try {
                for (String token : tokens(call)) deleteStaged(token);
                call.resolve();
            } catch (JSONException | IOException e) {
                call.reject("Could not remove the files", "INVALID_ARGUMENT", e);
            }
        });
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private Uri saveScoped(File file) throws IOException {
        ContentResolver resolver = getContext().getContentResolver();
        String mime = mimeOf(file.getName());
        boolean video = mime.startsWith("video/");
        Uri collection = video
            ? MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            : MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, file.getName());
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, (video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES) + "/" + FOLDER);
        values.put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis());
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri item;
        try {
            item = resolver.insert(collection, values);
        } catch (IllegalArgumentException | SecurityException e) {
            throw new IOException("Could not create a gallery entry", e);
        }
        if (item == null) throw new IOException("Could not create a gallery entry");
        boolean ok = false;
        try {
            try (OutputStream out = resolver.openOutputStream(item, "w"); InputStream in = new FileInputStream(file)) {
                if (out == null) throw new IOException("Could not open the gallery entry");
                copy(in, out);
            }
            ContentValues publish = new ContentValues();
            publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(item, publish, null, null);
            ok = true;
            return item;
        } finally {
            if (!ok) {
                try {
                    resolver.delete(item, null, null);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Could not remove the incomplete gallery entry", e);
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private Uri saveLegacy(File file) throws IOException {
        boolean video = mimeOf(file.getName()).startsWith("video/");
        File dir = new File(Environment.getExternalStoragePublicDirectory(video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_PICTURES), FOLDER);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Could not create " + dir);
        File target = new File(dir, file.getName());
        String base = file.getName().replaceFirst("\\.[^.]+$", "");
        String ext = file.getName().substring(base.length());
        for (int i = 1; target.exists(); i++) target = new File(dir, base + " (" + i + ")" + ext);
        try (InputStream in = new FileInputStream(file); OutputStream out = new FileOutputStream(target)) {
            copy(in, out);
        }
        MediaScannerConnection.scanFile(getContext(), new String[] { target.getAbsolutePath() }, null, null);
        return Uri.fromFile(target);
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
    }

    /** One type for the whole share: the shared type, else "image/*" or "video/*", else any. */
    private static String shareType(List<String> mimes) {
        String first = mimes.get(0);
        String family = first.substring(0, first.indexOf('/'));
        boolean same = true;
        boolean sameFamily = true;
        for (String mime : mimes) {
            same &= mime.equals(first);
            sameFamily &= mime.startsWith(family + "/");
        }
        return same ? first : sameFamily ? family + "/*" : "*/*";
    }

    private static String mimeOf(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".webm")) return "video/webm";
        return "image/jpeg";
    }

    private File stagingRoot() {
        return new File(getContext().getCacheDir(), STAGING_DIR);
    }

    private File staged(String token) throws IOException {
        if (token == null || !TOKEN.matcher(token).matches()) throw new IOException("Unknown file");
        File[] files = new File(stagingRoot(), token).listFiles();
        if (files == null || files.length != 1) throw new IOException("Unknown file");
        return files[0];
    }

    private void deleteStaged(String token) throws IOException {
        File file = staged(token);
        File dir = file.getParentFile();
        if (!file.delete() || dir == null || !dir.delete()) Log.w(TAG, "Could not delete staged " + token);
    }

    private List<String> tokens(PluginCall call) throws JSONException {
        JSArray array = call.getArray("tokens");
        List<String> out = new ArrayList<>();
        if (array == null) return out;
        for (int i = 0; i < array.length(); i++) out.add(array.getString(i));
        return out;
    }

    /** Shared files must outlive the share sheet, so staged files are only swept a day later. */
    private void removeStale() {
        File[] dirs = stagingRoot().listFiles();
        if (dirs == null) return;
        long cutoff = System.currentTimeMillis() - STALE_MS;
        for (File dir : dirs) {
            if (dir.lastModified() > cutoff) continue;
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) if (!file.delete()) Log.w(TAG, "Could not delete " + file);
            if (!dir.delete()) Log.w(TAG, "Could not delete " + dir);
        }
    }

    private boolean needsLegacyWritePermission() {
        return (
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(getContext(), Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        );
    }

    private void run(PluginCall call, Runnable task) {
        try {
            io.execute(task);
        } catch (RejectedExecutionException e) {
            call.reject("The app is closing", "UNAVAILABLE", e);
        }
    }

    private boolean tryStart(Intent intent) {
        try {
            Activity activity = getActivity();
            if (activity != null) {
                activity.startActivity(intent);
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(intent);
            }
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }
}
