package top.niunaijun.blackbox.media;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.R;

/** Mikan's version of the system "allow access to photos" dialog, answered per clone. */
public final class MediaPermissionActivity extends Activity {
    static final String EXTRA_USER = "bb_user", EXTRA_PACKAGE = "bb_package", EXTRA_LABEL = "bb_label",
            EXTRA_TARGET_SDK = "bb_target_sdk", EXTRA_CURRENT = "bb_current";
    private static final String TAG = "MediaPermission";
    private static final int HOST_MEDIA = 1, OTHERS = 2, PICK = 3;

    private String[] names;
    private int[] current;
    private int user, targetSdk;
    private String pkg;
    private final HashMap<String, Integer> hostResults = new HashMap<>();
    private int decided = -1;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        names = intent.getStringArrayExtra(CloneMediaAccess.EXTRA_NAMES);
        current = intent.getIntArrayExtra(EXTRA_CURRENT);
        user = intent.getIntExtra(EXTRA_USER, -1);
        pkg = intent.getStringExtra(EXTRA_PACKAGE);
        targetSdk = intent.getIntExtra(EXTRA_TARGET_SDK, Build.VERSION.SDK_INT);
        if (names == null || current == null || current.length != names.length || pkg == null || user < 0) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        if (state == null) ask(intent.getStringExtra(EXTRA_LABEL));
    }

    private void ask(String label) {
        String[] choices = {getString(R.string.bb_media_allow_all), getString(R.string.bb_media_allow_selected),
                getString(R.string.bb_media_deny)};
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.bb_media_title, label == null ? pkg : label))
                .setItems(choices, (d, which) -> {
                    if (which == 0) allowAll();
                    else if (which == 1) pickPhotos();
                    else decide(CloneMediaAccess.ASK);
                })
                // Dismissing answers this request only, like the system dialog.
                .setOnCancelListener(d -> keep())
                .show();
    }

    private void allowAll() {
        if (SystemGallery.hasPermission(this)) decide(CloneMediaAccess.ALL);
        else requestPermissions(SystemGallery.permissions(this), HOST_MEDIA);
    }

    private void pickPhotos() {
        Intent pick;
        if (Build.VERSION.SDK_INT >= 33) {
            pick = new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                    .putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
        } else {
            pick = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(pick, PICK);
        } catch (Exception e) {
            Toast.makeText(this, R.string.bb_media_picker_unavailable, Toast.LENGTH_SHORT).show();
            decide(CloneMediaAccess.SELECTED);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK) return;
        List<Uri> picked = new ArrayList<>();
        if (resultCode == RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) picked.add(clip.getItemAt(i).getUri());
            } else if (data.getData() != null) {
                picked.add(data.getData());
            }
        }
        if (picked.isEmpty()) {
            decide(CloneMediaAccess.SELECTED);
            return;
        }
        int owner = BlackBoxCore.get().getGalleryOwner(user, pkg);
        new Thread(() -> {
            for (Uri uri : picked) {
                try {
                    BlackBoxMediaStore.grantSelectedImage(getApplicationContext(), owner, uri);
                } catch (Exception e) {
                    Log.w(TAG, "Cannot copy a selected photo", e);
                }
            }
            runOnUiThread(() -> decide(CloneMediaAccess.SELECTED));
        }, "clone-photo-grant").start();
    }

    private void keep() {
        decided = CloneMediaAccess.state(user, pkg);
        askOthers();
    }

    private void decide(int state) {
        CloneMediaAccess.set(user, pkg, state);
        decided = state;
        askOthers();
    }

    /** Permissions requested together with media that the clone does not have yet go to the system as before. */
    private void askOthers() {
        List<String> missing = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            if (!CloneMediaAccess.isMediaPermission(names[i]) && current[i] != PackageManager.PERMISSION_GRANTED) {
                missing.add(names[i]);
            }
        }
        if (missing.isEmpty()) reply();
        else requestPermissions(missing.toArray(new String[0]), OTHERS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == HOST_MEDIA) {
            if (SystemGallery.hasPermission(this)) {
                decide(CloneMediaAccess.ALL);
            } else {
                Toast.makeText(this, R.string.bb_media_host_denied, Toast.LENGTH_LONG).show();
                keep();
            }
        } else if (requestCode == OTHERS) {
            for (int i = 0; i < permissions.length && i < grantResults.length; i++) {
                hostResults.put(permissions[i], grantResults[i]);
            }
            reply();
        }
    }

    private void reply() {
        int[] results = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            if (CloneMediaAccess.isMediaPermission(names[i])) {
                results[i] = CloneMediaAccess.result(decided, names[i], targetSdk);
            } else if (current[i] == PackageManager.PERMISSION_GRANTED) {
                results[i] = PackageManager.PERMISSION_GRANTED;
            } else {
                Integer host = hostResults.get(names[i]);
                results[i] = host != null ? host : PackageManager.PERMISSION_DENIED;
            }
        }
        setResult(RESULT_OK, new Intent()
                .putExtra(CloneMediaAccess.EXTRA_NAMES, names)
                .putExtra(CloneMediaAccess.EXTRA_RESULTS, results));
        finish();
    }
}
