// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.net.Uri;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Predicate;

/** Parse only the current share. Never consult the clipboard or open a URI here. */
final class ShareInput {
    final ClipData files;
    final String text;

    private ShareInput(ClipData files, String text) {
        this.files = files;
        this.text = text;
    }

    // PROCESS_TEXT is a separate, read-only selection. Never fall back to
    // a caption, a stream, a shortcut destination or the local clipboard.
    static String selection(Intent intent) {
        if (!Intent.ACTION_PROCESS_TEXT.equals(intent.getAction()) ||
                !"text/plain".equals(intent.getType()) || intent.getData() != null ||
                intent.getClipData() != null || intent.getSelector() != null ||
                intent.hasExtra(Intent.EXTRA_STREAM) || intent.hasExtra(Intent.EXTRA_TEXT) ||
                intent.hasExtra(Intent.EXTRA_HTML_TEXT) || intent.hasExtra(Intent.EXTRA_SHORTCUT_ID) ||
                intent.getBooleanExtra(ClipDescription.EXTRA_IS_SENSITIVE, false)) return null;
        CharSequence value = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        return value == null || value.length()==0 || value.length()>2047 ? null : value.toString();
    }

    static ShareInput read(Intent intent, String ownAuthority, Predicate<Uri> readable) {
        boolean single = Intent.ACTION_SEND.equals(intent.getAction());
        if (!single && !Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) return null;
        int limit = single ? 1 : 256;
        List<Uri> streams = null;
        if (intent.hasExtra(Intent.EXTRA_STREAM)) {
            if (single) {
                Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
                if (stream == null) return null;
                streams = List.of(stream);
            } else {
                streams = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
                if (streams == null || streams.isEmpty() || streams.size() > limit) return null;
            }
        }
        ClipData clip = intent.getClipData();
        List<Uri> attached = new ArrayList<>();
        if (clip != null) {
            int count = clip.getItemCount();
            if (count < 1 || count > limit) return null;
            for (int i = 0; i < count; i++) {
                ClipData.Item item = clip.getItemAt(i);
                if (item.getIntent() != null) return null;
                if (item.getUri() != null) attached.add(item.getUri());
            }
            if (!attached.isEmpty() && attached.size() != count) return null;
        }
        // The two carriers may describe the same selection. Never union
        // competing lists or fall back to the caption of a rejected file.
        if (!attached.isEmpty()) {
            if (streams != null && !attached.equals(streams)) return null;
            streams = attached;
        }
        if (streams == null) {
            if (!single || !"text/plain".equals(intent.getType()) || intent.getData() != null) return null;
            if (clip != null && clip.getDescription().getExtras() != null &&
                    clip.getDescription().getExtras().getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)) return null;
            CharSequence value = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            return value == null ? null : new ShareInput(null, value.toString());
        }
        ClipData safe = null;
        for (Uri uri : new LinkedHashSet<>(streams)) {
            if (uri == null || !"content".equals(uri.getScheme())) return null;
            String authority = uri.getAuthority();
            if (authority == null || authority.trim().isEmpty() || authority.indexOf('@') >= 0 ||
                    !authority.equals(uri.getEncodedAuthority()) || ownAuthority.equalsIgnoreCase(authority) ||
                    !readable.test(uri)) return null;
            if (safe == null) safe = ClipData.newRawUri("分享文件", uri);
            else safe.addItem(new ClipData.Item(uri));
        }
        return new ShareInput(safe, null);
    }
}
