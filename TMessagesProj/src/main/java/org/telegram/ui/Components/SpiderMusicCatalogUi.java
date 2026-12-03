package org.telegram.ui.Components;

import android.content.Context;

import org.telegram.messenger.DialogObject;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.spidergram.SpiderMusicCatalog;
import org.telegram.messenger.spidergram.Spidergram;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ChatActivity;

import java.util.ArrayList;

public final class SpiderMusicCatalogUi {
    private SpiderMusicCatalogUi() {}

    private static String text(int id) { return LocaleController.getString(id); }

    public static void show(ChatActivity chat, int account, long dialogId) {
        Context context = chat.getParentActivity();
        if (context == null || dialogId == 0) return;
        long source = SpiderMusicCatalog.source(account);
        ArrayList<CharSequence> labels = new ArrayList<>();
        ArrayList<Runnable> actions = new ArrayList<>();
        boolean allowed = !DialogObject.isEncryptedDialog(dialogId) &&
            !Spidergram.isEncrypted(account, dialogId, chat.getTopicId());

        if (source == dialogId) {
            labels.add(text(R.string.SpiderCatalogClear));
            actions.add(() -> SpiderMusicCatalog.setSource(account, 0));
        } else if (SpiderMusicCatalog.canUseSource(account, dialogId)) {
            labels.add(text(R.string.SpiderCatalogSelect));
            actions.add(() -> new AlertDialog.Builder(context, chat.getResourceProvider())
                .setTitle(text(R.string.SpiderCatalogSelect))
                .setMessage(text(R.string.SpiderCatalogCaptionInfo))
                .setPositiveButton(text(R.string.OK), (dialog, which) -> SpiderMusicCatalog.setSource(account, dialogId))
                .setNegativeButton(text(R.string.Cancel), null).show());
        }

        boolean enabled = SpiderMusicCatalog.enabled(account, dialogId);
        if (source != 0 && source != dialogId && (allowed || enabled)) {
            labels.add(text(enabled ? R.string.SpiderCatalogDisable : R.string.SpiderCatalogEnable));
            actions.add(() -> SpiderMusicCatalog.setEnabled(account, dialogId, !enabled));
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(context, chat.getResourceProvider())
            .setTitle(text(R.string.SpiderCatalogMenu))
            .setNegativeButton(text(R.string.Close), null);
        if (labels.isEmpty()) {
            builder.setMessage(text(allowed ? R.string.SpiderCatalogNoSource : R.string.SpiderCatalogEncrypted));
        } else {
            // Telegram's alert shows the explanatory text and the choices together.
            builder.setMessage(text(R.string.SpiderCatalogBehavior));
            builder.setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> actions.get(which).run());
        }
        builder.show();
    }
}
